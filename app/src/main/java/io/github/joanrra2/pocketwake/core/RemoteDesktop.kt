package io.github.joanrra2.pocketwake.core

/**
 * How to open a remote-desktop session to a PC, saved on this phone only (nothing goes to
 * the broker or the board). RustDesk by default; any other app that takes a link works by
 * giving its link with `{id}` where the ID goes.
 */
data class RemoteAccess(
    /** Already normalized (see [RemoteDesktop.normalizeId]). */
    val id: String,
    val app: String = RemoteDesktop.RUSTDESK,
    val link: String = RemoteDesktop.RUSTDESK_LINK,
) {
    val isRustDesk: Boolean get() = link == RemoteDesktop.RUSTDESK_LINK

    /** The ID can't change the link: it only has characters that are safe in any URI. */
    val uri: String get() = link.replace("{id}", id)
}

object RemoteDesktop {
    const val RUSTDESK = "RustDesk"
    const val RUSTDESK_LINK = "rustdesk://{id}"

    /** Android package of the official RustDesk app, for when its link isn't handled. */
    const val RUSTDESK_PACKAGE = "com.carriez.flutter_hbb"

    /**
     * Numeric IDs ("123 456 789", spaces as the apps show them), custom IDs, or a LAN
     * address for direct IP access ("192.168.1.40", "office-pc.lan:21118").
     */
    private val VALID_ID = Regex("""[A-Za-z0-9][A-Za-z0-9._:-]{0,63}""")
    private val SCHEME = Regex("""^([A-Za-z][A-Za-z0-9+.-]*):""")

    /** Schemes that run code or reach into the phone instead of opening an app. */
    private val BLOCKED_SCHEMES = setOf("javascript", "vbscript", "data", "file", "content", "intent", "blob", "about")

    /** The ID without spaces, or null when it isn't one. */
    fun normalizeId(input: String): String? = input.filterNot { it.isWhitespace() }.takeIf { VALID_ID.matches(it) }

    /** Shown under the field while typing, or null when the ID is fine (or still empty). */
    fun idError(input: String): String? = when {
        input.isBlank() -> null
        normalizeId(input) == null -> "Letters, digits, dots, dashes or a colon only"
        else -> null
    }

    /** Error for another app's link, or null when it can be used. */
    fun linkError(link: String): String? {
        val l = link.trim()
        val scheme = SCHEME.find(l)?.groupValues?.get(1)?.lowercase()
        return when {
            l.isEmpty() -> "Enter the app's link, e.g. anydesk:{id}"
            "{id}" !in l -> "Put {id} where the ID goes"
            l.any { it.isWhitespace() } -> "No spaces"
            l.length > 200 -> "At most 200 characters"
            scheme == null -> "Start with the app's scheme, e.g. anydesk:"
            scheme in BLOCKED_SCHEMES -> "$scheme: links can't be used"
            else -> null
        }
    }

    fun appError(app: String): String? = when {
        app.isBlank() -> "Enter the app's name"
        app.length > 32 -> "At most 32 characters"
        else -> null
    }

    /** Groups numeric IDs in threes like RustDesk and AnyDesk show them; others unchanged. */
    fun display(id: String): String =
        if (id.all { it.isDigit() }) id.reversed().chunked(3).joinToString(" ").reversed() else id
}
