package com.firefly.opendtbo.device

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * 临时屏幕超频 KO 的线上适配清单。
 *
 * 仓库只提供按设备代号 + 内核 release 精确匹配的 KO 二进制；匹配不到即视为不支持，
 * 不下载、不加载。所有匹配与校验逻辑与 Android 运行时解耦，便于单元测试。
 */
object LiveOcCatalog {
    /**
     * 适配仓库文件源，按序尝试。raw 为主源；jsDelivr 为 CDN 镜像；
     * api 为 GitHub Contents API（JSON + base64，出口策略与 raw 不同，
     * 结构化响应也不易被中间设备返回伪造的 200 页面）。
     */
    val SOURCES: List<Pair<String, (String) -> String>> = listOf(
        "raw" to { p -> "https://raw.githubusercontent.com/Firef1yfly/OpenDtbo-KO/main/$p" },
        "jsdelivr" to { p -> "https://cdn.jsdelivr.net/gh/Firef1yfly/OpenDtbo-KO@main/$p" },
        "api" to { p -> "https://api.github.com/repos/Firef1yfly/OpenDtbo-KO/contents/$p?ref=main" },
    )

    /** 主源常量（兼容保留）。 */
    const val CATALOG_URL =
        "https://raw.githubusercontent.com/Firef1yfly/OpenDtbo-KO/main/catalog.json"
    const val BASE_URL =
        "https://raw.githubusercontent.com/Firef1yfly/OpenDtbo-KO/main/"

    /** 清单文件名。 */
    const val CATALOG_FILE = "catalog.json"

    /** 本地缓存文件名：目录为 cacheDir/ko_catalog/。 */
    const val CACHE_DIR = "ko_catalog"
    const val CATALOG_CACHE = "catalog.json"

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_CATALOG_BYTES = 256 * 1024
    private const val MAX_KO_BYTES = 4 * 1024 * 1024

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class Catalog(
        @SerialName("schemaVersion") val schemaVersion: Int = 1,
        @SerialName("updatedAt") val updatedAt: String? = null,
        @SerialName("entries") val entries: List<Entry> = emptyList(),
    )

    @Serializable
    data class Setting(
        val namespace: String,
        val key: String,
        val value: String,
    )

    /** 条目在适配仓库中的提交时间（ISO-8601），用于卡片展示与同机型排序。 */
    @Serializable
    data class BuiltAt(
        val date: String? = null,
        val commit: String? = null,
    )

    /** 档位描述文件（profile）在适配仓库中的位置与完整性校验信息。 */
    @Serializable
    data class ProfileRef(
        val path: String = "",
        val sha256: String = "",
        val size: Long? = null,
    )

    @Serializable
    data class Entry(
        val id: String,
        val name: String,
        val device: String,
        val kernelRelease: String,
        val fingerprint: String? = null,
        val moduleName: String,
        val koPath: String,
        val sha256: String,
        val size: Long? = null,
        val insmodParams: String = "",
        val targetFps: Int? = null,
        val targetClockHz: Long? = null,
        val vendor: String? = null,
        val settings: List<Setting> = emptyList(),
        val restartHwc: String? = null,
        val verifyLog: String? = null,
        val notes: String? = null,
        val status: String? = null,
        val verifiedOn: String? = null,
        val moduleVersion: String? = null,
        val builtAt: BuiltAt? = null,
        /** 可选：档位描述文件。带 profile 的条目启用时走描述文件解释器，无则走旧流程。 */
        val profile: ProfileRef? = null,
    ) {
        /** 卡片展示时间：优先构建/提交时间，其次验证日期，再次清单更新时间。 */
        val displayTime: String get() = builtAt?.date?.takeIf { it.isNotBlank() }
            ?: verifiedOn?.takeIf { it.isNotBlank() }
            ?: "未知"

        /** KO 文件名（从 koPath 取 basename）。 */
        val koFileName: String get() = koPath.trim('/').substringAfterLast('/')

        /** 选择菜单卡片标题：按目标刷新率统一命名，不带机型、状态或「首选」后缀。 */
        val displayTitle: String get() = targetFps?.let { "${it}Hz 临时屏幕超频" } ?: name

        /** 刷新率标签文本；缺少目标刷新率时不显示。 */
        val refreshRateLabel: String? get() = targetFps?.let { "$it Hz" }

        /** 验证状态标签文本：已验证 / 实验性 / 已弃用。 */
        val statusLabel: String get() {
            val key = status?.trim()?.lowercase(Locale.US).orEmpty()
            return STATUS_LABELS[key] ?: status?.takeIf { it.isNotBlank() } ?: "未标注"
        }

        val isVerified: Boolean get() = status.equals("verified", ignoreCase = true)
        val isExperimental: Boolean get() = status.equals("experimental", ignoreCase = true)
        val isDeprecated: Boolean get() = status.equals("deprecated", ignoreCase = true)

        /** 供同机型按时间倒序排序的时间戳，缺失视为最早。 */
        val sortTimestamp: Long get() = parseTimestamp(displayTime) ?: Long.MIN_VALUE

        /** 卡片副标题展示的附加信息（版本 / 状态 / SHA-256 前缀）。 */
        val versionLabel: String get() = buildString {
            moduleVersion?.takeIf { it.isNotBlank() }?.let { append("v").append(it) }
            status?.takeIf { it.isNotBlank() }?.let {
                if (isNotEmpty()) append(" · ")
                append(STATUS_LABELS[it] ?: it)
            }
            if (isNotEmpty()) append(" · ")
            append(sha256.take(8))
        }

        /** 卡片展示摘要：时间 · 文件名 · 附加信息。 */
        val cardSummary: String get() =
            listOfNotNull(displayTime.takeIf { it != "未知" }, koFileName, versionLabel)
                .joinToString(" · ")

        companion object {
            private val STATUS_LABELS = mapOf(
                "verified" to "已验证",
                "experimental" to "实验性",
                "deprecated" to "已弃用",
            )
        }
    }

    /** 匹配结果：未匹配到适配条目时 [entry] 为 null；[candidates] 为同机型全部条目。 */
    data class Match(
        val entry: Entry?,
        val reason: String,
        val candidates: List<Entry> = emptyList(),
    ) {
        val supported: Boolean get() = entry != null
    }

    /** 状态优先级：verified 最先（首选），其次 experimental，deprecated 与其它置后。 */
    private fun statusRank(status: String?): Int = when (status) {
        "verified" -> 0
        "experimental" -> 1
        "deprecated" -> 2
        else -> 3
    }

    /** 同机型所有条目：verified 优先于 experimental 优先于 deprecated，其后同时间/版本排序。 */
    fun forDevice(catalog: Catalog, device: String): List<Entry> =
        catalog.entries
            .filter { it.device.equals(device, ignoreCase = true) }
            .sortedWith(
                compareBy<Entry> { statusRank(it.status) }
                    .thenByDescending { it.sortTimestamp }
                    .thenByDescending { it.moduleVersion?.parseVersion() ?: 0 }
                    .thenByDescending { it.id },
            )

    /** 解析形如 3.1 的模块版本号为可比较整数，无法解析返回 0。 */
    private fun String.parseVersion(): Int =
        split('.').fold(0) { acc, part -> acc * 100 + (part.toIntOrNull() ?: 0) }

    /** 按设备代号与内核 release 精确匹配；任一不符都返回不支持，但仍可提供同机型候选供选择。 */
    fun match(catalog: Catalog, device: String, kernelRelease: String): Match {
        if (device.isBlank() || kernelRelease.isBlank()) {
            return Match(null, "未能读取设备代号或内核版本")
        }
        val candidates = forDevice(catalog, device)
        val exact = candidates.firstOrNull {
            it.kernelRelease.trim() == kernelRelease.trim()
        }
        if (exact != null) return Match(exact, "已匹配适配：${exact.name}", candidates)
        val reason = if (candidates.isEmpty()) {
            "当前设备 $device 暂无适配的临时超频模块"
        } else {
            "内核版本不匹配：需要 ${candidates.joinToString(" / ") { it.kernelRelease }}，当前 $kernelRelease"
        }
        return Match(null, reason, candidates)
    }

    /** 条目的 kernelRelease 是否与本机内核版本逐字符一致（两端 trim 后比较）。 */
    fun kernelsMatch(entry: Entry, kernelRelease: String?): Boolean {
        val current = kernelRelease?.trim().orEmpty()
        return current.isNotEmpty() && entry.kernelRelease.trim() == current
    }

    /**
     * KO 选择菜单可见候选：关闭「显示实验性模块」时隐藏 experimental 条目，
     * 其余条目的排序沿用 [forDevice]（verified → experimental → deprecated）。
     */
    fun visibleCandidates(match: Match?, showExperimental: Boolean): List<Entry> {
        val candidates = match?.candidates.orEmpty()
        return if (showExperimental) candidates else candidates.filterNot { it.isExperimental }
    }

    /**
     * 解析当前选中条目：
     * 1. 显式选中的条目（须在当前可见候选中）；
     * 2. 与本机内核精确匹配且可见的条目；
     * 3. 内核精确匹配条目存在但被实验性过滤隐藏：未开启异内核放行时返回 null，
     *    由页面提示开启「显示实验性模块」；
     * 4. 无精确匹配（或开启异内核放行）时退回首个可见候选。
     */
    fun resolveSelection(
        match: Match?,
        selectedId: String?,
        showExperimental: Boolean,
        allowKernelMismatch: Boolean,
    ): Entry? {
        val visible = visibleCandidates(match, showExperimental)
        if (visible.isEmpty()) return null
        visible.firstOrNull { it.id == selectedId }?.let { return it }
        val exact = match?.entry
        if (exact != null) {
            visible.firstOrNull { it.id == exact.id }?.let { return it }
            if (!allowKernelMismatch) return null
        }
        return visible.first()
    }

    /** 解析 YYYY-MM-DD 或 ISO-8601 日期为毫秒时间戳。 */
    internal fun parseTimestamp(value: String): Long? = try {
        val trimmed = value.trim()
        when {
            trimmed.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) ->
                java.time.LocalDate.parse(trimmed).atStartOfDay(
                    java.time.ZoneId.systemDefault(),
                ).toInstant().toEpochMilli()
            trimmed.endsWith("Z") || trimmed.contains(Regex("[+-]\\d{2}:\\d{2}$")) ->
                java.time.Instant.parse(trimmed).toEpochMilli()
            else -> java.time.LocalDateTime.parse(trimmed).atZone(
                java.time.ZoneId.systemDefault(),
            ).toInstant().toEpochMilli()
        }
    } catch (_: Exception) {
        null
    }

    /** 解析清单文本；格式错误返回 null。 */
    fun parseCatalog(raw: String): Catalog? = try {
        json.decodeFromString<Catalog>(raw).takeIf { it.schemaVersion == 1 }
    } catch (_: Exception) {
        null
    }

    /** 只读取上一次成功缓存，不访问网络。 */
    fun loadCached(cacheDir: File): Catalog? {
        val cacheFile = File(File(cacheDir, CACHE_DIR), CATALOG_CACHE)
        val raw = runCatching { if (cacheFile.isFile) cacheFile.readText() else null }.getOrNull()
        return raw?.let { parseCatalog(it) }
    }

    /** 拉取线上清单；失败时回退到上一次成功的本地缓存。 */
    suspend fun load(cacheDir: File): Result<Catalog?> = withContext(Dispatchers.IO) {
        val dir = File(cacheDir, CACHE_DIR)
        val cacheFile = File(dir, CATALOG_CACHE)
        val (bytes, trace) = fetchFile(CATALOG_FILE, MAX_CATALOG_BYTES)
        val raw = bytes?.toString(Charsets.UTF_8)
        if (raw != null) {
            val parsed = parseCatalog(raw)
            if (parsed != null) {
                runCatching {
                    dir.mkdirs()
                    cacheFile.writeText(raw)
                }.onFailure { /* 缓存失败不影响本次使用 */ }
                return@withContext Result.success(parsed)
            }
        }
        val cached = runCatching { if (cacheFile.isFile) cacheFile.readText() else null }.getOrNull()
        val parsedCached = cached?.let { parseCatalog(it) }
        if (parsedCached != null) Result.success(parsedCached)
        else Result.failure(
            IllegalStateException(
                if (raw != null) "适配清单解析失败（内容长度 ${raw.length} 字符，首字符=${raw.take(24).replace("\n", " ")}）：$trace"
                else "无法获取适配清单：$trace，请检查网络/代理",
            ),
        )
    }

    /**
     * 下载并校验 KO：SHA-256 必须与清单一致，大小与声明一致。
     * 下载先写临时文件，校验通过才替换目标文件，避免半截文件被加载。
     */
    suspend fun downloadKo(
        cacheDir: File,
        entry: Entry,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val path = entry.koPath.trim('/')
            require(path.isNotBlank() && !path.contains("..") && path.endsWith(".ko")) {
                "清单元数据中的 KO 路径不合法"
            }
            val expectedSha = entry.sha256.lowercase(Locale.US)
            require(expectedSha.matches(Regex("[0-9a-f]{64}"))) { "清单元数据中的 SHA-256 不合法" }

            val dir = File(File(cacheDir, CACHE_DIR), "ko")
            dir.mkdirs()
            val target = File(dir, "${entry.device}_${entry.moduleName}_${expectedSha.take(12)}.ko")
            val existing = target.takeIf { it.isFile }?.readBytes()
            if (existing != null &&
                sha256Hex(existing).equals(expectedSha, ignoreCase = true) &&
                (entry.size == null || existing.size.toLong() == entry.size)
            ) {
                return@runCatching target
            }

            val (bytes, trace) = fetchFile(path, MAX_KO_BYTES)
            if (bytes == null) throw IllegalStateException("下载模块失败：$trace")
            val actualSha = sha256Hex(bytes)
            require(actualSha.equals(expectedSha, ignoreCase = true)) {
                "模块 SHA-256 校验失败（期望 ${expectedSha.take(12)}…，实际 ${actualSha.take(12)}…）"
            }
            if (entry.size != null) {
                require(bytes.size.toLong() == entry.size) { "模块大小与清单不一致" }
            }
            val tmp = File(dir, "${target.name}.tmp")
            try {
                tmp.writeBytes(bytes)
                if (target.exists()) target.delete()
                require(tmp.renameTo(target)) { "写入模块缓存失败" }
            } finally {
                tmp.delete()
            }
            target
        }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(64) {
            digest.forEach { append("%02x".format(it)) }
        }
    }

    /** 单源拉取结果：Ok 携带非空字节；Bad 携带可展示的短诊断。 */
    internal sealed interface Fetch {
        data class Ok(val bytes: ByteArray) : Fetch
        data class Bad(val detail: String) : Fetch
    }

    internal fun fetchWithOutcome(url: String, limit: Int): Fetch {
        val connection = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            return Fetch.Bad("连接异常 ${e.javaClass.simpleName}")
        }
        return try {
            connection.apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "OpenDtbo-LiveOC")
                setRequestProperty("Accept", "application/json, */*")
            }
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) return Fetch.Bad("HTTP $code")
            connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > limit) return Fetch.Bad("超过大小上限")
                    out.write(buf, 0, n)
                }
                if (total == 0) return Fetch.Bad("HTTP 200 空响应")
                Fetch.Ok(out.toByteArray())
            }
        } catch (e: Exception) {
            Fetch.Bad("读取异常 ${e.javaClass.simpleName}")
        } finally {
            connection.disconnect()
        }
    }

    /** 解析 GitHub Contents API 响应（JSON + base64）；非法返回 null。 */
    internal fun decodeContentsBase64(body: ByteArray): ByteArray? = try {
        val obj = json.parseToJsonElement(String(body, Charsets.UTF_8)).jsonObject
        val prim = obj["content"]?.jsonPrimitive ?: return null
        if (!prim.isString) return null
        val content = prim.contentOrNull ?: return null
        java.util.Base64.getMimeDecoder().decode(content.filterNot(Char::isWhitespace))
    } catch (_: Exception) {
        null
    }

    /** 跨源取一个仓库相对路径；成功返回 (字节, 源名)，全败返回 (null, 逐源诊断)。 */
    internal fun fetchFile(relativePath: String, limit: Int): Pair<ByteArray?, String> {
        val rel = relativePath.trim().trimStart('/')
        val trace = ArrayList<String>(SOURCES.size)
        var anyFetched = false
        for ((label, mk) in SOURCES) {
            when (val f = fetchWithOutcome(mk(rel), limit)) {
                is Fetch.Bad -> trace += "$label:${f.detail}"
                is Fetch.Ok -> {
                    anyFetched = true
                    val bytes = if (label == "api") decodeContentsBase64(f.bytes) else f.bytes
                    if (bytes != null && bytes.isNotEmpty()) return bytes to label
                    trace += "$label:内容不可用"
                }
            }
        }
        val kind = if (anyFetched) "内容无效" else "全部不可达"
        return null to "$kind（${trace.joinToString("; ")}）"
    }
}
