package com.nodedev.browser

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The ad blocker is built separately. An app without it, or with an old one, must never be made. */
class ShieldFilesTest {
    @Test fun everythingIsThere() {
        val dir = File("src/main/assets/shield")
        for ((name, size) in mapOf("background.js" to 100_000, "worker.js" to 100_000, "content.js" to 5_000, "media.js" to 300, "base.engine" to 1_000_000))
            assertTrue("$name is missing or too small", File(dir, name).length() > size)
        val manifest = File(dir, "manifest.json").readText()
        assertTrue("wrong version", "\"version\": \"${File("../version.txt").readText().trim()}\"" in manifest)
        assertTrue("media.js is not used", "media.js" in manifest)
    }
}
