package com.nodedev.browser

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * A profile's own passcode. Only a slow, salted fingerprint of it is stored, never the passcode itself,
 * so nobody (Neorbit included) can read it back.
 */
object Passcode {
    const val MIN = 4
    const val MAX = 12
    private const val ROUNDS = 50_000

    fun lengthOk(code: String) = code.length in MIN..MAX && code.all { it in '0'..'9' }

    fun seal(code: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val b = Base64.getEncoder()
        return "1:$ROUNDS:${b.encodeToString(salt)}:${b.encodeToString(stretch(code, salt, ROUNDS))}"
    }

    fun matches(sealed: String, code: String): Boolean = runCatching {
        val (_, rounds, salt, want) = sealed.split(':')
        val b = Base64.getDecoder()
        MessageDigest.isEqual(b.decode(want), stretch(code, b.decode(salt), rounds.toInt()))
    }.getOrDefault(false)

    private fun stretch(code: String, salt: ByteArray, rounds: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(code.toCharArray(), salt, rounds, 256)).encoded

    /** Seconds to wait after this many wrong tries in a row. */
    fun pause(wrong: Int) = when { wrong < 5 -> 0; wrong < 8 -> 30; wrong < 10 -> 120; else -> 600 }
}

/** A question for a profile's passcode, asked before opening or changing that profile. */
class PasscodeAsk(val profile: Profile, val title: String, val done: () -> Unit)

/** Asks for proof that the owner is here: the profile's passcode, or the phone's own lock. */
fun MainActivity.prove(p: Profile, title: String, done: () -> Unit) {
    when {
        p.code != null -> asking = PasscodeAsk(p, title, done)
        p.locked -> confirmIdentity(title) { ok -> if (ok) done() }
        else -> done()
    }
}

@Composable
fun PasscodeQuestion(a: MainActivity, ask: PasscodeAsk) {
    BackHandler { a.asking = null }
    PasscodePad(a, ask.profile, ask.title, onCancel = { a.asking = null }) { a.asking = null; ask.done() }
}

/** The number pad. [onCancel] is null when there is nowhere to go back to, as on the lock screen. */
@Composable
fun PasscodePad(a: MainActivity, p: Profile, title: String, onCancel: (() -> Unit)?, onOk: () -> Unit) {
    val t = T
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    var forgot by remember { mutableStateOf(false) }
    var wait by remember { mutableIntStateOf(Profiles.waitFor(p)) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(wait > 0) { while (wait > 0) { delay(500); wait = Profiles.waitFor(p) } }

    fun check() {
        val sealed = p.code ?: return
        if (busy || wait > 0 || code.length < Passcode.MIN) return
        busy = true
        // Counted before checking, so closing the app in the middle does not give a free try.
        Profiles.countTry(p)
        val typed = code
        scope.launch {
            val begun = System.nanoTime()
            val ok = withContext(Dispatchers.Default) { Passcode.matches(sealed, typed) }
            if (BuildConfig.DEBUG) android.util.Log.i("NodeBrowser", "PASSCODE checked in ${(System.nanoTime() - begun) / 1_000_000} ms")
            busy = false
            code = ""
            if (ok) { Profiles.clearTries(p); onOk() }
            else { wrong = true; wait = Profiles.waitFor(p); haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
        }
    }
    val finger = { a.confirmIdentity(title) { ok -> if (ok) { Profiles.clearTries(p); onOk() } } }

    Column(
        Modifier.fillMaxSize().background(t.main).noClickThrough().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Avatar(p, 58.dp)
        Text(title, color = t.text, fontSize = 21.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 16.dp))
        Text(
            when {
                busy -> "Checking…"
                wait >= 60 -> "Too many wrong tries. Wait ${(wait + 59) / 60} minutes."
                wait > 0 -> "Too many wrong tries. Wait $wait seconds."
                wrong -> "Wrong passcode. Try again."
                else -> "Enter the passcode"
            },
            color = if (!busy && (wait > 0 || wrong)) Color(0xFFFA6B83) else t.soft, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp),
        )
        Row(Modifier.height(58.dp).semantics { contentDescription = "${code.length} numbers typed" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            repeat(maxOf(Passcode.MIN, code.length)) { i -> Box(Modifier.size(12.dp).clip(CircleShape).background(if (i < code.length) t.accent else t.line)) }
        }
        listOf("123", "456", "789", "<0>").forEach { row ->
            Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                row.forEach { key ->
                    val on = !busy && wait == 0 && when (key) { '<' -> code.isNotEmpty(); '>' -> code.length >= Passcode.MIN; else -> code.length < Passcode.MAX }
                    val main = key == '>' && on
                    Box(
                        Modifier.size(70.dp).clip(CircleShape).background(if (main) t.accent else if (key == '<' || key == '>') Color.Transparent else t.bar)
                            .semantics { if (key == '<') contentDescription = "Delete number" else if (key == '>') contentDescription = "Unlock" }
                            .clickable(on) {
                                when (key) { '<' -> code = code.dropLast(1); '>' -> check(); else -> { wrong = false; code += key } }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        when (key) {
                            '<' -> NodeIcon("back", null, tint = if (on) t.text else t.line)
                            '>' -> NodeIcon("check", null, size = 28.dp, tint = if (main) Color(0xFF06101A) else t.line)
                            else -> Text(key.toString(), color = if (wait > 0) t.line else t.text, fontSize = 27.sp)
                        }
                    }
                }
            }
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onCancel != null) TextButton(onCancel) { Text("Cancel", color = t.soft, fontSize = 15.sp) }
            if (p.locked) TextButton(finger) { Text("Use fingerprint", color = t.accentText, fontSize = 15.sp) }
            TextButton({ forgot = true }) { Text("Forgot it?", color = t.soft, fontSize = 15.sp) }
        }
    }
    if (forgot) ForgotDialog(a, p) { forgot = false }
}

@Composable
private fun ForgotDialog(a: MainActivity, p: Profile, onClose: () -> Unit) {
    if (p.isMain) NodeDialog("Forgot the passcode?", onClose, "App settings", {
        onClose()
        runCatching { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", a.packageName, null))) }
    }) {
        Text("For your safety, a passcode cannot be read or reset by anyone. The only way in is to start over: in your phone's settings for Neorbit, open Storage and clear the data. This deletes everything in Neorbit, in every profile. Files you downloaded stay on your phone.", fontSize = 15.sp, lineHeight = 21.sp)
    } else NodeDialog("Forgot the passcode?", onClose, "Delete ${p.name}", {
        a.confirmIdentity("Delete ${p.name}") { ok -> if (ok) { onClose(); a.asking = null; Browser.abandonProfile(p); a.updateSecure() } }
    }) {
        Text("For your safety, a passcode cannot be read or reset by anyone. You can delete this profile and make a new one. Its logins, bookmarks, history, notes, workspaces and tabs are deleted for good. Your other profiles stay as they are.", fontSize = 15.sp, lineHeight = 21.sp)
    }
}
