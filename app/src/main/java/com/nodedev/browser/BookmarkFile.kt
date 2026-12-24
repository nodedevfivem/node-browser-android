package com.nodedev.browser

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

/** The bookmarks file every browser understands: Neorbit for Windows, Chrome, Edge, Firefox and others. */
object BookmarkFile {
    const val NAME = "Neorbit-Bookmarks.html"
    private const val LIMIT = 5000
    private const val MAX_BYTES = 12 * 1024 * 1024
    private val link = Regex("""<a\s([^>]*)>(.*?)</a\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val address = Regex("""\bhref\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
    private val tag = Regex("<[^>]*>")
    private val entity = Regex("""&(#\d{1,7}|#[xX][0-9a-fA-F]{1,6}|amp|lt|gt|quot|apos|nbsp);""")

    fun write(pages: List<Page>): String = buildString {
        append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n<TITLE>Neorbit Bookmarks</TITLE>\n<H1>Neorbit Bookmarks</H1>\n<DL><p>\n")
        for (p in pages) if (Address.isWeb(p.url)) append("  <DT><A HREF=\"").append(escape(p.url)).append("\" ADD_DATE=\"").append(p.time / 1000).append("\">").append(escape(p.title)).append("</A>\n")
        append("</DL><p>\n")
    }

    fun read(html: String): List<Page> = link.findAll(html).mapNotNull { m ->
        val a = address.find(m.groupValues[1]) ?: return@mapNotNull null
        val url = plain(a.groupValues[1].ifEmpty { a.groupValues[2] }).trim()
        if (!Address.isWeb(url) || url.length > 2048) return@mapNotNull null
        Page(url, plain(tag.replace(m.groupValues[2], "")).replace(Regex("\\s+"), " ").trim().take(300).ifEmpty { Address.host(url) })
    }.distinctBy { it.url }.take(LIMIT).toList()

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun plain(s: String) = entity.replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
            else -> {
                val n = if (e[1] == 'x' || e[1] == 'X') e.drop(2).toInt(16) else e.drop(1).toInt()
                if (n in 1..0x10FFFF && n !in 0xD800..0xDFFF) String(Character.toChars(n)) else ""
            }
        }
    }

    /** Null when the file is far too big to be a bookmarks file. */
    fun load(input: InputStream): List<Page>? {
        val out = java.io.ByteArrayOutputStream()
        val part = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(part)
            if (n < 0) break
            out.write(part, 0, n)
            if (out.size() > MAX_BYTES) return null
        }
        return read(out.toByteArray().toString(Charsets.UTF_8).removePrefix("\uFEFF"))
    }
}

@Composable
fun BookmarkFileDialog(a: MainActivity, onClose: () -> Unit) {
    val scope = remember { MainScope() } // goes on while this small window closes
    var found by remember { mutableStateOf<List<Page>?>(null) }
    val list = found
    if (list != null) {
        val fresh = list.count { !Browser.store.isBookmarked(it.url) }
        NodeDialog(if (fresh == 0) "Nothing new" else "Add $fresh bookmark${if (fresh == 1) "" else "s"}?", onClose, if (fresh == 0) null else "Add", {
            onClose()
            val n = Browser.store.importBookmarks(list)
            Browser.snack = Snack("$n bookmark${if (n == 1) "" else "s"} added")
        }, if (fresh == 0) "Close" else "Cancel") {
            Text(
                if (fresh == 0) "All ${list.size} bookmarks in this file are already here."
                else if (fresh == list.size) "They are added to ${Profiles.current.name}. Your other bookmarks stay as they are."
                else "${list.size - fresh} more in this file are already here and stay as they are.",
                fontSize = 15.sp, lineHeight = 21.sp,
            )
        }
        return
    }
    NodeDialog("Bookmarks file", onClose) {
        Text("Move your bookmarks between your phone, your PC and other browsers.", fontSize = 15.sp, lineHeight = 21.sp)
        ChoiceRow("Open a bookmarks file", false, false) {
            a.pickFiles(arrayOf("text/html", "application/xhtml+xml", "application/octet-stream", "text/plain"), false) { uris ->
                val uri = uris.firstOrNull() ?: return@pickFiles
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { a.contentResolver.openInputStream(uri)!!.use(BookmarkFile::load) } }
                    val pages = r.getOrNull()
                    if (pages.isNullOrEmpty()) { onClose(); Browser.snack = Snack(if (r.isFailure) "This file could not be opened." else "There are no bookmarks in this file.") } else found = pages
                }
            }
        }
        if (Browser.store.bookmarks.isNotEmpty()) {
            ChoiceRow("Save as a file", false, false) { onClose(); a.saveFile(BookmarkFile.NAME) { uri -> writeBookmarks(a, scope, uri) } }
            ChoiceRow("Share as a file", false, false) { onClose(); shareBookmarks(a, scope) }
        }
    }
}

private fun writeBookmarks(a: MainActivity, scope: CoroutineScope, uri: Uri) {
    val pages = Browser.store.bookmarks.toList()
    scope.launch {
        val ok = withContext(Dispatchers.IO) { runCatching { a.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(BookmarkFile.write(pages).toByteArray()) } }.isSuccess }
        Browser.snack = Snack(if (ok) "${pages.size} bookmark${if (pages.size == 1) "" else "s"} saved" else "The file could not be saved there. Choose another folder.")
    }
}

private fun shareBookmarks(a: MainActivity, scope: CoroutineScope) {
    val pages = Browser.store.bookmarks.toList()
    scope.launch {
        runCatching {
            val file = withContext(Dispatchers.IO) { File(a.cacheDir, "shared").apply { mkdirs() }.resolve(BookmarkFile.NAME).apply { writeText(BookmarkFile.write(pages)) } }
            val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", file)
            val send = Intent(Intent.ACTION_SEND).setType("text/html").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(null, uri)
            AppLock.onErrand()
            a.startActivity(Intent.createChooser(send, null))
        }.onFailure { Browser.snack = Snack("The file could not be shared.") }
    }
}
