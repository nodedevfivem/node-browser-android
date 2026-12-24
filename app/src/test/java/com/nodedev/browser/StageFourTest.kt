package com.nodedev.browser

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StageFourTest {
    @Test fun passcodes() {
        val sealed = Passcode.seal("2468")
        assertTrue(Passcode.matches(sealed, "2468"))
        assertFalse(Passcode.matches(sealed, "2469"))
        assertFalse(Passcode.matches(sealed, ""))
        assertFalse(Passcode.matches("rubbish", "2468"))
        assertFalse("2468" in sealed)
        assertNotEquals(sealed, Passcode.seal("2468"))
        assertTrue(Passcode.lengthOk("1234")); assertFalse(Passcode.lengthOk("123")); assertFalse(Passcode.lengthOk("12a4")); assertFalse(Passcode.lengthOk("1".repeat(13)))
        assertEquals(listOf(0, 30, 120, 600), listOf(4, 5, 8, 50).map(Passcode::pause))
    }

    @Test fun bookmarksThereAndBack() {
        val pages = listOf(Page("https://a.com/?x=1&y=\"2\"", "Tom & \"Jerry\" <3"), Page("https://b.org/", "Señor 日本 🚀"))
        assertEquals(pages, BookmarkFile.read(BookmarkFile.write(pages)))
        assertEquals(emptyList<Page>(), BookmarkFile.read("<html>nothing here</html>"))
        assertEquals(pages, BookmarkFile.load(("\uFEFF" + BookmarkFile.write(pages)).byteInputStream()))
        assertNull(BookmarkFile.load(java.io.ByteArrayInputStream(ByteArray(13 * 1024 * 1024))))
    }

    @Test fun bookmarksFromOtherBrowsers() {
        // Neorbit for Windows writes letters like é and 🚀 as numbers
        assertEquals(listOf(Page("https://a.com/?a=1&b=2", "Café & 🚀 it's")), BookmarkFile.read("  <DT><A HREF=\"https://a.com/?a=1&amp;b=2\">Caf&#233; &amp; &#128640; it&#39;s</A>\n"))
        // Chrome and Firefox: folders, dates, icons, their own inner pages, the same page twice
        val chrome = """<DT><H3 ADD_DATE="1">Folder</H3><DL><p><DT><A HREF="https://x.com/" ADD_DATE="17" ICON="data:image/png;base64,iVBOR/+=">X
            site</A><DT><A HREF="javascript:alert(1)">No</A><DT><a href='https://y.com/'></a><DT><A HREF="https://x.com/">Again</A><DT><A HREF="chrome://settings/">S</A></DL>"""
        assertEquals(listOf(Page("https://x.com/", "X site"), Page("https://y.com/", "y.com")), BookmarkFile.read(chrome))
    }

    @Test fun readsCodes() {
        val url = "https://example.com/watch?v=abc&list=" + "x".repeat(400) + "é"
        val m = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 640, 640, mapOf(com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8"))
        val stride = 704
        fun picture(dark: Int, light: Int) = ByteArray(stride * 640) { i -> val x = i % stride; (if (x < 640 && m[x, i / stride]) dark else light).toByte() }
        assertEquals(url, QrReader.read(picture(20, 235), stride, 640, 640))
        assertEquals(url, QrReader.read(picture(230, 15), stride, 640, 640))
        assertNull(QrReader.read(ByteArray(stride * 640) { (it * 31).toByte() }, stride, 640, 640))
    }
}
