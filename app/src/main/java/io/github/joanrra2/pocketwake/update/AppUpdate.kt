package io.github.joanrra2.pocketwake.update

import org.json.JSONObject

/** A published release of the app, as far as an update needs it. */
data class AppRelease(
    /** "0.4.0" */
    val version: String,
    /** The release page, for "what's new". */
    val pageUrl: String,
    /** The signed APK (`pocket-wake-v0.4.0.apk`). */
    val apkUrl: String,
    /** Its checksum file (`pocket-wake-v0.4.0.apk.sha256`). */
    val sumUrl: String,
) {
    val apkName: String get() = apkUrl.substringAfterLast('/')
}

object Versions {
    /** "0.4.0" or "v0.4.0" -> [0, 4, 0]; null for anything else ("0.4.0-debug", "nightly"). */
    fun parse(v: String): List<Int>? {
        val parts = v.trim().removePrefix("v").split('.')
        if (parts.size !in 2..4) return null
        return parts.map { p -> p.takeIf { it.isNotEmpty() && it.length <= 6 && it.all(Char::isDigit) }?.toInt() ?: return null }
    }

    /** True when [candidate] is a later release than [current]. */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = parse(candidate) ?: return false
        val b = parse(current) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}

object ReleaseFeed {
    const val GITHUB = "https://api.github.com/repos/joanrra2/pocket-wake/releases/latest"
    private const val GITHUB_RELEASES = "https://github.com/joanrra2/pocket-wake/releases"

    /**
     * Reads GitHub's "latest release" answer. Null for drafts, pre-releases, tags that are
     * not plain versions, or releases without the app's APK and its `.sha256`.
     * Files must come from this repository's releases, or, for a test build whose feed is
     * another server (set when building, never from the network), from that same server.
     */
    fun parse(body: String, feedUrl: String = GITHUB): AppRelease? {
        val r = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (r.optBoolean("draft") || r.optBoolean("prerelease")) return null
        val tag = r.optString("tag_name")
        val version = tag.removePrefix("v").takeIf { Versions.parse(it) != null } ?: return null
        val allowed = if (feedUrl == GITHUB) "$GITHUB_RELEASES/download/" else origin(feedUrl)?.plus("/") ?: return null
        val assets = r.optJSONArray("assets") ?: return null
        val urls = (0 until assets.length()).mapNotNull { i ->
            val a = assets.optJSONObject(i) ?: return@mapNotNull null
            val name = a.optString("name")
            val url = a.optString("browser_download_url")
            (name to url).takeIf { url.startsWith(allowed) && url.substringAfterLast('/') == name }
        }.toMap()
        val apkName = "pocket-wake-$tag.apk"
        val apk = urls[apkName] ?: return null
        val sum = urls["$apkName.sha256"] ?: return null
        val page = r.optString("html_url").takeIf { it.startsWith(if (feedUrl == GITHUB) "$GITHUB_RELEASES/" else allowed) }
            ?: GITHUB_RELEASES
        return AppRelease(version, page, apk, sum)
    }

    /** The SHA-256 (lowercase hex) of [name] in a `sha256sum` listing, or null. */
    fun sha256For(sums: String, name: String): String? =
        sums.lineSequence().map { it.trim() }.mapNotNull { line ->
            val hash = line.substringBefore(' ').lowercase()
            val file = line.substringAfter(' ').trim().removePrefix("*")
            hash.takeIf { file == name && it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
        }.firstOrNull()

    /** "http://10.0.2.2:8081" from "http://10.0.2.2:8081/latest"; null when it has no path. */
    private fun origin(url: String): String? =
        Regex("""^(https?://[A-Za-z0-9.-]+(:\d+)?)/""").find(url)?.groupValues?.get(1)
}

interface UpdateStore {
    fun get(key: String): String?

    /** Stores [value], or removes the key when it is null. */
    fun put(key: String, value: String?)
}

/**
 * Asks the release feed at most once a day, and only when the user left the check on.
 * Remembers the last answer, so opening the app again the same day shows the same offer.
 */
class UpdateChecker(
    private val store: UpdateStore,
    private val feedUrl: String,
    /** GETs a URL and returns its body, or null on any failure. */
    private val fetch: suspend (String) -> String?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    var enabled: Boolean
        get() = store.get(K_ENABLED) != "0"
        set(value) = store.put(K_ENABLED, if (value) null else "0")

    /** A version the user said "Later" to: not offered again in a dialog. */
    var skipped: String?
        get() = store.get(K_SKIPPED)
        set(value) = store.put(K_SKIPPED, value)

    /** The newer release to offer, or null (up to date, check off, offline). */
    suspend fun check(current: String): AppRelease? {
        if (!enabled) return null
        val last = store.get(K_CHECKED_AT)?.toLongOrNull()
        val release = if (last != null && now() - last in 0 until DAY_MS) {
            decode(store.get(K_LAST))
        } else {
            val body = fetch(feedUrl) ?: return null // offline: ask again next time
            ReleaseFeed.parse(body, feedUrl).also {
                store.put(K_CHECKED_AT, now().toString())
                store.put(K_LAST, it?.let(::encode))
            }
        }
        return release?.takeIf { Versions.isNewer(it.version, current) }
    }

    /** Downloads the release's `.sha256` and returns the APK's SHA-256, or null. */
    suspend fun sha256(release: AppRelease): String? =
        fetch(release.sumUrl)?.let { ReleaseFeed.sha256For(it, release.apkName) }

    private companion object {
        const val K_ENABLED = "update.check"
        const val K_SKIPPED = "update.skipped"
        const val K_CHECKED_AT = "update.checkedAt"
        const val K_LAST = "update.last"
        const val DAY_MS = 24 * 60 * 60 * 1000L

        fun encode(r: AppRelease) = listOf(r.version, r.pageUrl, r.apkUrl, r.sumUrl).joinToString("\n")

        fun decode(s: String?): AppRelease? {
            val p = s?.split('\n')?.takeIf { it.size == 4 } ?: return null
            return AppRelease(p[0], p[1], p[2], p[3])
        }
    }
}
