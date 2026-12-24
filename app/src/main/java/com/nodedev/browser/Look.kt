package com.nodedev.browser

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The same five themes as Neorbit for Windows. */
class NodeTheme(
    val id: String, val label: String,
    val main: Color, val bar: Color, val card: Color, val line: Color,
    val accent: Color, val accentText: Color, val selected: Color,
) {
    val text = Color(0xFFEAF0F7)
    val soft = Color(0xFF9AA9BA)
    /** The default theme carries the logo's cyan to violet. */
    val accentEnd = if (id == "node") Color(0xFF9B5CFF) else accent
}

val nodeThemes = listOf(
    NodeTheme("node", "Orbit blue", Color(0xFF0D131B), Color(0xFF141B25), Color(0xFF1C2532), Color(0xFF273342), Color(0xFF39AFFF), Color(0xFF7CC8FF), Color(0xFF273342)),
    NodeTheme("violet", "Violet", Color(0xFF110D19), Color(0xFF1A1524), Color(0xFF241E31), Color(0xFF322943), Color(0xFFB27BFF), Color(0xFFD2ABFF), Color(0xFF322943)),
    NodeTheme("crimson", "Crimson", Color(0xFF140E11), Color(0xFF1F1619), Color(0xFF2A1E22), Color(0xFF3B292F), Color(0xFFFA6B83), Color(0xFFFFABB7), Color(0xFF3B292F)),
    NodeTheme("emerald", "Emerald", Color(0xFF0C1311), Color(0xFF141D1A), Color(0xFF1C2824), Color(0xFF263832), Color(0xFF42DDA5), Color(0xFF80E8C2), Color(0xFF263832)),
    NodeTheme("graphite", "Graphite", Color(0xFF111214), Color(0xFF1A1B1E), Color(0xFF242529), Color(0xFF313338), Color(0xFFA9C2E0), Color(0xFFCBD9EB), Color(0xFF313338)),
)

/** The active theme. Reading it inside a composable follows theme changes. */
val T: NodeTheme get() = nodeThemes.firstOrNull { it.id == Prefs.theme } ?: nodeThemes[0]

/** Same drawn icon set as the Windows version (24 x 24, one stroke width). */
private val iconPaths = mapOf(
    "back" to "M19,12 H5 M11,6 L5,12 L11,18",
    "forward" to "M5,12 H19 M13,6 L19,12 L13,18",
    "reload" to "M19.5,12 A7.5,7.5 0 1 1 17.3,6.7 L19.5,8.9 M19.5,4.4 V8.9 H15",
    "home" to "M3.8,11.2 L12,4.2 L20.2,11.2 M6,9.6 V19.5 H18 V9.6",
    "close" to "M7,7 L17,17 M17,7 L7,17",
    "plus" to "M12,5.5 V18.5 M5.5,12 H18.5",
    "up" to "M6,14.5 L12,8.5 L18,14.5",
    "down" to "M6,9.5 L12,15.5 L18,9.5",
    "search" to "M10.5,4.5 A6,6 0 1 0 10.51,4.5 Z M15,15 L19.8,19.8",
    "lock" to "M6,11 H18 V19.8 H6 Z M8.6,11 V8 A3.4,3.4 0 0 1 15.4,8 V11",
    "warning" to "M12,4 A8,8 0 1 0 12.01,4 Z M12,8 V12.6 M12,15.9 V15.92",
    "info" to "M12,4 A8,8 0 1 0 12.01,4 Z M12,11.4 V16 M12,8.1 V8.12",
    "star" to "M12,4 L14.5,9.2 L20.1,9.9 L16,13.8 L17,19.4 L12,16.7 L7,19.4 L8,13.8 L3.9,9.9 L9.5,9.2 Z",
    "download" to "M12,4.2 V15 M7.2,10.4 L12,15.2 L16.8,10.4 M5,19.6 H19",
    "menu" to "M12,5.6 V5.62 M12,12 V12.02 M12,18.4 V18.42",
    "private" to "M3.5,11 H20.5 M6.4,11 L8,5.2 H16 L17.6,11 M7.6,13.9 A2.5,2.5 0 1 0 7.61,13.9 Z M16.4,13.9 A2.5,2.5 0 1 0 16.41,13.9 Z M10.2,16 H13.8",
    "bookmark" to "M7,4.6 H17 V19.6 L12,15.8 L7,19.6 Z",
    "history" to "M12,4 A8,8 0 1 0 12.01,4 Z M12,7.6 V12 L15,14",
    "clean" to "M18.8,4.6 L12.8,10.8 M8.2,9.4 L14.4,15.6 M8.2,9.4 C6.8,11.4 5.6,12.4 3.8,13 L10.8,20 C11.4,18.2 12.4,17 14.4,15.6 M7.4,16.6 L9.4,14.6",
    "settings" to "M4,8 H11.6 M16.4,8 H20 M14,5.6 A2.4,2.4 0 1 0 14.01,5.6 Z M4,16 H7.6 M12.4,16 H20 M10,13.6 A2.4,2.4 0 1 0 10.01,13.6 Z",
    "file" to "M7,4.2 H13.6 L17.4,8 V19.8 H7 Z M13.6,4.2 V8 H17.4",
    "qr" to "M4.6,4.6 H10 V10 H4.6 Z M14,4.6 H19.4 V10 H14 Z M4.6,14 H10 V19.4 H4.6 Z M14,14 V16 M14,19.4 H15.6 M17,14 H19.4 V16.4 M17.4,17.4 V19.4 H19.4",
    "camera" to "M4.4,8 H8 L9.6,5.4 H14.4 L16,8 H19.6 V18.6 H4.4 Z M12,10 A3.1,3.1 0 1 0 12.01,10 Z",
    "copy" to "M8.6,8.6 H19 V19 H8.6 Z M15.4,8.6 V5 H5 V15.4 H8.6",
    "check" to "M5.2,12.6 L10,17.2 L18.8,7",
    "external" to "M13.6,4.6 H19.4 V10.4 M19.4,4.6 L11.6,12.4 M17,13.6 V19.4 H4.6 V7 H10.4",
    "globe" to "M12,4 A8,8 0 1 0 12.01,4 Z M4,12 H20 M12,4 C8.4,8.2 8.4,15.8 12,20 M12,4 C15.6,8.2 15.6,15.8 12,20",
    "edit" to "M5,19 L6,15 L15.8,5.2 L18.8,8.2 L9,18 Z",
    "desktop" to "M4,5.2 H20 V15.8 H4 Z M9,19.4 H15 M12,15.8 V19.4",
    "shield" to "M12,3.8 L18.8,6.2 V11.6 C18.8,15.8 16,18.8 12,20.4 C8,18.8 5.2,15.8 5.2,11.6 V6.2 Z",
    "extensions" to "M9.2,7.2 V6.2 A2.1,2.1 0 0 1 13.4,6.2 V7.2 H17 V10.8 H18 A2.1,2.1 0 0 1 18,15 H17 V19.4 H5 V15 H5.8 A2.1,2.1 0 0 0 5.8,10.8 H5 V7.2 Z",
    "volume" to "M4.8,9.8 H8 L12,6.4 V17.6 L8,14.2 H4.8 Z M15,9.6 C16.3,11 16.3,13 15,14.4 M17.4,7.4 C20,10 20,14 17.4,16.6",
    "note" to "M6,4.4 H18 V14.6 L13,19.6 H6 Z M13,19.6 V14.6 H18 M9,8.6 H15 M9,12 H12.6",
    "layers" to "M12,4.4 L20,8.6 L12,12.8 L4,8.6 Z M4.6,12.4 L12,16.2 L19.4,12.4 M4.6,16 L12,19.8 L19.4,16",
    "pin" to "M9,4.4 H15 L14.2,10 L17,13.4 H7 L9.8,10 Z M12,13.4 V19.6",
    "trash" to "M5,7 H19 M9.4,7 V4.6 H14.6 V7 M6.8,7 L7.6,19.4 H16.4 L17.2,7 M10.4,10.4 V16 M13.6,10.4 V16",
    "finger" to "M6.2,8.4 A7,7 0 0 1 17.8,8.4 M5.4,14.4 V11.8 A6.6,6.6 0 0 1 18.6,11.8 V13.6 M8.4,17.8 C8.8,15.8 8.7,13.8 8.7,11.9 A3.3,3.3 0 0 1 15.3,11.9 C15.3,14 15.4,16.2 14.7,18.4 M12,11.9 C12,14.6 12,17 11.3,19.8",
    "share" to "M12,14.6 V4.4 M7.8,8.4 L12,4.2 L16.2,8.4 M6,12 V19.6 H18 V12",
)

private val iconCache = HashMap<String, ImageVector>()

private fun nodeVector(name: String, filled: Boolean): ImageVector = iconCache.getOrPut("$name$filled") {
    val white = SolidColor(Color.White)
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = addPathNodes(iconPaths.getValue(name)),
        fill = if (filled) white else null,
        stroke = white,
        strokeLineWidth = if (name == "menu") 2.6f else 1.7f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    ).build()
}

@Composable
fun NodeIcon(name: String, label: String?, modifier: Modifier = Modifier, size: Dp = 22.dp, tint: Color = T.text, filled: Boolean = false) {
    Icon(nodeVector(name, filled), label, modifier.size(size), tint)
}
