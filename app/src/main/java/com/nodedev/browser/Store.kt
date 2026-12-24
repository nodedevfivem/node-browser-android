package com.nodedev.browser

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

data class Page(val url: String, val title: String, val time: Long = 0)

/** Settings, saved on this phone only. */
object Prefs {
    private lateinit var sp: SharedPreferences

    var lockApp by mutableStateOf(false); private set
    var lockPrivate by mutableStateOf(false); private set
    /** Seconds away before the lock returns. */
    var lockDelay by mutableIntStateOf(0); private set

    var theme by mutableStateOf("node"); private set
    var engine by mutableStateOf("google"); private set
    var introSound by mutableStateOf(true); private set
    var restoreTabs by mutableStateOf(true); private set
    var strictTracking by mutableStateOf(true); private set
    var darkSites by mutableStateOf(false); private set
    var shield by mutableStateOf(true); private set
    var shieldOff by mutableStateOf(emptySet<String>()); private set
    var backgroundPlay by mutableStateOf(true); private set
    var floatingVideo by mutableStateOf(true); private set
    val addonsChecked get() = sp.getLong("addonsChecked", 0)
    val quickLinks = mutableStateListOf<Page>()

    fun load(c: Context) {
        if (::sp.isInitialized) return
        sp = c.getSharedPreferences("node", Context.MODE_PRIVATE)
        Profiles.load(sp)
        lockApp = sp.getBoolean("lockApp", false)
        lockPrivate = sp.getBoolean("lockPrivate", false)
        lockDelay = sp.getInt("lockDelay", 0)
        theme = sp.getString("theme", "node")!!
        engine = sp.getString("engine", "google")!!
        introSound = sp.getBoolean("introSound", true)
        restoreTabs = sp.getBoolean("restoreTabs", true)
        strictTracking = sp.getBoolean("strictTracking", true)
        darkSites = sp.getBoolean("darkSites", false)
        shield = sp.getBoolean("shield", true)
        shieldOff = sp.getStringSet("shieldOff", emptySet())!!.toSet()
        backgroundPlay = sp.getBoolean("backgroundPlay", true)
        floatingVideo = sp.getBoolean("floatingVideo", true)
        loadLinks()
    }

    /** Quick links belong to the profile in use. */
    fun loadLinks() {
        val saved = sp.getString(Profiles.current.linksKey, null)
        quickLinks.clear()
        quickLinks += if (saved == null) listOf(
            Page("https://www.google.com/", "Google"),
            Page("https://www.youtube.com/", "YouTube"),
            Page("https://github.com/", "GitHub"),
            Page("https://discord.com/app", "Discord"),
            Page("https://chatgpt.com/", "ChatGPT"),
        ) else runCatching {
            val a = JSONArray(saved)
            (0 until a.length()).map { a.getJSONObject(it).let { o -> Page(o.getString("u"), o.getString("t")) } }
        }.getOrDefault(emptyList())
    }

    fun chooseTheme(v: String) { theme = v; sp.edit().putString("theme", v).apply() }
    fun chooseEngine(v: String) { engine = v; sp.edit().putString("engine", v).apply() }
    fun useIntroSound(v: Boolean) { introSound = v; sp.edit().putBoolean("introSound", v).apply() }
    fun useRestoreTabs(v: Boolean) { restoreTabs = v; sp.edit().putBoolean("restoreTabs", v).apply() }
    fun useStrictTracking(v: Boolean) { strictTracking = v; sp.edit().putBoolean("strictTracking", v).apply(); Browser.applyEngineSettings() }
    fun useDarkSites(v: Boolean) { darkSites = v; sp.edit().putBoolean("darkSites", v).apply(); Browser.applyEngineSettings() }

    fun useLockApp(v: Boolean) { lockApp = v; sp.edit().putBoolean("lockApp", v).apply() }
    fun useLockPrivate(v: Boolean) { lockPrivate = v; sp.edit().putBoolean("lockPrivate", v).apply() }
    fun useLockDelay(v: Int) { lockDelay = v; sp.edit().putInt("lockDelay", v).apply() }
    fun useShield(v: Boolean) { shield = v; sp.edit().putBoolean("shield", v).apply(); Shield.push() }
    fun setShieldOff(host: String, off: Boolean) { shieldOff = if (off) shieldOff + host else shieldOff - host; sp.edit().putStringSet("shieldOff", shieldOff).apply() }
    fun useBackgroundPlay(v: Boolean) { backgroundPlay = v; sp.edit().putBoolean("backgroundPlay", v).apply() }
    fun useFloatingVideo(v: Boolean) { floatingVideo = v; sp.edit().putBoolean("floatingVideo", v).apply(); Browser.host?.updateFloating() }
    fun saveAddonsChecked(time: Long) { sp.edit().putLong("addonsChecked", time).apply() }

    fun addQuickLink(p: Page) { quickLinks += p; saveLinks() }
    fun replaceQuickLink(i: Int, p: Page) { if (i in quickLinks.indices) { quickLinks[i] = p; saveLinks() } }
    fun removeQuickLink(i: Int) { if (i in quickLinks.indices) { quickLinks.removeAt(i); saveLinks() } }
    private fun saveLinks() {
        val a = JSONArray()
        quickLinks.forEach { a.put(JSONObject().put("u", it.url).put("t", it.title)) }
        sp.edit().putString(Profiles.current.linksKey, a.toString()).apply()
    }
}

/** Bookmarks, history and the download list. Private tabs never write here. */
class Store(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 2) {
    /** Every write goes through one thread, in order. */
    val io = Executors.newSingleThreadExecutor()
    val bookmarks = mutableStateListOf<Page>()
    val notes = mutableStateListOf<Note>()
    val workspaces = mutableStateListOf<Workspace>()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE history(url TEXT PRIMARY KEY, title TEXT NOT NULL, visits INTEGER NOT NULL, time INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX history_time ON history(time)")
        db.execSQL("CREATE TABLE bookmarks(url TEXT PRIMARY KEY, title TEXT NOT NULL, time INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE downloads(id INTEGER PRIMARY KEY, url TEXT NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL, size INTEGER NOT NULL, state TEXT NOT NULL, file TEXT, time INTEGER NOT NULL)")
        addNotesAndWorkspaces(db)
    }

    private fun addNotesAndWorkspaces(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE notes(id INTEGER PRIMARY KEY, title TEXT NOT NULL, body TEXT NOT NULL, pinned INTEGER NOT NULL, time INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE workspaces(id INTEGER PRIMARY KEY, name TEXT NOT NULL, pages TEXT NOT NULL, selected INTEGER NOT NULL, time INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { if (oldVersion < 2) addNotesAndWorkspaces(db) }

    /** Finishes the writes that are waiting, then lets go of the file. */
    fun shutDown(after: () -> Unit = {}) { io.execute { runCatching { close() }; after() }; io.shutdown() }

    fun loadAll() {
        loadBookmarks()
        notes += query("SELECT id,title,body,pinned,time FROM notes ORDER BY pinned DESC, time DESC", emptyArray()) { c -> Note(c.getLong(0), c.getString(1), c.getString(2), c.getInt(3) == 1, c.getLong(4)) }
        workspaces += query("SELECT id,name,pages,selected,time FROM workspaces ORDER BY time DESC", emptyArray()) { c ->
            Workspace(c.getLong(0), c.getString(1), readPages(c.getString(2)), c.getInt(3), c.getLong(4))
        }.filter { it.pages.isNotEmpty() }
    }

    private fun readPages(json: String) = runCatching {
        val a = JSONArray(json)
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Page(o.getString("u"), o.optString("t")) } }.filter { Address.isWeb(it.url) }
    }.getOrDefault(emptyList())

    fun saveNote(n: Note) {
        notes.removeAll { it.id == n.id }
        notes += n
        notes.sortWith(compareByDescending<Note> { it.pinned }.thenByDescending { it.time })
        write { it.insertWithOnConflict("notes", null, values("id" to n.id, "title" to n.title, "body" to n.body, "pinned" to (if (n.pinned) 1L else 0L), "time" to n.time), SQLiteDatabase.CONFLICT_REPLACE) }
    }

    fun removeNote(id: Long) { notes.removeAll { it.id == id }; write { it.delete("notes", "id=?", arrayOf(id.toString())) } }

    fun saveWorkspace(w: Workspace) {
        val at = workspaces.indexOfFirst { it.id == w.id }
        if (at >= 0) workspaces[at] = w else { workspaces += w; workspaces.sortByDescending { it.time } }
        val a = JSONArray()
        w.pages.forEach { a.put(JSONObject().put("u", it.url).put("t", it.title)) }
        write { it.insertWithOnConflict("workspaces", null, values("id" to w.id, "name" to w.name, "pages" to a.toString(), "selected" to w.selected.toLong(), "time" to w.time), SQLiteDatabase.CONFLICT_REPLACE) }
    }

    fun removeWorkspace(id: Long) { workspaces.removeAll { it.id == id }; write { it.delete("workspaces", "id=?", arrayOf(id.toString())) } }

    private fun write(block: (SQLiteDatabase) -> Unit) {
        // Refused only when this profile was just left, and then there is nothing left to say.
        runCatching { io.execute { runCatching { block(writableDatabase) }.onFailure { android.util.Log.e("NodeBrowser", "store", it) } } }
    }

    fun loadBookmarks() {
        bookmarks.clear()
        bookmarks += query("SELECT url,title,time FROM bookmarks ORDER BY time DESC", emptyArray(), ::page)
    }

    private fun page(c: Cursor) = Page(c.getString(0), c.getString(1), c.getLong(2))

    private fun <R> query(sql: String, args: Array<String>, row: (Cursor) -> R): List<R> = runCatching {
        readableDatabase.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }
    }.getOrDefault(emptyList())

    fun isBookmarked(url: String) = bookmarks.any { it.url == url }

    fun addBookmark(url: String, title: String) {
        val p = Page(url, title.ifBlank { Address.host(url) }, System.currentTimeMillis())
        bookmarks.removeAll { it.url == url }
        bookmarks.add(0, p)
        write { it.insertWithOnConflict("bookmarks", null, values("url" to p.url, "title" to p.title, "time" to p.time), SQLiteDatabase.CONFLICT_REPLACE) }
    }

    /** Adds the pages that are not here yet, in the file's own order. Returns how many. */
    fun importBookmarks(pages: List<Page>): Int {
        val have = bookmarks.mapTo(HashSet()) { it.url }
        val now = System.currentTimeMillis()
        val fresh = pages.filter { have.add(it.url) }.mapIndexed { i, p -> Page(p.url, p.title, now - i) }
        bookmarks.addAll(0, fresh)
        write { db ->
            db.beginTransaction()
            try {
                fresh.forEach { db.insertWithOnConflict("bookmarks", null, values("url" to it.url, "title" to it.title, "time" to it.time), SQLiteDatabase.CONFLICT_IGNORE) }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        return fresh.size
    }

    fun removeBookmark(url: String) {
        bookmarks.removeAll { it.url == url }
        write { it.delete("bookmarks", "url=?", arrayOf(url)) }
    }

    fun visited(url: String, title: String) = write {
        val now = System.currentTimeMillis()
        val changed = it.compileStatement("UPDATE history SET visits=visits+1, time=?, title=CASE WHEN ?='' THEN title ELSE ? END WHERE url=?").run {
            bindLong(1, now); bindString(2, title); bindString(3, title); bindString(4, url); executeUpdateDelete()
        }
        if (changed == 0) it.insert("history", null, values("url" to url, "title" to title, "visits" to 1L, "time" to now))
    }

    fun titled(url: String, title: String) = write { it.update("history", values("title" to title), "url=?", arrayOf(url)) }

    fun history(filter: String): List<Page> = query(
        "SELECT url,title,time FROM history WHERE url LIKE ? ESCAPE '\\' OR title LIKE ? ESCAPE '\\' ORDER BY time DESC LIMIT 600",
        arrayOf(like(filter), like(filter)), ::page,
    )

    fun suggest(text: String): List<Page> = query(
        "SELECT url,title,time FROM history WHERE url LIKE ? ESCAPE '\\' OR title LIKE ? ESCAPE '\\' ORDER BY visits DESC, time DESC LIMIT 6",
        arrayOf(like(text), like(text)), ::page,
    )

    fun forget(url: String) = write { it.delete("history", "url=?", arrayOf(url)) }
    fun clearHistory() = write { it.delete("history", null, null) }

    fun saveDownload(d: DownloadItem) {
        val v = values("id" to d.id, "url" to d.url, "name" to d.name, "mime" to d.mime, "size" to d.received, "state" to d.state.name, "file" to d.file, "time" to d.time)
        write { it.insertWithOnConflict("downloads", null, v, SQLiteDatabase.CONFLICT_REPLACE) }
    }

    fun removeDownload(id: Long) = write { it.delete("downloads", "id=?", arrayOf(id.toString())) }

    fun loadDownloads(): List<DownloadItem> = query("SELECT id,url,name,mime,size,state,file,time FROM downloads ORDER BY time DESC LIMIT 300", emptyArray()) { c ->
        DownloadItem(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(7), false).apply {
            received = c.getLong(4); total = received; file = c.getString(6)
            state = runCatching { DownloadState.valueOf(c.getString(5)) }.getOrDefault(DownloadState.Failed)
        }
    }

    private fun like(s: String) = "%" + s.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    private fun values(vararg p: Pair<String, Any?>) = ContentValues().apply {
        p.forEach { (k, v) -> when (v) { null -> putNull(k); is Long -> put(k, v); else -> put(k, v.toString()) } }
    }
}
