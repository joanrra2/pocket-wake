package io.github.joanrra2.pocketwake.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.joanrra2.pocketwake.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * App updates from the GitHub releases: the daily check, the offer, and the download.
 * Only in builds from a GitHub release; Play builds and local builds have none.
 */
class AppUpdates private constructor(
    private val context: Context,
    val currentVersion: String,
    feedUrl: String,
) {
    private val updater = AndroidUpdater(context)
    private val checker = UpdateChecker(PrefsStore(context), feedUrl, updater::fetch)

    var offer by mutableStateOf<AppRelease?>(null)
        private set
    var enabled by mutableStateOf(checker.enabled)
        private set
    /** True while the dialog is shown: a new offer the user hasn't said "Later" to. */
    var dialog by mutableStateOf(false)
        private set
    /** Download progress 0..100 (-1: size unknown), or null when not downloading. */
    var progress by mutableStateOf<Int?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    suspend fun check() {
        offer = checker.check(currentVersion)
        dialog = offer?.let { it.version != checker.skipped } ?: false
    }

    fun setEnabled(on: Boolean, scope: CoroutineScope) {
        checker.enabled = on
        enabled = on
        if (on) scope.launch { check() } else { offer = null; dialog = false }
    }

    /** "Later": no dialog for this version again (Settings still offers it). */
    fun later() {
        offer?.let { checker.skipped = it.version }
        dialog = false
        message = null
    }

    fun whatsNew() {
        val page = offer?.pageUrl ?: return
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun update(scope: CoroutineScope) {
        val release = offer ?: return
        if (progress != null) return
        message = null
        progress = -1
        scope.launch {
            val sha = checker.sha256(release)
            val result = if (sha == null) InstallResult.Failed("${release.apkName}.sha256")
            else updater.install(release, sha) { progress = it }
            progress = null
            message = when (result) {
                InstallResult.Started -> "Confirm the update in the installer."
                InstallResult.NeedsPermission -> "Allow Pocket Wake to install apps (it opened in Settings), then tap Update again."
                is InstallResult.Failed ->
                    if (result.reason == AndroidUpdater.CHECKSUM) "The download didn't match the release's checksum, so it wasn't installed. Try again later."
                    else "The update didn't download: ${result.reason}"
            }
        }
    }

    private class PrefsStore(context: Context) : UpdateStore {
        private val prefs = context.applicationContext.getSharedPreferences("updates", Context.MODE_PRIVATE)
        override fun get(key: String): String? = prefs.getString(key, null)
        override fun put(key: String, value: String?) {
            prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
        }
    }

    companion object {
        /** Null for builds that never update themselves (Play, debug, local builds). */
        fun create(context: Context): AppUpdates? {
            val feed = BuildConfig.UPDATE_FEED.ifEmpty { return null }
            val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
                .getOrNull()?.takeIf { Versions.parse(it) != null } ?: return null
            return AppUpdates(context.applicationContext, version, feed)
        }
    }
}

@Composable
fun UpdateDialog(updates: AppUpdates) {
    if (!updates.dialog) return
    val release = updates.offer ?: return
    val scope = rememberCoroutineScope()
    val busy = updates.progress != null
    AlertDialog(
        onDismissRequest = { if (!busy) updates.later() },
        title = { Text("Pocket Wake ${release.version} is available") },
        text = { UpdateStatus(updates, "You have ${updates.currentVersion}.") },
        confirmButton = {
            TextButton(onClick = { updates.update(scope) }, enabled = !busy, modifier = Modifier.testTag("update-now")) { Text("Update") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = updates::whatsNew) { Text("What's new") }
                TextButton(onClick = updates::later, enabled = !busy) { Text("Later") }
            }
        },
    )
}

@Composable
private fun UpdateStatus(updates: AppUpdates, idle: String) {
    Column {
        val p = updates.progress
        Text(
            when {
                p == null -> idle
                p >= 0 -> "Downloading the update… $p %"
                else -> "Downloading the update…"
            },
        )
        updates.message?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp).testTag("update-message"))
        }
    }
}

/** For Settings → About: the on/off switch, and the offer when there is one. */
@Composable
fun UpdateSettings(updates: AppUpdates) {
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Check for app updates", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Once a day, the app asks GitHub for the latest release.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = updates.enabled, onCheckedChange = { updates.setEnabled(it, scope) }, modifier = Modifier.testTag("update-check"))
        }
        val release = updates.offer
        if (release != null) {
            OutlinedButton(
                onClick = { updates.update(scope) },
                enabled = updates.progress == null,
                modifier = Modifier.padding(top = 8.dp).testTag("update-settings"),
            ) { Text("Update to ${release.version}") }
            if (updates.progress != null || updates.message != null) UpdateStatus(updates, "")
        }
    }
}
