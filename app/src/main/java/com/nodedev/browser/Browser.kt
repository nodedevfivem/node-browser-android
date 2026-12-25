package com.nodedev.browser

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class Tab(val id: Long, val isPrivate: Boolean, url: String, title: String = "") {
    var url by mutableStateOf(url)
    var title by mutableStateOf(title)
    var progress by mutableIntStateOf(0)
    var loading by mutableStateOf(false)
    var canBack by mutableStateOf(false)
    var canForward by mutableStateOf(false)
    var secure by mutableStateOf(false)
    var desktop by mutableStateOf(false)
    var fullScreen by mutableStateOf(false)
    var thumb by mutableStateOf<Bitmap?>(null)
    /** The live page. Null while the tab is on the start page or has not been opened yet. */
    var session by mutableStateOf<GeckoSession?>(null)

    var savedState: String? = null
    var liveState: GeckoSession.SessionState? = null
    var parentId: Long = 0
    var httpFallback: String? = null
    var lastCrash = 0L
    var lastUsed = 0L
    var playing by mutableStateOf(false)
    /** The engine's own number for this tab, and how much NODE Shield blocked on the page. */
    var engineId = -1
    var blocked by mutableIntStateOf(0)
    var videoWidth = 0L
    var videoHeight = 0L

    val isHome get() = url == Address.HOME
    val label get() = if (isHome) "Start page" else title.ifBlank { Address.shown(url) }
}

class ContextTarget(val link: String?, val image: String?, val media: String?, val title: String?)

class Snack(val text: String, val action: String? = null, val onAction: () -> Unit = {})

/** All open tabs and the engine behind them. Lives as long as the app's process. Main thread only. */
object Browser {
    lateinit var app: Context; private set
    private val storeNow = mutableStateOf<Store?>(null)
    /** The data of the profile in use. */
    val store: Store get() = storeNow.value!!
    internal var runtime: GeckoRuntime? = null
    private val main = Handler(Looper.getMainLooper())

    val tabs = mutableStateListOf<Tab>()
    var current by mutableStateOf<Tab?>(null); private set
    var context by mutableStateOf<ContextTarget?>(null)
    var snack by mutableStateOf<Snack?>(null)
    val prompts = mutableStateListOf<PagePrompt>()

    /** The visible window, or null while the app is closed. */
    var host: MainActivity? = null

    private val ids = AtomicLong(System.currentTimeMillis())
    fun nextId() = ids.incrementAndGet()

    fun start(context: Context) {
        if (runtime != null) return
        app = context.applicationContext
        Prefs.load(app)
        storeNow.value = Store(app, Profiles.current.database).also { it.loadAll() }
        Downloads.load()
        AppLock.coldStart()
        val blocking = ContentBlocking.Settings.Builder()
            .enhancedTrackingProtectionLevel(trackingLevel())
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .build()
        runtime = GeckoRuntime.create(
            app,
            GeckoRuntimeSettings.Builder()
                .aboutConfigEnabled(false)
                .extensionsProcessEnabled(true)
                .extensionsWebAPIEnabled(true)
                .contentBlocking(blocking)
                .preferredColorScheme(colorScheme())
                .build(),
        )
        if (!Prefs.shield) gateOpen = true else main.postDelayed(::openGate, 2500)
        Addons.start(runtime!!)
        restore()
    }

    fun later(ms: Long, block: () -> Unit) { main.postDelayed(block, ms) }

    // The very first page waits until NODE Shield is awake, at most 2.5 seconds, while the intro plays.
    private var gateOpen = false
    private val atGate = LinkedHashSet<Tab>()

    fun openGate() {
        if (gateOpen) return
        gateOpen = true
        atGate.toList().forEach { if (it in tabs && it.session == null && !it.isHome) openSession(it) }
        atGate.clear()
    }

    private fun trackingLevel() =
        if (Prefs.strictTracking) ContentBlocking.EtpLevel.STRICT else ContentBlocking.EtpLevel.DEFAULT

    private fun colorScheme() =
        if (Prefs.darkSites) GeckoRuntimeSettings.COLOR_SCHEME_DARK else GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM

    fun applyEngineSettings() {
        val s = runtime?.settings ?: return
        s.contentBlocking.setEnhancedTrackingProtectionLevel(trackingLevel())
        s.setPreferredColorScheme(colorScheme())
    }

    // ---------- tabs ----------

    fun newTab(url: String = Address.HOME, isPrivate: Boolean = false, select: Boolean = true, parent: Tab? = null): Tab {
        val tab = Tab(nextId(), isPrivate, url)
        tab.parentId = parent?.id ?: 0
        val at = parent?.let { tabs.indexOf(it) } ?: -1
        if (at >= 0) tabs.add(at + 1, tab) else tabs.add(tab)
        if (select) select(tab) else if (!tab.isHome) openSession(tab)
        saveSoon()
        return tab
    }

    fun select(tab: Tab) {
        val old = current
        if (old !== tab) {
            old?.session?.let { if (old.fullScreen) it.exitFullScreen() }
            old?.session?.let { if (MediaHub.tab !== old || !old.playing) it.setActive(false); Addons.activeTab(it, false) }
        }
        current = tab
        if (!tab.isHome && tab.session == null) openSession(tab)
        tab.session?.let { it.setActive(true); Addons.activeTab(it, true) }
        tab.lastUsed = SystemClock.elapsedRealtime()
        host?.onTabChanged(tab)
        rest(awakeLimit)
        saveSoon()
    }

    /** How many pages stay loaded at once. The rest sleep, and wake up where you left them. */
    private val awakeLimit by lazy {
        val info = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        when { info.totalMem < 3_500_000_000 -> 3; info.totalMem < 7_000_000_000 -> 5; else -> 8 }
    }

    private fun rest(keep: Int) {
        val awake = tabs.filter { it.session != null }
        var extra = awake.size - keep
        if (extra <= 0) return
        for (t in awake.sortedBy { it.lastUsed }) {
            if (extra <= 0) break
            // Never the page in front, one that is playing, still loading, or waiting for an answer.
            if (t === current || t.playing || MediaHub.tab === t || t.loading || t.liveState == null || prompts.any { it.tab === t }) continue
            endSession(t)
            extra--
        }
    }

    /** Android is short on memory. */
    fun freeMemory() {
        if (runtime == null) return
        rest(1)
        tabs.forEach { if (it !== current) it.thumb = null }
    }

    fun close(tab: Tab) {
        val index = tabs.indexOf(tab)
        if (index < 0) return
        tabs.removeAt(index)
        prompts.removeAll { it.tab === tab }
        endSession(tab)
        Addons.forgetTab(tab)
        if (current === tab) {
            val next = tabs.firstOrNull { it.id == tab.parentId }
                ?: tabs.filter { it.isPrivate == tab.isPrivate }.let { same ->
                    same.minByOrNull { kotlin.math.abs(tabs.indexOf(it) - index) }
                }
                ?: tabs.lastOrNull { !it.isPrivate }
            current = null
            if (next != null) select(next) else newTab()
        }
        saveSoon()
    }

    fun closeAll(isPrivate: Boolean) {
        val going = tabs.filter { it.isPrivate == isPrivate }
        val was = current
        tabs.removeAll(going)
        if (isPrivate) AppLock.noPrivateTabs()
        prompts.removeAll { it.tab in going }
        going.forEach { endSession(it); Addons.forgetTab(it) }
        if (current in going) {
            current = null
            tabs.lastOrNull { !it.isPrivate }?.let(::select) ?: newTab()
        }
        if (!isPrivate && going.any { !it.isHome }) {
            val home = store
            val blank = current
            snack = Snack("Tabs closed", "Undo") {
                if (home === store) swapTabs(listOfNotNull(blank?.takeIf { it.isHome && !it.isPrivate && it in tabs }), going, was?.takeIf { it in going } ?: going.last())
            }
        }
        saveSoon()
    }

    fun load(url: String, tab: Tab? = current) {
        if (tab == null) { newTab(url); return }
        if (url == Address.HOME) { goHome(tab); return }
        tab.httpFallback = null
        tab.savedState = null
        val live = tab.session
        if (live == null) tab.liveState = null // open this address, not where the tab was before
        tab.url = url
        if (live == null) openSession(tab) else { live.loadUri(url); live.setActive(tab === current) }
    }

    /** Opens what was typed. An address typed without http(s) falls back to http if https cannot be reached. */
    fun go(input: String, tab: Tab? = current) {
        val typed = input.trim()
        if (typed.isEmpty()) return
        if (typed == Address.HOME) { tab?.let(::goHome); return }
        val url = Address.resolve(typed, Prefs.engine)
        load(url, tab)
        if (url == "https://$typed") current?.httpFallback = "http://$typed"
    }

    // ---------- profiles ----------

    /** Leaves this profile completely and opens the other one where it was left. */
    fun switchProfile(p: Profile): Boolean {
        if (p.id == Profiles.current.id) return true
        if (Downloads.active.isNotEmpty()) { snack = Snack("Wait for your downloads to finish, or cancel them first.", "View") { host?.showDownloads() }; return false }
        Notes.close()
        saveNow()
        main.removeCallbacks(saver)
        val old = tabs.toList()
        current = null
        tabs.clear(); prompts.clear(); context = null; snack = null; atGate.clear()
        old.forEach { endSession(it); Addons.forgetTab(it) }
        AppLock.noPrivateTabs()
        store.shutDown()
        Profiles.use(p)
        storeNow.value = Store(app, p.database).also { it.loadAll() }
        Prefs.loadLinks()
        Downloads.load()
        restore()
        return true
    }

    fun deleteProfile(p: Profile) {
        if (p.isMain || p.id == Profiles.current.id) return
        Profiles.forget(p)
        runtime?.storageController?.clearDataForSessionContext(p.id)
        store.io.execute { runCatching { app.deleteDatabase(p.database); AtomicFile(File(app.filesDir, p.tabsFile)).delete() } }
        snack = Snack("${p.name} deleted")
    }

    /** For a forgotten passcode: leaves the profile if it is the one in use, then deletes it. */
    fun abandonProfile(p: Profile) {
        if (p.isMain) return
        if (p.id == Profiles.current.id) {
            Downloads.active.toList().forEach(Downloads::remove)
            if (!switchProfile(Profiles.list.first { it.isMain })) return
            AppLock.profileChanged()
        }
        deleteProfile(p)
    }

    // ---------- workspaces ----------

    fun captureWorkspace(id: Long, name: String): Workspace {
        val open = tabs.filter { !it.isPrivate && Address.isWeb(it.url) }.take(50)
        return Workspace(id, name, open.map { Page(it.url, it.title) }, open.indexOf(current).coerceAtLeast(0), System.currentTimeMillis())
    }

    fun openWorkspace(w: Workspace, replace: Boolean) {
        // Only the page in front loads now. The others load when you go to them.
        val fresh = w.pages.map { Tab(nextId(), false, it.url, it.title) }
        val front = fresh.getOrNull(w.selected) ?: fresh.firstOrNull() ?: return
        if (replace) {
            val old = tabs.filter { !it.isPrivate }
            val was = current
            swapTabs(old, fresh, front)
            if (old.any { !it.isHome }) {
                val home = store
                snack = Snack("${w.name} opened", "Undo") { if (home === store) swapTabs(fresh, old, was?.takeIf { it in old } ?: old.last()) }
            }
        } else { tabs.addAll(fresh); select(front) }
        saveSoon()
    }

    /** Takes these tabs away and puts others in their place. The ones taken away can come back as they were. */
    private fun swapTabs(away: List<Tab>, come: List<Tab>, front: Tab) {
        tabs.removeAll(away)
        prompts.removeAll { it.tab in away }
        away.forEach { endSession(it); Addons.forgetTab(it) }
        tabs.addAll(0, come)
        if (current in away || current == null) current = null
        select(front)
        saveSoon()
    }

    fun goHome(tab: Tab) {
        endSession(tab)
        prompts.removeAll { it.tab === tab }
        tab.url = Address.HOME; tab.title = ""; tab.savedState = null; tab.liveState = null
        tab.thumb = null
        saveSoon()
    }

    /** Returns false when there is nothing left to go back to. */
    fun back(): Boolean {
        val tab = current ?: return false
        return when {
            tab.fullScreen -> { tab.session?.exitFullScreen(); true }
            tab.canBack -> { tab.session?.goBack(); true }
            tab.isHome -> false
            tabs.any { it.id == tab.parentId } -> { close(tab); true }
            else -> { goHome(tab); true }
        }
    }

    fun setDesktop(tab: Tab, on: Boolean) {
        tab.desktop = on
        tab.session?.let {
            applyDesktop(it, on)
            it.reload()
        }
    }

    private fun applyDesktop(s: GeckoSession, on: Boolean) {
        s.settings.setUserAgentMode(if (on) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
        s.settings.setViewportMode(if (on) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
    }

    fun onAppVisible(visible: Boolean) {
        val tab = current
        if (visible) tab?.session?.setActive(true)
        else if (MediaHub.tab == null || !MediaHub.playing) tab?.session?.setActive(false)
        else if (!Prefs.backgroundPlay) { MediaHub.pause(); tab?.session?.setActive(false) }
        else if (MediaHub.tab !== tab) tab?.session?.setActive(false)
        this.visible = visible
        if (!visible) { Notes.flush(); saveNow() }
    }

    private var visible = true

    fun mediaEnded(tab: Tab) { if (tab !== current || !visible) tab.session?.setActive(false) }

    // ---------- pages ----------

    private fun createSession(tab: Tab): GeckoSession {
        val session = GeckoSession(
            GeckoSessionSettings.Builder()
                .usePrivateMode(tab.isPrivate)
                .useTrackingProtection(true)
                .contextId(Profiles.current.engineContext)
                .build(),
        )
        applyDesktop(session, tab.desktop)
        session.settings.setUseTrackingProtection(!Shield.offFor(tab.url))
        session.contentDelegate = Content(tab)
        session.navigationDelegate = Navigation(tab)
        session.progressDelegate = Progress(tab)
        session.promptDelegate = PagePrompts(tab)
        session.permissionDelegate = PagePermissions(tab)
        session.mediaSessionDelegate = Media(tab)
        if (BuildConfig.DEBUG) session.contentBlockingDelegate = object : ContentBlocking.Delegate {
            override fun onContentBlocked(session: GeckoSession, event: ContentBlocking.BlockEvent) = note("engine blocked ${event.isBlocking} ${event.uri.take(80)}")
        }
        Addons.attach(tab, session)
        return session
    }

    /** A tab that a page or an extension opens. The engine opens the returned session itself. */
    fun sessionForNewTab(uri: String, parent: Tab?, isPrivate: Boolean, select: Boolean): GeckoSession {
        val child = Tab(nextId(), isPrivate, uri.ifBlank { "about:blank" })
        child.parentId = parent?.id ?: 0
        child.desktop = parent?.desktop == true
        val live = createSession(child)
        child.session = live
        val at = tabs.indexOf(parent)
        tabs.add(if (at >= 0) at + 1 else tabs.size, child)
        if (select) main.post { if (child in tabs) select(child) }
        return live
    }

    private fun openSession(tab: Tab) {
        val rt = runtime ?: return
        if (!gateOpen) { atGate += tab; return }
        val session = createSession(tab)
        session.open(rt)
        tab.session = session
        session.setActive(tab === current)
        Addons.activeTab(session, tab === current)
        val state = tab.liveState ?: tab.savedState?.let { runCatching { GeckoSession.SessionState.fromString(it) }.getOrNull() }
        if (state != null) session.restoreState(state) else session.loadUri(tab.url)
        tab.savedState = null
    }

    private fun endSession(tab: Tab) {
        val s = tab.session
        MediaHub.onEnd(tab)
        tab.session = null
        tab.engineId = -1; tab.blocked = 0
        tab.loading = false; tab.canBack = false; tab.canForward = false; tab.secure = false; tab.progress = 0
        if (tab.fullScreen) { tab.fullScreen = false; host?.setFullScreen(false) }
        // Closed a moment later, after the view has let go of it.
        if (s != null) main.post { runCatching { s.close() } }
    }

    /** The page's process stopped (crash, or Android needed the memory). Bring the page back instead of closing the app. */
    private fun recover(tab: Tab, crashed: Boolean) {
        endSession(tab)
        if (tab !== current) return // reopened when it is selected again
        val now = System.currentTimeMillis()
        if (crashed && now - tab.lastCrash < 15_000) {
            tab.liveState = null
            val url = tab.url
            goHome(tab)
            snack = Snack("That page keeps crashing.", "Try again") { load(url, tab) }
            return
        }
        if (crashed) { tab.lastCrash = now; snack = Snack("The page stopped working and was reopened.") }
        main.post { if (tab === current && tab.session == null && !tab.isHome) openSession(tab) }
    }

    private fun note(what: String) { if (BuildConfig.DEBUG) Log.i("NodeBrowser", "TIME $what") }

    private class Content(val tab: Tab) : GeckoSession.ContentDelegate {
        override fun onFirstComposite(session: GeckoSession) = note("first composite")
        override fun onFirstContentfulPaint(session: GeckoSession) = note("first paint ${tab.url}")
        override fun onTitleChange(session: GeckoSession, title: String?) {
            if (tab.session !== session) return
            tab.title = title.orEmpty()
            if (!tab.isPrivate && Address.isWeb(tab.url) && !title.isNullOrBlank()) store.titled(tab.url, title)
            saveSoon()
        }

        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            tab.fullScreen = fullScreen
            if (tab === current) { host?.setFullScreen(fullScreen); host?.updateFloating() }
        }

        override fun onCloseRequest(session: GeckoSession) = close(tab)

        override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: GeckoSession.ContentDelegate.ContextElement) {
            val src = element.srcUri
            val isImage = element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE
            val isMedia = element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO ||
                element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO
            if (element.linkUri == null && src == null) return
            context = ContextTarget(element.linkUri, src.takeIf { isImage }, src.takeIf { isMedia && Address.isWeb(it) }, element.title ?: element.altText)
        }

        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            Downloads.begin(response, tab.isPrivate)
            // A link that only started a download leaves an empty tab behind.
            if (tab.parentId != 0L && tab.title.isBlank() && !tab.canBack && !Address.isWeb(tab.url)) main.post { close(tab) }
        }

        override fun onCrash(session: GeckoSession) { if (tab.session === session) recover(tab, true) }
        override fun onKill(session: GeckoSession) { if (tab.session === session) recover(tab, false) }
    }

    private class Navigation(val tab: Tab) : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession, url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean,
        ) {
            if (tab.session !== session || url == null) return
            if (url == "about:blank" && Address.isWeb(tab.url)) return // the empty page every tab starts with
            val changed = tab.url != url
            tab.url = url
            if (changed) tab.title = ""
            if (!tab.isPrivate && Address.isWeb(url)) store.visited(url, "")
            saveSoon()
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) { if (tab.session === session) tab.canBack = canGoBack }
        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) { if (tab.session === session) tab.canForward = canGoForward }

        override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
            // The engine has a tracker blocker of its own. One switch per site controls both.
            if (Address.isWeb(request.uri)) session.settings.setUseTrackingProtection(!Shield.offFor(request.uri))
            val scheme = request.uri.substringBefore(':', "").lowercase()
            if (scheme == "https" && request.uri.startsWith("https://addons.mozilla.org/", true) && request.uri.substringBefore('?').endsWith(".xpi", true)) {
                Addons.install(request.uri, "This extension")
                return GeckoResult.deny()
            }
            if (scheme in setOf("http", "https", "about", "data", "blob", "javascript", "resource", "moz-extension")) return GeckoResult.allow()
            if (scheme == "file" || scheme == "content") return GeckoResult.deny()
            // tel:, mailto:, intent:, market: and other apps. Only after a real tap on the page.
            if (request.hasUserGesture || request.isDirectNavigation) openInOtherApp(request.uri, tab)
            return GeckoResult.deny()
        }

        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
            return GeckoResult.fromValue(sessionForNewTab(uri, tab, tab.isPrivate, true))
        }

        override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
            val fallback = tab.httpFallback
            tab.httpFallback = null
            val cannotConnect = error.category == WebRequestError.ERROR_CATEGORY_NETWORK || error.category == WebRequestError.ERROR_CATEGORY_SECURITY
            if (fallback != null && cannotConnect && error.code != WebRequestError.ERROR_OFFLINE) {
                main.post { if (tab.session === session) session.loadUri(fallback) }
                return null
            }
            return GeckoResult.fromValue(ErrorPage.dataUri(uri.orEmpty(), error))
        }
    }

    private class Progress(val tab: Tab) : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) { if (tab.session !== session) return; tab.loading = true; tab.progress = 5; note("start $url") }
        override fun onPageStop(session: GeckoSession, success: Boolean) { 
            if (tab.session !== session) return
            tab.loading = false
            note("stop ${tab.url}")
            if (success) tab.httpFallback = null
            main.postDelayed({ if (tab === current && tab.session === session && !tab.loading) takeThumb() }, 900)
        }
        override fun onProgressChange(session: GeckoSession, progress: Int) { if (tab.session === session) tab.progress = progress }
        override fun onSecurityChange(session: GeckoSession, securityInfo: GeckoSession.ProgressDelegate.SecurityInformation) { if (tab.session === session) tab.secure = securityInfo.isSecure }
        override fun onSessionStateChange(session: GeckoSession, sessionState: GeckoSession.SessionState) {
            if (tab.session !== session) return // a page that is already closed has no say any more
            tab.liveState = sessionState
            saveSoon()
        }
    }

    private class Media(val tab: Tab) : MediaSession.Delegate {
        override fun onMetadata(session: GeckoSession, mediaSession: MediaSession, meta: MediaSession.Metadata) = MediaHub.onMetadata(tab, meta)
        override fun onFeatures(session: GeckoSession, mediaSession: MediaSession, features: Long) = MediaHub.onFeatures(tab, features)
        override fun onPositionState(session: GeckoSession, mediaSession: MediaSession, state: MediaSession.PositionState) = MediaHub.onPosition(tab, state)
        override fun onPlay(session: GeckoSession, mediaSession: MediaSession) = MediaHub.onPlay(tab, mediaSession)
        override fun onPause(session: GeckoSession, mediaSession: MediaSession) = MediaHub.onPause(tab)
        override fun onStop(session: GeckoSession, mediaSession: MediaSession) = MediaHub.onPause(tab)
        override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) = MediaHub.onEnd(tab)

        override fun onFullscreen(session: GeckoSession, mediaSession: MediaSession, enabled: Boolean, meta: MediaSession.ElementMetadata?) {
            tab.videoWidth = if (enabled) meta?.width ?: 0 else 0
            tab.videoHeight = if (enabled) meta?.height ?: 0 else 0
            if (tab !== current) return
            host?.updateFloating()
            host?.requestedOrientation = when {
                !enabled -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                meta != null && meta.width > meta.height -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    /** Hands a non-web link to another app, without letting the page pick a private screen of that app. */
    private fun openInOtherApp(uri: String, tab: Tab) {
        val activity = host ?: return
        val intent = runCatching {
            if (uri.startsWith("intent:", true)) Intent.parseUri(uri, Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        }.getOrNull() ?: return
        val webFallback = intent.getStringExtra("browser_fallback_url")?.takeIf(Address::isWeb)
        val clean = Intent(Intent.ACTION_VIEW, intent.data).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        clean.setPackage(intent.`package`)
        val scheme = intent.data?.scheme?.lowercase()
        if (clean.data == null || scheme in setOf("file", "content", "javascript") || clean.`package` == app.packageName) {
            webFallback?.let { load(it, tab) }
            return
        }
        prompts += PagePrompt.Message(
            tab, "Open another app?", "${Address.host(tab.url)} wants to open a link outside Neorbit.", "Open", "Stay here",
            onOk = {
                runCatching { activity.startActivity(clean) }.onFailure {
                    if (webFallback != null) load(webFallback, tab) else snack = Snack("No app on this phone can open that link.")
                }
            },
            onCancel = { webFallback?.let { load(it, tab) } },
        )
    }

    /** Downloads a link or picture picked from the long-press menu, with the same cookies as the page. */
    fun download(url: String, isPrivate: Boolean, referrer: String? = null) {
        val rt = runtime ?: return
        if (!Address.isWeb(url)) { snack = Snack("This item can't be downloaded directly."); return }
        runCatching {
            val request = WebRequest.Builder(url).apply { if (Address.isWeb(referrer)) referrer(referrer!!) }.build()
            val flags = when {
                isPrivate -> GeckoWebExecutor.FETCH_FLAGS_PRIVATE
                Profiles.current.isMain -> GeckoWebExecutor.FETCH_FLAGS_NONE
                // The engine would send the main profile's logins here. No login at all is the honest choice.
                else -> GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS
            }
            GeckoWebExecutor(rt).fetch(request, flags).accept(
                { response ->
                    if (response == null || response.statusCode !in 200..299) snack = Snack("The website refused the download.")
                    else Downloads.begin(response, isPrivate)
                },
                { snack = Snack("The download could not start. Check your connection.") },
            )
        }.onFailure { snack = Snack("The download could not start.") }
    }

    fun clearSiteData(cookies: Boolean, cache: Boolean) {
        var flags = 0L
        if (cookies) flags = flags or StorageController.ClearFlags.SITE_DATA or StorageController.ClearFlags.COOKIES or
            StorageController.ClearFlags.AUTH_SESSIONS or StorageController.ClearFlags.PERMISSIONS
        if (cache) flags = flags or StorageController.ClearFlags.ALL_CACHES
        val control = runtime?.storageController ?: return
        val own = Profiles.current.engineContext
        if (own == null) { if (flags != 0L) control.clearData(flags) }
        else {
            // The engine can empty one extra profile on its own, but only everything in it at once.
            // Its pages must be closed for that, so they sleep for a moment.
            if (cookies) {
                tabs.filter { it.session != null && !it.isPrivate }.forEach(::endSession)
                main.postDelayed({
                    control.clearDataForSessionContext(own)
                    current?.let { if (!it.isHome && it.session == null) openSession(it) }
                }, 500)
            }
            if (cache) control.clearData(StorageController.ClearFlags.ALL_CACHES)
        }
    }

    // ---------- saving open tabs ----------

    private fun tabsFile() = AtomicFile(File(app.filesDir, Profiles.current.tabsFile))
    private val saver = Runnable { saveNow() }

    fun saveSoon() { main.removeCallbacks(saver); main.postDelayed(saver, 3000) }

    fun saveNow() {
        main.removeCallbacks(saver)
        val open = tabs.filter { !it.isPrivate }.map { t -> Triple(t, t.url, t.title) }
        val selected = current?.id ?: 0
        val file = tabsFile()
        store.io.execute {
            runCatching {
                val list = JSONArray()
                open.forEach { (t, url, title) ->
                    val state = t.liveState?.toString() ?: t.savedState
                    list.put(JSONObject().put("id", t.id).put("url", url).put("title", title).put("desktop", t.desktop)
                        .put("state", state?.takeIf { it.length < 400_000 } ?: ""))
                }
                val bytes = JSONObject().put("selected", selected).put("tabs", list).toString().toByteArray()
                val out = file.startWrite()
                try { out.write(bytes); file.finishWrite(out) } catch (e: Exception) { file.failWrite(out); throw e }
            }.onFailure { Log.e("NodeBrowser", "save tabs", it) }
        }
    }

    private fun restore() {
        if (Prefs.restoreTabs) runCatching {
            val saved = JSONObject(String(tabsFile().readFully()))
            val list = saved.getJSONArray("tabs")
            for (i in 0 until list.length()) {
                val o = list.getJSONObject(i)
                tabs += Tab(o.getLong("id"), false, o.getString("url"), o.optString("title")).apply {
                    savedState = o.optString("state").ifBlank { null }
                    desktop = o.optBoolean("desktop")
                }
            }
            tabs.firstOrNull { it.id == saved.optLong("selected") }?.let(::select)
        }
        if (current == null) tabs.lastOrNull()?.let(::select) ?: newTab()
    }
}

/** The page shown when a website cannot be opened. */
object ErrorPage {
    fun dataUri(url: String, error: WebRequestError): String {
        val (title, help) = when {
            error.code == WebRequestError.ERROR_OFFLINE -> "You're offline" to "Check your Wi-Fi or mobile data, then try again."
            error.code == WebRequestError.ERROR_UNKNOWN_HOST -> "Website not found" to "Check the address for typing mistakes. If it is right, your connection may be down."
            error.code == WebRequestError.ERROR_NET_TIMEOUT -> "The website took too long" to "It may be busy. Try again in a moment."
            error.category == WebRequestError.ERROR_CATEGORY_SECURITY -> "This connection isn't private" to
                "Neorbit could not confirm this is the real website, so nothing was sent. Do not enter passwords here."
            error.category == WebRequestError.ERROR_CATEGORY_SAFEBROWSING -> "Dangerous website blocked" to "This site was reported for harming its visitors."
            else -> "This page can't be opened" to "The website did not answer properly. Try again in a moment."
        }
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        fun hex(c: androidx.compose.ui.graphics.Color) = "#%02X%02X%02X".format((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())
        val retry = if (Address.isWeb(url)) "<a href=\"${esc(url)}\">Try again</a>" else ""
        val html = """<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${esc(title)}</title>
<style>body{margin:0;min-height:100vh;display:grid;place-items:center;background:${hex(T.main)};color:#eaf0f7;font:16px/1.5 system-ui,sans-serif}
main{padding:32px;max-width:420px}h1{font-size:24px;line-height:1.25;margin:0 0 10px}p{color:#9aa9ba;margin:0 0 8px;overflow-wrap:anywhere}
a{display:inline-block;margin-top:20px;padding:12px 22px;border-radius:14px;background:${hex(T.accent)};color:#06101a;font-weight:600;text-decoration:none}</style>
<main><h1>${esc(title)}</h1><p>${esc(help)}</p><p>${esc(Address.host(url))}</p>$retry</main></html>"""
        return "data:text/html;charset=utf-8;base64," + Base64.encodeToString(html.toByteArray(), Base64.NO_WRAP)
    }
}
