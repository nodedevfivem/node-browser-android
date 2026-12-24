package com.nodedev.browser

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.compose.BackHandler
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension

fun shieldNote(tab: Tab) = when {
    Shield.replaced -> "uBlock Origin is on"
    !Prefs.shield || Shield.offFor(tab.url) -> "Off"
    tab.blocked > 0 -> "${tab.blocked} blocked"
    else -> "On"
}

/** Opened from the lock in the address bar: connection, and ad blocking for this one site. */
@Composable
fun SiteSheet(a: MainActivity, tab: Tab?) {
    if (tab == null || !Address.isWeb(tab.url)) { LaunchedEffect(Unit) { a.screen = Screen.None }; return }
    val t = T
    val host = Address.host(tab.url)
    Text(host, color = t.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
    Row(Modifier.padding(horizontal = 22.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        NodeIcon(if (tab.secure) "lock" else "warning", null, tint = if (tab.secure) t.soft else Color(0xFFFFB454))
        Text(if (tab.secure) "Your connection to this site is private." else "This connection is not private. Do not type passwords here.", color = t.soft, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(start = 18.dp))
    }
    val on = Shield.on && !Shield.offFor(tab.url)
    if (Shield.replaced) SheetRow("shield", "uBlock Origin is blocking ads here") { a.screen = Screen.Extensions }
    else if (!Prefs.shield) SheetRow("shield", "Turn on NODE Shield") { Prefs.useShield(true); tab.session?.reload() }
    else {
        SheetRow("shield", "NODE Shield on this site", trailing = { NodeSwitch(on, null) }) { Shield.setFor(tab, !on) }
        Text(
            when {
                !on -> "Ads and trackers are allowed here. Other sites are still protected."
                tab.blocked == 0 -> "Nothing blocked on this page so far."
                else -> "${tab.blocked} ad${if (tab.blocked == 1) "" else "s"} and trackers blocked on this page. If something looks broken, turn this off."
            },
            color = t.soft, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(start = 62.dp, end = 22.dp, bottom = 14.dp),
        )
    }
}

@Composable
fun AddonIcon(id: String, size: Int) {
    val b = Addons.icons[id]
    if (b != null) Image(b.asImageBitmap(), null, Modifier.size(size.dp)) else NodeIcon("extensions", null, size = size.dp, tint = T.soft)
}

@Composable
fun ExtensionsScreen(a: MainActivity) = Column(Modifier.fillMaxSize()) {
    val t = T
    var removing by remember { mutableStateOf<WebExtension?>(null) }
    var opened by remember { mutableStateOf<String?>(null) }
    PanelTop("Extensions", a, "Browse all") { a.screen = Screen.None; Browser.newTab("https://addons.mozilla.org/android/") }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Addons.installing?.let { name ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), t.accent, 2.dp)
                Text("Getting $name", color = t.text, fontSize = 15.sp, modifier = Modifier.padding(start = 16.dp))
            }
        }
        Addons.list.forEach { e ->
            val open = opened == e.id
            Column(Modifier.padding(horizontal = 14.dp, vertical = 5.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(t.bar)) {
                Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Show less" else "Show options") { opened = if (open) null else e.id }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    AddonIcon(e.id, 32)
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        Text(e.metaData.name.orEmpty(), color = t.text, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Version ${e.metaData.version}", color = t.soft, fontSize = 13.sp)
                    }
                    Box(Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClickLabel = "Turn ${e.metaData.name} on or off") { Addons.setOn(e, !e.metaData.enabled) }) { NodeSwitch(e.metaData.enabled, null) }
                }
                if (open) {
                    e.metaData.description?.let { Text(it, color = t.soft, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(horizontal = 18.dp)) }
                    ChoiceLine("Use in private tabs", e.metaData.allowedInPrivateBrowsing) { Addons.setPrivate(e, !e.metaData.allowedInPrivateBrowsing) }
                    Row(Modifier.padding(horizontal = 8.dp).padding(bottom = 8.dp)) {
                        if (e.metaData.enabled && e.metaData.optionsPageUrl != null) TextButton({ Addons.options(e) }) { Text("Settings", color = t.accentText, fontSize = 15.sp) }
                        TextButton({ removing = e }) { Text("Remove", color = Color(0xFFFA6B83), fontSize = 15.sp) }
                    }
                }
            }
        }
        val more = Addons.picks.filter { p -> Addons.list.none { it.id == p.id } }
        if (more.isNotEmpty()) {
            Text(if (Addons.list.isEmpty()) "Popular extensions" else "More to try", color = t.soft, fontSize = 14.sp, modifier = Modifier.padding(start = 26.dp, top = 18.dp, bottom = 8.dp))
            Column(Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(t.bar)) {
                more.forEach { p ->
                    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp).heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                            Text(p.name, color = t.text, fontSize = 16.sp)
                            Text(p.about, color = t.soft, fontSize = 13.sp, lineHeight = 18.sp)
                        }
                        val busy = Addons.installing != null
                        TextButton({ Addons.install(p) }, enabled = !busy) { Text("Add", color = if (busy) t.soft else t.accentText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
        Text("Extensions come from Mozilla's store and are made by other developers. Add only the ones you need: each one uses some memory.", color = t.soft, fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.padding(24.dp))
    }
    removing?.let { e ->
        NodeDialog("Remove ${e.metaData.name}?", { removing = null }, "Remove", { removing = null; Addons.remove(e) }) { Text("Its settings are deleted too.", fontSize = 15.sp) }
    }
}

@Composable
private fun ChoiceLine(label: String, on: Boolean, change: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = change).padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = T.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
        NodeSwitch(on, null)
    }
}

/** The small window an extension opens when you tap its button. */
@Composable
fun AddonPopupPanel(p: AddonPopup) {
    if (Addons.popup === p) BackHandler { Addons.closePopup() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn("back", "Close ${p.name}") { Addons.closePopup() }
            Text(p.name, color = T.text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
        }
        key(p) {
            AndroidView(
                factory = { c -> GeckoView(c).apply { setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW); setSession(p.session) } },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                onRelease = { it.releaseSession() },
            )
        }
    }
}

@Composable
fun AddonAskDialog(a: AddonAsk) {
    var private by remember { mutableStateOf(false) }
    NodeDialog(a.title, { Addons.answer(false, false) }, a.ok, { Addons.answer(true, private) }) {
        Text("It will be able to:", fontSize = 15.sp, modifier = Modifier.padding(bottom = 6.dp))
        a.lines.forEach { line ->
            Row(Modifier.padding(vertical = 5.dp)) {
                NodeIcon("check", null, Modifier.padding(top = 2.dp), size = 17.dp, tint = T.accent)
                Text(line, color = T.text, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(start = 10.dp))
            }
        }
        if (a.privateChoice) ChoiceRow("Also use it in private tabs", private, true) { private = !private }
    }
}
