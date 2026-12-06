package io.github.joanrra2.pocketwake.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RustDeskTest {
    @Test fun `IDs lose their spaces and keep direct IP addresses`() {
        assertEquals("123456789", RustDesk.normalize(" 123 456 789 "))
        assertEquals("office-pc.lan:21118", RustDesk.normalize("office-pc.lan:21118"))
        assertEquals("192.168.1.40", RustDesk.normalize("192.168.1.40"))
        assertEquals("my_pc", RustDesk.normalize("my_pc"))
    }

    @Test fun `anything that could change the link is refused`() {
        for (bad in listOf("", "   ", "-abc", "a/b", "id?x=1", "a#b", "a".repeat(65))) {
            assertNull(bad, RustDesk.normalize(bad))
        }
    }

    @Test fun `errors only for something typed that isn't an ID`() {
        assertNull(RustDesk.error(""))
        assertNull(RustDesk.error("123 456 789"))
        assertNotNull(RustDesk.error("a/b"))
    }

    @Test fun `link and display`() {
        assertEquals("rustdesk://123456789", RustDesk.uri("123456789"))
        assertEquals("123 456 789", RustDesk.display("123456789"))
        assertEquals("1 234 567 890", RustDesk.display("1234567890"))
        assertEquals("office-pc", RustDesk.display("office-pc"))
    }
}
