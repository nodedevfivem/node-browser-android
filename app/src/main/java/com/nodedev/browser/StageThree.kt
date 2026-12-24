package com.nodedev.browser

import android.app.KeyguardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private val red = Color(0xFFFA6B83)

// ---------- lock ----------

@Composable
fun LockCover(a: MainActivity, onlyPrivate: Boolean) {
    val p = Profiles.current
    if (!onlyPrivate && p.code != null) {
        // The profile's own passcode comes first. Fingerprint only helps if this profile allows it.
        LaunchedEffect(AppLock.event, a.showIntro) {
            if (!a.showIntro && p.locked) { delay(350); if (a.resumed && AppLock.locked) a.confirmIdentity("Unlock Neorbit") { ok -> if (ok) AppLock.unlocked() } }
        }
        BackHandler { a.moveTaskToBack(true) }
        key(p.id, AppLock.event) { PasscodePad(a, p, if (p.isMain && Profiles.list.size == 1) "Neorbit is locked" else "${p.name} is locked", null) { AppLock.unlocked() } }
        return
    }
    val t = T
    val ask = { a.confirmIdentity(if (onlyPrivate) "Unlock private tabs" else "Unlock Neorbit") { ok -> if (ok) AppLock.unlocked() } }
    // Ask by itself once the intro is over, but only once. After "Cancel" the button is there.
    LaunchedEffect(AppLock.event, a.showIntro) {
        if (!a.showIntro) { delay(350); if (a.resumed && AppLock.hides(Browser.current)) ask() }
    }
    BackHandler { a.moveTaskToBack(true) }
    Column(
        Modifier.fillMaxSize().background(t.main).noClickThrough().windowInsetsPadding(WindowInsets.safeDrawing).padding(32.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (onlyPrivate) NodeIcon("private", null, size = 60.dp, tint = t.accent) else Image(painterResource(R.drawable.logo), "Neorbit", Modifier.height(170.dp))
        Spacer(Modifier.height(30.dp))
        Text(if (onlyPrivate) "Private tabs are locked" else "Neorbit is locked", color = t.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        if (!onlyPrivate && Profiles.list.size > 1) Text(Profiles.current.name, color = t.soft, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(28.dp))
        BigButton("Unlock", "finger") { ask() }
        if (onlyPrivate) TextButton({ Browser.tabs.lastOrNull { !it.isPrivate }?.let(Browser::select) ?: Browser.newTab() }, Modifier.padding(top = 10.dp)) { Text("Go to my normal tabs", color = t.accentText, fontSize = 15.sp) }
    }
}

@Composable
fun BigButton(label: String, icon: String? = null, onClick: () -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(18.dp)).background(T.accent).clickable(onClick = onClick).padding(horizontal = 30.dp, vertical = 15.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) NodeIcon(icon, null, size = 22.dp, tint = Color(0xFF06101A))
        Text(label, color = Color(0xFF06101A), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun ColumnScope.LockSettings(a: MainActivity) {
    var delays by remember { mutableStateOf(false) }
    fun change(title: String, act: () -> Unit) {
        if (!a.getSystemService(KeyguardManager::class.java).isDeviceSecure) Browser.snack = Snack("First set a fingerprint, PIN or pattern in your phone's own settings.")
        else a.confirmIdentity(title) { ok -> if (ok) act() }
    }
    Toggle("Lock Neorbit", "Fingerprint, face or your phone's PIN to open the app", Prefs.lockApp) { on -> change(if (on) "Turn on the lock" else "Turn off the lock") { Prefs.useLockApp(on); a.updateSecure() } }
    Toggle("Lock private tabs", "Asks again before showing private tabs you left open", Prefs.lockPrivate) { on -> change(if (on) "Turn on the lock" else "Turn off the lock") { Prefs.useLockPrivate(on); if (!on) AppLock.noPrivateTabs() } }
    if (Prefs.lockApp || Prefs.lockPrivate || Profiles.list.any { it.guarded }) SettingRow("Lock again", delayName(Prefs.lockDelay), { delays = true })
    if (delays) NodeDialog("Lock again", { delays = false }) {
        listOf(0, 60, 300, 1800).forEach { s -> ChoiceRow(delayName(s), s == Prefs.lockDelay, false) { delays = false; change("Change the lock") { Prefs.useLockDelay(s) } } }
    }
}

private fun delayName(s: Int) = when (s) { 0 -> "As soon as I leave"; 60 -> "After 1 minute"; 300 -> "After 5 minutes"; else -> "After 30 minutes" }

// ---------- profiles ----------

@Composable
fun Avatar(p: Profile, size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(p.tint), contentAlignment = Alignment.Center) {
        Text(p.name.take(1).uppercase(), color = Color(0xFF06101A), fontSize = (size.value * .45f).sp, lineHeight = (size.value * .5f).sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun ProfilesScreen(a: MainActivity) = Column(Modifier.fillMaxSize()) {
    val t = T
    var editing by remember { mutableStateOf<Profile?>(null) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Profile?>(null) }
    var switching by remember { mutableStateOf<Profile?>(null) }

    fun go(p: Profile) { if (Browser.switchProfile(p)) { a.screen = Screen.None; a.updateSecure(); Browser.snack = Snack("You are now in ${p.name}") } }
    fun enter(p: Profile) { a.prove(p, "Open ${p.name}") { go(p) } }
    fun choose(p: Profile) { if (Browser.tabs.any { it.isPrivate }) switching = p else enter(p) }
    // Changing a locked profile needs the same proof as opening it.
    fun guarded(p: Profile, act: () -> Unit) { a.prove(p, "Change ${p.name}", act) }

    PanelTop("Profiles", a)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Text("Each profile has its own logins, bookmarks, history, notes, workspaces and tabs.", color = t.soft, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        Profiles.list.forEach { p ->
            val on = p.id == Profiles.current.id
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 5.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(t.bar)
                    .border(if (on) 2.dp else 0.dp, if (on) t.accent else Color.Transparent, RoundedCornerShape(20.dp))
                    .clickable(!on, onClickLabel = "Switch to ${p.name}") { choose(p) }.padding(start = 16.dp, end = 6.dp).heightIn(min = 76.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(p, 42.dp)
                Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                    Text(p.name, color = t.text, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val note = listOfNotNull("In use now".takeIf { on }, "Locked".takeIf { p.guarded }).joinToString(", ")
                    Text(note.ifEmpty { "Tap to switch" }, color = t.soft, fontSize = 13.sp)
                }
                IconBtn("edit", "Edit ${p.name}", size = 20.dp, tint = t.soft) { guarded(p) { editing = p } }
            }
        }
        if (Profiles.list.size < Profiles.LIMIT) Row(
            Modifier.padding(horizontal = 14.dp, vertical = 5.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).border(1.5.dp, t.line, RoundedCornerShape(20.dp)).clickable { adding = true }.padding(horizontal = 16.dp).heightIn(min = 64.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) { NodeIcon("plus", null, tint = t.accent) }
            Text("Add a profile", color = t.text, fontSize = 16.sp, modifier = Modifier.padding(start = 16.dp))
        }
        Text("Settings, themes and extensions are the same in every profile.", color = t.soft, fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.padding(24.dp))
    }

    if (adding || editing != null) ProfileDialog(a, editing, onClose = { adding = false; editing = null }, onRemove = { removing = editing; editing = null }) { name, color, locked, code ->
        val old = editing
        if (old == null) enterNew(Profiles.add(name, color, locked, code), a) else Profiles.change(old.copy(name = name, color = color, locked = locked, code = code))
        a.updateSecure()
        adding = false; editing = null
    }
    removing?.let { p ->
        NodeDialog("Delete ${p.name}?", { removing = null }, "Delete", { removing = null; Browser.deleteProfile(p) }) {
            Text("Its logins, bookmarks, history, notes, workspaces and tabs are deleted for good. Files you downloaded stay on your phone.", fontSize = 15.sp, lineHeight = 21.sp)
        }
    }
    switching?.let { p ->
        NodeDialog("Switch to ${p.name}?", { switching = null }, "Switch", { switching = null; enter(p) }) { Text("Your private tabs will close.", fontSize = 15.sp) }
    }
}

private fun enterNew(p: Profile, a: MainActivity) {
    // Whoever just made it does not have to prove themselves again.
    if (Browser.tabs.none { it.isPrivate } && Browser.switchProfile(p)) { a.screen = Screen.None; Browser.snack = Snack("${p.name} is ready") }
}

@Composable
private fun ProfileDialog(a: MainActivity, old: Profile?, onClose: () -> Unit, onRemove: () -> Unit, onSave: (String, Int, Boolean, String?) -> Unit) {
    var name by remember { mutableStateOf(old?.name.orEmpty()) }
    var color by remember { mutableIntStateOf(old?.color ?: (Profiles.list.maxOf { it.color } + 1).mod(Profiles.colors.size)) }
    var locked by remember { mutableStateOf(old?.locked == true) }
    var coded by remember { mutableStateOf(old?.code != null) }
    var changing by remember { mutableStateOf(old?.code == null) }
    var one by remember { mutableStateOf("") }
    var two by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var tried by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val problem = when {
        !coded || !changing || (one.isEmpty() && two.isEmpty()) -> null
        !Passcode.lengthOk(one) -> "Use ${Passcode.MIN} to ${Passcode.MAX} numbers."
        two.isNotEmpty() && one != two && !(two.length < one.length && one.startsWith(two)) -> "The two passcodes are different."
        else -> null
    }
    val ready = name.isNotBlank() && !saving && (!coded || !changing || (Passcode.lengthOk(one) && one == two))
    NodeDialog(if (old == null) "New profile" else "Edit profile", onClose, if (old == null) "Create" else "Save", {
        if (ready) {
            saving = true
            scope.launch {
                val code = if (!coded) null else if (!changing) old?.code else withContext(Dispatchers.Default) { Passcode.seal(one) }
                onSave(name.trim(), color, locked, code)
            }
        } else if (coded && changing && name.isNotBlank()) tried = true
    }) {
        Field(name, "Name") { name = it.take(24) }
        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Profiles.colors.forEachIndexed { i, c ->
                Box(Modifier.size(38.dp).clip(CircleShape).background(c).clickable(onClickLabel = "Colour ${i + 1}") { color = i }, contentAlignment = Alignment.Center) { if (i == color) NodeIcon("check", "Chosen", size = 20.dp, tint = Color(0xFF06101A)) }
            }
        }
        ChoiceRow("Lock with fingerprint or phone PIN", locked, true) {
            if (locked) locked = false
            else if (a.getSystemService(KeyguardManager::class.java).isDeviceSecure) locked = true
            else Browser.snack = Snack("First set a fingerprint, PIN or pattern in your phone's own settings.")
        }
        ChoiceRow("Lock with a passcode", coded, true) { coded = !coded; one = ""; two = ""; tried = false; changing = !(coded && old?.code != null) }
        if (coded && !changing) TextButton({ changing = true }) { Text("Change the passcode", color = T.accentText, fontSize = 15.sp) }
        if (coded && changing) {
            Field(one, "New passcode", secret = true, digits = true) { one = it.filter { c -> c in '0'..'9' }.take(Passcode.MAX) }
            Field(two, "Same passcode again", secret = true, digits = true) { two = it.filter { c -> c in '0'..'9' }.take(Passcode.MAX) }
            val note = problem ?: if (tried && !ready) "Type a passcode of ${Passcode.MIN} to ${Passcode.MAX} numbers, two times." else null
            Text(note ?: "Remember it well. A forgotten passcode cannot be reset.", color = if (note != null) red else T.soft, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 8.dp))
        }
        if (locked && coded) Text("Either one opens this profile.", color = T.soft, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        if (old != null && !old.isMain && old.id != Profiles.current.id) TextButton(onRemove, Modifier.padding(top = 4.dp)) { Text("Delete this profile", color = red, fontSize = 15.sp) }
        else if (old != null && !old.isMain) Text("To delete this profile, switch to another one first.", color = T.soft, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
    }
}

// ---------- notes ----------

@Composable
fun NotesScreen(a: MainActivity) {
    val open = Notes.open
    if (open != null) { NoteEditor(a, open); return }
    val t = T
    var filter by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        PanelTop("Notes", a, "New note") { Notes.create() }
        val all = Browser.store.notes
        if (all.isEmpty()) Empty("note", "No notes yet", "Write something down, or save a page from the menu.", Modifier.weight(1f))
        else {
            SearchField(filter, "Search notes") { filter = it }
            val f = filter.trim()
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(all.filter { f.isEmpty() || it.title.contains(f, true) || it.body.contains(f, true) }, key = { it.id }) { n ->
                    Row(Modifier.animateItem().fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(t.bar).clickable { Notes.edit(n) }.padding(start = 18.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 14.dp)) {
                            Text(n.label, color = t.text, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val rest = if (n.title.isBlank()) n.body.trim().substringAfter('\n', "") else n.body
                            if (rest.isNotBlank()) Text(rest.take(300).replace(Regex("\\s+"), " ").trim(), color = t.soft, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                            Text(shortTime(n.time), color = t.soft.copy(alpha = .75f), fontSize = 12.sp, modifier = Modifier.padding(top = 5.dp))
                        }
                        IconBtn("pin", if (n.pinned) "Unpin ${n.label}" else "Pin ${n.label}", size = 19.dp, tint = if (n.pinned) t.accent else t.soft, filled = n.pinned) { Browser.store.saveNote(n.copy(pinned = !n.pinned)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun NoteEditor(a: MainActivity, n: Note) {
    val t = T
    BackHandler { Notes.close() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(n.id) { if (n.title.isBlank() && n.body.isBlank()) focus.requestFocus() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn("back", "Back to notes") { Notes.close() }
            Text("Saves by itself", color = t.soft, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(start = 6.dp))
            IconBtn("share", "Share note", enabled = n.body.isNotBlank() || n.title.isNotBlank(), size = 21.dp) { a.share(listOf(n.title, n.body).filter { it.isNotBlank() }.joinToString("\n\n")) }
            IconBtn("trash", "Delete note", size = 21.dp) { if (n.title.isBlank() && n.body.isBlank()) Notes.close() else Notes.delete(n) }
        }
        BasicTextField(
            n.title, { Notes.type(it, n.body) }, Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 6.dp).semantics { contentDescription = "Title" }, singleLine = true,
            textStyle = TextStyle(color = t.text, fontSize = 23.sp, fontWeight = FontWeight.SemiBold), cursorBrush = SolidColor(t.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            decorationBox = { field -> Box { if (n.title.isEmpty()) Text("Title", color = t.soft.copy(alpha = .6f), fontSize = 23.sp); field() } },
        )
        BasicTextField(
            n.body, { Notes.type(n.title, it) }, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp).focusRequester(focus).semantics { contentDescription = "Note" },
            textStyle = TextStyle(color = t.text, fontSize = 16.sp, lineHeight = 24.sp), cursorBrush = SolidColor(t.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            decorationBox = { field -> Box(Modifier.fillMaxSize()) { if (n.body.isEmpty()) Text("Write here", color = t.soft.copy(alpha = .6f), fontSize = 16.sp); field() } },
        )
        val links = remember(n.body) { Address.links(n.body) }
        if (links.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().heightIn(max = 170.dp).background(t.bar)) {
            items(links) { url ->
                Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Open link") { Notes.close(); a.screen = Screen.None; Browser.newTab(url) }.padding(horizontal = 22.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    NodeIcon("external", null, size = 18.dp, tint = t.accent)
                    Text(url.substringAfter("://").removePrefix("www."), color = t.accentText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 14.dp))
                }
            }
        }
    }
}

@Composable
fun SaveToNoteDialog(url: String, title: String, onClose: () -> Unit) {
    NodeDialog("Save page to", onClose) {
        ChoiceRow("New note", false, false) { onClose(); Notes.addPage(url, title, null) }
        Browser.store.notes.take(8).forEach { n -> ChoiceRow(n.label, false, false) { onClose(); Notes.addPage(url, title, n) } }
    }
}

private fun shortTime(time: Long): String {
    val day = DateFormat.getDateInstance(DateFormat.MEDIUM)
    val date = Date(time)
    return if (day.format(date) == day.format(Date())) DateFormat.getTimeInstance(DateFormat.SHORT).format(date) else day.format(date)
}

// ---------- workspaces ----------

@Composable
fun WorkspacesScreen(a: MainActivity) = Column(Modifier.fillMaxSize()) {
    val t = T
    var naming by remember { mutableStateOf<Workspace?>(null) }
    var saving by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<Long?>(null) }
    var updating by remember { mutableStateOf<Workspace?>(null) }
    val all = Browser.store.workspaces
    val now = Browser.tabs.filter { !it.isPrivate && Address.isWeb(it.url) }
    PanelTop("Workspaces", a, if (now.isEmpty()) null else "Save tabs") { saving = true }
    if (all.isEmpty()) Empty("layers", "No workspaces yet", if (now.isEmpty()) "Open the pages you use together, then come back and save them as one workspace." else "Save the ${now.size} page${if (now.size == 1) "" else "s"} you have open, and bring them all back with one tap.", Modifier.weight(1f))
    else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(all, key = { it.id }) { w ->
            val show = opened == w.id
            Column(Modifier.animateItem().fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(t.bar)) {
                Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (show) "Show less" else "Show options") { opened = if (show) null else w.id }.padding(start = 18.dp, end = 10.dp).heightIn(min = 74.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                        Text(w.name, color = t.text, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${w.pages.size} page${if (w.pages.size == 1) "" else "s"}: " + w.pages.map { Address.host(it.url) }.distinct().joinToString(", "), color = t.soft, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text("Open", color = Color(0xFF06101A), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(t.accent).clickable(onClickLabel = "Open ${w.name}") { a.screen = Screen.None; Browser.openWorkspace(w, true) }.padding(horizontal = 18.dp, vertical = 10.dp))
                }
                if (show) {
                    w.pages.take(12).forEach { p -> Text(p.title.ifBlank { Address.host(p.url) }, color = t.soft, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 18.dp, vertical = 3.dp)) }
                    if (w.pages.size > 12) Text("and ${w.pages.size - 12} more", color = t.soft, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 3.dp))
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(Modifier.padding(horizontal = 6.dp, vertical = 6.dp)) {
                        TextButton({ a.screen = Screen.None; Browser.openWorkspace(w, false) }) { Text("Add to my tabs", color = t.accentText, fontSize = 15.sp) }
                        if (now.isNotEmpty()) TextButton({ updating = w }) { Text("Replace with open tabs", color = t.accentText, fontSize = 15.sp) }
                        TextButton({ naming = w }) { Text("Rename", color = t.accentText, fontSize = 15.sp) }
                        TextButton({
                            val home = Browser.store
                            home.removeWorkspace(w.id)
                            Browser.snack = Snack("Workspace deleted", "Undo") { if (home === Browser.store) home.saveWorkspace(w) }
                        }) { Text("Delete", color = red, fontSize = 15.sp) }
                    }
                }
            }
        }
    }
    if (saving) NameDialog("Save ${now.size} page${if (now.size == 1) "" else "s"} as a workspace", "", "Save", { saving = false }) { name ->
        saving = false
        Browser.store.saveWorkspace(Browser.captureWorkspace(Browser.nextId(), name))
        Browser.snack = Snack("$name saved")
    }
    naming?.let { w -> NameDialog("Rename workspace", w.name, "Save", { naming = null }) { naming = null; Browser.store.saveWorkspace(w.copy(name = it)) } }
    updating?.let { w ->
        NodeDialog("Replace ${w.name}?", { updating = null }, "Replace", { updating = null; Browser.store.saveWorkspace(Browser.captureWorkspace(w.id, w.name)); Browser.snack = Snack("${w.name} updated") }) {
            Text("It will hold the ${now.size} page${if (now.size == 1) "" else "s"} you have open now.", fontSize = 15.sp)
        }
    }
}

@Composable
private fun NameDialog(title: String, start: String, ok: String, onClose: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(start) }
    NodeDialog(title, onClose, ok, { if (name.isNotBlank()) onSave(name.trim()) }) { Field(name, "Name") { name = it.take(60) } }
}
