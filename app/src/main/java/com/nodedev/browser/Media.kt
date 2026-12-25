package com.nodedev.browser

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import org.mozilla.geckoview.MediaSession
import android.media.session.MediaSession as PhoneSession

/**
 * What is playing in the browser right now: the notification and lock-screen buttons, headphones, calls,
 * and keeping it alive when you leave the app. One thing plays at a time.
 */
object MediaHub {
    private val main = Handler(Looper.getMainLooper())
    private val app get() = Browser.app
    private val audio by lazy { app.getSystemService(AudioManager::class.java) }

    var tab: Tab? = null; private set
    private var page: MediaSession? = null
    var playing = false; private set
    private var title = ""
    private var artist = ""
    private var art: Bitmap? = null
    private var features = 0L
    private var length = -1L
    private var position = 0L
    private var speed = 1f
    private var positionTime = 0L
    private var resume = false
    private var phone: PhoneSession? = null

    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setOnAudioFocusChangeListener({ change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> pause()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (playing) { pause(); resume = true } // a call or an alarm
                    AudioManager.AUDIOFOCUS_GAIN -> if (resume) { resume = false; page?.play() }
                }
            }, main).build()
    }

    fun onPlay(t: Tab, m: MediaSession) {
        if (tab !== t) {
            if (playing) page?.pause()
            tab?.playing = false
            reset()
            tab = t
        }
        page = m
        t.playing = true
        playing = true
        resume = false
        audio.requestAudioFocus(focus)
        changed()
        Browser.host?.updateFloating()
    }

    fun onPause(t: Tab) {
        t.playing = false
        if (tab !== t) return
        position = now(); positionTime = SystemClock.elapsedRealtime()
        playing = false
        changed()
        Browser.host?.updateFloating()
    }

    /** The page has nothing left to play, or its tab is gone. */
    fun onEnd(t: Tab) {
        t.playing = false
        if (tab !== t) return
        playing = false
        tab = null; page = null
        reset()
        audio.abandonAudioFocusRequest(focus)
        phone?.run { isActive = false; release() }
        phone = null
        MediaService.running?.finish()
        Browser.host?.updateFloating()
        Browser.mediaEnded(t)
    }

    private fun reset() { title = ""; artist = ""; art = null; features = 0; length = -1; position = 0; positionTime = SystemClock.elapsedRealtime(); speed = 1f; resume = false }

    fun onMetadata(t: Tab, meta: MediaSession.Metadata) {
        if (tab !== t && tab != null) return
        tab = tab ?: t
        title = meta.title.orEmpty(); artist = meta.artist.orEmpty()
        val picture = meta.artwork
        if (picture == null || t.isPrivate) { art = null; changed(); return }
        picture.getBitmap(320).accept({ b -> if (tab === t) { art = b; changed() } }, {})
        changed()
    }

    fun onFeatures(t: Tab, f: Long) { if (tab === t) { features = f; changed() } }

    fun onPosition(t: Tab, s: MediaSession.PositionState) {
        if (tab !== t) return
        length = if (s.duration.isFinite() && s.duration > 0) (s.duration * 1000).toLong() else -1
        position = (s.position * 1000).toLong()
        speed = s.playbackRate.toFloat()
        positionTime = SystemClock.elapsedRealtime()
        changed()
    }

    private fun now() = if (playing) position + ((SystemClock.elapsedRealtime() - positionTime) * speed).toLong() else position

    fun play() { page?.play() }
    fun pause() { resume = false; page?.pause() }
    fun toggle() { if (playing) pause() else play() }
    fun next() { page?.nextTrack() }
    fun previous() { page?.previousTrack() }
    fun stop() { val t = tab ?: return; page?.pause(); onEnd(t) }
    val canNext get() = features and MediaSession.Feature.NEXT_TRACK != 0L
    val canPrevious get() = features and MediaSession.Feature.PREVIOUS_TRACK != 0L

    /** Shows the new state on the phone. Several changes at once become one update. */
    private val show = Runnable { publish() }
    private fun changed() { main.removeCallbacks(show); main.postDelayed(show, 80) }

    private fun publish() {
        val t = tab ?: return
        if (page == null) return
        val s = phone ?: PhoneSession(app, "Neorbit").also { p ->
            phone = p
            p.setCallback(object : PhoneSession.Callback() {
                override fun onPlay() = MediaHub.play()
                override fun onPause() = MediaHub.pause()
                override fun onStop() = MediaHub.stop()
                override fun onSkipToNext() = next()
                override fun onSkipToPrevious() = previous()
                override fun onSeekTo(pos: Long) { page?.seekTo(pos / 1000.0, false) }
            }, main)
            p.isActive = true
        }
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
        if (canNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (canPrevious) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (features and MediaSession.Feature.SEEK_TO != 0L && length > 0) actions = actions or PlaybackState.ACTION_SEEK_TO
        s.setPlaybackState(PlaybackState.Builder().setActions(actions).setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, now(), if (playing) speed else 0f).build())
        s.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, shownTitle(t)).putString(MediaMetadata.METADATA_KEY_ARTIST, shownSite(t))
            .putLong(MediaMetadata.METADATA_KEY_DURATION, length).apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }.build())
        MediaService.show()
    }

    private fun shownTitle(t: Tab) = if (t.isPrivate) "Private tab" else title.ifBlank { t.title.ifBlank { Address.host(t.url) } }
    private fun shownSite(t: Tab) = if (t.isPrivate) "A website is playing" else artist.ifBlank { Address.host(t.url) }

    fun notification(c: Context): Notification {
        val t = tab
        c.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("media", "Playing in the browser", NotificationManager.IMPORTANCE_LOW))
        val b = Notification.Builder(c, "media").setSmallIcon(R.drawable.ic_stat_play).setVisibility(if (t?.isPrivate == true) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setContentTitle(t?.let(::shownTitle) ?: "Neorbit").setContentText(t?.let(::shownSite)).setLargeIcon(art).setOngoing(playing).setShowWhen(false)
            .setContentIntent(PendingIntent.getActivity(c, 7, Intent(c, MainActivity::class.java).setAction(MainActivity.SHOW_MEDIA), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setDeleteIntent(MediaService.intent(c, MediaService.STOP))
        fun button(icon: Int, label: String, what: String) = b.addAction(Notification.Action.Builder(Icon.createWithResource(c, icon), label, MediaService.intent(c, what)).build())
        var middle = 0
        if (canPrevious) { button(R.drawable.ic_prev, "Previous", MediaService.PREVIOUS); middle = 1 }
        if (playing) button(R.drawable.ic_pause, "Pause", MediaService.TOGGLE) else button(R.drawable.ic_stat_play, "Play", MediaService.TOGGLE)
        if (canNext) button(R.drawable.ic_next, "Next", MediaService.NEXT)
        b.setStyle(Notification.MediaStyle().setShowActionsInCompactView(middle).also { style -> phone?.let { style.setMediaSession(it.sessionToken) } })
        return b.build()
    }
}

/** Only exists while something is playing, or was paused in the last few minutes. */
class MediaService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val sleep = Runnable { MediaHub.stop() }
    private var listening = false

    /** With the screen off, the phone would soon let the processor and the Wi-Fi rest, and streaming would dry up. Held only while something plays. */
    private val awake by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Neorbit:media").apply { setReferenceCounted(false) } }
    @Suppress("DEPRECATION")
    private val wifi by lazy { applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Neorbit:media").apply { setReferenceCounted(false) } }

    @SuppressLint("WakelockTimeout") // released as soon as the sound stops
    private fun stayAwake(on: Boolean) {
        runCatching { if (on) { awake.acquire(); wifi.acquire() } else { if (awake.isHeld) awake.release(); if (wifi.isHeld) wifi.release() } }.onFailure { Log.w("NodeBrowser", "stay awake", it) }
    }
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = MediaHub.pause() // headphones came out: do not play out loud
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = this
        // Android requires this within seconds of starting, whatever happens next.
        runCatching {
            val n = MediaHub.notification(this)
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(ID, n)
        }.onFailure { Log.w("NodeBrowser", "media service", it) }
        when (intent?.action) {
            TOGGLE -> MediaHub.toggle()
            NEXT -> MediaHub.next()
            PREVIOUS -> MediaHub.previous()
            STOP -> MediaHub.stop()
        }
        if (MediaHub.tab == null) finish() else refresh()
        return START_NOT_STICKY
    }

    fun refresh() {
        if (MediaHub.playing != listening) {
            listening = MediaHub.playing
            stayAwake(listening)
            if (listening) ContextCompat.registerReceiver(this, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
            else runCatching { unregisterReceiver(unplugged) }
        }
        main.removeCallbacks(sleep)
        if (!MediaHub.playing) main.postDelayed(sleep, 10 * 60_000L)
        runCatching { getSystemService(NotificationManager::class.java).notify(ID, MediaHub.notification(this)) }
    }

    fun finish() {
        main.removeCallbacks(sleep)
        stayAwake(false)
        if (listening) { listening = false; runCatching { unregisterReceiver(unplugged) } }
        running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Swiping the app away means you are done with it. */
    override fun onTaskRemoved(rootIntent: Intent?) { MediaHub.stop() }
    override fun onDestroy() { stayAwake(false); main.removeCallbacks(sleep); if (running === this) running = null }

    companion object {
        private const val ID = 2
        const val TOGGLE = "toggle"
        const val NEXT = "next"
        const val PREVIOUS = "previous"
        const val STOP = "stop"
        var running: MediaService? = null; private set

        fun intent(c: Context, what: String): PendingIntent =
            PendingIntent.getService(c, what.hashCode(), Intent(c, MediaService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        fun show() {
            running?.let { it.refresh(); return }
            if (!MediaHub.playing) return
            runCatching { ContextCompat.startForegroundService(Browser.app, Intent(Browser.app, MediaService::class.java)) }.onFailure { Log.w("NodeBrowser", "media start", it) }
        }
    }
}
