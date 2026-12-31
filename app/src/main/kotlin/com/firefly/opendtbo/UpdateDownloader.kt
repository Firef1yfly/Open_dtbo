package com.firefly.opendtbo

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 一次下载任务：进度、取消标记与活动连接都属于实例本身，不再使用全局单例状态。
 *
 * GitHub 直连下载在国内普遍偏慢，这里按 Content-Length 均分 [THREADS] 个字节段，
 * 每段一个连接以 HTTP Range 并发拉取，按段序写入同一文件的互不重叠区间。
 * 任一段失败即取消其余分段并清理半成品；取消/失败都会主动断开活动连接，
 * 避免阻塞中的 read 拖到超时。进度经 [downloadedBytes] / [totalBytes] 暴露，
 * 由调用方换算百分比。
 */
class UpdateDownloadSession(
    private val url: String,
    private val dest: File,
) {
    /** 已写入字节数（跨线程累加）。 */
    val downloadedBytes = AtomicLong(0)

    /** 总字节数，未知时为 -1。 */
    @Volatile
    var totalBytes: Long = -1
        private set

    /** 是否已被取消（用户取消、失败联动取消或协程取消）。 */
    val isCancelled = AtomicBoolean(false)

    /** 整任务截止时刻（单调时钟），防止低速连接无限拖延。 */
    @Volatile
    private var deadlineMillis: Long = 0

    /** 活动连接集合：取消/失败时统一断开，立即打断阻塞读。 */
    private val activeConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()

    /** 本次任务的后台线程池。 */
    @Volatile
    private var pool: java.util.concurrent.ExecutorService? = null

    /** 防止同一 session 被重复 run()（每次下载应新建 session）。 */
    private val started = AtomicBoolean(false)

    /** 请求取消：置位并断开所有活动连接。幂等、可并发调用。 */
    fun cancel() {
        if (!isCancelled.compareAndSet(false, true)) return
        activeConnections.forEach { runCatching { it.disconnect() } }
        pool?.shutdownNow()
    }

    private fun register(conn: HttpURLConnection): HttpURLConnection {
        activeConnections.add(conn)
        if (isCancelled.get()) {
            runCatching { conn.disconnect() }
            activeConnections.remove(conn)
            throw IOException("已取消")
        }
        return conn
    }

    private fun checkCancelled() {
        if (isCancelled.get()) throw IOException("已取消")
    }

    /** 分段/单流读取超时时重试：瞬时网络抖动或 CDN 连接卡死不应直接判失败。 */
    private fun <T> withRetry(times: Int, block: () -> T): T {
        var last: Throwable? = null
        repeat(times) { attempt ->
            checkCancelled()
            checkDeadline()
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (isCancelled.get()) throw t
                checkDeadline()
                last = t
                if (attempt + 1 < times) {
                    // 退避等待期间保持可取消与截止检查，避免连续重试把失败拖得过久。
                    val wait = minOf(200L * (attempt + 1), remainingMillis())
                    if (wait <= 0) throw IOException("下载超时", t)
                    Thread.sleep(wait)
                    checkCancelled()
                    checkDeadline()
                }
            }
        }
        throw last ?: IOException("下载失败")
    }

    private fun remainingMillis(): Long = deadlineMillis - android.os.SystemClock.elapsedRealtime()

    private fun checkDeadline() {
        if (remainingMillis() <= 0) throw IOException("下载超时")
    }

    /**
     * 执行下载；失败时清理临时文件并以 IOException 抛出。
     * 协程取消时同步取消本任务并原样抛出 CancellationException。
     */
    suspend fun run(): File = withContext(Dispatchers.IO) {
        if (!started.compareAndSet(false, true)) throw IOException("该下载任务已启动")
        deadlineMillis = android.os.SystemClock.elapsedRealtime() + TOTAL_TIMEOUT
        // 清理上次留在磁盘的半成品，避免异常中断后再次下载误判为已完成。
        File(dest.parentFile, dest.name + ".part").delete()
        downloadedBytes.set(0)
        totalBytes = -1
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        try {
            ensureActive()
            val (length, acceptRanges) = withRetry(PROBE_RETRIES) { probe() }
            totalBytes = length
            if (length > 0 && acceptRanges) {
                // 分段数按总长上限收敛，避免请求数超过实际文件大小。
                val threads = minOf(threadCountFor(length), length.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()).coerceAtLeast(0)
                if (threads >= 2) {
                    downloadParallel(tmp, length, threads)
                } else {
                    downloadSingle(tmp)
                }
            } else {
                downloadSingle(tmp)
            }
            if (!tmp.renameTo(dest)) throw IOException("无法重命名下载临时文件")
            dest
        } catch (e: CancellationException) {
            cancel()
            tmp.delete()
            throw e
        } catch (t: Throwable) {
            cancel()
            tmp.delete()
            throw if (t is IOException) t else IOException(t.message ?: "下载失败", t)
        }
    }

    /** HEAD 探测总长与 Range 支持；失败则用 Range: bytes=0-0 探测。 */
    private fun probe(): Pair<Long, Boolean> {
        val headLength = tryHead()
        if (headLength.first > 0) return headLength
        checkCancelled()
        return tryRangeProbe()
    }

    private fun tryHead(): Pair<Long, Boolean> {
        val conn = register(open(url))
        return try {
            try {
                conn.requestMethod = "HEAD"
                conn.connect()
                if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                    val len = conn.contentLengthLong
                    val ranges = "bytes".equals(
                        conn.headerFields["Accept-Ranges"]?.firstOrNull()?.trim(),
                        ignoreCase = true,
                    )
                    if (len > 0) len to ranges else -1L to false
                } else {
                    // 明确的 HTTP 不支持（405/501 等）回退 Range 探测，不消耗重试次数。
                    -1L to false
                }
            } catch (e: IOException) {
                checkCancelled()
                checkDeadline()
                // 网络/超时异常向上抛给 withRetry 统一重试。
                throw e
            } finally {
                activeConnections.remove(conn)
                runCatching { conn.disconnect() }
            }
        } catch (e: CancellationException) {
            throw e
        }
    }

    private fun tryRangeProbe(): Pair<Long, Boolean> {
        val conn = register(open(url))
        return try {
            try {
                conn.setRequestProperty("Range", "bytes=0-0")
                conn.connect()
                if (conn.responseCode == HttpURLConnection.HTTP_PARTIAL) {
                    val len = parseTotalFromContentRange(
                        conn.headerFields["Content-Range"]?.firstOrNull(),
                    )
                    if (len > 0) len to true else -1L to false
                } else {
                    -1L to false
                }
            } catch (e: IOException) {
                checkCancelled()
                checkDeadline()
                throw e
            } finally {
                activeConnections.remove(conn)
                runCatching { conn.disconnect() }
            }
        } catch (e: CancellationException) {
            throw e
        }
    }

    private fun downloadParallel(tmp: File, length: Long, threads: Int) {
        val seg = (length + threads - 1) / threads
        val ranges = buildList {
            var start = 0L
            while (start < length) {
                add(start to minOf(start + seg - 1, length - 1))
                start += seg
            }
        }
        RandomAccessFile(tmp, "rw").use { raf -> raf.setLength(length) }
        val executor = Executors.newFixedThreadPool(minOf(ranges.size, threads))
        pool = executor
        // 只保留首个失败原因（compareAndSet 保证先到先得，避免竞争），
        // 其余分段在失败后被 cancel() 主动断开，不再叠加噪声原因。
        val firstFailure = AtomicReference<Throwable?>(null)
        val futures: List<Future<*>> = ranges.map { (start, end) ->
            executor.submit {
                if (firstFailure.get() != null || isCancelled.get()) return@submit
                try {
                    checkDeadline()
                    downloadSegment(tmp, start, end)
                } catch (t: Throwable) {
                    firstFailure.compareAndSet(null, t)
                    // 任一段失败即取消其余分段，避免空等读超时。
                    cancel()
                }
            }
        }
        try {
            futures.forEach { it.get() }
            // 先报告真实失败原因（某段失败会联动 cancel，不能先看 isCancelled）。
            firstFailure.get()?.let { throw IOException("分段下载失败", it) }
            checkCancelled()
            if (downloadedBytes.get() != length) throw IOException("分段大小校验不一致")
        } finally {
            executor.shutdownNow()
            // 仅当 pool 仍是本次 executor 时才清空，避免误清其它 session 的池引用。
            if (pool === executor) pool = null
        }
    }

    private fun downloadSegment(tmp: File, start: Long, end: Long) {
        withRetry(SEGMENT_RETRIES) {
            var written = 0L
            val conn = register(open(url))
            try {
                conn.setRequestProperty("Range", "bytes=$start-$end")
                conn.connect()
                if (conn.responseCode != HttpURLConnection.HTTP_PARTIAL) {
                    throw IOException("分段下载被拒（HTTP ${conn.responseCode}）")
                }
                // 校验区间起点与长度，防止代理/CDN 返回错误 206 造成静默损坏；
                // 不强制校验 total（部分 CDN 在 206 中省略或给出不一致的总长）。
                verifyContentRange(conn, start, end, expectedTotal = totalBytes)
                RandomAccessFile(tmp, "rw").use { raf ->
                    raf.seek(start)
                    conn.inputStream.use { input ->
                        val buf = ByteArray(64 * 1024)
                        var expect = end - start + 1
                        while (expect > 0) {
                            checkCancelled()
                            checkDeadline()
                            val n = input.read(buf, 0, buf.size.coerceAtMost(expect.toInt()))
                            if (n < 0) throw IOException("连接提前结束")
                            raf.write(buf, 0, n)
                            expect -= n
                            written += n
                            downloadedBytes.addAndGet(n.toLong())
                        }
                    }
                }
            } catch (t: Throwable) {
                // 重试前回滚本段已计入的进度，避免百分比虚高甚至超过 100%。
                if (written > 0) downloadedBytes.addAndGet(-written)
                throw t
            } finally {
                activeConnections.remove(conn)
                runCatching { conn.disconnect() }
            }
        }
    }

    /**
     * 解析并校验 `Content-Range: bytes start-end/total` 与请求区间一致。
     * 只校验起点与结束位置：某些 CDN/代理的 206 响应不返回可靠的 `/total`。
     */
    private fun verifyContentRange(
        conn: HttpURLConnection,
        start: Long,
        end: Long,
        expectedTotal: Long,
    ) {
        val header = conn.headerFields["Content-Range"]?.firstOrNull()
            ?: conn.getHeaderField("Content-Range")
            ?: throw IOException("响应缺少 Content-Range")
        // 严格校验区间与总长：total 必须与探测长度一致，
        // 防止 HEAD 与分段 GET 跨版本/CDN 切换后把不同资源片段拼成损坏文件。
        if (!isContentRangeMatching(header, start, end, expectedTotal)) {
            throw IOException("Content-Range 与请求不符：$header")
        }
    }

    private fun downloadSingle(tmp: File) {
        withRetry(SEGMENT_RETRIES) {
            var written = 0L
            val conn = register(open(url))
            try {
                conn.connect()
                if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                    throw IOException("下载失败（HTTP ${conn.responseCode}）")
                }
                val len = conn.contentLengthLong
                if (len > 0) totalBytes = len
                conn.inputStream.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            checkCancelled()
                            checkDeadline()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            total += n
                            written = total
                            downloadedBytes.set(total)
                        }
                        if (len > 0 && total != len) throw IOException("下载不完整（$total/$len）")
                    }
                }
            } catch (t: Throwable) {
                if (written > 0) downloadedBytes.addAndGet(-written)
                throw t
            } finally {
                activeConnections.remove(conn)
                runCatching { conn.disconnect() }
            }
        }
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "OpenDtbo-UpdateDownloader")
        }

    companion object {
        /** 并发连接上限：GitHub CDN 单连接限速明显，提高并发以打满带宽，
         *  同时控制在服务端/移动网络可承受范围内（过多连接会触发 429 或超时）。 */
        private const val MAX_THREADS = 32

        /** 单段最小字节数：避免小文件被切成过多碎片，低于此大小退回单线程。 */
        private const val MIN_SEGMENT = 512 * 1024

        /** 按文件大小自适应分段数：上限 [MAX_THREADS]，每段不少于 [MIN_SEGMENT]。 */
        internal fun threadCountFor(length: Long): Int =
            minOf(MAX_THREADS.toLong(), length / MIN_SEGMENT).toInt().coerceAtLeast(0)

        private const val CONNECT_TIMEOUT = 10_000
        /** 单连接读取超时：配合分段重试，避免慢连接长时间卡住下载。 */
        private const val READ_TIMEOUT = 12_000

        /** 整任务超时上界：无论重试多少次，超过此时长即主动中止。 */
        internal const val TOTAL_TIMEOUT = 180_000L

        /** 探测/单段的最大尝试次数：覆盖瞬时抖动，同时限制总等待上界。 */
        internal const val PROBE_RETRIES = 3
        internal const val SEGMENT_RETRIES = 3

        private val CONTENT_RANGE = Regex("""bytes\s+(\d+)-(\d+)/(\d+)""")

        /** 从 `Content-Range: bytes 0-0/12345` 提取总长；解析失败返回 -1。 */
        internal fun parseTotalFromContentRange(header: String?): Long =
            header?.let { CONTENT_RANGE.find(it.trim())?.groupValues?.get(3)?.toLongOrNull() } ?: -1

        /** 校验 206 响应的 Content-Range 与请求区间、探测总长是否完全一致。 */
        internal fun isContentRangeMatching(
            header: String?,
            start: Long,
            end: Long,
            expectedTotal: Long,
        ): Boolean {
            val m = CONTENT_RANGE.find(header?.trim() ?: return false) ?: return false
            val (s, e, total) = m.destructured
            return s.toLongOrNull() == start &&
                e.toLongOrNull() == end &&
                total.toLongOrNull() == expectedTotal
        }

        /** 由下载的 APK 拉起系统安装器（只读共享 FileProvider URI）。 */
        fun installApk(context: Context, file: File) {
            if (context.packageManager.canRequestPackageInstalls() != true) {
                // 未授予未知来源安装权限时直接引导到系统设置，避免安装器静默拒绝。
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${context.packageName}".toUri(),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settingsIntent)
                return
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK,
                )
            context.startActivity(intent)
        }
    }
}
