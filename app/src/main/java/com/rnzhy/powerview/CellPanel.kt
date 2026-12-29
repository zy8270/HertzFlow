package com.rnzhy.powerview

import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlinx.coroutines.awaitCancellation
import java.util.Locale

internal fun Radio.fullDetails() = buildString {
    append(details)
    for (cell in cells) {
        append("\n").append(cell.fields().joinToString("  "))
    }
}

private fun coordinates(lon: Double, lat: Double) = String.format(Locale.US, "%.5f / %.5f", lon, lat)

@Suppress("MissingPermission")
@Composable
private fun PositionEye(frame: SignalFrame, live: Boolean) {
    val ctx = LocalContext.current
    var open by remember(live) { mutableStateOf(false) }
    var fix by remember { mutableStateOf<String?>(null) }
    val values = frame.radios.getOrNull(3)?.values.orEmpty()
    val stored = values["经度 °"]?.let { lon -> values["纬度 °"]?.let { coordinates(lon, it) } }
    // 仅在查看实时位置期间订阅，位置不进入采样、导出和持久化路径。
    LaunchedEffect(open, live) {
        if (!open || !live) return@LaunchedEffect
        (ctx as ComponentActivity).lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val manager = ctx.getSystemService(LocationManager::class.java) ?: return@repeatOnLifecycle
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    fix = coordinates(location.longitude, location.latitude)
                }
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
                @Deprecated("Legacy callback")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }
            try {
                for (provider in listOf("gps","network")) runCatching {
                    manager.requestLocationUpdates(provider, 1000L, 0f, listener, Looper.getMainLooper())
                }
                awaitCancellation()
            } finally {
                runCatching { manager.removeUpdates(listener) }
                fix = null
            }
        }
    }
    val tint = if (open) C.PowerLine else C.TextDim
    Row(Modifier.clickable { open = !open; fix = null }.heightIn(min = 30.dp)
        .semantics { contentDescription = if (open) ui("隐藏位置") else ui("查看位置") },
        verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(21.dp)) {
            drawOval(tint, Offset(0f, size.height * .2f), size.copy(height = size.height * .6f), style = Stroke(1.5.dp.toPx()))
            drawCircle(tint, size.width * .14f)
            if (!open) drawLine(tint, Offset(0f, size.height), Offset(size.width, 0f), 1.6.dp.toPx())
        }
        Spacer(Modifier.width(6.dp))
        Text(when {
            !open -> ui("位置已隐藏")
            stored != null -> stored
            !live -> ui("此样本未记录坐标")
            !ctx.allowed(android.Manifest.permission.ACCESS_FINE_LOCATION) || !ctx.locationOn() -> ui("请开启精确定位")
            else -> fix ?: ui("定位中…")
        }, color = tint, fontSize = 12.sp)
    }
}

@Composable
private fun Property(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = C.TextDim, fontSize = 13.sp, lineHeight = 16.sp, modifier = Modifier.weight(1f))
        Text(value, color = C.Variable, fontSize = 13.sp, lineHeight = 16.sp, textAlign = TextAlign.End)
    }
    HorizontalDivider(color = C.GridAxis.copy(alpha = .45f))
}

@Composable
internal fun CellPanel(frame: SignalFrame, tab: Int, live: Boolean) {
    val radio = frame.radios[tab]
    val serving = radio.cells.filter { it.role != "邻区" }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(ui("服务小区"), color = C.Text, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        PositionEye(frame, live)
    }
    if (radio.details.isNotBlank()) Text(signalText(radio.details), color = C.Text, fontSize = 12.sp, lineHeight = 16.sp)
    for (c in serving) {
        Property(ui(c.role), c.rat)
        val legacy = c.rat == "GSM" || c.rat == "WCDMA"
        Property(if (legacy) "LAC" else "TAC", c.tac)
        Property(when (c.rat) { "GSM" -> "BSIC"; "WCDMA" -> "PSC"; else -> "PCI" }, c.pci)
        Property(when (c.rat) { "NR" -> "NCI"; "LTE" -> "ECI"; else -> "CID" }, c.ci)
        Property(when (c.rat) { "NR" -> "NR-ARFCN"; "LTE" -> "EARFCN"; "WCDMA" -> "UARFCN"; else -> "ARFCN" }, c.channel)
        c.frequency?.let { Property(ui("频率"), "${it.display()} MHz") }
        if (!legacy) Property("BAND", c.band)
        val prefix = if (c.rat == "NR") "SS-" else ""
        Property(if (legacy) ui("信号") else "${prefix}RSRP", if (c.power == "—") "—" else "${c.power} dBm")
        if (!legacy) {
            Property("${prefix}RSRQ", if (c.quality == "—") "—" else "${c.quality} dB")
            Property(if (c.rat == "NR") "SS-SINR" else "RSSNR", if (c.sinr == "—") "—" else "${c.sinr} dB")
        }
    }
}

@Composable
internal fun NeighborPanel(radio: Radio?) {
    val neighbors = radio?.cells.orEmpty().filter { it.role == "邻区" }
    Text((if (inEnglish) "Neighbors · ${neighbors.size}" else "邻区 · ${neighbors.size}"), color = C.Text, fontWeight = FontWeight.Medium)
    if (neighbors.isEmpty()) Text(ui("系统未上报邻区"), color = C.TextDim, fontSize = 12.sp)
    for ((rat, rows) in neighbors.groupBy { it.rat }) {
        val nr = rat == "NR"
        val legacy = rat == "GSM" || rat == "WCDMA"
        val labels = when {
            nr -> listOf("BAND","NR-ARFCN","PCI","SS-RSRP","SS-RSRQ","SS-SINR")
            legacy -> listOf("BAND",ui("频点"),if (rat == "GSM") "BSIC" else "PSC","dBm","—","—")
            else -> listOf("BAND","EARFCN","PCI","RSRP","RSRQ","RSSNR")
        }
        Text("$rat  ·  dBm / dB", color = C.TextDim, fontSize = 11.sp, lineHeight = 14.sp)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = maxOf(maxWidth, (296 * androidx.compose.ui.platform.LocalDensity.current.fontScale).dp)
            Column(Modifier.excludePanelSwipe().horizontalScroll(rememberScrollState()).width(width)) {
                for (i in -1 until rows.size) {
                    val cells = if (i < 0) labels else rows[i].run { listOf(band,channel,pci,power,quality,sinr) }
                    Row(Modifier.fillMaxWidth().background(if (i % 2 == 0) C.Panel else C.PanelAlt)) {
                        cells.forEachIndexed { j, text ->
                            Text(text, color = if (i < 0) C.TextDim else C.Variable,
                                fontSize = if (i < 0) 10.sp else 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center,
                                modifier = Modifier.weight(when (j) { 0 -> .79f; 1 -> 1.29f; 2 -> .66f; else -> 1.086f }))
                        }
                    }
                }
            }
        }
    }
}
