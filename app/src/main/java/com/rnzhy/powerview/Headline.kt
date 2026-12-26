package com.rnzhy.powerview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.rnzhy.powerview.ui.theme.CodeColors as C

internal data class HeadlineValue(val text: String, val unit: String, val label: String, val frozen: Boolean = false)

internal class HeadlineState : ViewModel() {
    val choices = mutableStateMapOf<String, String>()
    val frozen = mutableStateMapOf<String, HeadlineValue>()

    fun select(source: String, id: String) {
        choices[source] = id
        frozen.remove(source)
    }
}

internal fun PlugProfile?.extraMetrics() = buildSet {
    if ((this@extraMetrics?.voltagePiid ?: 0) > 0) add(Metric.VOLTAGE)
    if ((this@extraMetrics?.electricCurrentPiid ?: 0) > 0) add(Metric.CURRENT)
    if ((this@extraMetrics?.temperaturePiid ?: 0) > 0) add(Metric.TEMPERATURE)
}

internal fun batteryValue(info: PowerInfo?, scale: DisplayScale, metric: Metric): Float? {
    info ?: return null
    return when (metric) {
        Metric.POWER -> info.powerW.toFloat()
        Metric.VOLTAGE -> info.voltageMv.takeUnless { info.voltageUnsupported }?.div(1000f)
        Metric.CURRENT -> kotlin.math.abs(info.currentUa.toFloat()) * scale.currentFactor / 1_000_000f
        Metric.LEVEL -> info.levelPercent.takeIf { it >= 0 }?.toFloat()
        Metric.TEMPERATURE -> info.temperatureC.toFloat()
    }?.takeIf { it.isFinite() }
}

internal fun plugValue(live: PlugLive?, last: PowerSample?, metric: Metric): Float? {
    val reading = live?.reading
    val value = when (metric) {
        Metric.POWER -> reading?.displayPowerW()
        Metric.VOLTAGE -> reading?.voltageV
        Metric.CURRENT -> reading?.currentA
        Metric.TEMPERATURE -> live?.temperatureC
        Metric.LEVEL -> null
    }
    return (value ?: last?.valueOf(metric, DisplayScale.Identity))?.takeIf { it.isFinite() }
}

@Composable
internal fun PowerReadout(
    did: String?, metrics: Set<Metric>, fullscreen: Boolean = false, onClick: () -> Unit, value: (Metric) -> Float?,
    content: @Composable (HeadlineValue, Modifier) -> Unit,
) {
    val options = (listOf(Metric.POWER) + metrics).associate { it.name to (it.label + " · " + it.unit) }
    Headline(did?.let { "plug_$it" } ?: "battery", options, Metric.POWER.name, onClick, { id ->
        val m = Metric.valueOf(id)
        HeadlineValue(value(m)?.let { formatValue(it, m) } ?: "—", m.unit, m.label)
    }, fullscreen, content)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Headline(
    source: String, options: Map<String, String>, default: String, onClick: (() -> Unit)?,
    read: (String) -> HeadlineValue, fullscreen: Boolean = false, content: @Composable (HeadlineValue, Modifier) -> Unit,
) {
    val ctx = LocalContext.current
    val state = remember(ctx) { ViewModelProvider(ctx as ComponentActivity)[HeadlineState::class.java] }
    val prefs = remember(ctx) { ctx.getSharedPreferences("headline_metrics", 0) }
    val saved = remember(source) { prefs.getString(source, default) }
    val selected = state.choices[source] ?: saved ?: default
    val choice = if (selected in options || default.isEmpty()) selected else default
    val choices = if (choice in options) options else options + (choice to choice)
    val held = state.frozen[source]
    val shown = held?.copy(frozen = true) ?: read(choice)
    var capture by remember(source) { mutableStateOf<HeadlineValue?>(null) }
    val open = { capture = shown }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        content(shown, Modifier.combinedClickable(
            onClick = onClick ?: open, onLongClick = open, onLongClickLabel = "选择指标或冻结读数"))
        if (!fullscreen && held != null) Text("已冻结 · 点此解冻", color = C.Function, fontSize = 13.sp,
            modifier = Modifier.clickable { state.frozen.remove(source) }.padding(6.dp))
    }
    val snapshot = capture ?: return
    AlertDialog(onDismissRequest = { capture = null }, containerColor = C.PanelAlt,
        title = { Text("顶部大数字", color = C.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                TextButton(enabled = held != null || snapshot.text != "—", onClick = {
                    if (held != null) state.frozen.remove(source) else state.frozen[source] = snapshot
                    capture = null
                }) {
                    Text(if (held != null) "解冻读数" else "冻结  ${snapshot.text} ${snapshot.unit}",
                        color = if (snapshot.text == "—") C.TextDim else C.PowerLine)
                }
                HorizontalDivider(color = C.Border)
                choices.forEach { (id, title) ->
                    Row(Modifier.fillMaxWidth().clickable {
                        state.select(source, id)
                        prefs.edit().putString(source, id).apply()
                        capture = null
                    }.heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f), color = if (id == choice) C.PowerLine else C.Text)
                        if (id == choice) Text("✓", color = C.PowerLine)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { capture = null }) { Text("关闭", color = C.PowerLine) } })
}
