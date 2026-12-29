package com.rnzhy.powerview

import android.graphics.Paint
import android.graphics.RectF
import androidx.activity.ComponentActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.rnzhy.powerview.ui.theme.CodeColors as C

private fun Hotspot.tint() = if (connected) C.PowerLine else
    Color.hsv(((mac.hashCode() and Int.MAX_VALUE) % 360).toFloat(), .59f, 1f)

@Composable
private fun FilterChip(label: String, active: Boolean, change: () -> Unit) {
    Text(label, color = if (active) Color.Black else C.Text, fontSize = 12.sp,
        lineHeight = 16.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(16.dp))
            .background(if (active) C.PowerLine else C.Border)
            .clickable(onClick = change).padding(horizontal = 10.dp, vertical = 5.dp))
}

@Composable
internal fun rememberWifiScan(enabled: Boolean): ScanView {
    val ctx = LocalContext.current
    var view by remember { mutableStateOf(ScanView()) }
    LaunchedEffect(ctx, enabled) {
        (ctx as ComponentActivity).lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            ctx.wifiScans().collect { view = it }
        }
    }
    return view
}

internal class WifiFilters {
    var mask by mutableIntStateOf(7)
    var mac by mutableStateOf(false)
    var all by mutableStateOf(true)
    var selected by mutableStateOf<String?>(null)

    companion object {
        val saver = androidx.compose.runtime.saveable.listSaver<WifiFilters, Any>(
            save = { listOf(it.mask, it.mac, it.all, it.selected.orEmpty()) },
            restore = { data -> WifiFilters().apply {
                mask = data[0] as Int
                mac = data[1] as Boolean
                all = data[2] as Boolean
                selected = (data[3] as String).ifBlank { null }
            } },
        )
    }
}

@Composable
internal fun WifiFilters.WifiSpectrum(view: ScanView, list: Boolean) {
    val bands = WifiBand.entries.filter { it != WifiBand.SIX || view.points.any { p -> p.band == it } }
    val active = bands.filter { mask and (1 shl it.ordinal) != 0 }.toSet().ifEmpty { bands.toSet() }
    val points = remember(view.points, active) { view.points.visibleHotspots(active, true) }
    val rows = remember(points, all) { points.visibleHotspots(active, all) }
    val focus = rows.firstOrNull { it.mac == selected }
    val panel = Modifier.fillMaxWidth().background(C.Panel, RoundedCornerShape(10.dp))
        .padding(horizontal = 10.dp, vertical = 8.dp)
    if (!list) Column(panel) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(ui("信道场图"), Modifier.weight(1f), color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            bands.forEach { band ->
                FilterChip(band.label, band in active) {
                    val bit = 1 shl band.ordinal
                    mask = if (active.size == 1 && band in active) 7 else
                        active.fold(0) { bits, b -> bits or (1 shl b.ordinal) } xor bit
                    selected = null
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(if (focus != null) (if (inEnglish) "${focus.label}  ·  ${focus.level} dBm  ·  Ch ${focus.channel}" else "${focus.label}  ·  ${focus.level} dBm  ·  信道 ${focus.channel}")
            else view.message, color = focus?.tint() ?: muted, fontSize = 11.sp, lineHeight = 16.sp, maxLines = 1)
        if (points.isNotEmpty()) ChannelPlot(points, focus)
        else if (view.points.isNotEmpty()) Text(ui("所选频段暂无热点"), color = muted, fontSize = 12.sp)
    } else Column(panel) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text((if (inEnglish) "Access points · ${rows.size}" else "热点列表 · ${rows.size}"), Modifier.weight(1f), color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            FilterChip("MAC", mac) { mac = !mac }
            FilterChip("AP", all) { all = !all; selected = null }
        }
        Text(if (all) ui("每行一个接入点  ·  横滑查看更多 · 长按复制") else ui("同名仅显示最强信号  ·  横滑查看更多 · 长按复制"),
            color = muted, fontSize = 10.sp, lineHeight = 16.sp, modifier = Modifier.padding(vertical = 4.dp))
        HotspotTable(rows, mac, focus) { selected = if (selected == it.mac) null else it.mac }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HotspotTable(rows: List<Hotspot>, mac: Boolean, focus: Hotspot?, select: (Hotspot) -> Unit) {
    val columns = listOf(ui("名称"), if (mac) "MAC" else ui("设备 / MAC"), ui("强度 dBm"), ui("频率 MHz"), ui("信道"), ui("带宽 MHz"), ui("标准"))
    val scroll = rememberScrollState()
    val values = remember(rows, mac) {
        rows.map { ap -> listOf(ap.label, if (mac) ap.mac else ap.vendor ?: ap.mac,
            ap.level.toString(), ap.frequency.toString(), ap.channel?.toString() ?: "—", ap.bandwidth, ap.standard) }
    }
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val style = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, lineHeight = 17.sp)
    val widths = remember(values, density, measurer) {
        with(density) {
            columns.indices.map { index ->
                val widest = (values.map { it[index] } + columns[index]).maxOf {
                    measurer.measure(it, style, softWrap = false, maxLines = 1).size.width
                }
                widest.toDp() + (if (index == 0) 25.dp else 14.dp)
            }
        }
    }
    val menu = remember { WifiCopyMenu() }
    menu.Display()
    Column(menu.track(Modifier).excludePanelSwipe().horizontalScroll(scroll).width(widths.reduce { a,b -> a + b })) {
        for (i in -1 until rows.size) {
            val ap = rows.getOrNull(i)
            val tint = ap?.tint() ?: muted
            val cells = values.getOrNull(i) ?: columns
            val fill = when {
                ap == null -> C.Border
                ap == focus -> tint.copy(alpha = .19f)
                i % 2 == 0 -> C.Panel
                else -> C.PanelAlt
            }
            Row(Modifier.fillMaxWidth().background(fill)
                .then(if (ap != null) Modifier.combinedClickable(
                    onClick = { select(ap) }, onLongClickLabel = ui("打开复制菜单"),
                    onLongClick = { menu.open(ui("热点列表"), hotspotTableText(rows), ap.copyText()) }
                ) else Modifier)
                .padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                cells.forEachIndexed { j, text ->
                    Row(Modifier.width(widths[j]).padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (j == 0 && ap != null) {
                            Box(Modifier.size(7.dp).background(tint, RoundedCornerShape(if (ap.connected) 1.dp else 4.dp)))
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(text, modifier = Modifier.weight(1f), style = style,
                            fontSize = if (ap == null) 10.sp else 12.sp,
                            color = when {
                                ap == null -> C.Text
                                j == 0 || j == 2 -> tint
                                else -> C.Text
                            }, textAlign = if (j < 2) TextAlign.Start else TextAlign.Center,
                            maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

// 分开布局相距很远的频段，段内按实际 MHz 比例定位。
internal fun spectrumRanges(points: List<Hotspot>): List<IntRange> {
    val parts = mutableListOf<IntRange>()
    for (band in WifiBand.entries) {
        val group = points.filter { it.band == band }
        if (group.isEmpty()) continue
        val spans = group.flatMap { it.spans() }.sortedBy { it.first }
        if (band == WifiBand.LOW) {
            parts += minOf(2402, spans.first().first)..maxOf(2482, spans.maxOf { it.last })
        } else {
            var part = spans.first()
            for (next in spans.drop(1)) {
                if (next.first > part.last + 40) {
                    parts += part
                    part = next
                } else part = part.first..maxOf(next.last, part.last)
            }
            parts += part
        }
    }
    return parts
}

@Composable
private fun ChannelPlot(points: List<Hotspot>, focus: Hotspot?) {
    val ranges = remember(points) { spectrumRanges(points) }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    Canvas(Modifier.fillMaxWidth().height(205.dp).padding(top = 4.dp)) {
        val text = drawContext.canvas.nativeCanvas
        val left = 29.dp.toPx()
        val bottom = size.height - 19.dp.toPx()
        val top = 12.dp.toPx()
        val gap = 10.dp.toPx()
        val right = size.width - 3.dp.toPx()
        val minDb = minOf(-100, points.minOf { it.level })
        fun y(db: Int) = top + (bottom - top) * db.toFloat() / minDb
        paint.textSize = 10.sp.toPx()
        paint.color = muted.toArgb()
        text.drawText("dBm", left * .44f, top, paint)
        for (db in listOf(-25, -50, -75, -100)) {
            drawLine(C.GridAxis, Offset(left, y(db)), Offset(right, y(db)), 1f)
            text.drawText(db.toString(), left * .44f, y(db) + 3.dp.toPx(), paint)
        }
        val widths = ranges.map { kotlin.math.sqrt((it.last - it.first).toFloat()) }
        val scale = (right - left - gap * (ranges.size - 1)) / widths.sum()
        val labels = mutableListOf<RectF>()
        var start = left
        val xs = ranges.mapIndexed { i, range ->
            val base = start
            val width = widths[i] * scale
            start += width + gap
            fun x(mhz: Int) = base + (mhz - range.first) * width / (range.last - range.first)
            val ticks = if (range.first < 2500) (1..13 step 2).map { it * 5 + 2407 } +
                listOfNotNull(2484.takeIf { points.any { p -> p.frequency == 2484 } })
            else points.map { it.frequency }.filter { it in range }.distinct().sorted()
            var edge = base - gap / 2
            for (mhz in ticks) {
                val tag = wifiChannel(mhz)?.toString() ?: continue
                val half = paint.measureText(tag) / 2
                val pos = x(mhz)
                if (pos - half < edge || pos + half > base + width + gap / 2) continue
                text.drawText(tag, pos, size.height - 4.dp.toPx(), paint)
                edge = pos + half + 3.dp.toPx()
            }
            if (i > 0) drawLine(C.TextDim, Offset(base-gap/2,bottom), Offset(base-gap/2, bottom+5.dp.toPx()), 1.dp.toPx())
            ::x
        }
        val priority = points.sortedWith(compareByDescending<Hotspot> { it == focus }
            .thenByDescending { it.connected }.thenByDescending { it.level })
        for (ap in priority.asReversed()) {
            val dim = focus != null && ap != focus
            val color = ap.tint()
            for (span in ap.spans()) {
                val index = ranges.indexOfFirst { span.first >= it.first && span.last <= it.last }
                if (index < 0) continue
                val x = xs[index]
                val a = x(span.first)
                val b = x(span.last)
                val peak = y(ap.level)
                val mid = (a + b)/2
                val path = Path().apply {
                    moveTo(a, bottom)
                    cubicTo(a+(b-a)*.20f, bottom, mid-(b-a)*.2f, peak, mid, peak)
                    cubicTo(mid+(b-a)*.2f, peak, b-(b-a)*.20f, bottom, b, bottom)
                }
                drawPath(path, color.copy(alpha = if (dim) .012f else if (ap == focus) .24f else .065f))
                drawPath(path, color.copy(alpha = if (dim) .18f else .94f),
                    style = Stroke(if (ap == focus || ap.connected) 1.9.dp.toPx() else 1.dp.toPx()))
            }
        }
        for (ap in priority) {
            if (focus != null && ap != focus) continue
            val span = ap.spans().first()
            val index = ranges.indexOfFirst { span.first >= it.first && span.last <= it.last }
            if (index < 0) continue
            val x = xs[index]((span.first + span.last) / 2)
            val title = android.text.TextUtils.ellipsize(ap.label, android.text.TextPaint(paint), size.width * .34f,
                android.text.TextUtils.TruncateAt.END).toString()
            val half = paint.measureText(title) / 2 + 2.dp.toPx()
            val tx = x.coerceIn(left + half, right - half)
            val ty = (y(ap.level) - 4.dp.toPx()).coerceAtLeast(top)
            val box = RectF(tx - half, ty - paint.textSize, tx + half, ty + 3.dp.toPx())
            if (labels.any { RectF.intersects(it, box) }) continue
            labels += box
            paint.color = ap.tint().toArgb()
            text.drawText(title, tx, ty, paint)
        }
    }
}
