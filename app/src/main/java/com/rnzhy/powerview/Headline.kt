package com.rnzhy.powerview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.rnzhy.powerview.ui.theme.CodeColors as C

internal fun android.content.Context.headlinePreferences() = getSharedPreferences("headline_metrics", 0)
internal fun signalHeadlineKey(tab: Int) = "signal_$tab"
internal fun powerHeadlineKey(did: String?) = did?.takeIf { it.isNotEmpty() }?.let { "plug_$it" } ?: "battery"

internal data class HeadlineValue(val text: String, val unit: String, val label: String, val frozen: Boolean = false)

internal const val HIDE_HEADLINE_HINT = "hide_headline_hint"

// 只允许本进程首次创建首页时提示。通知打开、任务恢复也会消耗首次机会。
internal class LaunchHintGate {
    private var first = true
    fun consume(fresh: Boolean, fromLauncher: Boolean): Boolean {
        val show = first && fresh && fromLauncher
        first = false
        return show
    }
}

@Composable
internal fun HomeReadout(
    reading: HeadlineValue, status: String, gestures: Modifier, showNumber: Boolean = true,
) {
    Column(gestures.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(listOf(reading.label, status).filter { it.isNotBlank() }.joinToString("  ·  "),
            color = C.Text, fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 1)
        if (showNumber) {
            Text(reading.text, color = C.PowerLine, fontSize = if (reading.text.length > 9) 34.sp else 44.sp,
                fontWeight = FontWeight.Light, maxLines = 1)
        }
    }
}

internal class HeadlineState : ViewModel() {
    var hintPending by mutableStateOf(false)
        private set

    fun startHint(disabled: Boolean) { hintPending = !disabled }
    fun dismissHint() { hintPending = false }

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
    Headline(powerHeadlineKey(did), options, Metric.POWER.name, onClick, { id ->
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
    val prefs = remember(ctx) { ctx.headlinePreferences() }
    val saved = remember(source) { prefs.getString(source, default) }
    val selected = state.choices[source] ?: saved ?: default
    val choice = if (selected in options || default.isEmpty()) selected else default
    val choices = if (choice in options) options else options + (choice to ui(choice))
    val held = state.frozen[source]
    val shown = held?.copy(frozen = true) ?: read(choice)
    var capture by remember(source) { mutableStateOf<HeadlineValue?>(null) }
    val open = { state.dismissHint(); capture = shown }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        if (!fullscreen && state.hintPending) {
            HeadlineHint(ctx as ComponentActivity, state) {
                prefs.edit().putBoolean(HIDE_HEADLINE_HINT, true).apply()
                state.dismissHint()
            }
        }
        content(shown, Modifier.combinedClickable(
            onClick = { state.dismissHint(); (onClick ?: open)() }, onLongClick = open, onLongClickLabel = ui("选择指标或冻结读数")))
        if (!fullscreen && held != null) Text(ui("已冻结 · 点此解冻"), color = C.Function, fontSize = 13.sp,
            modifier = Modifier.clickable { state.frozen.remove(source) }.padding(6.dp))
    }
    val snapshot = capture ?: return
    AlertDialog(onDismissRequest = { capture = null }, containerColor = C.PanelAlt,
        title = { Text(ui("顶部大数字"), color = C.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                TextButton(enabled = held != null || snapshot.text != "—", onClick = {
                    if (held != null) state.frozen.remove(source) else state.frozen[source] = snapshot
                    capture = null
                }) {
                    Text(if (held != null) ui("解冻读数") else (if (inEnglish) "Freeze ${snapshot.text} ${snapshot.unit}" else "冻结  ${snapshot.text} ${snapshot.unit}"),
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
        }, confirmButton = { TextButton(onClick = { capture = null }) { Text(ui("关闭"), color = C.PowerLine) } })
}

// 零高锚点让箭头指向数字顶部，不挤动下方曲线或遮住长按区域。
@Composable
private fun HeadlineHint(activity: ComponentActivity, state: HeadlineState, disable: () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            visible = true
            try {
                delay(3000L)
                state.dismissHint()
            } finally {
                visible = false
            }
        }
    }
    if (!visible) return
    Box(Modifier.fillMaxWidth().height(0.dp)) {
        Popup(
            alignment = Alignment.BottomCenter,
            onDismissRequest = state::dismissHint,
            properties = PopupProperties(focusable = false, dismissOnClickOutside = true),
        ) {
            val background = androidx.compose.ui.graphics.Color(0xFF203344)
            Column(Modifier.padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(
                    Modifier.widthIn(max = 340.dp).background(background, RoundedCornerShape(12.dp))
                        .padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(ui("长按大数字切换指标，悬浮窗会同步显示。"), color = androidx.compose.ui.graphics.Color.White,
                        fontSize = 13.sp, lineHeight = 18.sp,
                        modifier = Modifier.weight(1f).padding(vertical = 9.dp))
                    TextButton(onClick = disable, modifier = Modifier.widthIn(max = 122.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
                        Text(ui("不再提示"), color = C.PowerLine, fontSize = 13.sp)
                    }
                }
                Canvas(Modifier.size(16.dp, 8.dp)) {
                    drawPath(Path().apply {
                        moveTo(0f, 0f)
                        lineTo(size.width, 0f)
                        lineTo(size.width / 2f, size.height)
                        close()
                    }, background)
                }
            }
        }
    }
}
