package com.firefly.opendtbo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Xml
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
 * prompt based on [isNewer] and the persisted "ignored version".
 */
object UpdateChecker {
    private const val ATOM_FEED = "https://github.com/Firef1yfly/Open_dtbo/releases.atom"
    private const val RELEASES_API =
        "https://api.github.com/repos/Firef1yfly/Open_dtbo/releases/latest"
    private const val RELEASE_PAGE = "https://github.com/Firef1yfly/Open_dtbo/releases/latest"
    private const val PREFS_NAME = "miuix_demo_prefs"
    private const val KEY_IGNORED_VERSION = "ignored_update_version"

    /** Result of a single check. */
    data class UpdateInfo(
        val version: String,
        val notes: String,
        val releaseUrl: String,
        val downloadUrl: String?,
    )

    /** Fetch the latest release and compare it with the running version. */
    suspend fun check(): Result<UpdateInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val info = checkAtom() ?: checkApi()
            ?: return@runCatching null
            if (isNewer(info.version, BuildConfig.VERSION_NAME)) info else null
        }
    }

    // ---- Primary: releases.atom (no rate limit) --------------------------------

    private fun checkAtom(): UpdateInfo? {
        val xml = fetch(ATOM_FEED) ?: return null
        val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
        var version: String? = null
        var title: String? = null
        var notes: StringBuilder? = null
        var link: String? = null
        var inEntry = false

        var event = parser.eventType
        entryLoop@ while (event != XmlPullParser.END_DOCUMENT) {
            val name = parser.name
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (name == "entry") inEntry = true
                    if (inEntry && name == "id" && version == null) {
                        val text = parser.nextText().trim()
                        text.substringAfterLast('/').removePrefix("v").takeIf { it.isNotEmpty() }
                            ?.let { version = it }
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
                // The feed is newest-first; stop after the first <entry> so an
                // older release never overwrites the latest version we parsed.
                XmlPullParser.END_TAG -> if (name == "entry") break@entryLoop
            }
            event = parser.next()
        }
        val v = version ?: return null
        return UpdateInfo(
            version = v,
            notes = plainText(notes?.toString()?.takeIf { it.isNotEmpty() } ?: title ?: "暂无更新说明"),
            releaseUrl = link ?: RELEASE_PAGE,
            downloadUrl = null, // "更新" opens the release page; user picks the APK there.
        )
    }

    // ---- Fallback: REST API (rate-limited) ------------------------------------

    private fun checkApi(): UpdateInfo? {
        val raw = fetch(RELEASES_API, acceptJson = true) ?: return null
        // Minimal manual extraction to avoid a kotlinx.serialization model here.
        val tag = regex(raw, "\"tag_name\"\\s*:\\s*\"([^\"]+)\"") ?: return null
        val body = regex(raw, "\"body\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
            ?.replace("\\r\\n", "\n")
            ?.replace("\\n", "\n")
            ?.replace("\\\"", "\"")
        val htmlUrl = regex(raw, "\"html_url\"\\s*:\\s*\"([^\"]+)\"")
        val apkUrl = regex(raw, "\"browser_download_url\"\\s*:\\s*\"([^\"]+\\.apk)\"")
        return UpdateInfo(
            version = tag.removePrefix("v"),
            notes = body?.takeIf { it.isNotBlank() } ?: "暂无更新说明",
            releaseUrl = htmlUrl ?: RELEASE_PAGE,
            downloadUrl = apkUrl,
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

    /** Compare dotted numeric versions (e.g. 2.01 vs 2.00). */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = parse(candidate)
        val b = parse(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av > bv
        }
        return false
    }

    private fun parse(version: String): List<Int> =
        version.trim().removePrefix("v").split('.').mapNotNull { it.toIntOrNull() }

    /** Version the user chose to ignore; null means nothing ignored. */
    fun loadIgnoredVersion(context: Context): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_IGNORED_VERSION, null)

    fun saveIgnoredVersion(context: Context, version: String?) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .apply {
                if (version == null) remove(KEY_IGNORED_VERSION)
                else putString(KEY_IGNORED_VERSION, version)
            }
            .apply()
    }

    /** Open the release page (or direct APK link) in a browser. */
    fun openUpdate(context: Context, info: UpdateInfo) {
        val url = info.downloadUrl ?: info.releaseUrl
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
