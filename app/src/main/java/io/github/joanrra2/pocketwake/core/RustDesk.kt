package io.github.joanrra2.pocketwake.core

/**
 * The RustDesk ID saved on this phone for a PC, so its card can open a remote session once
 * the PC is up. Nothing about it goes to the broker or the board.
 */
object RustDesk {
    /** Android package of the official RustDesk app, for when the link isn't handled. */
    const val PACKAGE = "com.carriez.flutter_hbb"

    /**
     * Numeric IDs ("123 456 789", spaces as RustDesk shows them), custom IDs, or a LAN
     * address for direct IP access ("192.168.1.40", "office-pc.lan:21118").
     */
    private val VALID = Regex("""[A-Za-z0-9][A-Za-z0-9._:-]{0,63}""")

    /** The ID without spaces, or null when it isn't one. */
    fun normalize(input: String): String? {
        val id = input.filterNot { it.isWhitespace() }
        return id.takeIf { VALID.matches(it) }
    }

    /** Shown under the field while typing, or null when the ID is fine (or still empty). */
    fun error(input: String): String? = when {
        input.isBlank() -> null
        normalize(input) == null -> "Letters, digits, dots, dashes or a colon only"
        else -> null
    }

    /** The link RustDesk registers on desktop and Android. */
    fun uri(id: String): String = "rustdesk://$id"

    /** Groups numeric IDs in threes like RustDesk does ("123 456 789"); others unchanged. */
    fun display(id: String): String =
        if (id.all { it.isDigit() }) id.reversed().chunked(3).joinToString(" ").reversed() else id
}
