package com.nodedev.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class NotesTest {
    @Test fun findsLinks() {
        assertEquals(listOf("https://a.com/x", "https://www.b.org", "http://c.net/?q=1"), Address.links("See https://a.com/x, www.b.org. and (http://c.net/?q=1) or me@www.mail.com https://a.com/x"))
        assertEquals(emptyList<String>(), Address.links("no links, just text. http:// and www."))
    }

    @Test fun namesNotes() {
        assertEquals("First line", Note(1, "", "\n First line \nsecond", false, 0).label)
        assertEquals("Empty note", Note(1, " ", "  \n", false, 0).label)
    }
}
