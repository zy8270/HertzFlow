package com.rnzhy.powerview

import android.graphics.Paint
import android.location.GnssStatus
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlin.math.cos
import kotlin.math.sin

// North is up, azimuth increases clockwise. The zenith is at the origin.
internal fun skyPosition(azimuth: Float, elevation: Float): Pair<Float, Float> {
    val radius = 1f - elevation.coerceIn(0f, 90f) / 90f
    val angle = Math.toRadians(azimuth.toDouble())
    return radius * sin(angle).toFloat() to -radius * cos(angle).toFloat()
}

internal val skySystems = linkedMapOf(
    GnssStatus.CONSTELLATION_BEIDOU to ("🇨🇳" to "北斗"),
    GnssStatus.CONSTELLATION_GPS to ("🇺🇸" to "GPS"),
    GnssStatus.CONSTELLATION_GLONASS to ("🇷🇺" to "GLONASS"),
    GnssStatus.CONSTELLATION_GALILEO to ("🇪🇺" to "Galileo"),
    GnssStatus.CONSTELLATION_QZSS to ("🇯🇵" to "QZSS"),
    7 to ("🇮🇳" to "NavIC"),
    GnssStatus.CONSTELLATION_SBAS to ("🛰" to "SBAS"),
    GnssStatus.CONSTELLATION_UNKNOWN to ("🛰" to "其他"),
)

@Composable
internal fun SatelliteSky(frame: SignalFrame?, tracking: Boolean, onToggle: (() -> Unit)?) {
    val points = frame?.sky.orEmpty()
    val metrics = frame?.radios?.get(3)?.values.orEmpty()
    val visible = metrics["可见卫星"]?.toInt()?.toString() ?: "—"
    val used = metrics["参与定位"]?.toInt()?.toString() ?: "—"
    Column(Modifier.fillMaxWidth().background(C.Panel, RoundedCornerShape(10.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(ui("GNSS 实时天空图"), color = Color.White, fontSize = 14.sp)
            Spacer(Modifier.weight(1f))
            if (onToggle != null) SignalAction(if (tracking) ui("关闭测速") else ui("开启测速"), C.Type, onToggle)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text((if (inEnglish) "Visible  $visible" else "可见  $visible"), color = C.Variable, fontSize = 13.sp)
            Text((if (inEnglish) "Used  $used" else "参与定位  $used"), color = C.Type, fontSize = 13.sp)
            Text(ui("精度  ") + "${metrics["精度 m"]?.display() ?: "—"} m", color = C.Function, fontSize = 13.sp)
        }
        if (tracking) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.sizeIn(maxWidth = 360.dp).fillMaxWidth().aspectRatio(1f)) {
                val radius = size.minDimension / 2 - 17.dp.toPx()
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = C.Text.toArgb()
                    textAlign = Paint.Align.CENTER
                    textSize = 11.sp.toPx()
                }
                val canvas = drawContext.canvas.nativeCanvas
                fun position(az: Float, el: Float, r: Float = radius): Offset {
                    val (x, y) = skyPosition(az, el)
                    return center + Offset(x * r, y * r)
                }
                drawCircle(Color(0xFF101C26), radius)
                for (i in 1..3) drawCircle(Color(0xFF425765), radius * i / 3, style = Stroke(1.dp.toPx()))
                for (i in 0..11) drawLine(Color(0xFF30404F), center, position(30f * i, 0f))
                listOf(ui("北"), ui("东"), ui("南"), ui("西")).forEachIndexed { i, label ->
                    val p = position(90f * i, 0f, radius + 11.dp.toPx())
                    canvas.drawText(label, p.x, p.y + paint.textSize / 3, paint)
                }
                val occupied = mutableListOf<Offset>()
                val w = 19.dp.toPx()
                val h = 22.dp.toPx()
                val offsets = buildList {
                    add(Offset.Zero)
                    for (step in 1..5) for (direction in 0..15) {
                        val angle = direction * Math.PI / 8
                        add(Offset(cos(angle).toFloat(), sin(angle).toFloat()) * (step * 7.dp.toPx()))
                    }
                }
                // Keep the true bearing at the small dot when a nearby flag has to move.
                val labels = points.sortedWith(compareByDescending<SkyPoint> {
                    it.system == GnssStatus.CONSTELLATION_BEIDOU
                }.thenByDescending { it.used }.thenBy { it.system }.thenBy { it.id }).mapNotNull { satellite ->
                    if (!satellite.azimuth.isFinite() || !satellite.elevation.isFinite()) return@mapNotNull null
                    val p = position(satellite.azimuth, satellite.elevation)
                    val marker = offsets.asSequence().map { p + it }.firstOrNull { candidate ->
                        (candidate - center).getDistance() <= radius && occupied.none {
                            kotlin.math.abs(candidate.x - it.x) < w && kotlin.math.abs(candidate.y - it.y) < h
                        }
                    }
                    if (marker != null) occupied += marker
                    val tint = if (satellite.used) C.Type else C.PowerLine
                    if (marker == null || marker != p) {
                        if (marker != null) drawLine(tint.copy(alpha = .65f), p, marker, .8.dp.toPx())
                        drawCircle(tint, 2.dp.toPx(), p)
                    }
                    marker?.let { satellite to it }
                }
                for ((satellite, p) in labels) {
                    val flag = skySystems[satellite.system]?.first ?: "🛰"
                    val origin = p - Offset(w / 2, h / 2)
                    val rounding = CornerRadius(4.dp.toPx())
                    val box = Size(w, h)
                    drawRoundRect(Color(0xFF0D141C), origin, box, rounding)
                    if (satellite.used) drawRoundRect(C.Type, origin, box, rounding, style = Stroke(1.4.dp.toPx()))
                    paint.color = Color.White.toArgb()
                    paint.textSize = 13.dp.toPx()
                    canvas.drawText(flag, p.x, p.y - 4.dp.toPx() - (paint.ascent()+paint.descent())/2, paint)
                    paint.textSize = 8.dp.toPx()
                    paint.color = (if (satellite.used) C.Type else Color.White).toArgb()
                    canvas.drawText(satellite.id.toString(), p.x, p.y + 9.dp.toPx(), paint)
                }
            }
            if (points.isEmpty()) Text(ui("等待卫星数据"), color = C.Text, fontSize = 13.sp)
        }
        if (points.isNotEmpty()) {
            Text(ui("绿框表示参与定位   ·   参与 / 可见"), color = C.Text, fontSize = 12.sp)
            val systems = skySystems.keys.filter { system ->
                system == GnssStatus.CONSTELLATION_BEIDOU || points.any { it.system == system }
            }
            systems.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { system ->
                        val (flag, name) = skySystems.getValue(system)
                        val group = points.filter { it.system == system }
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Text("$flag  ${ui(name)}", color = C.Text, fontSize = 12.sp)
                            Spacer(Modifier.weight(1f))
                            Text("${group.count { it.used }}/${group.size}", color = C.Type, fontSize = 12.sp)
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
