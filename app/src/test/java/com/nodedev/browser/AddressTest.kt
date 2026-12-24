package com.nodedev.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AddressTest {
    @Test fun sites() {
        assertEquals("https://youtube.com", Address.toUrl(" youtube.com "))
        assertEquals("https://nodedevfivem.github.io/connectoid", Address.toUrl("nodedevfivem.github.io/connectoid"))
        assertEquals("https://a.com:8080/x?y=1", Address.toUrl("a.com:8080/x?y=1"))
        assertEquals("HTTPS://A.com", Address.toUrl("HTTPS://A.com"))
        assertEquals("http://192.168.1.1", Address.toUrl("192.168.1.1"))
        assertEquals("http://localhost:3000/a", Address.toUrl("localhost:3000/a"))
    }

    @Test fun searches() {
        for (s in listOf("", "https://", "how are you", "node.js", "server.lua", "hello", "me@mail.com", "999.1.1.1", "javascript:alert(1)", "data:text/html,x", "file:///sdcard", "a.com:99999", "c++", ".com"))
            assertNull(s, Address.toUrl(s))
        assertEquals("https://duckduckgo.com/?q=a%26b+c", Address.search("a&b c", "duckduckgo"))
        assertEquals("https://www.google.com/search?q=x", Address.search("x", "nope"))
    }

    @Test fun hosts() {
        assertEquals("192.168.1.5", Address.site("http://192.168.1.5:8080/x"))
        assertEquals("youtube.com", Address.site("https://WWW.youtube.com/".lowercase()))
        assertEquals("[::1]", Address.site("http://[::1]:80/"))
        assertEquals("youtube.com", Address.host("https://www.youtube.com/watch?v=1"))
        assertEquals("evil.com", Address.host("https://google.com@evil.com/"))
    }

    private fun name(d: String?, u: String, m: String? = null) = FileNames.choose(d, u, { if (it == "application/pdf") "pdf" else null }, m)

    @Test fun fileNames() {
        assertEquals("a b.zip", name("attachment; filename=\"a b.zip\"", "https://x.com/y"))
        assertEquals("ñ é.txt", name("attachment; filename=\"x.txt\"; filename*=UTF-8''%C3%B1%20%C3%A9.txt", "https://x.com/y"))
        assertEquals("passwd", name("attachment; filename=\"../../etc/passwd\"", "https://x.com/"))
        assertEquals("song+1.mp3", name(null, "https://x.com/a/song+1.mp3?dl=1"))
        assertEquals("report.pdf", name(null, "https://x.com/report", "application/pdf; charset=x"))
        assertEquals("download", name(null, "https://x.com/"))
        assertEquals("download", name(null, "blob:https://x.com/123"))
        assertEquals("abc.exe", FileNames.clean("a\u202Ebc.exe"))
        assertEquals(120, FileNames.clean("x".repeat(400) + ".zip").length)
    }
}
