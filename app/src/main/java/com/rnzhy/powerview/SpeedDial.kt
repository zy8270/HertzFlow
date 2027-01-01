package com.rnzhy.powerview

import android.graphics.Paint
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlin.math.*

internal data class SpeedReading(
    val phase: String = "等待测速", val rate: Float = 0f, val latency: Double? = null,
    val download: Double? = null, val upload: Double? = null,
    val selection: String? = null, val server: String? = null, val note: String? = null,
)

@Composable
internal fun SpeedMetrics(reading: SpeedReading, running: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)
        .background(C.Panel, androidx.compose.foundation.shape.RoundedCornerShape(9.dp))
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf("延迟" to reading.latency, "下载" to reading.download, "上传" to reading.upload)
            .forEachIndexed { i, (label, result) ->
                if (i > 0) Spacer(Modifier.width(1.dp).height(34.dp).background(C.Border))
                val active = running && reading.phase.startsWith(label)
                val tint = listOf(C.Type, C.PowerLine, C.Charging)[i]
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(label + if (i == 0) "  ms" else "  Mbps", fontSize = 11.sp, lineHeight = 16.sp,
                        color = if (active) tint else C.TextDim)
                    val line = result?.let { (if (i == 0) "%.1f" else "%.2f").format(it) } ?: if (active) "…" else "—"
                    Text(line, fontSize = 17.sp, lineHeight = 24.sp, maxLines = 1,
                        color = if (result == null && !active) C.TextDim else tint)
                }
            }
    }
}

@Composable
internal fun SpeedDial(reading: SpeedReading, running: Boolean) {
    val value by animateFloatAsState(reading.rate, tween(220), label = "Mbps")
    val accent by androidx.compose.animation.animateColorAsState(if (reading.phase.startsWith("上传")) C.Charging else C.PowerLine, label = "phase")
    val track = C.Border
    val dim = C.TextDim
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.widthIn(max = 310.dp).fillMaxWidth().aspectRatio(1.35f)) {
            val r = size.width * .37f
            val hub = Offset(size.width / 2, size.height * .62f)
            val origin = hub - Offset(r, r)
            val circle = Size(2*r, 2*r)
            fun point(turn: Float, distance: Float): Offset {
                val a = Math.toRadians(145.0 + 250 * turn)
                return hub + Offset(cos(a).toFloat(), sin(a).toFloat()) * distance
            }
            fun fraction(speed: Float) = (ln(1 + speed) / ln(1001f)).coerceIn(0f, 1f)
            val progress = fraction(value)
            val arc = Stroke(8.dp.toPx(), cap = StrokeCap.Round)
            drawArc(track, 145f, 250f, false, origin, circle, style = arc)
            drawArc(accent.copy(alpha = .12f), 145f, 250f * progress, false, origin, circle,
                style = Stroke(16.dp.toPx(), cap = StrokeCap.Round))
            drawArc(accent, 145f, 250f * progress, false, origin, circle, style = arc)
            for (i in 0..60) {
                val f = i / 60f
                drawLine(if (f <= progress) accent else dim, point(f, r - 8.dp.toPx()),
                    point(f, r - (if (i % 5 == 0) 16 else 12).dp.toPx()), 1.dp.toPx())
            }
            paint.textSize = 10.sp.toPx()
            paint.color = dim.toArgb()
            for (tick in listOf(0,1,3,10,30,100,300,1000)) {
                val p = point(fraction(tick.toFloat()), r + 16.dp.toPx())
                drawContext.canvas.nativeCanvas.drawText(tick.toString(), p.x, p.y + paint.textSize / 3, paint)
            }
            drawLine(accent, point(progress, r * .6f), point(progress, r - 5.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
            drawCircle(accent, 6.dp.toPx(), point(progress, r))
            drawCircle(C.Text, 2.dp.toPx(), point(progress, r))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.offset(y = 24.dp)) {
            Text(reading.phase + if (running) "中" else "", fontSize = 13.sp, color = accent)
            Text("%.2f".format(value), fontSize = 24.sp, color = C.Text,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
            Text("Mbps", fontSize = 12.sp, color = dim)
        }
    }
}
