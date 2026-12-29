package com.rnzhy.powerview

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.rnzhy.powerview.ui.theme.CodeColors as C

private val hotspotHeaders get() = listOf("SSID", "MAC", ui("设备厂商"), ui("强度 dBm"), ui("频率 MHz"), ui("信道"), ui("带宽 MHz"), ui("标准"))

private fun String.cellText() = replace(Regex("[\\r\\n\\t\\u2028\\u2029]"), " ")

private fun Hotspot.fields() = listOf(label, mac, vendor ?: "—", level.toString(), frequency.toString(),
    channel?.toString() ?: "—", bandwidth, standard).map { it.cellText() }

internal fun Hotspot.copyText() = fields().joinToString("\t")

private fun String.displayCells(): Int = codePoints().toArray().fold(0) { width, code ->
    width + when (code) {
        in 0x2e80..0xa4cf, in 0xac00..0xd7af, in 0xf900..0xfaff, in 0xff01..0xff60,
        in 0x1f300..0x1faff, in 0x20000..0x3ffff -> 2
        else -> 1
    }
}

internal fun hotspotTableText(rows: List<Hotspot>): String {
    val lines = listOf(hotspotHeaders) + rows.map { it.fields() }
    val widths = hotspotHeaders.indices.map { index -> lines.maxOf { it[index].displayCells() } }
    return lines.joinToString("\n") { line ->
        line.mapIndexed { i, value ->
            if (i == line.lastIndex) value else value + " ".repeat(widths[i] - value.displayCells())
        }.joinToString("  ")
    }
}

internal data class WifiCopyRequest(val title: String, val text: String, val point: IntOffset, val row: String?)

// 只观察按下位置，不消费手势，让表格横滑和页面滚动照常工作。
internal class WifiCopyMenu {
    private var coordinates: LayoutCoordinates? = null
    private var down = IntOffset.Zero
    var request by mutableStateOf<WifiCopyRequest?>(null)
        private set

    fun track(modifier: Modifier) = modifier.onGloballyPositioned { coordinates = it }
        .pointerInput(this) {
            awaitEachGesture {
                val press = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                down = coordinates?.takeIf { it.isAttached }?.localToWindow(press.position)?.round() ?: IntOffset.Zero
            }
        }

    fun open(title: String, text: String, row: String? = null) { request = WifiCopyRequest(title, text, down, row) }
    fun close() { request = null }
}

@Composable
internal fun WifiCopyMenu.Display() {
    val item = request ?: return
    val context = LocalContext.current
    var choosing by remember(item) { mutableStateOf(false) }
    fun copy(text: String, message: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText(item.title, text))
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        close()
    }
    if (choosing) {
        var value by remember(item) { mutableStateOf(TextFieldValue(item.text)) }
        val range = value.selection
        AlertDialog(onDismissRequest = ::close, containerColor = C.PanelAlt,
            title = { Text(item.title, color = C.Text, fontSize = 18.sp) },
            text = {
                Column {
                    Text(ui("左右滑动查看，长按文字选择内容"), color = C.TextDim, fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    BoxWithConstraints(Modifier.fillMaxWidth().border(1.dp, C.Border, RoundedCornerShape(8.dp))
                        .padding(10.dp)) {
                        val viewport = maxWidth
                        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                            BasicTextField(value = value, onValueChange = { value = it }, readOnly = true,
                                modifier = Modifier.widthIn(min = viewport), minLines = 4, maxLines = 14,
                                cursorBrush = SolidColor(C.PowerLine),
                                textStyle = TextStyle(color = C.Text, fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp, lineHeight = 21.sp))
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = ::close) { Text(ui("取消"), color = C.Text) } },
            confirmButton = {
                TextButton(enabled = !range.collapsed, onClick = {
                    copy(value.text.substring(range.min, range.max), ui("已复制所选内容"))
                }) { Text(ui("复制选中内容"), color = if (range.collapsed) C.TextDim else C.PowerLine) }
            })
        return
    }
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val provider = remember(item.point, gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
                layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                val right = (windowSize.width - popupContentSize.width - gap).coerceAtLeast(gap)
                val bottom = (windowSize.height - popupContentSize.height - gap).coerceAtLeast(gap)
                val y = if (item.point.y + gap <= bottom) item.point.y + gap
                    else item.point.y - popupContentSize.height - gap
                return IntOffset(item.point.x.coerceIn(gap, right), y.coerceIn(gap, bottom))
            }
        }
    }
    Popup(popupPositionProvider = provider, onDismissRequest = ::close, properties = PopupProperties(focusable = true)) {
        Surface(shape = RoundedCornerShape(10.dp), color = C.PanelAlt, shadowElevation = 8.dp,
            border = androidx.compose.foundation.BorderStroke(1.dp, C.Border)) {
            Column(Modifier.width(128.dp)) {
                for (all in listOf(true, false)) {
                    if (!all) HorizontalDivider(color = C.Border)
                    Box(Modifier.fillMaxWidth().clickable {
                        if (all) copy(item.row ?: item.text,
                            if (item.row != null) ui("已复制整行") else ui("已复制全部内容"))
                        else choosing = true
                    }.heightIn(min = 44.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.CenterStart) {
                        Text(if (!all) ui("选择复制") else if (item.row != null) ui("复制整行") else ui("复制全部"), color = C.Text, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}
