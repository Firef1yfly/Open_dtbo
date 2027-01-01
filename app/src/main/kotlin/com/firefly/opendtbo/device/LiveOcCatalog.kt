package com.firefly.opendtbo.device

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
    const val CATALOG_URL =
        "https://raw.githubusercontent.com/Firef1yfly/OpenDtbo-KO/main/catalog.json"
    const val BASE_URL =
        "https://raw.githubusercontent.com/Firef1yfly/OpenDtbo-KO/main/"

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
        val raw = fetchText(CATALOG_URL, MAX_CATALOG_BYTES)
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
        else Result.failure(IllegalStateException("无法获取或解析超频模块适配清单"))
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

            val url = BASE_URL + path
            val bytes = fetchBytes(url, MAX_KO_BYTES)
                ?: throw IllegalStateException("下载模块失败，请检查网络")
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

    private fun fetchText(url: String, limit: Int): String? =
        fetchBytes(url, limit)?.toString(Charsets.UTF_8)

    internal fun fetchBytes(url: String, limit: Int): ByteArray? {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "OpenDtbo-LiveOC")
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > limit) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }
}
