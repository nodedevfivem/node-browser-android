package com.nodedev.browser

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors

/** Reads QR codes on the phone itself. No picture is kept, and nothing is sent anywhere. */
object QrReader {
    /** Pictures looked at, and how bright the last one was. For the tests. */
    @Volatile var looked = 0
    @Volatile var spread = 0
    private val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.CHARACTER_SET to "UTF-8", DecodeHintType.TRY_HARDER to true)

    fun read(gray: ByteArray, rowStride: Int, width: Int, height: Int): String? {
        val source = PlanarYUVLuminanceSource(gray, rowStride, height, 0, 0, width, height, false)
        return read(source) ?: read(source.invert()) // light codes on a dark background too
    }

    private fun read(source: LuminanceSource) = runCatching { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), hints).text }.getOrNull()?.takeIf { it.isNotBlank() }
}

@Composable
fun ScanScreen(a: MainActivity) {
    val t = T
    var allowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(a, Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) }
    var refused by remember { mutableStateOf(false) }
    var broken by remember { mutableStateOf(false) }
    val found = a.scanned
    val close = { a.scanned = null; a.screen = Screen.None }
    BackHandler { if (a.scanned != null) a.scanned = null else close() }
    DisposableEffect(Unit) { onDispose { a.scanned = null } }
    LaunchedEffect(Unit) { if (!allowed) a.askAndroid(arrayOf(Manifest.permission.CAMERA)) { got -> allowed = Manifest.permission.CAMERA in got; refused = !allowed } }

    Column(Modifier.fillMaxSize()) {
        PanelTop("Scan a QR code", a)
        when {
            found != null -> Found(a, found, close)
            broken -> Empty("camera", "The camera did not start", "Close other apps that use the camera, then try again.", Modifier.weight(1f))
            refused -> Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Empty("camera", "Neorbit may not use the camera", "To scan QR codes, allow the camera in your phone's settings for Neorbit.", Modifier.weight(1f))
                TextButton({ runCatching { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", a.packageName, null))) }; close() }, Modifier.padding(bottom = 24.dp)) { Text("Open settings", color = t.accentText, fontSize = 16.sp) }
            }
            allowed -> {
                Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
                    Camera(a, { broken = true }) { text -> if (a.scanned == null) a.scanned = text }
                    Box(Modifier.fillMaxWidth(.68f).aspectRatio(1f).border(3.dp, t.accent, RoundedCornerShape(26.dp)))
                }
                Text("In Neorbit on your PC, right-click a tab and choose “Send to phone”. Then point your camera at the code.", color = t.soft, fontSize = 15.sp, lineHeight = 21.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(22.dp))
            }
        }
    }
}

/** You always see where a code leads before it opens. */
@Composable
private fun ColumnScope.Found(a: MainActivity, text: String, close: () -> Unit) {
    val t = T
    val web = Address.isWeb(text)
    Column(Modifier.weight(1f).fillMaxWidth().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        NodeIcon(if (web) "globe" else "file", null, size = 44.dp, tint = t.accent)
        Text(if (web) Address.host(text) else "This code holds text", color = t.text, fontSize = 23.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 18.dp))
        Text(text, color = t.soft, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 6, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp, bottom = 26.dp))
        BigButton(if (web) "Open page" else "Search for it") { close(); a.openOutside(if (web) text else Address.resolve(text.take(500), Prefs.engine)) }
        TextButton({ a.scanned = null }, Modifier.padding(top = 8.dp)) { Text("Scan again", color = t.accentText, fontSize = 15.sp) }
    }
}

@Composable
private fun Camera(a: MainActivity, onBroken: () -> Unit, onText: (String) -> Unit) {
    val context = LocalContext.current
    val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; scaleType = PreviewView.ScaleType.FILL_CENTER } }
    DisposableEffect(Unit) {
        val worker = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        var provider: ProcessCameraProvider? = null
        var gone = false
        val preview = Preview.Builder().build()
        // Enough detail for a full code on a PC screen, small enough to stay quick on simple phones.
        val sizes = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
        val frames = ImageAnalysis.Builder().setResolutionSelector(sizes).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        frames.setAnalyzer(worker) { frame: ImageProxy ->
            val text = frame.use {
                val plane = it.planes[0]
                val gray = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
                if (BuildConfig.DEBUG) {
                    val some = (gray.indices step 997).map { i -> gray[i].toInt() and 255 }
                    QrReader.spread = some.max() - some.min(); QrReader.looked++
                    if (QrReader.looked % 20 == 1) android.util.Log.i("NodeBrowser", "CAMERA picture ${QrReader.looked}: ${it.width}x${it.height}, light from ${some.min()} to ${some.max()}")
                }
                // The last row may be cut short, and the reader wants complete rows.
                val full = if (gray.size >= plane.rowStride * it.height) gray else gray.copyOf(plane.rowStride * it.height)
                QrReader.read(full, plane.rowStride, it.width, it.height)
            }
            if (text != null) main.execute { if (!gone) onText(text) }
        }
        val ready = ProcessCameraProvider.getInstance(context)
        ready.addListener({
            if (gone) return@addListener
            runCatching {
                val p = ready.get()
                provider = p
                val camera = if (p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                preview.surfaceProvider = view.surfaceProvider
                p.bindToLifecycle(a, camera, preview, frames)
            }.onFailure { android.util.Log.e("NodeBrowser", "camera", it); onBroken() }
        }, main)
        onDispose { gone = true; runCatching { provider?.unbind(preview, frames) }; frames.clearAnalyzer(); worker.shutdown() }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
}
