package com.nodedev.browser

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

private fun copyText(a: MainActivity, text: String) {
    a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", text))
    if (android.os.Build.VERSION.SDK_INT < 33) Browser.snack = Snack("Link copied") // newer Android shows its own message
}

// ---------- menus ----------

@Composable
fun MenuSheet(a: MainActivity, tab: Tab?) {
    val t = T
    val close = { a.screen = Screen.None }
    val page = tab != null && Address.isWeb(tab.url)
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        IconBtn("back", "Back", enabled = tab?.canBack == true) { close(); tab?.session?.goBack() }
        IconBtn("forward", "Forward", enabled = tab?.canForward == true) { close(); tab?.session?.goForward() }
        val saved = page && Browser.store.isBookmarked(tab!!.url)
        IconBtn("star", if (saved) "Remove bookmark" else "Add bookmark", enabled = page, filled = saved, tint = if (saved) t.accent else t.text) {
            if (saved) { Browser.store.removeBookmark(tab!!.url); Browser.snack = Snack("Bookmark removed") }
            else { Browser.store.addBookmark(tab!!.url, tab.title); Browser.snack = Snack("Bookmark added") }
            close()
        }
        IconBtn("share", "Share page", enabled = page) { close(); a.share(tab!!.url) }
        IconBtn("reload", "Reload page", enabled = page) { close(); tab?.session?.reload() }
    }
    Spacer(Modifier.height(8.dp))
    val tools = Addons.list.filter { it.metaData.enabled && Addons.button(it, tab) != null && (tab?.isPrivate != true || it.metaData.allowedInPrivateBrowsing) }
    if (tools.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        tools.forEach { e ->
            val b = Addons.button(e, tab)
            Row(
                Modifier.clip(RoundedCornerShape(14.dp)).background(t.card).clickable(onClickLabel = "Open") { close(); Addons.press(e, tab) }.heightIn(min = 46.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AddonIcon(e.id, 22)
                Text(e.metaData.name.orEmpty(), color = t.text, fontSize = 14.sp, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                if (!b?.badgeText.isNullOrBlank()) Text(b!!.badgeText!!, color = t.accentText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 7.dp))
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
        MenuTile("bookmark", "Bookmarks") { a.screen = Screen.Bookmarks }
        MenuTile("history", "History") { a.screen = Screen.History }
        MenuTile("download", "Downloads", Downloads.active.size) { a.screen = Screen.Downloads }
        MenuTile("extensions", "Extensions") { a.screen = Screen.Extensions }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(bottom = 8.dp)) {
        MenuTile("note", "Notes") { a.screen = Screen.Notes }
        MenuTile("layers", "Workspaces") { a.screen = Screen.Workspaces }
        MenuTile(null, Profiles.current.name) { a.screen = Screen.Profiles }
        MenuTile("settings", "Settings") { a.screen = Screen.Settings }
    }
    SheetRow("plus", "New tab") { close(); Browser.newTab() }
    SheetRow("private", "New private tab") { close(); Browser.newTab(isPrivate = true) }
    SheetRow("qr", "Scan a QR code") { a.screen = Screen.Scan }
    if (page) {
        SheetRow("shield", "NODE Shield", shieldNote(tab!!)) { a.screen = Screen.Site }
        SheetRow("note", "Save page to Notes") { close(); a.savingPage = tab!!.url to tab.title }
        SheetRow("search", "Find in page") { close(); a.finding = true }
        SheetRow("desktop", "Desktop site", trailing = { NodeSwitch(tab!!.desktop, null) }) { close(); Browser.setDesktop(tab!!, !tab.desktop) }
    }
}

@Composable
private fun RowScope.MenuTile(icon: String?, label: String, count: Int = 0, onClick: () -> Unit) {
    Column(Modifier.weight(1f).padding(4.dp).clip(RoundedCornerShape(16.dp)).background(T.card).clickable(onClick = onClick).padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            if (icon != null) NodeIcon(icon, null, tint = if (count > 0) T.accent else T.text) else Avatar(Profiles.current, 25.dp)
        }
        Text(if (count > 0) "$label $count" else label, color = T.soft, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp, start = 3.dp, end = 3.dp))
    }
}

@Composable
fun ContextSheet(a: MainActivity, c: ContextTarget, tab: Tab?) {
    val close = { Browser.context = null }
    val private = tab?.isPrivate == true
    Text(c.title?.ifBlank { null } ?: c.link ?: c.image.orEmpty().take(200), color = T.soft, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 22.dp).padding(bottom = 8.dp))
    val link = c.link
    if (Address.isWeb(link)) {
        SheetRow("plus", "Open in new tab") {
            close()
            val made = Browser.newTab(link!!, private, select = false, parent = tab)
            Browser.snack = Snack("Opened in a new tab", "Switch") { Browser.select(made) }
        }
        if (!private) SheetRow("private", "Open in private tab") { close(); Browser.newTab(link!!, true) }
    }
    if (link != null) {
        SheetRow("copy", "Copy link") { close(); copyText(a, link) }
        SheetRow("share", "Share link") { close(); a.share(link) }
    }
    if (Address.isWeb(link)) SheetRow("download", "Download link") { close(); Browser.download(link!!, private, tab?.url) }
    if (Address.isWeb(c.image)) {
        SheetRow("external", "Open image") { close(); Browser.newTab(c.image!!, private, parent = tab) }
        SheetRow("download", "Download image") { close(); Browser.download(c.image!!, private, tab?.url) }
    }
    if (c.media != null) SheetRow("download", "Download video or audio") { close(); Browser.download(c.media, private, tab?.url) }
}

// ---------- tabs ----------

@Composable
fun TabsScreen(a: MainActivity) {
    val t = T
    val close = { a.screen = Screen.None }
    BackHandler(onBack = close)
    var private by remember { mutableStateOf(Browser.current?.isPrivate == true) }
    val list = Browser.tabs.filter { it.isPrivate == private }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = (list.indexOf(Browser.current) / 2 * 2).coerceAtLeast(0))
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.Center) {
            Row(Modifier.clip(RoundedCornerShape(16.dp)).background(t.bar).padding(4.dp)) {
                for (p in listOf(false, true)) {
                    val on = p == private
                    val n = Browser.tabs.count { it.isPrivate == p }
                    Text(
                        (if (p) "Private" else "Tabs") + if (n > 0) "  $n" else "", color = if (on) t.text else t.soft, fontSize = 15.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(if (on) t.selected else Color.Transparent).clickable { private = p }.padding(horizontal = 24.dp, vertical = 10.dp),
                    )
                }
            }
        }
        if (private && AppLock.privateLocked && list.isNotEmpty()) Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            NodeIcon("private", null, size = 42.dp, tint = t.soft)
            Text("Private tabs are locked", color = t.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(16.dp))
            TextButton({ a.confirmIdentity("Unlock private tabs") { ok -> if (ok) AppLock.unlocked() } }) { Text("Unlock", color = t.accentText, fontSize = 16.sp) }
        }
        else if (list.isEmpty()) Empty("private", "No private tabs", "Private tabs keep pages out of your history.", Modifier.weight(1f))
        else LazyVerticalGrid(GridCells.Adaptive(158.dp), Modifier.weight(1f), grid, PaddingValues(horizontal = 14.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(list, key = { it.id }) { tab -> TabCard(tab, Modifier.animateItem()) { Browser.select(tab); close() } }
        }
        Row(Modifier.fillMaxWidth().background(t.bar).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Close all", color = if (list.isEmpty()) t.soft.copy(alpha = .4f) else t.soft, fontSize = 15.sp, modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(list.isNotEmpty()) { confirm = true }.padding(12.dp))
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.clip(RoundedCornerShape(16.dp)).background(t.accent).clickable { Browser.newTab(isPrivate = private); close() }.padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NodeIcon("plus", null, size = 20.dp, tint = Color(0xFF06101A))
                Spacer(Modifier.width(8.dp))
                Text(if (private) "Private tab" else "New tab", color = Color(0xFF06101A), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.weight(1f))
            Text("Done", color = t.accentText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { close() }.padding(12.dp).padding(start = 14.dp))
        }
    }
    if (confirm) Confirm("Close ${list.size} ${if (private) "private " else ""}tab${if (list.size == 1) "" else "s"}?", "You can find normal pages again in your history.", "Close all", { confirm = false }) { confirm = false; Browser.closeAll(private); if (!private) close() }
}

@Composable
private fun TabCard(tab: Tab, modifier: Modifier, onOpen: () -> Unit) {
    val t = T
    val active = tab === Browser.current
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(t.bar)
            .border(if (active) 2.dp else 1.dp, if (active) t.accent else t.line, RoundedCornerShape(18.dp)).clickable(onClickLabel = "Open tab", onClick = onOpen),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tab.label, color = t.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (tab.playing) NodeIcon("volume", "Playing", size = 17.dp, tint = t.accent)
            IconBtn("close", "Close ${tab.label}", Modifier.size(42.dp), size = 18.dp, tint = t.soft) { Browser.close(tab) }
        }
        Box(Modifier.fillMaxWidth().height(170.dp).padding(horizontal = 6.dp).padding(bottom = 6.dp).clip(RoundedCornerShape(13.dp)).background(t.main), contentAlignment = Alignment.Center) {
            val thumb = tab.thumb
            if (thumb != null) Image(thumb.asImageBitmap(), null, Modifier.fillMaxSize(), alignment = Alignment.TopCenter, contentScale = ContentScale.Crop)
            else if (tab.isHome && !tab.isPrivate) Image(androidx.compose.ui.res.painterResource(R.drawable.logo), null, Modifier.height(88.dp))
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                NodeIcon(if (tab.isPrivate) "private" else "globe", null, size = 30.dp, tint = t.soft)
                if (!tab.isHome) Text(Address.host(tab.url), color = t.soft, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(10.dp))
            }
        }
    }
}

// ---------- lists ----------

@Composable
internal fun PanelTop(title: String, a: MainActivity, action: String? = null, onAction: () -> Unit = {}) {
    BackHandler { a.screen = Screen.None }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBtn("back", "Close $title") { a.screen = Screen.None }
        Text(title, color = T.text, fontSize = 21.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 6.dp))
        if (action != null) Text(action, color = T.accentText, fontSize = 15.sp, modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onAction).padding(14.dp))
    }
}

@Composable
internal fun Empty(icon: String, title: String, text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(36.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        NodeIcon(icon, null, size = 42.dp, tint = T.soft)
        Spacer(Modifier.height(16.dp))
        Text(title, color = T.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(text, color = T.soft, fontSize = 15.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun PageRow(p: Page, removeLabel: String, onOpen: () -> Unit, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 20.dp, end = 8.dp).heightIn(min = 62.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(T.card), contentAlignment = Alignment.Center) {
            Text(Address.host(p.url).take(1).uppercase(), color = T.accentText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 8.dp)) {
            Text(p.title.ifBlank { Address.host(p.url) }, color = T.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Address.host(p.url), color = T.soft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconBtn("close", removeLabel, size = 17.dp, tint = T.soft, onClick = onRemove)
    }
}

@Composable
internal fun SearchField(value: String, hint: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), singleLine = true, shape = RoundedCornerShape(16.dp),
        placeholder = { Text(hint) }, leadingIcon = { NodeIcon("search", null, size = 20.dp, tint = T.soft) }, colors = fieldColors(),
    )
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = T.card, unfocusedContainerColor = T.card, unfocusedBorderColor = Color.Transparent, focusedBorderColor = T.accent,
    focusedTextColor = T.text, unfocusedTextColor = T.text, cursorColor = T.accent, focusedPlaceholderColor = T.soft, unfocusedPlaceholderColor = T.soft,
)

@Composable
fun BookmarksScreen(a: MainActivity) = Column(Modifier.fillMaxSize()) {
    var file by remember { mutableStateOf(false) }
    PanelTop("Bookmarks", a, "Import/Export") { file = true }
    if (file) BookmarkFileDialog(a) { file = false }
    var filter by remember { mutableStateOf("") }
    val all = Browser.store.bookmarks
    if (all.isEmpty()) Empty("star", "No bookmarks yet", "Open a page, tap the menu, then tap the star.", Modifier.weight(1f))
    else {
        SearchField(filter, "Search bookmarks") { filter = it }
        LazyColumn(Modifier.weight(1f)) {
            items(all.filter { filter.isBlank() || it.title.contains(filter.trim(), true) || it.url.contains(filter.trim(), true) }, key = { it.url }) { p ->
                PageRow(p, "Remove bookmark", { a.screen = Screen.None; Browser.load(p.url) }) {
                    Browser.store.removeBookmark(p.url)
                    Browser.snack = Snack("Bookmark removed", "Undo") { Browser.store.addBookmark(p.url, p.title) }
                }
            }
        }
    }
}

@Composable
fun HistoryScreen(a: MainActivity) = Column(Modifier.fillMaxSize()) {
    var filter by remember { mutableStateOf("") }
    var version by remember { mutableIntStateOf(0) }
    var pages by remember { mutableStateOf<List<Page>?>(null) }
    var clearing by remember { mutableStateOf(false) }
    LaunchedEffect(filter, version) { if (filter.isNotEmpty()) delay(120); pages = withContext(Dispatchers.IO) { Browser.store.history(filter) } }
    PanelTop("History", a, "Clear") { clearing = true }
    val list = pages
    if (list != null && list.isEmpty() && filter.isBlank()) Empty("history", "No history yet", "Pages you visit appear here.", Modifier.weight(1f))
    else {
        SearchField(filter, "Search history") { filter = it }
        val day = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
        val today = remember { day.format(Date()) }
        val days = remember(list) { list.orEmpty().groupBy { day.format(Date(it.time)) } }
        LazyColumn(Modifier.weight(1f)) {
            days.forEach { (d, rows) ->
                item(key = d) { Text(if (d == today) "Today" else d, color = T.soft, fontSize = 14.sp, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 6.dp)) }
                items(rows, key = { it.url }) { p ->
                    PageRow(p, "Remove from history", { a.screen = Screen.None; Browser.load(p.url) }) { Browser.store.forget(p.url); pages = pages?.filter { it.url != p.url } }
                }
            }
        }
    }
    if (clearing) ClearDialog({ clearing = false }) { version++ }
}

@Composable
fun DownloadsScreen(a: MainActivity) = Column(Modifier.fillMaxSize()) {
    PanelTop("Downloads", a)
    if (Downloads.items.isEmpty()) Empty("download", "No downloads yet", "Files are saved in your phone's Download folder.", Modifier.weight(1f))
    else LazyColumn(Modifier.weight(1f)) {
        items(Downloads.items, key = { it.id }) { d ->
            Row(Modifier.fillMaxWidth().clickable(d.state == DownloadState.Done) { Downloads.open(d) }.padding(start = 20.dp, end = 8.dp).heightIn(min = 70.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(T.card), contentAlignment = Alignment.Center) {
                    NodeIcon(when (d.state) { DownloadState.Failed -> "warning"; DownloadState.Running -> "download"; else -> "file" }, null, tint = if (d.state == DownloadState.Failed) Color(0xFFFFB454) else T.accentText)
                }
                Column(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(d.name, color = T.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(3.dp))
                    if (d.state == DownloadState.Running) {
                        val m = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        if (d.total > 0) LinearProgressIndicator({ (d.received.toFloat() / d.total).coerceIn(0f, 1f) }, m, T.accent, T.line, drawStopIndicator = {})
                        else LinearProgressIndicator(m, T.accent, T.line)
                    }
                    Text(
                        when (d.state) {
                            DownloadState.Running -> if (d.total > 0) "${size(d.received)} of ${size(d.total)}" else size(d.received)
                            DownloadState.Done -> size(d.received)
                            DownloadState.Failed -> d.problem ?: "Failed"
                            DownloadState.Cancelled -> "Cancelled"
                        }, color = T.soft, fontSize = 13.sp,
                    )
                }
                if (d.state == DownloadState.Failed || d.state == DownloadState.Cancelled) IconBtn("reload", "Retry ${d.name}", size = 20.dp) { Downloads.retry(d) }
                if (d.state == DownloadState.Running) IconBtn("close", "Cancel ${d.name}", size = 18.dp) { Downloads.cancel(d) }
                else IconBtn("close", "Remove ${d.name} from list", size = 17.dp, tint = T.soft) { Downloads.remove(d) }
            }
        }
    }
}

// ---------- settings ----------

@Composable
fun NodeSwitch(on: Boolean, change: ((Boolean) -> Unit)?) = Switch(
    on, change,
    colors = SwitchDefaults.colors(checkedTrackColor = T.accent, checkedThumbColor = Color(0xFF06101A), uncheckedTrackColor = T.line, uncheckedThumbColor = T.soft, uncheckedBorderColor = Color.Transparent),
)

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title, color = T.soft, fontSize = 14.sp, modifier = Modifier.padding(start = 26.dp, top = 22.dp, bottom = 8.dp))
    Column(Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(T.bar).padding(vertical = 4.dp), content = content)
}

@Composable
internal fun SettingRow(title: String, note: String? = null, onClick: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 58.dp).padding(horizontal = 18.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = T.text, fontSize = 16.sp)
            if (note != null) Text(note, color = T.soft, fontSize = 13.sp, lineHeight = 18.sp)
        }
        trailing()
    }
}

@Composable
internal fun Toggle(title: String, note: String?, on: Boolean, set: (Boolean) -> Unit) = SettingRow(title, note, { set(!on) }) { NodeSwitch(on, null) }

@Composable
fun SettingsScreen(a: MainActivity) = Column(Modifier.fillMaxSize()) {
    val t = T
    var engines by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    PanelTop("Settings", a)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Group("Look") {
            Text("Theme: ${t.label}", color = t.text, fontSize = 16.sp, modifier = Modifier.padding(start = 18.dp, top = 12.dp))
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                nodeThemes.forEach { n ->
                    val on = n.id == t.id
                    Box(
                        Modifier.size(52.dp).clip(CircleShape).border(2.dp, if (on) t.text else Color.Transparent, CircleShape).padding(6.dp).clip(CircleShape).background(n.main).border(1.dp, n.line, CircleShape)
                            .clickable(onClickLabel = "Use ${n.label}") { Prefs.chooseTheme(n.id) },
                        contentAlignment = Alignment.Center,
                    ) { Box(Modifier.size(20.dp).clip(CircleShape).background(n.accent)); if (on) NodeIcon("check", n.label, size = 14.dp, tint = Color(0xFF06101A)) }
                }
            }
            Toggle("Dark websites", "Asks sites that have a dark design to use it", Prefs.darkSites, Prefs::useDarkSites)
            Toggle("Intro sound", "Silent mode always keeps the intro quiet", Prefs.introSound, Prefs::useIntroSound)
        }
        Group("Browsing") {
            val name = Address.engines.firstOrNull { it.id == Prefs.engine }?.name ?: "Google"
            SettingRow("Search engine", name, { engines = true })
            Toggle("Reopen my tabs", "Brings back normal tabs when you open the app", Prefs.restoreTabs, Prefs::useRestoreTabs)
            SettingRow(if (a.isDefault) "Neorbit is your default" else "Make Neorbit my default", if (a.isDefault) null else "Links from other apps will open here", { if (!a.isDefault) a.becomeDefault() }) { if (a.isDefault) NodeIcon("check", null, tint = t.accent) }
        }
        Group("Video and music") {
            Toggle("Keep playing in the background", "Sound goes on when you leave the app or turn off the screen", Prefs.backgroundPlay, Prefs::useBackgroundPlay)
            Toggle("Floating video", "Leaving a fullscreen video shrinks it to a small window", Prefs.floatingVideo, Prefs::useFloatingVideo)
        }
        Group("Lock and profiles") {
            LockSettings(a)
            SettingRow("Profiles", Profiles.current.name, { a.screen = Screen.Profiles }) { Avatar(Profiles.current, 30.dp) }
        }
        Group("Privacy") {
            Toggle("NODE Shield", if (Shield.replaced) "Resting while uBlock Origin does the blocking" else "Blocks ads and trackers", Prefs.shield, Prefs::useShield)
            Toggle("Strict tracker blocking", "Blocks more trackers. Turn off if a site does not work", Prefs.strictTracking, Prefs::useStrictTracking)
            SettingRow("Clear browsing data", "History, cookies and saved files from sites", { clearing = true })
        }
        Text(
            "Neorbit ${BuildConfig.VERSION_NAME} by NODE Development\nFirefox engine ${BuildConfig.ENGINE_VERSION} (GeckoView, Mozilla Public License 2.0)\nNODE Shield uses the Ghostery ad-blocking engine (MPL 2.0) with EasyList and EasyPrivacy (CC BY-SA 3.0)",
            color = t.soft, fontSize = 13.sp, lineHeight = 19.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp),
        )
    }
    if (engines) NodeDialog("Search engine", { engines = false }) {
        Address.engines.forEach { e -> ChoiceRow(e.name, e.id == Prefs.engine, false) { Prefs.chooseEngine(e.id); engines = false } }
    }
    if (clearing) ClearDialog({ clearing = false }) {}
}

// ---------- dialogs ----------

@Composable
internal fun NodeDialog(title: String, onClose: () -> Unit, ok: String? = null, onOk: () -> Unit = {}, cancel: String? = "Cancel", content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(
        onDismissRequest = onClose, containerColor = T.bar, titleContentColor = T.text, textContentColor = T.soft, shape = RoundedCornerShape(24.dp),
        title = if (title.isBlank()) null else { { Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold) } },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), content = content) },
        confirmButton = { if (ok != null) TextButton(onOk) { Text(ok, color = T.accentText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) } },
        dismissButton = { if (cancel != null) TextButton(onClose) { Text(cancel, color = T.soft, fontSize = 15.sp) } },
    )
}

@Composable
private fun Confirm(title: String, text: String, ok: String, onClose: () -> Unit, onOk: () -> Unit) = NodeDialog(title, onClose, ok, onOk) { Text(text, fontSize = 15.sp, lineHeight = 21.sp) }

@Composable
internal fun ChoiceRow(label: String, on: Boolean, box: Boolean, enabled: Boolean = true, indent: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled, onClick = onClick).heightIn(min = 48.dp).padding(start = if (indent) 18.dp else 2.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = if (enabled) T.text else T.soft.copy(alpha = .5f), fontSize = 16.sp, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
        if (box) Checkbox(on, null, colors = CheckboxDefaults.colors(checkedColor = T.accent, checkmarkColor = Color(0xFF06101A)))
        else if (on) NodeIcon("check", "Selected", size = 20.dp, tint = T.accent)
    }
}

@Composable
internal fun Field(value: String, label: String, secret: Boolean = false, uri: Boolean = false, digits: Boolean = false, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().padding(top = 10.dp), singleLine = true, label = { Text(label) }, shape = RoundedCornerShape(14.dp), colors = fieldColors(),
    visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions = KeyboardOptions(keyboardType = if (digits) KeyboardType.NumberPassword else if (secret) KeyboardType.Password else if (uri) KeyboardType.Uri else KeyboardType.Text),
)

@Composable
private fun ClearDialog(onClose: () -> Unit, onCleared: () -> Unit) {
    var history by remember { mutableStateOf(true) }
    var cookies by remember { mutableStateOf(false) }
    var cache by remember { mutableStateOf(true) }
    NodeDialog("Clear browsing data", onClose, "Clear", {
        if (history) Browser.store.clearHistory()
        Browser.clearSiteData(cookies, cache)
        onClose(); onCleared()
        Browser.snack = Snack("Browsing data cleared")
    }) {
        ChoiceRow("History", history, true) { history = !history }
        ChoiceRow(if (Profiles.current.isMain && Profiles.list.size > 1) "Cookies (signs you out in every profile)" else "Cookies (signs you out of sites)", cookies, true) { cookies = !cookies }
        ChoiceRow("Cached pictures and files", cache, true) { cache = !cache }
    }
}

@Composable
fun LinkDialog(old: Page?, onRemove: () -> Unit, onClose: () -> Unit, onSave: (Page) -> Unit) {
    var name by remember { mutableStateOf(old?.title.orEmpty()) }
    var url by remember { mutableStateOf(old?.url.orEmpty()) }
    var wrong by remember { mutableStateOf(false) }
    NodeDialog(if (old == null) "Add a quick link" else "Edit quick link", onClose, "Save", {
        val real = Address.toUrl(url)
        if (real == null) wrong = true else onSave(Page(real, name.trim().ifEmpty { Address.host(real) }))
    }) {
        Field(name, "Name") { name = it.take(40) }
        Field(url, "Address", uri = true) { url = it; wrong = false }
        if (wrong) Text("Type a website address, like example.com", color = Color(0xFFFFB454), fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        if (old != null) TextButton(onRemove, Modifier.padding(top = 6.dp)) { Text("Remove this link", color = Color(0xFFFA6B83)) }
    }
}

/** Questions asked by a web page. */
@Composable
fun PromptDialog(p: PagePrompt, onDone: () -> Unit) {
    val cancel = { onDone(); p.onCancel() }
    when (p) {
        is PagePrompt.Message -> NodeDialog(p.title, cancel, p.ok, { onDone(); p.onOk() }, p.cancel) { Text(p.text, fontSize = 15.sp, lineHeight = 21.sp) }
        is PagePrompt.Text -> {
            var v by remember { mutableStateOf(p.initial) }
            NodeDialog(p.title, cancel, "OK", { onDone(); p.onOk(v) }) { Text(p.text, fontSize = 15.sp); Field(v, "Answer") { v = it } }
        }
        is PagePrompt.Login -> {
            var u by remember { mutableStateOf(p.user) }
            var w by remember { mutableStateOf("") }
            NodeDialog("Sign in", cancel, "Sign in", { onDone(); p.onOk(u, w) }) {
                Text(p.text, fontSize = 15.sp)
                if (!p.onlyPassword) Field(u, "User name") { u = it }
                Field(w, "Password", secret = true) { w = it }
            }
        }
        is PagePrompt.Choices -> {
            val picked = remember { mutableStateListOf<String>().apply { addAll(p.items.filter { it.selected && !it.header }.map { it.id }) } }
            NodeDialog(p.title, cancel, if (p.multiple) "Done" else null, { onDone(); p.onOk(picked.toList()) }) {
                p.items.forEach { i ->
                    if (i.header) Text(i.label, color = T.accentText, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                    else ChoiceRow(i.label, i.id in picked, p.multiple, i.enabled, i.indent) {
                        if (p.multiple) { if (!picked.remove(i.id)) picked.add(i.id) } else { onDone(); p.onOk(listOf(i.id)) }
                    }
                }
            }
        }
        is PagePrompt.Colour -> {
            val colours = listOf("#000000", "#5f6b7a", "#ffffff", "#e5484d", "#f76b15", "#ffc53d", "#30a46c", "#12a594", "#0090ff", "#3e63dd", "#8e4ec6", "#d6409f")
            var v by remember { mutableStateOf(p.initial) }
            NodeDialog("Pick a colour", cancel, "Use colour", { onDone(); p.onOk(v) }) {
                colours.chunked(6).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        row.forEach { c -> Box(Modifier.size(38.dp).clip(CircleShape).background(Color(android.graphics.Color.parseColor(c))).border(if (c.equals(v, true)) 3.dp else 1.dp, if (c.equals(v, true)) T.text else T.line, CircleShape).clickable(onClickLabel = c) { v = c }) }
                    }
                }
            }
        }
        is PagePrompt.Date -> DateDialog(p, onDone)
    }
}

/** Uses the phone's own date and time pickers. */
@Composable
private fun DateDialog(p: PagePrompt.Date, onDone: () -> Unit) {
    val context = LocalContext.current
    DisposableEffect(p) {
        var answered = false
        val finish = { v: String? -> if (!answered) { answered = true; onDone(); if (v == null) p.onCancel() else p.onOk(v) } }
        val now = Calendar.getInstance()
        Regex("""(\d{4})-(\d{2})(?:-(\d{2}))?""").find(p.initial)?.let { m ->
            now.set(m.groupValues[1].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[3].toIntOrNull() ?: 1)
        }
        Regex("""(\d{2}):(\d{2})""").find(p.initial)?.let { m -> now.set(Calendar.HOUR_OF_DAY, m.groupValues[1].toInt()); now.set(Calendar.MINUTE, m.groupValues[2].toInt()) }
        fun time(prefix: String) = TimePickerDialog(context, { _, h, m -> finish(prefix + "%02d:%02d".format(java.util.Locale.US, h, m)) }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), android.text.format.DateFormat.is24HourFormat(context))
            .apply { setOnCancelListener { finish(null) }; show() }
        val first = if (p.type == DateTimePrompt.Type.TIME) time("") else DatePickerDialog(context, { _, y, m, d ->
            val date = "%04d-%02d-%02d".format(java.util.Locale.US, y, m + 1, d)
            when (p.type) {
                DateTimePrompt.Type.MONTH -> finish(date.take(7))
                DateTimePrompt.Type.WEEK -> {
                    val day = java.time.LocalDate.of(y, m + 1, d)
                    val iso = java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR
                    finish("%04d-W%02d".format(java.util.Locale.US, day.get(java.time.temporal.IsoFields.WEEK_BASED_YEAR), day.get(iso)))
                }
                DateTimePrompt.Type.DATETIME_LOCAL -> time("${date}T")
                else -> finish(date)
            }
        }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).apply { setOnCancelListener { finish(null) }; show() }
        onDispose { runCatching { first.dismiss() } }
    }
}
