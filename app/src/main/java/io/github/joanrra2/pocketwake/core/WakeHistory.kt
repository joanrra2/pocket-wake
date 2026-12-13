package io.github.joanrra2.pocketwake.core

/**
 * The last wakes of each PC, newest first, kept on this phone only.
 *
 * Built from each PC's [LastWake]. A wake is identified by when it started, so a result that
 * arrives later (a PC that boots after the wait timed out) replaces its entry instead of
 * adding a second one.
 */
object WakeHistory {
    /** Wakes kept per PC. */
    const val KEEP = 10

    /**
     * Adds what [last] holds that [history] doesn't have yet. Returns the same instance when
     * nothing changed, so callers can skip saving.
     */
    fun record(history: Map<String, List<LastWake>>, last: Map<String, LastWake>): Map<String, List<LastWake>> {
        var out = history
        for ((name, w) in last) {
            val list = out[name].orEmpty()
            if (w in list) continue
            // Older than everything kept: it was dropped before, don't bring it back.
            if (list.size >= KEEP && w.at < list.last().at) continue
            out = out + (name to (list.filterNot { it.at == w.at } + w).sortedByDescending { it.at }.take(KEEP))
        }
        return out
    }

    /** Median time to online of the confirmed wakes; null with fewer than two. */
    fun typicalSeconds(list: List<LastWake>): Long? {
        val s = list.mapNotNull { it.onlineAfterSeconds }.sorted()
        return if (s.size < 2) null else s[(s.size - 1) / 2]
    }
}
