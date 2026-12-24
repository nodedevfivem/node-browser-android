package com.nodedev.browser

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors

enum class DownloadState { Running, Done, Failed, Cancelled }

class DownloadItem(val id: Long, val url: String, name: String, val mime: String, val time: Long, val isPrivate: Boolean) {
    var name by mutableStateOf(name)
    var received by mutableLongStateOf(0)
    var total by mutableLongStateOf(-1)
    var state by mutableStateOf(DownloadState.Running)
    var problem by mutableStateOf<String?>(null)
    /** content:// address of the saved file. */
    @Volatile var file: String? = null
    @Volatile var stop = false
    @Volatile var stream: InputStream? = null
}

/**
 * Saves files into the phone's Download folder. Each file is copied on its own thread and every
 * failure ends in a message on that download, never in a crash.
 */
object Downloads {
    val items = mutableStateListOf<DownloadItem>()
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newCachedThreadPool()
    private val app get() = Browser.app

    val active get() = items.filter { it.state == DownloadState.Running }

    fun load() {
        items.clear()
        items += Browser.store.loadDownloads()
        // Left over from a closed app: they cannot continue, so tidy up and offer a retry.
        items.filter { it.state == DownloadState.Running }.forEach {
            it.state = DownloadState.Failed
            it.problem = "Stopped when the app was closed"
            erase(it)
            Browser.store.saveDownload(it)
        }
    }

    /** Main thread. Takes over a response the engine does not display. */
    fun begin(response: WebResponse, isPrivate: Boolean) {
        val body = response.body
        if (body == null) { Browser.snack = Snack("The website sent an empty file."); return }
        val headers = response.headers.entries.associate { it.key.lowercase() to it.value }
        val sentType = headers["content-type"]?.substringBefore(';')?.trim()?.lowercase()
        val name = FileNames.choose(headers["content-disposition"], response.uri, MimeTypeMap.getSingleton()::getExtensionFromMimeType, sentType)
        val mime = sentType?.takeIf { '/' in it && it != "application/octet-stream" }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val item = DownloadItem(Browser.nextId(), response.uri, name, mime, System.currentTimeMillis(), isPrivate)
        // With compression the announced size is not the size of the saved file.
        if (headers["content-encoding"] == null) item.total = headers["content-length"]?.trim()?.toLongOrNull() ?: -1
        items.add(0, item)

        val run = {
            save(item)
            DownloadService.update()
            Browser.snack = Snack("Downloading ${item.name}", "View") { Browser.host?.showDownloads() }
            pool.execute { copy(item, body) }
        }
        val permission = when {
            Build.VERSION.SDK_INT >= 33 -> Manifest.permission.POST_NOTIFICATIONS
            Build.VERSION.SDK_INT <= 28 -> Manifest.permission.WRITE_EXTERNAL_STORAGE
            else -> null
        }
        val activity = Browser.host
        if (permission == null || activity == null || ContextCompat.checkSelfPermission(app, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) run()
        else activity.askAndroid(arrayOf(permission)) { run() } // works without it too
    }

    private fun copy(item: DownloadItem, body: InputStream) {
        item.stream = body
        var problem: String? = null
        try {
            openTarget(item).use { out ->
                val buffer = ByteArray(128 * 1024)
                var got = 0L
                var shown = 0L
                while (!item.stop) {
                    val n = body.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    got += n
                    val now = System.nanoTime()
                    if (now - shown > 250_000_000) { shown = now; val g = got; main.post { item.received = g; DownloadService.update() } }
                }
                val g = got
                main.post { item.received = g }
                if (!item.stop && item.total > 0 && got < item.total) throw IOException("connection closed early")
            }
            if (!item.stop) finishTarget(item)
        } catch (t: Throwable) {
            Log.w("NodeBrowser", "download failed", t)
            problem = when {
                t.message?.contains("ENOSPC") == true -> "Not enough storage space"
                else -> "The connection was lost"
            }
        } finally {
            runCatching { body.close() }
            item.stream = null
        }
        main.post {
            when {
                item.stop -> { item.state = DownloadState.Cancelled; erase(item) }
                problem != null -> { item.state = DownloadState.Failed; item.problem = problem; erase(item); Browser.snack = Snack("${item.name} failed. $problem.", "Retry") { retry(item) } }
                else -> { item.state = DownloadState.Done; Browser.snack = Snack("${item.name} saved", "Open") { open(item) } }
            }
            if (item in items) save(item) else erase(item)
            DownloadService.update()
            if (item.state == DownloadState.Done) DownloadService.finished(item)
        }
    }

    private fun openTarget(item: DownloadItem): OutputStream {
        val resolver = app.contentResolver
        if (Build.VERSION.SDK_INT >= 29) {
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, item.name)
                put(MediaStore.Downloads.MIME_TYPE, item.mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }) ?: throw IOException("no storage")
            item.file = uri.toString()
            main.post { if (item in items) save(item) }
            return resolver.openOutputStream(uri) ?: throw IOException("no storage")
        }
        val allowed = ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
        @Suppress("DEPRECATION")
        val folder = if (allowed) Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        else app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("no storage")
        folder.mkdirs()
        val base = item.name.substringBeforeLast('.', item.name)
        val ext = item.name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var target = File(folder, item.name)
        var n = 1
        while (!target.createNewFile()) target = File(folder, "$base (${n++})$ext")
        item.file = FileProvider.getUriForFile(app, app.packageName + ".files", target).toString()
        val finalName = target.name
        main.post { item.name = finalName; if (item in items) save(item) }
        return FileOutputStream(target)
    }

    private fun finishTarget(item: DownloadItem) {
        if (Build.VERSION.SDK_INT < 29) return
        val uri = Uri.parse(item.file)
        app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        // Android may have renamed it to "name (1).zip".
        app.contentResolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { n -> main.post { item.name = n } }
        }
    }

    private fun erase(item: DownloadItem) {
        val f = item.file ?: return
        item.file = null
        pool.execute { runCatching { app.contentResolver.delete(Uri.parse(f), null, null) } }
    }

    private fun save(item: DownloadItem) { if (!item.isPrivate) Browser.store.saveDownload(item) }

    fun cancel(item: DownloadItem) {
        item.stop = true
        pool.execute { runCatching { item.stream?.close() } } // wakes up a stuck read
    }

    fun retry(item: DownloadItem) {
        if (item.state == DownloadState.Running) return
        if (!Address.isWeb(item.url)) { Browser.snack = Snack("Open the page and start this download again."); return }
        remove(item)
        Browser.download(item.url, item.isPrivate)
    }

    /** Takes it off the list. A finished file stays in the Download folder. */
    fun remove(item: DownloadItem) {
        if (item.state == DownloadState.Running) cancel(item)
        items.remove(item)
        Browser.store.removeDownload(item.id)
    }

    fun openIntent(item: DownloadItem): Intent? = item.file?.let {
        Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(it), item.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun open(item: DownloadItem) {
        val intent = openIntent(item) ?: return
        runCatching { app.startActivity(intent) }.onFailure { Browser.snack = Snack("No app on this phone can open ${item.name}.") }
    }
}

/** Keeps downloads running when you leave the app, with a progress notification. */
class DownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = this
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, progress(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(ID, progress(this))
        }.onFailure { Log.w("NodeBrowser", "foreground", it) }
        if (Browser.host == null && Downloads.items.isEmpty() || Downloads.active.isEmpty()) stop()
        return START_NOT_STICKY
    }

    private fun stop() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        running = null
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stop()
    override fun onDestroy() { if (running === this) running = null }

    companion object {
        private const val ID = 1
        private var running: DownloadService? = null

        fun update() {
            val app = Browser.app
            val service = running
            if (Downloads.active.isEmpty()) { service?.stop(); return }
            if (service == null) runCatching { ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java)) }
                .onFailure { Log.w("NodeBrowser", "service", it) }
            else notify(app, ID, progress(app))
        }

        fun finished(item: DownloadItem) {
            val app = Browser.app
            val open = Downloads.openIntent(item) ?: return
            val tap = PendingIntent.getActivity(app, item.id.toInt(), open, PendingIntent.FLAG_IMMUTABLE)
            notify(app, 1000 + (item.id % 100_000).toInt(), builder(app, "done").setContentTitle(item.name).setContentText("Download finished").setContentIntent(tap).setAutoCancel(true).build())
        }

        private fun notify(c: Context, id: Int, n: Notification) {
            runCatching { c.getSystemService(NotificationManager::class.java).notify(id, n) }
        }

        private fun builder(c: Context, channel: String): NotificationCompat.Builder {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("progress", "Downloads in progress", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel("done", "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT))
            return NotificationCompat.Builder(c, channel).setSmallIcon(R.drawable.ic_stat_download)
        }

        private fun progress(c: Context): Notification {
            val list = Downloads.active
            val got = list.sumOf { it.received }
            val total = if (list.isNotEmpty() && list.all { it.total > 0 }) list.sumOf { it.total } else 0
            val tap = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).setAction(MainActivity.SHOW_DOWNLOADS), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return builder(c, "progress")
                .setContentTitle(if (list.size == 1) list[0].name else "Downloading ${list.size} files")
                .setContentText(if (total > 0) "${size(got)} of ${size(total)}" else size(got))
                .setProgress(1000, if (total > 0) (got * 1000 / total).toInt() else 0, total <= 0)
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(tap).build()
        }
    }
}

fun size(bytes: Long): String = when {
    bytes < 0 -> ""
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / 1048576.0)
    else -> "%.2f GB".format(bytes / 1073741824.0)
}
