package com.nodedev.browser

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

/** One person or purpose: its own logins, bookmarks, history, notes, workspaces, quick links and tabs. */
/** [locked]: opens with the phone's own lock. [code]: opens with a passcode, stored sealed (see [Passcode]). With both, either one opens it. */
data class Profile(val id: String, val name: String, val color: Int, val locked: Boolean, val code: String? = null) {
    val guarded get() = locked || code != null
    val isMain get() = id == Profiles.MAIN
    /** Keeps this profile's cookies apart inside the engine. The first profile uses the normal cookie jar. */
    val engineContext get() = if (isMain) null else id
    val database get() = if (isMain) "node.db" else "node-$id.db"
    val tabsFile get() = if (isMain) "tabs.json" else "tabs-$id.json"
    val linksKey get() = if (isMain) "quickLinks" else "quickLinks-$id"
    val tint get() = Profiles.colors[color.mod(Profiles.colors.size)]
}

object Profiles {
    const val MAIN = "main"
    const val LIMIT = 8
    val colors = listOf(Color(0xFF39AFFF), Color(0xFFB27BFF), Color(0xFFFA6B83), Color(0xFF42DDA5), Color(0xFFFFB454), Color(0xFFA9C2E0))

    private lateinit var sp: SharedPreferences
    val list = mutableStateListOf<Profile>()
    var current by mutableStateOf(Profile(MAIN, "Main", 0, false)); private set

    fun load(prefs: SharedPreferences) {
        sp = prefs
        val saved = runCatching {
            val a = JSONArray(sp.getString("profiles", "[]"))
            (0 until a.length()).map { i -> a.getJSONObject(i).let { Profile(it.getString("id"), it.getString("name"), it.optInt("color"), it.optBoolean("locked"), it.optString("code").ifEmpty { null }) } }
        }.getOrDefault(emptyList())
        list += if (saved.any { it.isMain }) saved else listOf(current) + saved
        current = list.firstOrNull { it.id == sp.getString("profile", MAIN) } ?: list.first { it.isMain }
    }

    private fun save() {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color).put("locked", it.locked).apply { if (it.code != null) put("code", it.code) }) }
        sp.edit().putString("profiles", a.toString()).putString("profile", current.id).apply()
    }

    fun add(name: String, color: Int, locked: Boolean, code: String? = null): Profile {
        val p = Profile("p" + System.currentTimeMillis().toString(36), name, color, locked, code)
        list += p
        save()
        return p
    }

    fun change(p: Profile) {
        val i = list.indexOfFirst { it.id == p.id }
        if (i < 0) return
        list[i] = p
        if (current.id == p.id) current = p
        save()
    }

    fun forget(p: Profile) { list.removeAll { it.id == p.id }; sp.edit().remove(p.linksKey).apply(); clearTries(p); save() }

    // ---------- wrong passcodes ----------

    fun countTry(p: Profile) {
        val n = sp.getInt("tries-${p.id}", 0) + 1
        // commit, not apply: this must be on the phone before the passcode is checked
        sp.edit().putInt("tries-${p.id}", n).putLong("wait-${p.id}", System.currentTimeMillis() + Passcode.pause(n) * 1000L).commit()
    }

    fun clearTries(p: Profile) { sp.edit().remove("tries-${p.id}").remove("wait-${p.id}").apply() }

    /** Seconds until the next try. Never longer than the pause itself, even if the phone's clock was changed. */
    fun waitFor(p: Profile): Int {
        val left = sp.getLong("wait-${p.id}", 0) - System.currentTimeMillis()
        return if (left <= 0) 0 else minOf(((left + 999) / 1000).toInt(), Passcode.pause(sp.getInt("tries-${p.id}", 0)))
    }

    /** Only [Browser.switchProfile] calls this: it moves the tabs and the data at the same time. */
    fun use(p: Profile) { current = p; save() }
}
