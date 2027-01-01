package com.firefly.opendtbo.device

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

/**
 * 临时屏幕超频档位描述文件（profile）的数据模型、解析与下载校验。
 *
 * 设计目标：把「临时屏幕超频启用流程」从 App 硬编码迁移为由 KO 仓库的 profile 驱动，
 * App 只做通用解释器；整个 schema 只解析这里声明的字段，未知字段忽略、缺失字段取默认值。
 */
@Serializable
data class LiveOcRequirements(
    @SerialName("needsUnlock") val needsUnlock: Boolean = false,
    @SerialName("needsForegroundApp") val needsForegroundApp: Boolean = false,
    @SerialName("needsUserSpaceRestartWait") val needsUserSpaceRestartWait: Boolean = false,
)

@Serializable
data class LiveOcProfileSetting(
    @SerialName("namespace") val namespace: String = "",
    @SerialName("key") val key: String = "",
    @SerialName("value") val value: String = "",
    @SerialName("phase") val phase: String = "pre",
)

@Serializable
data class LiveOcProfileStep(
    @SerialName("op") val op: String = "",
    @SerialName("promptUnlock") val promptUnlock: Boolean = true,
    @SerialName("enable") val enable: Boolean = true,
    @SerialName("phase") val phase: String = "pre",
    @SerialName("requireAwakeUnlockedForeground") val requireAwakeUnlockedForeground: Boolean = false,
    @SerialName("package") val packageName: String = "",
    @SerialName("activity") val activity: String = "",
    @SerialName("code") val code: Int? = null,
    @SerialName("args") val args: List<Int> = emptyList(),
    @SerialName("delaysMs") val delaysMs: List<Long> = emptyList(),
    @SerialName("repeat") val repeat: Int = 1,
    @SerialName("process") val process: String = "",
    @SerialName("signal") val signal: String = "TERM",
    @SerialName("immediately") val immediately: Boolean = false,
    @SerialName("minSec") val minSec: Int = 0,
    @SerialName("maxSec") val maxSec: Int = 30,
    @SerialName("watch") val watch: List<String> = emptyList(),
    @SerialName("keyevent") val keyevent: Int = 26,
    @SerialName("waitAodOff") val waitAodOff: Boolean = false,
    @SerialName("expectBacklight") val expectBacklight: Int = 0,
    @SerialName("timeoutSec") val timeoutSec: Int = 5,
)

@Serializable
data class LiveOcVerifyCheck(
    @SerialName("type") val type: String = "",
    @SerialName("module") val module: String? = null,
    @SerialName("pattern") val pattern: String? = null,
    @SerialName("expect") val expect: String? = null,
    @SerialName("expectFps") val expectFps: Double? = null,
    @SerialName("toleranceFps") val toleranceFps: List<Int> = emptyList(),
    @SerialName("package") val packageName: String? = null,
    @SerialName("activity") val activity: String? = null,
    @SerialName("name") val name: String? = null,
)

@Serializable
data class LiveOcVerify(
    @SerialName("checks") val checks: List<LiveOcVerifyCheck> = emptyList(),
)

@Serializable
data class LiveOcRestore(
    @SerialName("rmmod") val rmmod: Boolean = true,
    @SerialName("restoreSettings") val restoreSettings: Boolean = true,
    @SerialName("rebootRequired") val rebootRequired: Boolean = true,
)

@Serializable
data class LiveOcProfile(
    @SerialName("schemaVersion") val schemaVersion: Int = 1,
    @SerialName("id") val id: String = "",
    @SerialName("title") val title: String = "",
    @SerialName("status") val status: String? = null,
    @SerialName("vendor") val vendor: String? = null,
    @SerialName("targetFps") val targetFps: Int? = null,
    @SerialName("targetClockHz") val targetClockHz: Long? = null,
    @SerialName("moduleName") val moduleName: String? = null,
    @SerialName("insmodParams") val insmodParams: String? = null,
    @SerialName("requirements") val requirements: LiveOcRequirements = LiveOcRequirements(),
    @SerialName("settings") val settings: List<LiveOcProfileSetting> = emptyList(),
    @SerialName("steps") val steps: List<LiveOcProfileStep> = emptyList(),
    @SerialName("verify") val verify: LiveOcVerify = LiveOcVerify(),
    @SerialName("restore") val restore: LiveOcRestore = LiveOcRestore(),
) {
    /** profile 的模块名优先，缺失回退清单条目。 */
    fun effectiveModuleName(entry: LiveOcCatalog.Entry): String =
        moduleName?.trim()?.takeIf { it.isNotEmpty() } ?: entry.moduleName

    /** profile 的 insmod 参数优先，缺失（null）回退清单条目。 */
    fun effectiveInsmodParams(entry: LiveOcCatalog.Entry): String =
        insmodParams ?: entry.insmodParams

    /**
     * profile 的 settings 优先；profile 未声明 settings 时回退清单条目 settings。
     * 同一键在 pre/post 重复声明时取靠后的（post）值作为最终目标
     * ——旧实现 distinctBy 取首个，会把 pre 的 secure user_refresh_rate=120 当作最终目标，
     * 重启后 refreshStatus 反而写回 120（成功配方 post 为 135）。
     */
    fun allSettings(entry: LiveOcCatalog.Entry): List<LiveOcCatalog.Setting> {
        val fromProfile = settings
            .map { LiveOcCatalog.Setting(it.namespace, it.key, it.value) }
            .associateBy { "${it.namespace}/${it.key}" }
            .values
            .toList()
        return if (fromProfile.isNotEmpty()) fromProfile else entry.settings
    }

    /** 成功配方拆分：档位文件 phase=pre 的设置（policy 项，不切换当前刷新率）。 */
    fun preSettings(): List<LiveOcCatalog.Setting> =
        settings.filter { it.phase == "pre" }
            .map { LiveOcCatalog.Setting(it.namespace, it.key, it.value) }

    /** 成功配方拆分：档位文件 phase=post 的设置（重启解锁后写入）。 */
    fun postSettings(): List<LiveOcCatalog.Setting> =
        settings.filter { it.phase == "post" }
            .map { LiveOcCatalog.Setting(it.namespace, it.key, it.value) }

    fun displayTitle(entry: LiveOcCatalog.Entry): String =
        title.takeIf { it.isNotBlank() }
            ?: id.takeIf { it.isNotBlank() }
            ?: entry.name

    companion object {
        const val MAX_PROFILE_BYTES = 1024 * 1024

        private val json = Json { ignoreUnknownKeys = true }
        private val SHA256_HEX = Regex("^[0-9a-f]{64}$")

        /** 解析档位描述文件；格式错误或不支持的 schemaVersion 抛出带中文原因的错误。 */
        fun parse(raw: String): LiveOcProfile {
            val profile = try {
                json.decodeFromString<LiveOcProfile>(raw)
            } catch (e: Exception) {
                throw IllegalArgumentException("档位描述文件解析失败：${e.message ?: "格式错误"}")
            }
            require(profile.schemaVersion == 1) {
                "不支持的档位描述文件版本：${profile.schemaVersion}"
            }
            return profile
        }

        fun parseOrNull(raw: String): LiveOcProfile? = runCatching { parse(raw) }.getOrNull()

        /** 取 path 的 basename 作为缓存文件名；拒绝包含 .. 或非 .json 的路径。 */
        internal fun profileFileName(path: String): String {
            val trimmed = path.trim().trim('/')
            require(
                trimmed.isNotBlank() &&
                    !trimmed.contains("..") &&
                    trimmed.endsWith(".json"),
            ) { "清单元数据中的档位描述文件路径不合法" }
            return trimmed.substringAfterLast('/')
        }

        /** profile 缓存位置：cacheDir/ko_catalog/<basename>。 */
        fun profileCacheFile(cacheDir: File, path: String): File =
            File(File(cacheDir, LiveOcCatalog.CACHE_DIR), profileFileName(path))

        /**
         * 校验档位描述文件字节：SHA-256 大小写不敏感、size 必须与清单一致。
         * 返回可读错误（统一以「档位描述文件校验失败」开头）；通过返回 null。
         */
        internal fun verifyProfileBytes(bytes: ByteArray, sha256: String, size: Long?): String? {
            val expected = sha256.trim().lowercase(Locale.US)
            if (!SHA256_HEX.matches(expected)) {
                return "档位描述文件校验失败：清单元数据中的 SHA-256 不合法"
            }
            if (size == null) {
                return "档位描述文件校验失败：清单元数据缺少文件大小"
            }
            val actual = LiveOcCatalog.sha256Hex(bytes)
            if (!actual.equals(expected, ignoreCase = true)) {
                return "档位描述文件校验失败（SHA-256 不匹配：期望 ${expected.take(12)}…，实际 ${actual.take(12)}…）"
            }
            if (bytes.size.toLong() != size) {
                return "档位描述文件校验失败（大小不匹配：期望 $size 字节，实际 ${bytes.size} 字节）"
            }
            return null
        }

        /**
         * 下载并校验档位描述文件：先读本地缓存（校验通过才复用），否则从
         * BASE_URLS 多源按序拉取（主源 + CDN 镜像 + Contents API），校验通过后原子替换缓存文件。
         */
        suspend fun download(cacheDir: File, ref: LiveOcCatalog.ProfileRef): Result<File> =
            withContext(Dispatchers.IO) {
                runCatching {
                    val target = profileCacheFile(cacheDir, ref.path)
                    val cached = runCatching { target.takeIf { it.isFile }?.readBytes() }.getOrNull()
                    if (cached != null && verifyProfileBytes(cached, ref.sha256, ref.size) == null) {
                        return@runCatching target
                    }
                    val rel = ref.path.trim().trimStart('/')
                    val (bytes, trace) = LiveOcCatalog.fetchFile(rel, MAX_PROFILE_BYTES)
                    if (bytes == null) throw IllegalStateException("下载档位描述文件失败：$trace")
                    verifyProfileBytes(bytes, ref.sha256, ref.size)?.let {
                        throw IllegalStateException(it)
                    }
                    val dir = target.parentFile
                        ?: throw IllegalStateException("档位描述文件缓存目录不合法")
                    dir.mkdirs()
                    val tmp = File(dir, "${target.name}.tmp")
                    try {
                        tmp.writeBytes(bytes)
                        if (target.exists()) target.delete()
                        require(tmp.renameTo(target)) { "写入档位描述文件缓存失败" }
                    } finally {
                        tmp.delete()
                    }
                    target
                }
            }

        /** 下载、校验并解析 profile。校验失败时返回失败，绝不使用未通过校验的文件。 */
        suspend fun load(cacheDir: File, ref: LiveOcCatalog.ProfileRef): Result<LiveOcProfile> =
            download(cacheDir, ref).mapCatching { parse(it.readText()) }

        /** 只读本地缓存（不联网）；缓存缺失或校验失败返回 null。供重启后展示/恢复原厂使用。 */
        fun loadCached(cacheDir: File, ref: LiveOcCatalog.ProfileRef?): LiveOcProfile? {
            ref ?: return null
            return runCatching {
                val file = profileCacheFile(cacheDir, ref.path)
                if (!file.isFile) return null
                val bytes = file.readBytes()
                if (verifyProfileBytes(bytes, ref.sha256, ref.size) != null) return null
                parse(bytes.toString(Charsets.UTF_8))
            }.getOrNull()
        }
    }
}

/** 成功配方 pre/post 拆分：优先档位文件 phase，无档位文件时按 post 键兜底。 */
internal object LiveOcSettingPhases {
    private val POST_KEYS = setOf(
        "secure/miui_refresh_rate",
        "secure/user_refresh_rate",
        "system/is_smart_fps",
    )

    fun isPost(setting: LiveOcCatalog.Setting): Boolean =
        "${setting.namespace}/${setting.key}" in POST_KEYS

    fun pre(entry: LiveOcCatalog.Entry, profile: LiveOcProfile?): List<LiveOcCatalog.Setting> {
        val fromProfile = profile?.preSettings().orEmpty()
        return fromProfile.ifEmpty { entry.settings.filter { !isPost(it) } }
    }

    fun post(entry: LiveOcCatalog.Entry, profile: LiveOcProfile?): List<LiveOcCatalog.Setting> {
        val fromProfile = profile?.postSettings().orEmpty()
        return fromProfile.ifEmpty { entry.settings.filter { isPost(it) } }
    }
}
