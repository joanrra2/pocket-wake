package io.github.joanrra2.pocketwake.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class BoardTest {

    @Test fun `parses the board's stats payload`() {
        val s = BoardStats.parse("""{"blocked":1834,"allowed":4127,"percent":30.7,"domains":139651,"clients":6}""", at = 5)
        assertNotNull(s)
        s!!
        assertEquals(1834L, s.blocked)
        assertEquals(4127L, s.allowed)
        assertEquals(5961L, s.total)
        assertEquals(30.7, s.percent, 1e-9)
        assertEquals(139_651L, s.domains)
        assertEquals(6L, s.clients)
        assertEquals(5L, s.at)
    }

    @Test fun `stats tolerate spaces, missing optional fields and zero totals`() {
        val s = BoardStats.parse("""{ "blocked" : 1, "allowed": 3 }""", at = 0)!!
        assertEquals(25.0, s.percent, 1e-9)
        assertEquals(0L, s.domains)
        assertEquals(0.0, BoardStats.parse("""{"blocked":0,"allowed":0}""", 0)!!.percent, 1e-9)
    }

    @Test fun `stats without counters are ignored`() {
        assertNull(BoardStats.parse("""{"percent":3.5}""", 0))
        assertNull(BoardStats.parse("garbage", 0))
        assertNull(BoardStats.parse("", 0))
    }

    @Test fun `stats from firmware 0_6 carry uptime and the restart reason`() {
        val s = BoardStats.parse("""{"blocked":1,"allowed":3,"uptime":3600,"restart":"power dip (brownout)"}""", at = 1_000)!!
        assertEquals(3600L, s.uptime)
        assertEquals("power dip (brownout)", s.restart)
        assertEquals(3690L, s.uptimeAt(1_000 + 90_000))
        assertTrue(s.unexpectedRestart)
        assertFalse(BoardStats.parse("""{"blocked":1,"allowed":3,"restart":"firmware update"}""", 0)!!.unexpectedRestart)
        assertEquals("say \"hi\"", BoardStats.parse("""{"blocked":1,"allowed":3,"restart":"say \"hi\""}""", 0)!!.restart)
    }

    @Test fun `older boards send neither`() {
        val s = BoardStats.parse("""{"blocked":1,"allowed":3}""", 0)!!
        assertNull(s.uptime)
        assertNull(s.restart)
        assertNull(s.uptimeAt(5_000))
        assertFalse(s.unexpectedRestart)
        assertNull(BoardStats.parse("""{"blocked":1,"allowed":3,"uptime":-4,"restart":"  "}""", 0)!!.uptime)
        assertNull(BoardStats.parse("""{"blocked":1,"allowed":3,"restart":"  "}""", 0)!!.restart)
    }

    @Test fun `formats board uptime`() {
        assertEquals("45 s", Format.uptime(45))
        assertEquals("12 min", Format.uptime(754))
        assertEquals("2 h", Format.uptime(7200))
        assertEquals("3 h 12 min", Format.uptime(11_520))
        assertEquals("1 d", Format.uptime(86_400))
        assertEquals("4 d 6 h", Format.uptime(367_200))
        assertEquals("Power on", Format.sentence("power on"))
    }

    @Test fun `parses blocking payloads`() {
        assertEquals(true, Blocking.parse("ON"))
        assertEquals(true, Blocking.parse(" on\n"))
        assertEquals(false, Blocking.parse("OFF"))
        assertEquals(false, Blocking.parse("0"))
        assertNull(Blocking.parse(""))
        assertNull(Blocking.parse("paused"))
    }

    @Test fun `switch shows the request until the board confirms it`() {
        var b = Blocking().onReported(true)
        assertTrue(b.known)
        b = b.onRequested(false, now = 1_000)
        assertTrue(b.pending)
        assertEquals(false, b.shown)
        assertEquals(true, b.on)
        // A periodic refresh with the old value doesn't end the wait.
        b = b.onReported(true)
        assertTrue(b.pending)
        b = b.onReported(false)
        assertFalse(b.pending)
        assertEquals(false, b.on)
        assertNull(b.problem)
    }

    @Test fun `unconfirmed change times out with a hint about the broker rules`() {
        val b = Blocking(on = true).onRequested(false, now = 0)
        assertSame(b, b.onTick(BLOCKING_CONFIRM_MS - 1, "sinkhole/blocking/set"))
        val t = b.onTick(BLOCKING_CONFIRM_MS, "sinkhole/blocking/set")
        assertFalse(t.pending)
        assertEquals(true, t.shown)
        assertTrue(t.problem!!.contains("sinkhole/blocking/set"))
        // The next request clears the problem.
        assertNull(t.onRequested(true, 0).problem)
    }

    @Test fun `failed publish restores the board's value`() {
        val b = Blocking(on = false).onRequested(true, 0).onFailed("Not connected to the broker")
        assertEquals(false, b.shown)
        assertEquals("Not connected to the broker", b.problem)
    }

    @Test fun `formats counts and percentages`() {
        assertEquals("139,651", Format.count(139_651, Locale.US))
        assertEquals("139.651", Format.count(139_651, Locale.forLanguageTag("es-ES")))
        assertEquals("30.7 %", Format.percent(30.66, Locale.US))
    }

    @Test fun `topics for blocking and stats`() {
        assertEquals("sinkhole/blocking", Topics.blockingTopic("sinkhole"))
        assertEquals("sinkhole/blocking/set", Topics.blockingSetTopic("sinkhole"))
        assertEquals("home/sinkhole/stats", Topics.statsTopic("home/sinkhole"))
        assertEquals(
            listOf("sinkhole/status", "sinkhole/wol/+/state", "sinkhole/blocking", "sinkhole/stats", "sinkhole/wol/+/result",
                "sinkhole/new_device", "sinkhole/pc/+/agent", "sinkhole/pc/+/remote"),
            Topics.filters("sinkhole"),
        )
        // Everything but the board and PC states is optional.
        assertEquals(Topics.filters("sinkhole") - listOf("sinkhole/status", "sinkhole/wol/+/state"), Topics.optionalFilters("sinkhole"))
    }

    @Test fun `stats from firmware 0_8 carry the Internet monitor`() {
        val up = BoardStats.parse("""{"blocked":1,"allowed":2,"uptime":60,"restart":"power on","internet":"online","latency":18}""", 0)!!
        assertEquals(BoardStats.Internet.ONLINE, up.internet)
        assertEquals(18L, up.latency)
        val down = BoardStats.parse("""{"blocked":1,"allowed":2,"internet":"offline","latency":null}""", 0)!!
        assertEquals(BoardStats.Internet.OFFLINE, down.internet)
        assertNull(down.latency)
        // Before the board's first check, and on older firmware.
        assertNull(BoardStats.parse("""{"blocked":1,"allowed":2,"internet":"unknown","latency":null}""", 0)!!.internet)
        assertNull(BoardStats.parse("""{"blocked":1,"allowed":2}""", 0)!!.internet)
    }

    @Test fun `parses the board's new-device alert`() {
        val d = NewDevice.parse("""{"ip":"192.168.1.77","mac":"AA:BB:CC:00:11:22","name":"phone"}""", at = 9)!!
        assertEquals("192.168.1.77", d.ip)
        assertEquals("aa:bb:cc:00:11:22", d.mac)
        assertEquals("phone", d.name)
        assertEquals("phone (192.168.1.77)", d.label)
        assertEquals(9L, d.at)
        val noName = NewDevice.parse("""{"ip":"10.0.0.5","mac":"aa:bb:cc:00:11:22","name":""}""", 0)!!
        assertNull(noName.name)
        assertEquals("10.0.0.5", noName.label)
        assertNull(NewDevice.parse("""{"mac":"aa:bb:cc:00:11:22"}""", 0))
        assertNull(NewDevice.parse("""{"ip":"not an ip"}""", 0))
        assertNull(NewDevice.parse("garbage", 0))
    }

    @Test fun `new-device alerts keep the newest few, once per device`() {
        var list = emptyList<NewDevice>()
        for (i in 1..7) list = NewDevice.add(list, NewDevice("10.0.0.$i", "", null, i.toLong()))
        assertEquals(NewDevice.KEEP, list.size)
        assertEquals("10.0.0.7", list.first().ip)
        list = NewDevice.add(list, NewDevice("10.0.0.5", "", null, 99))
        assertEquals(NewDevice.KEEP, list.size)
        assertEquals(99L, list.first().at)
        assertEquals(1, list.count { it.ip == "10.0.0.5" })
    }
}
