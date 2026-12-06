package io.github.joanrra2.pocketwake.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.joanrra2.pocketwake.core.RemoteAccess
import io.github.joanrra2.pocketwake.core.RemoteDesktop

/**
 * Opens a remote-desktop session with [remote]'s link. For RustDesk, when no app takes the
 * link, copies the ID and opens the RustDesk app so it can be pasted. Returns a message to
 * show, or null when the link opened.
 */
fun openRemote(context: Context, remote: RemoteAccess): String? {
    val link = Intent(Intent.ACTION_VIEW, Uri.parse(remote.uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(link)
        return null
    } catch (_: ActivityNotFoundException) {
        // Fall through: the app isn't installed, or a version that doesn't take links.
    }
    if (!remote.isRustDesk) return "No app on this phone opens ${remote.app} links"
    val app = context.packageManager.getLaunchIntentForPackage(RemoteDesktop.RUSTDESK_PACKAGE)
        ?: return "RustDesk isn't installed on this phone"
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("RustDesk ID", remote.id))
    return try {
        context.startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        "ID copied: paste it in RustDesk"
    } catch (_: ActivityNotFoundException) {
        "RustDesk isn't installed on this phone"
    }
}
