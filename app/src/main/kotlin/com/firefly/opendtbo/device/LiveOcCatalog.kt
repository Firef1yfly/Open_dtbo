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
    )

    /** 匹配结果：未匹配到适配条目时 [entry] 为 null。 */
    data class Match(
        val entry: Entry?,
        val reason: String,
    ) {
        val supported: Boolean get() = entry != null
    }

    /** 按设备代号与内核 release 精确匹配；任一不符都返回不支持。 */
    fun match(catalog: Catalog, device: String, kernelRelease: String): Match {
        if (device.isBlank() || kernelRelease.isBlank()) {
            return Match(null, "未能读取设备代号或内核版本")
        }
        val exact = catalog.entries.firstOrNull {
            it.device.equals(device, ignoreCase = true) &&
                it.kernelRelease.trim() == kernelRelease.trim()
        }
        if (exact != null) return Match(exact, "已匹配适配：${exact.name}")
        val deviceEntries = catalog.entries.filter { it.device.equals(device, ignoreCase = true) }
        val reason = if (deviceEntries.isEmpty()) {
            "当前设备 $device 暂无适配的临时超频模块"
        } else {
            "内核版本不匹配：需要 ${deviceEntries.joinToString(" / ") { it.kernelRelease }}，当前 $kernelRelease"
        }
        return Match(null, reason)
    }

    /** 解析清单文本；格式错误返回 null。 */
    fun parseCatalog(raw: String): Catalog? = try {
        json.decodeFromString<Catalog>(raw).takeIf { it.schemaVersion == 1 }
    } catch (_: Exception) {
        null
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

    private fun fetchBytes(url: String, limit: Int): ByteArray? {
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
