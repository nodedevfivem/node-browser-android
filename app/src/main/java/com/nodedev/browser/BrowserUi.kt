package com.nodedev.browser

import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/** The one engine view. Kept here so the tab screen can take a small picture of the page. */
internal var engineView: GeckoView? = null

fun takeThumb() {
    val tab = Browser.current ?: return
    val view = engineView ?: return
    if (tab.isHome || tab.session == null || view.session !== tab.session) return
    runCatching {
        view.capturePixels().accept({ bmp ->
            if (bmp != null && bmp.width > 0) runCatching {
                // Small and in a light format: about 0.3 MB instead of 10 MB for a full picture.
                val w = 320
                val h = (bmp.height.toLong() * w / bmp.width).toInt().coerceIn(1, 480)
                val small = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGB_565)
                val scaled = bmp.height.toFloat() * w / bmp.width
                android.graphics.Canvas(small).drawBitmap(bmp, null, android.graphics.RectF(0f, 0f, w.toFloat(), scaled), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                bmp.recycle()
                tab.thumb = small
            }
        }, { })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrowserApp(activity: MainActivity) {
    val t = T
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = t.accent, onPrimary = Color(0xFF06101A), surface = t.bar, onSurface = t.text, onSurfaceVariant = t.soft,
            background = t.main, surfaceContainerHigh = t.bar, surfaceContainerHighest = t.card, outline = t.line, secondaryContainer = t.selected,
        ),
    ) {
        val tab = Browser.current
        val screen = activity.screen
        val keyboard = WindowInsets.isImeVisible
        val full = tab?.fullScreen == true

        BackHandler {
            when {
                full -> Browser.back()
                activity.finding -> activity.finding = false
                !Browser.back() -> activity.moveTaskToBack(true)
            }
        }

        Box(Modifier.fillMaxSize().background(if (full) Color.Black else t.bar)) {
            // The status bar takes the page colour, so only the bottom bar stands out.
            if (!full) Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing).background(t.main))
            Column(if (full) Modifier.fillMaxSize() else Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Box(Modifier.weight(1f).fillMaxWidth().background(t.main)) {
                    EngineView(tab, AppLock.hides(tab))
                    if (tab == null || tab.isHome) StartPage(activity, tab)
                }
                if (!full) {
                    if (activity.finding && tab?.session != null) FindBar(tab.session!!) { activity.finding = false }
                    else if (!keyboard || tab == null || tab.isHome) BottomBar(activity, tab)
                }
            }

            if (activity.floating) return@Box // only the video fits in the small window

            if (AppLock.hides(tab)) {
                LockCover(activity, onlyPrivate = !AppLock.locked)
                if (activity.showIntro) Intro(activity::introDone)
                return@Box // no menus, questions or messages from behind the lock
            }


            Sheet(screen == Screen.Menu, { activity.screen = Screen.None }) { MenuSheet(activity, tab) }
            Sheet(screen == Screen.Site, { activity.screen = Screen.None }) { SiteSheet(activity, tab) }
            Browser.context.let { target ->
                var last by remember { mutableStateOf(target) }
                if (target != null) last = target
                Sheet(target != null, { Browser.context = null }) { last?.let { ContextSheet(activity, it, tab) } }
            }
            FullPanel(screen == Screen.Tabs) { TabsScreen(activity) }
            FullPanel(screen == Screen.Bookmarks) { BookmarksScreen(activity) }
            FullPanel(screen == Screen.History) { HistoryScreen(activity) }
            FullPanel(screen == Screen.Downloads) { DownloadsScreen(activity) }
            FullPanel(screen == Screen.Extensions) { ExtensionsScreen(activity) }
            FullPanel(screen == Screen.Profiles) { ProfilesScreen(activity) }
            FullPanel(screen == Screen.Notes) { NotesScreen(activity) }
            FullPanel(screen == Screen.Workspaces) { WorkspacesScreen(activity) }
            FullPanel(screen == Screen.Scan) { ScanScreen(activity) }
            FullPanel(screen == Screen.Settings) { SettingsScreen(activity) }
            AnimatedVisibility(screen == Screen.Address, enter = fadeIn(tween(120)), exit = fadeOut(tween(90))) { AddressScreen(activity, tab) }

            // Above the panels, or nobody would see it there
            val panel = screen != Screen.None && screen != Screen.Menu && screen != Screen.Site
            // Not over the menu or the camera, where it would hide buttons and instructions
            if (screen != Screen.Menu && screen != Screen.Site && screen != Screen.Scan) SnackHost(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = if (screen == Screen.Tabs) 88.dp else if (full || panel) 12.dp else 70.dp))

            Browser.prompts.firstOrNull { it.tab === tab }?.let { p -> key(p) { PromptDialog(p) { Browser.prompts.remove(p) } } }

            activity.savingPage?.let { (url, title) -> SaveToNoteDialog(url, title) { activity.savingPage = null } }

            Addons.popup.let { p ->
                var last by remember { mutableStateOf(p) }
                if (p != null) last = p
                FullPanel(p != null) { last?.let { AddonPopupPanel(it) } }
            }
            activity.asking.let { q ->
                var last by remember { mutableStateOf(q) }
                if (q != null) last = q
                FullPanel(q != null) { last?.let { key(it) { PasscodeQuestion(activity, it) } } }
            }
            Addons.ask?.let { a -> key(a) { AddonAskDialog(a) } }

            if (activity.showIntro) Intro(activity::introDone)
        }
    }
}

@Composable
private fun EngineView(tab: Tab?, hidden: Boolean) {
    val session = tab?.session
    val cover = T.main
    AndroidView(
        factory = { c -> GeckoView(c).also { engineView = it } },
        modifier = Modifier.fillMaxSize(),
        update = { v ->
            // Behind the lock, neither the keyboard nor a screen reader reaches the page.
            v.importantForAccessibility = if (hidden) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_YES
            // Both, in this order: switching the first one off also switches the second one off, and without it no website opens the keyboard.
            if (v.isFocusableInTouchMode == hidden) { v.isFocusable = !hidden; v.isFocusableInTouchMode = !hidden }
            if (hidden && v.hasFocus()) { v.clearFocus(); v.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0) }
            if (v.session !== session) {
                v.releaseSession()
                v.coverUntilFirstPaint(android.graphics.Color.rgb((cover.red * 255).toInt(), (cover.green * 255).toInt(), (cover.blue * 255).toInt()))
                if (session != null) v.setSession(session)
            }
        },
        onRelease = { v -> v.releaseSession(); if (engineView === v) engineView = null },
    )
}

// ---------- shared pieces ----------

@Composable
fun IconBtn(icon: String, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = T.text, filled: Boolean = false, size: Dp = 22.dp, onClick: () -> Unit) {
    Box(
        modifier.size(46.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { NodeIcon(icon, label, size = size, tint = if (enabled) tint else tint.copy(alpha = .3f), filled = filled) }
}

@Composable
fun FullPanel(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(visible, enter = fadeIn(tween(140)) + slideInVertically(tween(200)) { it / 14 }, exit = fadeOut(tween(120)) + slideOutVertically(tween(140)) { it / 18 }) {
        Box(Modifier.fillMaxSize().background(T.main).noClickThrough().windowInsetsPadding(WindowInsets.safeDrawing)) { content() }
    }
}

@Composable
fun Modifier.noClickThrough() = clickable(remember { MutableInteractionSource() }, null) {}

/** A sheet that rises from the bottom, close to the thumb. */
@Composable
fun Sheet(visible: Boolean, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (visible) BackHandler(onBack = onClose)
    AnimatedVisibility(visible, enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
        Box(
            Modifier.fillMaxSize().background(Color(0x99000000))
                .clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", onClick = onClose),
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(visible, enter = slideInVertically(tween(220)) { it }, exit = slideOutVertically(tween(180)) { it }) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().statusBarsPadding().clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)).background(T.bar).noClickThrough()
                    .verticalScroll(rememberScrollState()).navigationBarsPadding().padding(top = 14.dp, bottom = 10.dp),
                content = content,
            )
        }
    }
}

@Composable
fun SheetRow(icon: String, label: String, note: String? = null, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick).padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
        NodeIcon(icon, null, tint = T.soft)
        Spacer(Modifier.width(18.dp))
        Text(label, color = T.text, fontSize = 16.sp, modifier = Modifier.weight(1f))
        if (note != null) Text(note, color = T.soft, fontSize = 14.sp)
        trailing?.invoke()
    }
}

@Composable
private fun SnackHost(modifier: Modifier) {
    val s = Browser.snack
    LaunchedEffect(s) { if (s != null) { delay(if (s.action == null) 3500 else 8000); if (Browser.snack === s) Browser.snack = null } }
    var last by remember { mutableStateOf(s) }
    if (s != null) last = s
    AnimatedVisibility(s != null, modifier, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
        val shown = last ?: return@AnimatedVisibility
        // A new message is a new thing on the screen, also for screen readers, which read it aloud.
        key(shown) { Row(
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(horizontal = 14.dp).widthIn(max = 520.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.line).padding(start = 18.dp, end = 6.dp).heightIn(min = 50.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(shown.text, color = T.text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(vertical = 10.dp))
            if (shown.action != null) Text(
                shown.action, color = T.accentText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { Browser.snack = null; shown.onAction() }.padding(14.dp),
            )
        } }
    }
}

// ---------- bottom bar ----------

@Composable
private fun BottomBar(activity: MainActivity, tab: Tab?) {
    val t = T
    Column(Modifier.background(t.bar)) {
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (tab != null && tab.loading) Box(Modifier.fillMaxHeight().fillMaxWidth((tab.progress / 100f).coerceIn(.05f, 1f)).background(Brush.horizontalGradient(listOf(t.accent, t.accentEnd))))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn("home", "Start page") { tab?.let(Browser::goHome) }
            AddressPill(activity, tab, Modifier.weight(1f))
            val count = Browser.tabs.count { it.isPrivate == (tab?.isPrivate == true) }
            Box(
                Modifier.size(46.dp).clip(CircleShape).clickable { takeThumb(); activity.screen = Screen.Tabs }.semantics { contentDescription = "Tabs, $count open" },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(22.dp).border(1.7.dp, if (tab?.isPrivate == true) t.accent else t.text, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
                    Text(if (count > 99) "99" else "$count", color = if (tab?.isPrivate == true) t.accent else t.text, fontSize = 11.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            IconBtn("menu", "Menu") { activity.screen = Screen.Menu }
        }
    }
}

@Composable
private fun AddressPill(activity: MainActivity, tab: Tab?, modifier: Modifier) {
    val t = T
    val swipe = Modifier.pointerInput(tab?.id) {
        // Swipe the address bar sideways to move between tabs.
        var dx = 0f
        detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = {
            if (tab != null && kotlin.math.abs(dx) > 60.dp.toPx()) {
                val row = Browser.tabs.filter { it.isPrivate == tab.isPrivate }
                row.getOrNull(row.indexOf(tab) + if (dx < 0) 1 else -1)?.let(Browser::select)
            }
        }) { change, amount -> change.consume(); dx += amount }
    }
    Row(
        modifier.height(46.dp).clip(RoundedCornerShape(16.dp)).background(t.card).then(swipe)
            .clickable(onClickLabel = "Edit address") { activity.screen = Screen.Address }.padding(start = if (tab == null || tab.isHome) 14.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (tab == null || tab.isHome) {
            NodeIcon(if (tab?.isPrivate == true) "private" else "search", null, size = 19.dp, tint = t.soft)
            Spacer(Modifier.width(10.dp))
            Text(if (tab?.isPrivate == true) "Search privately" else "Search or type address", color = t.soft, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 10.dp))
        } else {
            val web = Address.isWeb(tab.url)
            Box(
                Modifier.size(width = 40.dp, height = 46.dp).clickable(web, onClickLabel = "About this site") { activity.screen = Screen.Site },
                contentAlignment = Alignment.Center,
            ) {
                NodeIcon(
                    if (tab.isPrivate) "private" else if (!web || tab.loading) "globe" else if (tab.secure) "lock" else "warning",
                    if (!web || tab.loading) "Site details" else if (tab.secure) "Secure connection, site details" else "Not secure, site details",
                    size = 18.dp, tint = if (web && !tab.loading && !tab.secure) Color(0xFFFFB454) else t.soft,
                )
            }
            Text(Address.shown(tab.url), color = t.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            IconBtn(if (tab.loading) "close" else "reload", if (tab.loading) "Stop" else "Reload", size = 20.dp, tint = t.soft) {
                if (tab.loading) tab.session?.stop() else tab.session?.reload() ?: Browser.select(tab)
            }
        }
    }
}

@Composable
private fun FindBar(session: GeckoSession, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    fun find(flags: Int) {
        if (text.isEmpty()) { session.finder.clear(); result = ""; return }
        session.finder.find(text, flags).accept({ r -> result = if (r == null || !r.found) "None" else "${r.current} of ${r.total}" }, { result = "" })
    }
    LaunchedEffect(Unit) { session.finder.displayFlags = GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL; focus.requestFocus() }
    LaunchedEffect(text) { delay(150); find(0) }
    DisposableEffect(session) { onDispose { runCatching { session.finder.clear() } } }
    Row(Modifier.fillMaxWidth().background(T.bar).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).height(46.dp).clip(RoundedCornerShape(16.dp)).background(T.card).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (text.isEmpty()) Text("Find in page", color = T.soft, fontSize = 15.sp)
                BasicTextField(
                    text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                    textStyle = TextStyle(color = T.text, fontSize = 15.sp), cursorBrush = SolidColor(T.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { find(0) }),
                )
            }
            Text(result, color = T.soft, fontSize = 13.sp)
        }
        IconBtn("up", "Previous match") { find(GeckoSession.FINDER_FIND_BACKWARDS) }
        IconBtn("down", "Next match") { find(0) }
        IconBtn("close", "Close find", onClick = onClose)
    }
}

// ---------- typing an address ----------

@Composable
private fun AddressScreen(activity: MainActivity, tab: Tab?) {
    val t = T
    val start = remember { tab?.url?.takeIf { it != Address.HOME && !it.startsWith("data:") && it != "about:blank" }.orEmpty() }
    var field by remember { mutableStateOf(TextFieldValue(start, TextRange(0, start.length))) }
    var found by remember { mutableStateOf(emptyList<Page>()) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val close = { keyboard?.hide(); activity.screen = Screen.None }
    val go = { s: String -> close(); if (s.isNotBlank()) Browser.go(s, tab) }
    BackHandler(onBack = { close() })
    LaunchedEffect(Unit) { focus.requestFocus(); keyboard?.show() }
    val typed = field.text.trim()
    LaunchedEffect(typed) {
        found = if (typed.isEmpty() || typed == start) emptyList() else {
            delay(60)
            withContext(Dispatchers.IO) { Browser.store.suggest(typed) }
        }
    }
    Column(Modifier.fillMaxSize().background(t.main).noClickThrough().windowInsetsPadding(WindowInsets.safeDrawing)) {
        val open = if (typed.isEmpty() || typed == start) emptyList() else Browser.tabs.filter { it !== tab && it.isPrivate == (tab?.isPrivate == true) && !it.isHome && (it.title.contains(typed, true) || it.url.contains(typed, true)) }.take(2)
        val marks = if (typed.isEmpty() || typed == start) emptyList() else Browser.store.bookmarks.filter { it.title.contains(typed, true) || it.url.contains(typed, true) }.take(3)
        val past = found.filter { f -> marks.none { it.url == f.url } && open.none { it.url == f.url } }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true, contentPadding = PaddingValues(vertical = 8.dp)) {
            if (typed.isNotEmpty() && typed != start) item {
                val url = Address.toUrl(typed)
                val engine = Address.engines.firstOrNull { it.id == Prefs.engine } ?: Address.engines[0]
                if (url != null) SuggestRow("globe", "Open $typed", null) { go(typed) }
                else SuggestRow("search", typed, "Search ${engine.name}") { go(typed) }
            }
            items(open) { o -> SuggestRow("copy", o.label, "Already open, switch to it") { close(); Browser.select(o) } }
            items(marks) { p -> SuggestRow("star", p.title, Address.host(p.url)) { go(p.url) } }
            items(past) { p -> SuggestRow("history", p.title.ifBlank { Address.host(p.url) }, p.url.substringAfter("://").removePrefix("www.")) { go(p.url) } }
        }
        Row(Modifier.fillMaxWidth().background(t.bar).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(16.dp)).background(t.card).border(1.5.dp, t.accent, RoundedCornerShape(16.dp)).padding(start = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (field.text.isEmpty()) Text(if (tab?.isPrivate == true) "Search privately" else "Search or type address", color = t.soft, fontSize = 16.sp, maxLines = 1)
                    BasicTextField(
                        field, { field = it }, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                        textStyle = TextStyle(color = t.text, fontSize = 16.sp), cursorBrush = SolidColor(t.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { go(field.text) }),
                    )
                }
                if (field.text.isNotEmpty()) IconBtn("close", "Clear text", size = 18.dp, tint = t.soft) { field = TextFieldValue("") } else Spacer(Modifier.width(16.dp))
            }
            Text("Cancel", color = t.accentText, fontSize = 15.sp, modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { close() }.padding(horizontal = 12.dp, vertical = 14.dp))
        }
    }
}

@Composable
private fun SuggestRow(icon: String, title: String, note: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        NodeIcon(icon, null, tint = T.soft, size = 20.dp)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, color = T.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (note != null) Text(note, color = T.soft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------- start page ----------

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun StartPage(activity: MainActivity, tab: Tab?) {
    val t = T
    var editing by remember { mutableIntStateOf(-2) } // -2 closed, -1 new, otherwise the link's position
    Column(
        Modifier.fillMaxSize().background(t.main).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.fillMaxWidth().height(56.dp))
        if (tab?.isPrivate == true) {
            NodeIcon("private", null, size = 64.dp, tint = t.accent)
            Spacer(Modifier.height(20.dp))
            Text("Private tab", color = t.text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Text(
                "Pages you open here are not added to your history, and their cookies are removed when you close your private tabs. Files you download stay on your phone. Your internet provider and the websites can still see your visit.",
                color = t.soft, fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 420.dp),
            )
            return@Column
        }
        Image(painterResource(R.drawable.logo), "Neorbit", Modifier.height(196.dp))
        Spacer(Modifier.height(36.dp))
        FlowRow(Modifier.widthIn(max = 460.dp), horizontalArrangement = Arrangement.Center, maxItemsInEachRow = 4) {
            Prefs.quickLinks.forEachIndexed { i, link ->
                Column(
                    Modifier.width(82.dp).clip(RoundedCornerShape(16.dp)).combinedClickable(onLongClickLabel = "Edit link", onLongClick = { editing = i }) { Browser.load(link.url, tab) }.padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(54.dp).clip(RoundedCornerShape(17.dp)).background(t.card), contentAlignment = Alignment.Center) {
                        Text(link.title.take(1).uppercase(), color = t.accentText, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(link.title, color = t.soft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
                }
            }
            if (Prefs.quickLinks.size < 12) Column(
                Modifier.width(82.dp).clip(RoundedCornerShape(16.dp)).clickable { editing = -1 }.padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(54.dp).clip(RoundedCornerShape(17.dp)).border(1.5.dp, t.line, RoundedCornerShape(17.dp)), contentAlignment = Alignment.Center) { NodeIcon("plus", null, tint = t.soft) }
                Spacer(Modifier.height(8.dp))
                Text("Add", color = t.soft, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    if (editing > -2) LinkDialog(Prefs.quickLinks.getOrNull(editing), onRemove = { Prefs.removeQuickLink(editing); editing = -2 }, onClose = { editing = -2 }) { p ->
        if (editing >= 0) Prefs.replaceQuickLink(editing, p) else Prefs.addQuickLink(p)
        editing = -2
    }
}
