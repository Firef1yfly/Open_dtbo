package com.firefly.opendtbo

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

/**
 * Multi-threaded APK downloader for in-app updates.
 *
 * GitHub 直连下载在国内普遍偏慢，这里按 Content-Length 均分 [THREADS] 个字节段，
 * 每段一个连接以 HTTP Range 并发拉取，最后按段序合并写入目标文件——服务端只需
 * 支持标准的 Range/206 即可，无需额外依赖。任一段失败即整体失败并清理半成品，
 * 由调用方决定重试；重试时从零开始（段内不做断点续传，APK 体积小、重下成本低）。
 *
 * 进度经 [progress]（已写入字节）与 [totalBytes]（Content-Length，未知为 -1）上报；
 * 两者均为瞬态值，UI 侧自行换算百分比。整个过程在 Dispatchers.IO 上执行。
 */
object UpdateDownloader {

    /** 并发连接数：足够打满常见单线程瓶颈，又不会触发服务端限流。 */
    private const val THREADS = 8

    /** 单段最小字节数：文件太小时不值得拆段，退回单线程。 */
    private const val MIN_SEGMENT = 256 * 1024

    /** 连接超时与读超时（毫秒）。 */
    private const val CONNECT_TIMEOUT = 10_000
    private const val READ_TIMEOUT = 30_000

    /** 已下载字节数（跨线程累加），未开始时为 0。 */
    val progress = AtomicLong(0)

    /** 本次下载的总字节数，Content-Length 未知时为 -1。 */
    @Volatile
    var totalBytes: Long = -1
        private set

    /** 用户请求取消标记；取向后所有分段尽快中止并清理半成品。 */
    @Volatile
    private var cancelled = false

    /** 请求取消当前下载（若有）。下载协程会以「已取消」异常结束。 */
    fun cancel() {
        cancelled = true
    }

    /**
     * Download [url] to [dest] (overwrites any existing file).
     * Returns the destination file on success.
     *
     * @throws IOException 网络/磁盘失败，或服务端不支持分段下载且单线程也失败。
     */
    suspend fun download(url: String, dest: File): File = withContext(Dispatchers.IO) {
        progress.set(0)
        totalBytes = -1
        cancelled = false
        val tmp = File(dest.parentFile, dest.name + ".part")
        runCatching {
            downloadInternal(url, tmp)
            if (!tmp.renameTo(dest)) throw IOException("无法重命名下载临时文件")
        }.onFailure {
            tmp.delete()
        }.getOrThrow()
        dest
    }

    /** 下载是否已被用户取消。 */
    private fun checkCancelled() {
        if (cancelled) throw IOException("已取消")
    }

    private fun downloadInternal(url: String, tmp: File) {
        val (length, acceptRanges) = probe(url)
        totalBytes = length
        if (length > 0 && acceptRanges && length >= MIN_SEGMENT * 2) {
            downloadParallel(url, tmp, length)
        } else {
            downloadSingle(url, tmp)
        }
    }

    /** HEAD 探测：拿 Content-Length 与是否支持 Range；失败则退回 GET 0-0 探测。 */
    private fun probe(url: String): Pair<Long, Boolean> {
        runCatching {
            open(url).apply {
                requestMethod = "HEAD"
                connect()
                if (responseCode == HttpURLConnection.HTTP_OK) {
                    val len = contentLengthLong
                    val ranges = "bytes".equals(
                        headerFields["Accept-Ranges"]?.firstOrNull()?.trim(), ignoreCase = true,
                    )
                    disconnect()
                    if (len > 0) return len to ranges
                }
                disconnect()
            }
        }
        // HEAD 被拒或不回长度时，用 Range: bytes=0-0 试探（成功则返回 206 与总长）。
        runCatching {
            open(url).apply {
                setRequestProperty("Range", "bytes=0-0")
                connect()
                if (responseCode == HttpURLConnection.HTTP_PARTIAL) {
                    val len = headerFields["Content-Range"]?.firstOrNull()
                        ?.substringAfter('/')?.substringBefore('/')?.toLongOrNull() ?: -1
                    disconnect()
                    if (len > 0) return len to true
                }
                disconnect()
            }
        }
        return -1L to false
    }

    private fun downloadParallel(url: String, tmp: File, length: Long) {
        // 均分字节段，段数不超过 THREADS；每段 [start, end] 闭区间。
        val seg = (length + THREADS - 1) / THREADS
        val ranges = buildList {
            var start = 0L
            while (start < length) {
                add(start to minOf(start + seg - 1, length - 1))
                start += seg
            }
        }
        // 预分配最终大小，各线程在自己的区间内 seek 写入，无需中间分片文件。
        RandomAccessFile(tmp, "rw").use { raf -> raf.setLength(length) }
        val done = AtomicLong(0)
        val pool = Executors.newFixedThreadPool(minOf(ranges.size, THREADS))
        val failures = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val futures: List<Future<*>> = ranges.map { (start, end) ->
            pool.submit {
                if (failures.isNotEmpty()) return@submit // 已有失败，尽快退出不白耗流量。
                try {
                    val conn = open(url)
                    try {
                        conn.setRequestProperty("Range", "bytes=$start-$end")
                        conn.connect()
                        if (conn.responseCode != HttpURLConnection.HTTP_PARTIAL) {
                            throw IOException("分段下载被拒（HTTP ${conn.responseCode}）")
                        }
                        RandomAccessFile(tmp, "rw").use { raf ->
                            raf.seek(start)
                            conn.inputStream.use { input ->
                                val buf = ByteArray(64 * 1024)
                                var expect = end - start + 1
                                while (expect > 0) {
                                    checkCancelled()
                                    if (failures.isNotEmpty()) throw IOException("其它分段失败，取消")
                                    val n = input.read(buf, 0, buf.size.coerceAtMost(expect.toInt()))
                                    if (n < 0) throw IOException("连接提前结束")
                                    raf.write(buf, 0, n)
                                    expect -= n
                                    val d = done.addAndGet(n.toLong())
                                    progress.set(d)
                                }
                            }
                        }
                    } finally {
                        conn.disconnect()
                    }
                } catch (t: Throwable) {
                    failures.add(t)
                }
            }
        }
        try {
            futures.forEach { it.get() }
            if (failures.isNotEmpty()) throw IOException("分段下载失败", failures.first())
            if (progress.get() != length) throw IOException("分段大小校验不一致")
        } finally {
            pool.shutdown()
        }
    }

    private fun downloadSingle(url: String, tmp: File) {
        val conn = open(url)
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
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        progress.set(total)
                    }
                    if (len > 0 && total != len) throw IOException("下载不完整（$total/$len）")
                }
            }
        } finally {
            conn.disconnect()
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

    /**
     * Trigger the system package installer for a downloaded APK. The file must
     * live inside app-private storage so [FileProvider] can share it read-only;
     * unknown-source consent is handled by the system flow.
     */
    fun installApk(context: Context, file: File) {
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
