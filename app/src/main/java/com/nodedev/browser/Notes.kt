package com.nodedev.browser

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

data class Note(val id: Long, val title: String, val body: String, val pinned: Boolean, val time: Long) {
    val label get() = title.ifBlank { body.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(80) ?: "Empty note" }
}

data class Workspace(val id: Long, val name: String, val pages: List<Page>, val selected: Int, val time: Long)

/** The note being written. Every change is saved by itself, half a second after you stop typing. */
object Notes {
    const val MAX = 150_000
    private val main = Handler(Looper.getMainLooper())
    private val saver = Runnable { flush() }

    var open by mutableStateOf<Note?>(null); private set
    private var dirty = false

    fun edit(note: Note) { flush(); open = note }

    fun create(title: String = "", body: String = ""): Note {
        flush()
        val n = Note(Browser.nextId(), title, body, false, System.currentTimeMillis())
        open = n
        if (title.isNotBlank() || body.isNotBlank()) { dirty = true; flush() }
        return n
    }

    fun type(title: String, body: String) {
        val n = open ?: return
        val t = title.take(160).replace('\n', ' ')
        val b = body.take(MAX)
        if (t == n.title && b == n.body) return
        open = n.copy(title = t, body = b, time = System.currentTimeMillis())
        dirty = true
        main.removeCallbacks(saver)
        main.postDelayed(saver, 500)
    }

    fun flush() {
        main.removeCallbacks(saver)
        val n = open ?: return
        if (!dirty) return
        dirty = false
        // A note that was emptied completely is not worth keeping.
        if (n.title.isBlank() && n.body.isBlank()) Browser.store.removeNote(n.id) else Browser.store.saveNote(n)
    }

    fun close() { flush(); open = null }

    fun delete(n: Note) {
        main.removeCallbacks(saver)
        if (open?.id == n.id) { dirty = false; open = null }
        Browser.store.removeNote(n.id)
        val home = Browser.store
        Browser.snack = Snack("Note deleted", "Undo") { if (home === Browser.store) home.saveNote(n) }
    }

    /** Puts the page you are reading on top of a note, or starts a new one. */
    fun addPage(url: String, title: String, to: Note?) {
        val line = if (title.isBlank()) url else "$title\n$url"
        val old = to?.let { t -> open?.takeIf { it.id == t.id } ?: t }
        val n = if (old == null) Note(Browser.nextId(), title.take(160), url, false, System.currentTimeMillis())
        else old.copy(body = (old.body.trimEnd() + "\n\n" + line).trim().take(MAX), time = System.currentTimeMillis())
        if (open?.id == n.id) open = n
        Browser.store.saveNote(n)
        Browser.snack = Snack(if (old == null) "Saved to a new note" else "Added to ${old.label.take(30)}", "Open") { edit(n); Browser.host?.screen = Screen.Notes }
    }

    private val link = Regex("""(?<![\w@])(?:https?://|www\.)[^\s<>"'\[\]{}]+""", RegexOption.IGNORE_CASE)

    fun links(text: String): List<String> = link.findAll(text).map { it.value.trimEnd('.', ',', ';', ':', '!', '?', ')') }
        .map { if (it.startsWith("www.", true)) "https://$it" else it }.filter { Address.toUrl(it) != null }.distinct().take(12).toList()
}
