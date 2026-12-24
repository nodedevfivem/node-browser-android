package com.nodedev.browser

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/** NODE Shield, the built-in ad blocker. It runs inside the engine; this is the app's side of the line. */
object Shield {
    private const val ID = "shield@nodedevelopment"
    private const val CHANNEL = "node"
    var ext: WebExtension? = null; private set
    var ready by mutableStateOf(false); private set
    /** True once the phone has fetched the newest filters, instead of the ones inside the app. */
    var updated by mutableStateOf(false); private set
    private var port: WebExtension.Port? = null
    private var sent = 0
    var applied = 0; private set

    /** uBlock Origin does the same job. Running both would only cost speed, so NODE Shield steps aside. */
    val replaced get() = Addons.list.any { it.id == "uBlock0@raymondhill.net" && it.metaData.enabled }
    val on get() = Prefs.shield && !replaced

    fun start(rt: GeckoRuntime) {
        rt.webExtensionController.ensureBuiltIn("resource://android/assets/shield/", ID).accept({ e ->
            if (e == null) return@accept
            rt.webExtensionController.setAllowedInPrivateBrowsing(e, true).accept({ fresh -> begin(fresh ?: e) }, { begin(e) })
        }, { Log.e("NodeBrowser", "shield", it) })
    }

    private fun begin(e: WebExtension) {
        ext = e
        e.setMessageDelegate(object : WebExtension.MessageDelegate {
            override fun onConnect(p: WebExtension.Port) {
                note("connected")
                port = p
                p.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) { (message as? JSONObject)?.let(::hear) }
                    override fun onDisconnect(gone: WebExtension.Port) { note("disconnected, current ${port === gone}"); if (port === gone) { port = null; ready = false } }
                })
                push()
            }
        }, CHANNEL)
        Browser.tabs.forEach { t -> t.session?.let { attach(t, it) } }
    }

    /** Lets each page say which tab it is in. */
    fun attach(tab: Tab, session: GeckoSession) {
        val e = ext ?: return
        session.webExtensionController.setMessageDelegate(e, object : WebExtension.MessageDelegate {
            override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                val m = message as? JSONObject ?: return null
                if (m.optString("type") == "tab") { tab.engineId = m.optInt("tab", -1); tab.blocked = m.optInt("count") }
                return null
            }
        }, CHANNEL)
    }

    private fun note(s: String) { if (BuildConfig.DEBUG) Log.i("NodeBrowser", "SHIELD $s") }

    private fun hear(m: JSONObject) {
        note("heard $m")
        when (m.optString("type")) {
            "ready" -> { ready = true; updated = m.optString("source") == "updated"; push() }
            "count" -> Browser.tabs.firstOrNull { it.engineId == m.optInt("tab", -2) }?.blocked = m.optInt("count")
            "applied" -> { applied = m.optInt("id"); Browser.openGate(); if (applied >= waitFor) runWaiting() }
        }
    }

    fun push() {
        val p = port ?: return
        val m = JSONObject().put("type", "settings").put("id", ++sent).put("on", on).put("allow", JSONArray(Prefs.shieldOff.toList()))
        note("send $m")
        runCatching { p.postMessage(m) }.onFailure { note("not sent: $it") }
    }

    private var waiting: (() -> Unit)? = null
    private var waitFor = 0
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val giveUp = Runnable { runWaiting() }
    private fun runWaiting() { main.removeCallbacks(giveUp); waiting?.also { waiting = null }?.invoke() }

    /** Sends the settings, and goes on once NODE Shield says they are in use (or after a moment, if it is silent). */
    private fun pushThen(act: () -> Unit) {
        runWaiting()
        push()
        waitFor = if (port == null) sent + 1 else sent // when it is restarting, it gets the settings as soon as it is back
        waiting = act
        main.postDelayed(giveUp, if (ext == null) 0 else 8000)
    }

    fun offFor(url: String) = Address.site(url) in Prefs.shieldOff

    fun setFor(tab: Tab, active: Boolean) {
        Prefs.setShieldOff(Address.site(tab.url), !active)
        val session = tab.session
        pushThen {
            if (session != null && tab.session === session) { session.settings.setUseTrackingProtection(active); session.reload() }
        }
    }
}

class AddonAsk(val title: String, val lines: List<String>, val ok: String, val privateChoice: Boolean, val answer: (Boolean, Boolean) -> Unit)

class AddonPopup(val name: String, val session: GeckoSession)

/** Firefox extensions: installing, switching on and off, their buttons and their pop-up windows. */
object Addons {
    val list = mutableStateListOf<WebExtension>()
    val icons = mutableStateMapOf<String, Bitmap>()
    private val buttons = mutableStateMapOf<String, WebExtension.Action>()
    private val tabButtons = mutableStateMapOf<Pair<Long, String>, WebExtension.Action>()
    var ask by mutableStateOf<AddonAsk?>(null); private set
    var popup by mutableStateOf<AddonPopup?>(null); private set
    var installing by mutableStateOf<String?>(null); private set

    private lateinit var rt: GeckoRuntime
    private val control get() = rt.webExtensionController

    class Pick(val slug: String, val id: String, val name: String, val about: String)

    val picks = listOf(
        Pick("ublock-origin", "uBlock0@raymondhill.net", "uBlock Origin", "The strongest ad blocker, with every setting"),
        Pick("darkreader", "addon@darkreader.org", "Dark Reader", "Turns bright websites dark"),
        Pick("sponsorblock", "sponsorBlocker@ajay.app", "SponsorBlock", "Skips sponsor parts in YouTube videos"),
        Pick("bitwarden-password-manager", "{446900e4-71c2-419f-a6a7-df9c091e268b}", "Bitwarden", "Password manager"),
        Pick("violentmonkey", "{aecec67f-0d10-4fa7-b7c7-609a2db280cf}", "Violentmonkey", "Runs small scripts that change websites"),
    )

    fun start(runtime: GeckoRuntime) {
        rt = runtime
        control.setPromptDelegate(Questions)
        control.setAddonManagerDelegate(object : WebExtensionController.AddonManagerDelegate {
            override fun onInstalled(extension: WebExtension) { refresh() }
            override fun onUninstalled(extension: WebExtension) { refresh() }
            override fun onEnabled(extension: WebExtension) { refresh() }
            override fun onDisabled(extension: WebExtension) { refresh() }
            override fun onReady(extension: WebExtension) { refresh() }
        })
        control.setExtensionProcessDelegate(object : WebExtensionController.ExtensionProcessDelegate {
            // The engine stops restarting extensions after repeated crashes. Try again once things are calm.
            override fun onDisabledProcessSpawning() { Browser.later(5000) { control.enableExtensionProcessSpawning() } }
        })
        Shield.start(runtime)
        refresh()
        Browser.later(40_000) { updateAll() }
    }

    fun refresh() {
        control.list().accept({ all ->
            val was = Shield.on
            list.clear()
            list += all.orEmpty().filter { !it.isBuiltIn && it.id != Shield.ext?.id }.sortedBy { it.metaData.name?.lowercase() }
            val live = list.filter { it.metaData.enabled }.map { it.id }.toSet()
            buttons.keys.toList().filter { it !in live }.forEach(buttons::remove)
            tabButtons.keys.toList().filter { it.second !in live }.forEach(tabButtons::remove)
            list.forEach { e ->
                hook(e)
                if (e.id !in icons) e.metaData.icon.getBitmap(96).accept({ b -> if (b != null) icons[e.id] = b }, {})
            }
            if (was != Shield.on) Shield.push()
        }, { Log.w("NodeBrowser", "extensions", it) })
    }

    private fun updateAll() {
        val now = System.currentTimeMillis()
        if (now - Prefs.addonsChecked < 24 * 3_600_000L || list.isEmpty()) return
        Prefs.saveAddonsChecked(now)
        list.toList().forEach { control.update(it).accept({ fresh -> if (fresh != null) refresh() }, {}) }
    }

    private fun hook(e: WebExtension) {
        e.setActionDelegate(object : WebExtension.ActionDelegate {
            override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) { buttons[extension.id] = action }
            override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action) = openPopup(extension)
            override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action) = openPopup(extension)
        })
        e.setTabDelegate(object : WebExtension.TabDelegate {
            override fun onNewTab(source: WebExtension, details: WebExtension.CreateTabDetails): GeckoResult<GeckoSession>? {
                closePopup()
                return GeckoResult.fromValue(Browser.sessionForNewTab(details.url ?: "about:blank", null, false, details.active != false))
            }
            override fun onOpenOptionsPage(source: WebExtension) = options(source)
        })
        Browser.tabs.forEach { t -> t.session?.let { hook(e, t, it) } }
    }

    private fun hook(e: WebExtension, tab: Tab, session: GeckoSession) {
        val c = session.webExtensionController
        c.setActionDelegate(e, object : WebExtension.ActionDelegate {
            override fun onBrowserAction(extension: WebExtension, s: GeckoSession?, action: WebExtension.Action) { tabButtons[tab.id to extension.id] = action }
            override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action) = openPopup(extension)
            override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action) = openPopup(extension)
        })
        c.setTabDelegate(e, object : WebExtension.SessionTabDelegate {
            override fun onCloseTab(source: WebExtension?, s: GeckoSession): GeckoResult<AllowOrDeny> { Browser.close(tab); return GeckoResult.allow() }
            override fun onUpdateTab(extension: WebExtension, s: GeckoSession, details: WebExtension.UpdateTabDetails): GeckoResult<AllowOrDeny> {
                if (details.active == true) { closePopup(); Browser.select(tab) }
                return GeckoResult.allow()
            }
        })
    }

    /** Called for every page the browser opens. */
    fun attach(tab: Tab, session: GeckoSession) {
        Shield.attach(tab, session)
        list.forEach { if (it.metaData.enabled) hook(it, tab, session) }
    }

    fun forgetTab(tab: Tab) { tabButtons.keys.toList().filter { it.first == tab.id }.forEach(tabButtons::remove) }

    fun activeTab(session: GeckoSession, active: Boolean) { if (::rt.isInitialized) runCatching { control.setTabActive(session, active) } }

    fun button(e: WebExtension, tab: Tab?): WebExtension.Action? {
        val default = buttons[e.id]
        val own = tab?.let { tabButtons[it.id to e.id] } ?: return default
        return if (default != null) own.withDefault(default) else own
    }

    fun press(e: WebExtension, tab: Tab?) {
        val b = button(e, tab)
        if (b == null || b.enabled == false) { if (e.metaData.optionsPageUrl != null) options(e) else Browser.snack = Snack("${e.metaData.name} works by itself. It has no button here.") }
        else b.click()
    }

    private fun openPopup(e: WebExtension): GeckoResult<GeckoSession>? {
        closePopup()
        val s = GeckoSession(GeckoSessionSettings.Builder().build())
        s.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCloseRequest(session: GeckoSession) = closePopup()
            override fun onCrash(session: GeckoSession) = closePopup()
            override fun onKill(session: GeckoSession) = closePopup()
        }
        s.open(rt)
        popup = AddonPopup(e.metaData.name ?: "Extension", s)
        return GeckoResult.fromValue(s)
    }

    fun closePopup() {
        val p = popup ?: return
        popup = null
        Browser.later(300) { runCatching { p.session.close() } }
    }

    fun options(e: WebExtension) {
        val url = e.metaData.optionsPageUrl ?: return
        Browser.host?.screen = Screen.None
        Browser.newTab(url)
    }

    // ---------- installing ----------

    fun install(pick: Pick) = install("https://addons.mozilla.org/android/downloads/latest/${pick.slug}/latest.xpi", pick.name)

    fun install(url: String, name: String) {
        if (installing != null) return
        installing = name
        control.install(url, WebExtensionController.INSTALLATION_METHOD_MANAGER).accept({ e ->
            installing = null
            refresh()
            if (e != null) Browser.snack = Snack("${e.metaData.name} is ready", "Open list") { Browser.host?.screen = Screen.Extensions }
        }, { error ->
            installing = null
            val code = (error as? WebExtension.InstallException)?.code
            Log.w("NodeBrowser", "install $code", error)
            Browser.snack = when (code) {
                WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED -> null
                WebExtension.InstallException.ErrorCodes.ERROR_NETWORK_FAILURE -> Snack("$name could not be downloaded. Check your connection.", "Retry") { install(url, name) }
                WebExtension.InstallException.ErrorCodes.ERROR_INCOMPATIBLE -> Snack("$name does not work on phones.")
                WebExtension.InstallException.ErrorCodes.ERROR_BLOCKLISTED, WebExtension.InstallException.ErrorCodes.ERROR_SOFT_BLOCKED -> Snack("$name was blocked by Mozilla because it is not safe.")
                else -> Snack("$name could not be installed.")
            }
        })
    }

    fun setOn(e: WebExtension, on: Boolean) {
        val r = if (on) control.enable(e, WebExtensionController.EnableSource.USER) else control.disable(e, WebExtensionController.EnableSource.USER)
        r.accept({ refresh() }, { Browser.snack = Snack("That did not work. Try again.") })
    }

    fun setPrivate(e: WebExtension, on: Boolean) = control.setAllowedInPrivateBrowsing(e, on).accept({ refresh() }, {})

    fun remove(e: WebExtension) = control.uninstall(e).accept({ icons.remove(e.id); refresh() }, { Browser.snack = Snack("It could not be removed.") })

    private object Questions : WebExtensionController.PromptDelegate {
        override fun onInstallPromptRequest(extension: WebExtension, permissions: Array<out String>, origins: Array<out String>, dataCollectionPermissions: Array<out String>): GeckoResult<WebExtension.PermissionPromptResponse>? {
            val r = GeckoResult<WebExtension.PermissionPromptResponse>()
            show(AddonAsk("Add ${extension.metaData.name}?", explain(permissions, origins, dataCollectionPermissions), "Add", true) { yes, private ->
                r.complete(WebExtension.PermissionPromptResponse(yes, private && yes, false))
            })
            return r
        }

        override fun onUpdatePrompt(extension: WebExtension, newPermissions: Array<out String>, newOrigins: Array<out String>, newDataCollectionPermissions: Array<out String>) =
            allow("${extension.metaData.name} has an update that needs more access", explain(newPermissions, newOrigins, newDataCollectionPermissions))

        override fun onOptionalPrompt(extension: WebExtension, permissions: Array<out String>, origins: Array<out String>, dataCollectionPermissions: Array<out String>) =
            allow("Give ${extension.metaData.name} more access?", explain(permissions, origins, dataCollectionPermissions))

        private fun allow(title: String, lines: List<String>): GeckoResult<AllowOrDeny> {
            val r = GeckoResult<AllowOrDeny>()
            show(AddonAsk(title, lines, "Allow", false) { yes, _ -> r.complete(if (yes) AllowOrDeny.ALLOW else AllowOrDeny.DENY) })
            return r
        }
    }

    private val waiting = ArrayDeque<AddonAsk>()
    private fun show(a: AddonAsk) { if (ask == null) ask = a else waiting += a }
    fun answer(yes: Boolean, private: Boolean) {
        val a = ask ?: return
        ask = waiting.removeFirstOrNull()
        a.answer(yes, private)
    }

    private val words = mapOf(
        "tabs" to "See your open tabs", "history" to "See your browsing history", "bookmarks" to "Read and change bookmarks",
        "downloads" to "Download files and see your downloads", "cookies" to "Read and change cookies", "notifications" to "Show notifications",
        "clipboardRead" to "Read what you copied", "clipboardWrite" to "Put text on your clipboard", "geolocation" to "Know your location",
        "privacy" to "Read and change privacy settings", "proxy" to "Control how the browser connects", "management" to "See and control your other extensions",
        "nativeMessaging" to "Exchange messages with other apps", "webNavigation" to "See which pages you open", "browsingData" to "Clear your browsing data",
        "declarativeNetRequest" to "Block content on any page", "userScripts" to "Run scripts that are not made by its developer", "unlimitedStorage" to "Store unlimited data on this phone",
        "sessions" to "See recently closed tabs", "find" to "Read the text of your open tabs", "topSites" to "See your most visited sites",
    )

    private fun explain(permissions: Array<out String>, origins: Array<out String>, data: Array<out String>): List<String> = buildList {
        val every = origins.any { it == "<all_urls>" || it.startsWith("*://*/") || it.startsWith("http://*/") || it.startsWith("https://*/") } || "<all_urls>" in permissions
        if (every) add("Read and change what you see on every website")
        else if (origins.isNotEmpty()) {
            val hosts = origins.map { it.substringAfter("://").substringBefore('/').removePrefix("*.") }.distinct()
            add("Read and change what you see on " + hosts.take(4).joinToString(", ") + if (hosts.size > 4) " and ${hosts.size - 4} more" else "")
        }
        permissions.mapNotNullTo(this) { words[it] }
        val collected = data.filter { it != "none" }
        if (collected.isNotEmpty()) add("Its developer collects: " + collected.joinToString(", ") { it.replace(Regex("([A-Z])"), " $1").lowercase().removeSuffix(" info") })
        if (isEmpty()) add("It does not need any special access.")
    }
}
