package com.firefly.opendtbo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Xml
import com.firefly.opendtbo.AppSettings.UpdateChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Update check against the GitHub Releases feed. The app has no network stack of
 * its own, so this uses [HttpURLConnection] from the platform and parses XML with
 * Android's built-in [XmlPullParser] — no extra dependency.
 *
 * The releases Atom feed (`releases.atom`) is used as the primary source because
 * it is not subject to the GitHub REST API's 60 requests/hour/IP rate limit,
 * which is easily exhausted on shared networks. It still carries the latest tag,
 * title and release notes. The REST API is kept as a fallback.
 *
 * Nothing here mutates global state; the UI layer decides whether to show a
 * prompt based on [isNewer] and a session-local ignored version.
 */
object UpdateChecker {
    private const val ATOM_FEED = "https://github.com/Firef1yfly/Open_dtbo/releases.atom"
    private const val RELEASES_API =
        "https://api.github.com/repos/Firef1yfly/Open_dtbo/releases/latest"
    private const val RELEASE_PAGE = "https://github.com/Firef1yfly/Open_dtbo/releases/latest"
    /** Release 资产 APK 的固定文件名（发布流程产物，即 Gradle 默认输出名）。 */
    const val APK_ASSET_NAME = "app-debug.apk"
    private const val PREFS_NAME = "miuix_demo_prefs"
    private const val KEY_IGNORED_VERSION = "ignored_update_version"

    /** 开发版 tag 后缀前缀，与稳定版版本号前三位相同；后可跟序号如 -dev1。 */
    const val DEV_SUFFIX = "-dev"

    /** 开发版 tag 后缀：-dev 或 -dev<数字>（如 v2.19-dev1）。 */
    private val DEV_TAG_SUFFIX = Regex("(?i)-dev(\\d+)?$")

    /** 从版本/tag 中提取开发版序号（-dev=0、-dev1=1；稳定版返回 null）。 */
    fun devBuildNumber(version: String): Int? {
        val m = DEV_TAG_SUFFIX.find(version.trim()) ?: return null
        return m.groupValues[1].ifEmpty { "0" }.toIntOrNull() ?: 0
    }

    /** Result of a single check. */
    data class UpdateInfo(
        val version: String,
        val notes: String,
        val releaseUrl: String,
        /** 该 Release 对应的 tag（如 v2.20）；无法识别的条目为 null。 */
        val tag: String? = null,
        val downloadUrl: String?,
        val channel: UpdateChannel = UpdateChannel.STABLE,
    ) {
        /** Release 资产 APK 直链；无 tag 时为 null。 */
        val apkUrl: String?
            get() = tag?.let {
                "https://github.com/Firef1yfly/Open_dtbo/releases/download/$it/$APK_ASSET_NAME"
            }
    }

    /** Fetch the latest release for [channel] and compare it with the running version. */
    suspend fun check(channel: UpdateChannel = UpdateChannel.STABLE): Result<UpdateInfo?> =
        withContext(Dispatchers.IO) {
            runCatching {
                val info = checkAtom(channel) ?: checkApi(channel) ?: return@runCatching null
                if (isNewer(info.version, BuildConfig.VERSION_NAME, channel)) info else null
            }
        }

    /** 版本是否属于开发版：-dev 或 -dev<数字>。 */
    fun isDevVersion(version: String): Boolean =
        DEV_TAG_SUFFIX.containsMatchIn(version.trim())

    /** 从 tag 解析版本名（数字段）与渠道；非法 tag 返回 null。 */
    fun parseTag(tag: String): Pair<String, UpdateChannel>? {
        val raw = tag.trim().removePrefix("v")
        if (raw.isEmpty() || !raw.first().isDigit()) return null
        // 只保留数字点分段 + 可选 -dev/-devN 尾巴，避免异常 tag 干扰比较
        val dev = isDevVersion(raw)
        val numeric = DEV_TAG_SUFFIX.replace(raw, "")
        if (!numeric.matches(Regex("\\d+(\\.\\d+)*"))) return null
        return numeric to if (dev) UpdateChannel.DEV else UpdateChannel.STABLE
    }

    /** 开发版展示名：保留 -devN 序号，纯 -dev 归一为 -dev。 */
    fun displayVersion(tag: String): String {
        val parsed = parseTag(tag) ?: return tag.trim().removePrefix("v")
        val num = devBuildNumber(tag) ?: return parsed.first + DEV_SUFFIX
        return parsed.first + DEV_SUFFIX + if (num == 0) "" else num.toString()
    }

    /**
     * 按渠道匹配发布条目：稳定版渠道只看稳定版；开发版渠道同时接受开发版
     * 与稳定版，避免开发版用户永远收不到稳定版更新提示。
     */
    fun matchesChannel(version: String, channel: UpdateChannel): Boolean =
        when (channel) {
            UpdateChannel.STABLE -> !isDevVersion(version)
            UpdateChannel.DEV -> true
        }

    // ---- Primary: releases.atom (no rate limit) --------------------------------

    private fun checkAtom(channel: UpdateChannel): UpdateInfo? {
        val xml = fetch(ATOM_FEED) ?: return null
        val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
        // 逐 entry 收集字段；feed 覆盖全部历史 Release，因此不能只看第一条，
        // 需扫描全部条目并保留渠道匹配范围内版本号最新的一个。
        var tag: String? = null
        var title: String? = null
        var notes: StringBuilder? = null
        var link: String? = null
        var inEntry = false
        var best: UpdateInfo? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val name = parser.name
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (name == "entry") inEntry = true
                    if (inEntry && name == "id" && tag == null) {
                        val text = parser.nextText().trim()
                        tag = text.substringAfterLast('/')
                    }
                    if (inEntry && name == "link" && link == null) {
                        val href = parser.getAttributeValue(null, "href")
                        if (href != null && href.contains("/releases/tag/")) link = href
                    }
                    if (inEntry && name == "title" && title == null) title = parser.nextText().trim()
                    if (inEntry && name == "content" && notes == null) {
                        notes = StringBuilder(parser.nextText().trim())
                    }
                }
                // Feed is newest-first; keep the newest matching entry across all items.
                XmlPullParser.END_TAG -> if (name == "entry") {
                    val t = tag
                    if (t != null && matchesChannel(t, channel)) {
                        val info = UpdateInfo(
                            version = displayVersion(t),
                            notes = plainText(
                                notes?.toString()?.takeIf { it.isNotEmpty() }
                                    ?: title ?: "暂无更新说明",
                            ),
                            releaseUrl = link ?: RELEASE_PAGE,
                            tag = t,
                            // 有 tag 时直接给出资产直链，供应用内下载器使用。
                            downloadUrl = "https://github.com/Firef1yfly/Open_dtbo/releases/download/$t/$APK_ASSET_NAME",
                            channel = channel,
                        )
                        val cur = best
                        // 同版本时保留先见者（feed 按发布时间倒序，即较新发布的）。
                        if (cur == null || isNewer(info.version, cur.version, channel)) best = info
                    }
                    tag = null
                    title = null
                    notes = null
                    link = null
                }
            }
            event = parser.next()
        }
        return best
    }

    // ---- Fallback: REST API (rate-limited) ------------------------------------

    private fun checkApi(channel: UpdateChannel): UpdateInfo? {
        val raw = fetch(RELEASES_API, acceptJson = true) ?: return null
        // Minimal manual extraction to avoid a kotlinx.serialization model here.
        val tag = regex(raw, "\"tag_name\"\\s*:\\s*\"([^\"]+)\"") ?: return null
        val parsed = parseTag(tag) ?: return null
        if (!matchesChannel(tag, channel)) return null
        val body = regex(raw, "\"body\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
            ?.replace("\\r\\n", "\n")
            ?.replace("\\n", "\n")
            ?.replace("\\\"", "\"")
        val htmlUrl = regex(raw, "\"html_url\"\\s*:\\s*\"([^\"]+)\"")
        // 只认固定资产名（app-debug.apk）；Release 日后若新增其它 APK 资产，
        // 也不会被误收入下载链路。
        val apkUrl = Regex("\"browser_download_url\"\\s*:\\s*\"([^\"]+/$APK_ASSET_NAME)\"")
            .find(raw)?.groupValues?.getOrNull(1)
        return UpdateInfo(
            version = displayVersion(tag),
            notes = body?.takeIf { it.isNotBlank() } ?: "暂无更新说明",
            releaseUrl = htmlUrl ?: RELEASE_PAGE,
            tag = tag,
            // REST 正常响应含 assets 列表可拿到 apk 直链；拿不到时退回由
            // tag 构造的固定名直链。
            downloadUrl = apkUrl
                ?: "https://github.com/Firef1yfly/Open_dtbo/releases/download/$tag/$APK_ASSET_NAME",
            channel = channel,
        )
    }

    private fun regex(input: String, pattern: String): String? =
        Regex(pattern).find(input)?.groupValues?.getOrNull(1)

    /** Strip HTML tags from the Atom content so the dialog shows readable text. */
    private fun plainText(html: String): String = html
        .replace(Regex("<[^>]+>"), "")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
        .replace("&quot;", "\"").replace("&#39;", "'")
        .lines().map { it.trim() }.filter { it.isNotEmpty() }
        .joinToString("\n")
        .ifEmpty { "暂无更新说明" }

    private fun fetch(url: String, acceptJson: Boolean = false): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("User-Agent", "OpenDtbo-UpdateChecker")
            if (acceptJson) setRequestProperty("Accept", "application/vnd.github+json")
        }
        return try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Compare dotted numeric versions (e.g. 2.01 vs 2.00).
     * 开发版与稳定版前三位相同、仅以 -dev 后缀区分，故同数字版本时开发版更新；
     * 跨数字版本时按数值比较，不因渠道不同误判；开发版渠道接受稳定版候选，
     * 但稳定版数字不高于当前开发版数字时（含同数字）不算新版本。
     */
    fun isNewer(
        candidate: String,
        current: String,
        channel: UpdateChannel = UpdateChannel.STABLE,
    ): Boolean {
        if (!matchesChannel(candidate, channel)) return false
        val a = parse(candidate)
        val b = parse(current)
        if (a.isEmpty() || b.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av > bv
        }
        val ca = devBuildNumber(candidate)
        val cb = devBuildNumber(current)
        return when {
            ca != null && cb == null -> true
            ca == null && cb != null -> false
            ca != null && cb != null -> ca > cb
            else -> false
        }
    }

    private fun parse(version: String): List<Int> =
        DEV_TAG_SUFFIX.replace(version.trim().removePrefix("v"), "")
            .split('.').mapNotNull { it.toIntOrNull() }

    /**
     * 清除旧版本持久化保存的「忽略版本号」。忽略现已改为仅本次进程生效，
     * 这里清掉历史遗留值，避免升级后仍被旧记录压制更新提示。
     */
    fun clearLegacyIgnoredVersion(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_IGNORED_VERSION).apply()
    }

    /** Open the release page (or direct APK link) in a browser. */
    fun openUpdate(context: Context, info: UpdateInfo) {
        val url = info.downloadUrl ?: info.releaseUrl
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
