package com.nodedev.browser

import android.app.PictureInPictureParams
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle

enum class Screen { None, Tabs, Menu, Address, Bookmarks, History, Downloads, Settings, Extensions, Site }

class MainActivity : ComponentActivity() {
    companion object { const val SHOW_DOWNLOADS = "com.nodedev.browser.DOWNLOADS"; const val SHOW_MEDIA = "com.nodedev.browser.MEDIA" }

    var screen by mutableStateOf(Screen.None)
    var showIntro by mutableStateOf(false); private set
    var finding by mutableStateOf(false)
    var floating by mutableStateOf(false); private set
    var isDefault by mutableStateOf(false); private set

    private var onFiles: ((List<Uri>) -> Unit)? = null
    private var onPermissions: ((Set<String>) -> Unit)? = null

    private val oneFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> deliver(listOfNotNull(uri)) }
    private val manyFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { deliver(it) }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val done = onPermissions
        onPermissions = null
        done?.invoke(result.filterValues { it }.keys)
    }
    private val role = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { checkDefault() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        window.attributes = window.attributes.apply {
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        // A fresh open always starts with the NODE Browser intro. Coming back to the open app does not.
        showIntro = savedInstanceState == null
        Browser.start(this)
        Browser.host = this
        Browser.current?.let(::onTabChanged)
        setContent { BrowserApp(this) }
        if (savedInstanceState == null) handle(intent)
    }

    fun introDone() { showIntro = false }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        when (intent?.action) {
            SHOW_DOWNLOADS -> screen = Screen.Downloads
            SHOW_MEDIA -> MediaHub.tab?.let { screen = Screen.None; Browser.select(it) }
            Intent.ACTION_VIEW -> intent.dataString?.takeIf(Address::isWeb)?.let { openOutside(it) }
            Intent.ACTION_WEB_SEARCH -> intent.getStringExtra("query")?.takeIf { it.isNotBlank() }?.let { openOutside(Address.resolve(it, Prefs.engine)) }
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }?.let { text ->
                val link = Regex("""https?://\S+""", RegexOption.IGNORE_CASE).find(text)?.value
                openOutside(link ?: Address.resolve(text.take(500), Prefs.engine))
            }
        }
    }

    private fun openOutside(url: String) {
        screen = Screen.None
        val now = Browser.current
        if (now != null && now.isHome && !now.isPrivate) Browser.load(url, now) else Browser.newTab(url)
    }

    override fun onStart() { super.onStart(); Browser.host = this; Browser.onAppVisible(true); checkDefault() }
    override fun onStop() { super.onStop(); showIntro = false; Browser.onAppVisible(false) }
    override fun onTrimMemory(level: Int) { super.onTrimMemory(level); if (level >= TRIM_MEMORY_BACKGROUND) Browser.freeMemory() }
    override fun onDestroy() {
        super.onDestroy()
        if (Browser.host === this) Browser.host = null
        onFiles?.invoke(emptyList()); onFiles = null
        onPermissions?.invoke(emptySet()); onPermissions = null
    }

    fun onTabChanged(tab: Tab) {
        finding = false
        // Private pages stay out of screenshots and the recent-apps preview.
        if (tab.isPrivate) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (!tab.fullScreen) setFullScreen(false)
        updateFloating()
    }

    fun setFullScreen(on: Boolean) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (on) {
            bars.hide(WindowInsetsCompat.Type.systemBars())
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            bars.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // ---------- floating video ----------

    private fun canFloat(): Boolean {
        val t = Browser.current ?: return false
        return Prefs.floatingVideo && t.fullScreen && t.playing && t.videoWidth > 0 && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    private fun floatingShape(): PictureInPictureParams {
        val t = Browser.current
        // Android only accepts shapes between 1:2.39 and 2.39:1.
        val ratio = if (t == null || t.videoHeight <= 0) 16f / 9 else (t.videoWidth.toFloat() / t.videoHeight).coerceIn(.42f, 2.38f)
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(canFloat())
        return b.build()
    }

    fun updateFloating() { if (Build.VERSION.SDK_INT >= 31) runCatching { setPictureInPictureParams(floatingShape()) } }

    /** Leaving the app during a fullscreen video turns it into a small floating window. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && canFloat()) runCatching { enterPictureInPictureMode(floatingShape()) }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        floating = isInPictureInPictureMode
        // Closed with its X, not opened back up.
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) MediaHub.pause()
    }

    fun showDownloads() { screen = Screen.Downloads }

    fun pickFiles(types: Array<String>, multiple: Boolean, done: (List<Uri>) -> Unit) {
        onFiles?.invoke(emptyList())
        onFiles = done
        runCatching { if (multiple) manyFiles.launch(types) else oneFile.launch(types) }.onFailure { deliver(emptyList()) }
    }

    private fun deliver(uris: List<Uri>) { val done = onFiles; onFiles = null; done?.invoke(uris) }

    fun askAndroid(wanted: Array<String>, done: (Set<String>) -> Unit) {
        val have = wanted.filter { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }.toSet()
        if (have.size == wanted.size) { done(have); return }
        if (onPermissions != null) { done(have); return } // one question at a time
        onPermissions = { done(have + it) }
        runCatching { permissions.launch(wanted) }.onFailure { onPermissions = null; done(have) }
    }

    fun share(text: String) {
        runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }
    }

    private fun checkDefault() {
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        isDefault = packageManager.resolveActivity(web, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == packageName
    }

    fun becomeDefault() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                val rm = getSystemService(RoleManager::class.java)
                if (rm.isRoleAvailable(RoleManager.ROLE_BROWSER) && !rm.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                    role.launch(rm.createRequestRoleIntent(RoleManager.ROLE_BROWSER)); return
                }
            }
            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }
    }
}
