package io.github.joanrra2.pocketwake.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.joanrra2.pocketwake.core.RustDesk

/**
 * Opens a RustDesk session to [id]. Tries the `rustdesk://` link first; if no app handles
 * it, copies the ID and opens the RustDesk app so it can be pasted. Returns a message to
 * show, or null when the link opened.
 */
fun openRustDesk(context: Context, id: String): String? {
    val link = Intent(Intent.ACTION_VIEW, Uri.parse(RustDesk.uri(id))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(link)
        return null
    } catch (_: ActivityNotFoundException) {
        // Fall through: RustDesk not installed, or a version that doesn't take links.
    }
    val app = context.packageManager.getLaunchIntentForPackage(RustDesk.PACKAGE)
        ?: return "RustDesk isn't installed on this phone"
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("RustDesk ID", id))
    return try {
        context.startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        "ID copied: paste it in RustDesk"
    } catch (_: ActivityNotFoundException) {
        "RustDesk isn't installed on this phone"
    }
}
