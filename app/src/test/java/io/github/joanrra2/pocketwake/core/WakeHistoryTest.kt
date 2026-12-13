package io.github.joanrra2.pocketwake.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class WakeHistoryTest {

    @Test fun `records each wake once, newest first`() {
        var h = WakeHistory.record(emptyMap(), mapOf("PC" to LastWake(100, 40)))
        h = WakeHistory.record(h, mapOf("PC" to LastWake(200, 35), "NAS" to LastWake(150, null)))
        assertEquals(listOf(LastWake(200, 35), LastWake(100, 40)), h["PC"])
        assertEquals(listOf(LastWake(150, null)), h["NAS"])
    }

    @Test fun `nothing new returns the same map, so nothing is saved`() {
        val h = WakeHistory.record(emptyMap(), mapOf("PC" to LastWake(100, 40)))
        assertSame(h, WakeHistory.record(h, mapOf("PC" to LastWake(100, 40))))
    }

    @Test fun `a late result replaces the wake it belongs to`() {
        // Timed out first, then the PC booted within twice the timeout.
        var h = WakeHistory.record(emptyMap(), mapOf("PC" to LastWake(100, null)))
        h = WakeHistory.record(h, mapOf("PC" to LastWake(100, 250)))
        assertEquals(listOf(LastWake(100, 250)), h["PC"])
    }

    @Test fun `keeps the last ten and never brings an older one back`() {
        var h = emptyMap<String, List<LastWake>>()
        for (i in 1..12) h = WakeHistory.record(h, mapOf("PC" to LastWake(i * 100L, i.toLong())))
        assertEquals(WakeHistory.KEEP, h["PC"]!!.size)
        assertEquals(1200L, h["PC"]!!.first().at)
        assertEquals(300L, h["PC"]!!.last().at)
        assertSame(h, WakeHistory.record(h, mapOf("PC" to LastWake(100, 1))))
    }

    @Test fun `typical time is the median of confirmed wakes`() {
        assertNull(WakeHistory.typicalSeconds(listOf(LastWake(1, 40), LastWake(2, null))))
        assertEquals(40L, WakeHistory.typicalSeconds(listOf(LastWake(1, 40), LastWake(2, 90), LastWake(3, 35), LastWake(4, null))))
        assertEquals(35L, WakeHistory.typicalSeconds(listOf(LastWake(1, 40), LastWake(2, 35))))
    }
}
