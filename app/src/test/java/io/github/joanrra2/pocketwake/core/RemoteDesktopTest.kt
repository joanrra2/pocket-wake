package io.github.joanrra2.pocketwake.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteDesktopTest {
    @Test fun `IDs lose their spaces and keep direct IP addresses`() {
        assertEquals("123456789", RemoteDesktop.normalizeId(" 123 456 789 "))
        assertEquals("office-pc.lan:21118", RemoteDesktop.normalizeId("office-pc.lan:21118"))
        assertEquals("192.168.1.40", RemoteDesktop.normalizeId("192.168.1.40"))
        assertEquals("my_pc", RemoteDesktop.normalizeId("my_pc"))
    }

    @Test fun `anything that could change the link is refused`() {
        for (bad in listOf("", "   ", "-abc", "a/b", "id?x=1", "a#b", "a&b", "a".repeat(65))) {
            assertNull(bad, RemoteDesktop.normalizeId(bad))
        }
    }

    @Test fun `errors only for something typed that isn't an ID`() {
        assertNull(RemoteDesktop.idError(""))
        assertNull(RemoteDesktop.idError("123 456 789"))
        assertNotNull(RemoteDesktop.idError("a/b"))
    }

    @Test fun `RustDesk is the default`() {
        val r = RemoteAccess("123456789")
        assertTrue(r.isRustDesk)
        assertEquals("RustDesk", r.app)
        assertEquals("rustdesk://123456789", r.uri)
    }

    @Test fun `other apps by their link`() {
        val r = RemoteAccess("123456789", app = "AnyDesk", link = "anydesk:{id}")
        assertFalse(r.isRustDesk)
        assertEquals("anydesk:123456789", r.uri)
        assertNull(RemoteDesktop.linkError("anydesk:{id}"))
        assertNull(RemoteDesktop.linkError("https://example.com/connect?to={id}"))
    }

    @Test fun `links that run code or have no ID are refused`() {
        for (bad in listOf("", "anydesk:", "{id}", "javascript:alert({id})", "JavaScript:x{id}", "intent://{id}#Intent;end",
            "file:///{id}", "data:text/html,{id}", "any desk:{id}", "x:" + "a".repeat(200) + "{id}")) {
            assertNotNull(bad, RemoteDesktop.linkError(bad))
        }
        assertNotNull(RemoteDesktop.appError(" "))
        assertNull(RemoteDesktop.appError("AnyDesk"))
    }

    @Test fun `display groups numeric IDs`() {
        assertEquals("123 456 789", RemoteDesktop.display("123456789"))
        assertEquals("1 234 567 890", RemoteDesktop.display("1234567890"))
        assertEquals("office-pc", RemoteDesktop.display("office-pc"))
    }
}
