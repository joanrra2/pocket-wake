package io.github.joanrra2.pocketwake.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

sealed interface InstallResult {
    /** The system installer is open; Android asks the user to confirm. */
    data object Started : InstallResult
    /** The user must first allow this app to install apps; Settings was opened. */
    data object NeedsPermission : InstallResult
    data class Failed(val reason: String) : InstallResult
}

/**
 * Updates from the GitHub releases: downloads the APK into the app's cache, checks its
 * SHA-256 against the release's `.sha256` file, then hands it to the system installer.
 * Android also refuses an APK that isn't signed with the installed app's key.
 */
class AndroidUpdater(private val context: Context) {

    init {
        // An APK left from an earlier update (installed or not) only takes space.
        dir().listFiles()?.forEach { it.delete() }
    }

    private fun dir() = File(context.cacheDir, "updates")

    /** GETs [url] as text (at most 1 MB), or null on any failure. */
    suspend fun fetch(url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val buf = java.io.ByteArrayOutputStream()
            get(url, buf, MAX_TEXT) {}
            buf.toString(Charsets.UTF_8.name())
        }.getOrNull()
    }

    suspend fun install(release: AppRelease, sha256: String, progress: (Int) -> Unit): InstallResult {
        if (!context.packageManager.canRequestPackageInstalls()) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return InstallResult.NeedsPermission
        }
        val file = File(dir().apply { mkdirs() }, "update.apk")
        val hash = try {
            withContext(Dispatchers.IO) {
                val digest = MessageDigest.getInstance("SHA-256")
                file.outputStream().use { out ->
                    get(release.apkUrl, DigestStream(out, digest), MAX_APK, progress)
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
        } catch (e: Exception) {
            file.delete()
            return InstallResult.Failed(e.message ?: e.javaClass.simpleName)
        }
        if (!hash.equals(sha256, ignoreCase = true)) {
            file.delete()
            return InstallResult.Failed(CHECKSUM)
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }
            .fold({ InstallResult.Started }, { InstallResult.Failed(it.message ?: "no installer") })
    }

    /** Streams [url] into [out], at most [max] bytes. Follows GitHub's redirect to its file host. */
    private suspend fun get(url: String, out: OutputStream, max: Long, progress: (Int) -> Unit) {
        var target = URL(url)
        var conn: HttpURLConnection
        var hops = 0
        while (true) {
            conn = (target.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/vnd.github+json, */*")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val next = URL(target, conn.getHeaderField("Location") ?: error("redirect without a location"))
                conn.disconnect()
                // Never from HTTPS down to plain HTTP.
                if (target.protocol == "https" && next.protocol != "https") error("insecure redirect")
                if (++hops > 5) error("too many redirects")
                target = next
                continue
            }
            if (code != 200) error("HTTP $code")
            break
        }
        try {
            if (conn.contentLengthLong > max) error("file too large")
            val total = conn.contentLengthLong.takeIf { it > 0 }
            conn.inputStream.use { input ->
                val buf = ByteArray(64 * 1024)
                var read = 0L
                var shown = -2
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    read += n
                    if (read > max) error("file too large")
                    out.write(buf, 0, n)
                    val pct = total?.let { (read * 100 / it).toInt() } ?: -1
                    if (pct != shown) { shown = pct; progress(pct) }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private class DigestStream(private val out: OutputStream, private val digest: MessageDigest) : OutputStream() {
        override fun write(b: Int) { digest.update(b.toByte()); out.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { digest.update(b, off, len); out.write(b, off, len) }
    }

    companion object {
        const val CHECKSUM = "checksum"
        private const val MAX_APK = 100L * 1024 * 1024
        private const val MAX_TEXT = 1024L * 1024
    }
}
