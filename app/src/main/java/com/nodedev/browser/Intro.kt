package com.nodedev.browser

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

/** The NODE Browser opening animation: full length with sound, tap to skip, then it melts into the browser. */
@Composable
fun Intro(onDone: () -> Unit) {
    var leaving by remember { mutableStateOf(false) }
    val alpha = remember { Animatable(1f) }
    val hint = remember { Animatable(0f) }
    val context = LocalContext.current
    val player = remember { IntroPlayer(context) { leaving = true } }

    DisposableEffect(Unit) { onDispose { player.release() } }
    LaunchedEffect(Unit) { delay(1400); hint.animateTo(1f, tween(500)) }
    // Whatever happens to the video, the browser always opens.
    LaunchedEffect(Unit) { delay(8000); leaving = true }
    LaunchedEffect(leaving) {
        if (leaving) { player.quiet(); alpha.animateTo(0f, tween(320)); onDone() }
    }

    Box(
        Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }.background(Color(0xFF00040C))
            .clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Skip intro") { leaving = true },
    ) {
        AndroidView({ player.view }, Modifier.fillMaxSize())
        Text(
            "Tap to skip", color = Color(0x99C5D8EC), fontSize = 13.sp,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 28.dp).graphicsLayer { this.alpha = hint.value },
        )
    }
}

private class IntroPlayer(private val context: Context, private val finished: () -> Unit) : TextureView.SurfaceTextureListener {
    val view = TextureView(context).also { it.surfaceTextureListener = this; it.isOpaque = false }
    private var player: MediaPlayer? = null
    private var videoW = 0
    private var videoH = 0
    private var started = false

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) {
        if (started) return
        started = true
        runCatching {
            val file = if (w > h) R.raw.intro_landscape else R.raw.intro_portrait
            player = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(context, Uri.parse("android.resource://${context.packageName}/$file"))
                setSurface(Surface(texture))
                // A phone on silent or vibrate stays silent.
                val ringer = context.getSystemService(AudioManager::class.java).ringerMode
                val volume = if (Prefs.introSound && ringer == AudioManager.RINGER_MODE_NORMAL) 1f else 0f
                setVolume(volume, volume)
                setOnVideoSizeChangedListener { _, vw, vh -> videoW = vw; videoH = vh; fill(view.width, view.height) }
                setOnPreparedListener { it.start() }
                setOnCompletionListener { finished() }
                setOnErrorListener { _, _, _ -> finished(); true }
                prepareAsync()
            }
        }.onFailure { finished() }
    }

    /** Fills the whole screen, cutting only the empty edges. */
    private fun fill(w: Int, h: Int) {
        if (videoW == 0 || videoH == 0 || w == 0 || h == 0) return
        val scale = maxOf(w.toFloat() / videoW, h.toFloat() / videoH)
        view.setTransform(Matrix().apply { setScale(videoW * scale / w, videoH * scale / h, w / 2f, h / 2f) })
    }

    override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) = fill(w, h)
    override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { release(); return true }
    override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}

    fun quiet() { runCatching { player?.setVolume(0f, 0f) } }
    fun release() { val p = player; player = null; runCatching { p?.release() } }
}
