package io.github.joanrra2.pocketwake.update

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    private val dl = "https://github.com/joanrra2/pocket-wake/releases/download/v0.4.0"

    private fun release(
        tag: String = "v0.4.0",
        prerelease: Boolean = false,
        apk: String = "$dl/pocket-wake-$tag.apk",
        sum: String = "$apk.sha256",
        page: String = "https://github.com/joanrra2/pocket-wake/releases/tag/$tag",
    ) = """{"tag_name":"$tag","html_url":"$page","draft":false,"prerelease":$prerelease,
        "body":"Notes with \"tag_name\":\"v9.9.9\" in them",
        "assets":[{"name":"${apk.substringAfterLast('/')}","browser_download_url":"$apk"},
                  {"name":"${sum.substringAfterLast('/')}","browser_download_url":"$sum"},
                  {"name":"pocket-wake-agent-$tag.zip","browser_download_url":"$dl/pocket-wake-agent-$tag.zip"}]}"""

    private class Memory : UpdateStore {
        val map = mutableMapOf<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
    }

    @Test fun comparesVersions() {
        assertTrue(Versions.isNewer("0.4.0", "0.3.0"))
        assertTrue(Versions.isNewer("v0.10.0", "0.9.9"))
        assertTrue(Versions.isNewer("1.0", "0.99.1"))
        assertFalse(Versions.isNewer("0.3.0", "0.3.0"))
        assertFalse(Versions.isNewer("0.2.9", "0.3.0"))
        assertNull(Versions.parse("0.3.0-debug"))
        assertFalse(Versions.isNewer("0.4.0-rc.1", "0.3.0"))
    }

    @Test fun readsTheLatestRelease() {
        val r = ReleaseFeed.parse(release())!!
        assertEquals("0.4.0", r.version)
        assertEquals("$dl/pocket-wake-v0.4.0.apk", r.apkUrl)
        assertEquals("$dl/pocket-wake-v0.4.0.apk.sha256", r.sumUrl)
        assertEquals("pocket-wake-v0.4.0.apk", r.apkName)
        assertEquals("https://github.com/joanrra2/pocket-wake/releases/tag/v0.4.0", r.pageUrl)
    }

    @Test fun refusesReleasesItShouldNotInstall() {
        assertNull(ReleaseFeed.parse(release(prerelease = true)))
        assertNull(ReleaseFeed.parse(release(tag = "nightly")))
        assertNull(ReleaseFeed.parse(release(apk = "https://example.com/pocket-wake-v0.4.0.apk")))
        assertNull(ReleaseFeed.parse(release(apk = "https://github.com/someone/else/releases/download/v0.4.0/pocket-wake-v0.4.0.apk")))
        assertNull(ReleaseFeed.parse(release(sum = "https://example.com/pocket-wake-v0.4.0.apk.sha256")))
        assertNull(ReleaseFeed.parse("""{"tag_name":"v0.4.0","assets":[]}"""))
        assertNull(ReleaseFeed.parse("not json"))
        assertEquals("https://github.com/joanrra2/pocket-wake/releases", ReleaseFeed.parse(release(page = "https://example.com/x"))?.pageUrl)
    }

    @Test fun aTestFeedServesItsOwnFiles() {
        val feed = "http://10.0.2.2:8081/latest"
        val local = release(apk = "http://10.0.2.2:8081/files/pocket-wake-v0.4.0.apk")
        assertNotNull(ReleaseFeed.parse(local, feed))
        assertNull(ReleaseFeed.parse(local))
        assertNull(ReleaseFeed.parse(release(), feed))
        assertNull(ReleaseFeed.parse(local, "http://10.0.2.20:8081/latest"))
    }

    @Test fun findsTheChecksum() {
        val h = "AB".repeat(32)
        assertEquals(h.lowercase(), ReleaseFeed.sha256For("$h  pocket-wake-v0.4.0.apk\n", "pocket-wake-v0.4.0.apk"))
        assertNull(ReleaseFeed.sha256For("$h  other.apk", "pocket-wake-v0.4.0.apk"))
        assertNull(ReleaseFeed.sha256For("abc  pocket-wake-v0.4.0.apk", "pocket-wake-v0.4.0.apk"))
    }

    @Test fun checksAtMostOnceADayAndOnlyWhenOn() = runTest {
        var calls = 0
        var answer = release()
        var now = 1_000_000L
        val checker = UpdateChecker(Memory(), ReleaseFeed.GITHUB, { calls++; answer }) { now }

        assertEquals("0.4.0", checker.check("0.3.0")?.version)
        now += 60 * 60 * 1000L
        assertEquals("0.4.0", checker.check("0.3.0")?.version)
        assertEquals(1, calls)
        assertNull(checker.check("0.4.0"))
        now += 24 * 60 * 60 * 1000L
        answer = release(tag = "v0.5.0")
        assertEquals("0.5.0", checker.check("0.4.0")?.version)
        assertEquals(2, calls)
        now += 2 * 24 * 60 * 60 * 1000L
        checker.enabled = false
        assertNull(checker.check("0.3.0"))
        assertEquals(2, calls)
    }

    @Test fun offlineAsksAgainNextTime() = runTest {
        var calls = 0
        val checker = UpdateChecker(Memory(), ReleaseFeed.GITHUB, { calls++; null }) { 5L }
        assertNull(checker.check("0.3.0"))
        assertNull(checker.check("0.3.0"))
        assertEquals(2, calls)
    }

    @Test fun laterIsRemembered() {
        val store = Memory()
        UpdateChecker(store, ReleaseFeed.GITHUB, { null }).skipped = "0.4.0"
        assertEquals("0.4.0", UpdateChecker(store, ReleaseFeed.GITHUB, { null }).skipped)
    }
}
