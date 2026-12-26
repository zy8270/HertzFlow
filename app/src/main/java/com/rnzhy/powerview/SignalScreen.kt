package com.rnzhy.powerview

import android.Manifest.permission.*
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlinx.coroutines.*
import java.io.File
import java.util.Locale
import kotlin.math.abs

@Composable
internal fun ColumnScope.SignalHome(
    sourceRow: @Composable () -> Unit, settings: AppSettings, interactive: Boolean, gps: Boolean,
    onGpsChange: (Boolean) -> Unit, onToggleRecording: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val recording by SignalService.recording.collectAsState()
    val live by SignalService.recent.collectAsState()
    val error by SignalService.failure.collectAsState()
    val prefs = remember { ctx.getSharedPreferences("signal_chart", 0) }
    var tab by rememberSaveable { mutableIntStateOf(prefs.getInt("tab", 0)) }
    var fileName by rememberSaveable { mutableStateOf<String?>(null) }
    var history by remember { mutableStateOf<List<SignalFrame>>(emptyList()) }
    var preview by remember { mutableStateOf(live) }
    var menu by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    val file = fileName?.let { File(ctx.signalDir(), it) }
    val permissions = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        revision++
        SignalService.resumeIfEnabled(ctx, gps)
    }
    val export = rememberLauncherForActivityResult(CreateDocument("text/csv")) { uri ->
        if (uri != null && file != null) scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { ctx.exportSignals(file, uri) } }
            Toast.makeText(ctx, if (result.isSuccess) "已导出 CSV" else "导出失败", Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(menu) {
        if (menu) files = withContext(Dispatchers.IO) {
            ctx.signalDir().listFiles().orEmpty().filter { it.extension == "jsonl" && it.name != SignalService.activeFile }.sortedByDescending { it.name }
        }
    }
    LaunchedEffect(fileName) {
        history = emptyList()
        loading = file != null
        if (file != null) history = withContext(Dispatchers.IO) {
            runCatching { file.history() }.getOrDefault(emptyList())
        }
        loading = false
    }
    LaunchedEffect(recording, fileName, gps, revision) {
        if (!recording && file == null) {
            if (preview.isEmpty()) preview = live
            (ctx as ComponentActivity).lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                ctx.signalFrames(gps).collect {
                    SignalService.latest.value = it
                    preview = (preview + it).takeLast(900)
                }
            }
        } else preview = emptyList()
    }
    val samples = when {
        file != null -> history
        recording -> live
        else -> preview
    }
    val fine = ctx.allowed(ACCESS_FINE_LOCATION)
    val phone = ctx.allowed(READ_PHONE_STATE)
    val enabled = ctx.locationOn()
    val notify = Build.VERSION.SDK_INT < 33 || ctx.allowed(POST_NOTIFICATIONS)
    var neighbors by remember(tab) { mutableStateOf(false) }
    var selected by remember(fileName, recording) { mutableStateOf<Long?>(null) }
    val current = selected?.let { t -> samples.lastOrNull { it.time == t } } ?: samples.lastOrNull()
    val radio = current?.radios?.get(tab)
    val keys = remember(samples, tab) {
        signalKeys(tab, samples.flatMap { it.radios[tab].values.keys }.toSet())
    }
    val primary = if (tab == 3) "速度 km/h" else keys.firstOrNull { radio?.values?.containsKey(it) == true }
    val speed by SignalService.measureSpeed.collectAsState()
    val tracking = speed || (if (recording) SignalService.coordinates else gps)
    val listMode = settings.viewMode == ViewMode.LIST
    var inspected by remember(tab, fileName, listMode) { mutableStateOf<SignalFrame?>(null) }
    LaunchedEffect(tab, fileName) {
        if (tab == 3 && fileName == null) SignalService.measureSpeed.value = true
    }
    val status = when {
        file != null -> file.nameWithoutExtension.toLong().signalTime("yyyy-MM-dd HH:mm:ss")
        recording -> {
            val elapsed = ((live.lastOrNull()?.time ?: SignalService.startedAt) - SignalService.startedAt)
                .coerceAtLeast(0) / 1000
            "● 已记录 " + String.format(Locale.US, "%02d:%02d:%02d", elapsed/3600, elapsed/60%60, elapsed%60)
        }
        else -> "实时预览 · 2 秒采样"
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box {
            SignalAction("历史") { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = C.PanelAlt) {
                if (files.isEmpty()) DropdownMenuItem(text = { Text("暂无记录", color = muted) }, onClick = { menu = false })
                files.forEach { f ->
                    DropdownMenuItem(text = {
                        Text(f.nameWithoutExtension.toLong().signalTime("yyyy-MM-dd HH:mm:ss"), color = C.Text)
                    }, onClick = { fileName = f.name; menu = false })
                }
            }
        }
        Text(status, color = if (recording) C.Type else muted, fontSize = 11.sp, maxLines = 1,
            modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
        if (file != null) SignalAction("回到实时", C.Type) { fileName = null }
        else RecordingPill(recording = recording, onToggle = onToggleRecording)
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(primary?.let { radio?.values?.get(it)?.metricText(it) } ?: "—",
            color = C.PowerLine, fontSize = 44.sp, fontWeight = FontWeight.Light, maxLines = 1)
        Text(listOfNotNull(primary, radio?.status ?: if (loading) "读取历史中" else "正在读取").joinToString("  ·  "),
            color = C.Text, fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 1)
    }
    Spacer(Modifier.height(8.dp))
    sourceRow()
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf("卡1", "卡2", "Wi-Fi", "定位").forEachIndexed { i, label ->
            val active = tab == i
            Box(Modifier.weight(1f).clip(RoundedCornerShape(7.dp))
                .background(if (active) C.Accent else C.PanelAlt)
                .clickable { tab = i; prefs.edit().putInt("tab", i).apply() }
                .padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                Text(label, color = if (active) Color.White else C.Text, fontSize = 13.sp)
            }
        }
    }
    if (file == null) {
        error?.let { Text(it, color = coral, fontSize = 13.sp) }
        if (!fine || !phone || !notify || !enabled) {
            Text(listOfNotNull(
                if (!phone) "读取双卡需要电话权限" else null,
                if (!fine || !enabled) "小区和记录需要精确位置及系统定位" else null,
                if (!notify) "通知可用于停止记录" else null
            ).joinToString(" · "), color = C.Function, fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!phone || !fine || !notify) {
                    SignalAction("授权") {
                        permissions.launch(buildList {
                            if (!phone) add(READ_PHONE_STATE)
                            if (!fine) { add(ACCESS_COARSE_LOCATION); add(ACCESS_FINE_LOCATION) }
                            if (!notify && Build.VERSION.SDK_INT >= 33) add(POST_NOTIFICATIONS)
                        }.toTypedArray())
                    }
                    SignalAction("权限设置") {
                        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:${ctx.packageName}")))
                    }
                }
                if (!enabled) SignalAction("开启定位") { ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
            }
        }
    }

    if (listMode) {
        val source = file ?: if (recording) SignalService.activeFile?.let { File(ctx.signalDir(), it) } else null
        key(tab, fileName, recording, settings.listIntervalMs) {
            SignalList(samples, tab, settings.listIntervalMs, source, file != null,
                Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) { inspected = it }
        }
        inspected?.let { frame ->
            val item = frame.radios[tab]
            AlertDialog(onDismissRequest = { inspected = null }, containerColor = C.PanelAlt,
                title = { Text(frame.time.signalTime("yyyy-MM-dd HH:mm:ss"), color = C.Text) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(frame.network, color = C.Type)
                        Text(item.status, color = C.Variable)
                        item.values.forEach { (name, value) -> Text("$name   ${value.display()}", color = C.Text) }
                        if (item.details.isNotEmpty()) Text(item.details, color = C.Text)
                    }
                }, confirmButton = { SignalAction("关闭") { inspected = null } })
        }
        return
    }
    key(fileName, recording) {
        SignalChart(samples, keys, tab, file != null, current, selected, interactive) { selected = it }
    }
    Spacer(Modifier.height(12.dp))
    if (tab == 3 && file == null) {
        SatelliteSky(samples.lastOrNull(), tracking,
            if (if (recording) SignalService.coordinates else gps) null
            else { { SignalService.measureSpeed.value = !speed } })
        Spacer(Modifier.height(10.dp))
    }
    Column(Modifier.fillMaxWidth().background(C.Panel, RoundedCornerShape(10.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("网络信息", Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.Medium)
            Text(current?.time?.signalTime().orEmpty(), color = muted, fontSize = 12.sp)
        }
        Text(current?.network ?: "暂无网络数据", color = C.Type, fontSize = 14.sp)
        HorizontalDivider(color = C.GridAxis)
        Text(radio?.status ?: "暂无样本", color = C.Variable, fontSize = 14.sp)
        val details = radio?.details.orEmpty()
        val summary = details.substringBefore("\n邻区")
        if (summary.isNotEmpty()) Text(summary.replace(Regex("  (-?[0-9]+) dBm"), "  $1 dBm"), color = C.Text, fontSize = 13.sp, lineHeight = 21.sp)
        if (summary != details) {
            SignalAction(if (neighbors) "收起邻区" else "查看邻区") { neighbors = !neighbors }
            if (neighbors) Text(details.drop(summary.length + 1), color = C.Text, fontSize = 13.sp, lineHeight = 21.sp)
        }
        HorizontalDivider(color = C.GridAxis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (file == null) {
                Text("采集定位坐标", color = C.Text, fontSize = 13.sp)
                Spacer(Modifier.weight(1f))
                if (recording) Text(if (SignalService.coordinates) "已开启" else "已关闭", color = C.Variable)
                else SignalAction(if (gps) "已开启" else "已关闭", if (gps) C.Type else C.Text) { onGpsChange(!gps) }
            } else {
                SignalAction("导出 CSV") { export.launch("signal-${file.nameWithoutExtension}.csv") }
                SignalAction("删除记录", coral) { remove = true }
            }
        }
    }
    Spacer(Modifier.navigationBarsPadding())
    if (remove && file != null) AlertDialog(onDismissRequest = { remove = false },
        containerColor = C.PanelAlt, titleContentColor = Color.White, textContentColor = C.Text,
        title = { Text("删除这次信号记录？") }, text = { Text("删除后无法恢复。") },
        confirmButton = { SignalAction("删除", coral) {
            if (file.delete()) fileName = null else Toast.makeText(ctx, "删除失败", Toast.LENGTH_SHORT).show()
            remove = false
        } },
        dismissButton = { SignalAction("取消") { remove = false } })
}

internal val muted = Color(0xFFB6BDC7)
private val coral = Color(0xFFFF9990)

@Composable
internal fun SignalAction(label: String, tint: Color = C.PowerLine, click: () -> Unit) {
    Text(label, color = tint, fontSize = 13.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(7.dp)).background(tint.copy(alpha = 0.14f))
            .clickable(onClick = click).padding(horizontal = 10.dp, vertical = 7.dp))
}

internal fun Double.metricText(key: String) = when (key) {
    "速度 km/h", "精度 m", "海拔 m", "方向 °" -> String.format(Locale.US, "%.1f", this)
    else -> display()
}

internal fun Double.display() = if (this == toLong().toDouble()) toLong().toString()
    else String.format(Locale.US, "%.6f", this).trimEnd('0')

private val cellKeys = listOf("SS-RSRP dBm", "SS-RSRQ dB", "SS-SINR dB",
    "RSRP dBm", "RSRQ dB", "RSSNR dB", "CSI-RSRP dBm", "CSI-RSRQ dB", "CSI-SINR dB",
    "RSSI dBm", "CQI", "TA", "GSM dBm", "WCDMA dBm", "信号 dBm")

internal fun signalKeys(tab: Int, seen: Set<String>): List<String> {
    val order = when (tab) {
        2 -> listOf("RSSI dBm", "链路 Mbps", "频率 MHz", "接收 Mbps", "发送 Mbps")
        3 -> listOf("速度 km/h", "精度 m", "海拔 m", "方向 °", "可见卫星", "参与定位", "纬度 °", "经度 °")
        else -> cellKeys
    }
    val base = if (tab == 2) order else order.take(6)
    return (base + order.filter { it in seen } + seen).distinct()
}

internal fun signalColor(tab: Int, key: String, index: Int): Color {
    val i = if (tab < 2) cellKeys.indexOf(key) else index
    return palette[i.coerceAtLeast(0) % palette.size]
}

private val palette = listOf(C.PowerLine, C.Type, C.Function, coral, Color(0xFFD5AAFF),
    Color(0xFFB5E584), Color(0xFFFFAADB), Color(0xFFFFB871), Color(0xFF8EAFFF),
    Color(0xFF5EE7FF), Color(0xFFEBCEB1), Color(0xFFCBDBFF), C.String, C.Variable, C.Number)

internal data class SignalWindow(val start: Long, val end: Long)

internal fun signalWindow(first: Long, latest: Long, span: Long, anchor: Long?): SignalWindow {
    val end = (anchor ?: latest).coerceIn(minOf(first + span, latest), latest)
    return SignalWindow(end - span, end)
}

@Composable
private fun SignalChart(
    samples: List<SignalFrame>, keys: List<String>, tab: Int, history: Boolean,
    current: SignalFrame?, selected: Long?, interactive: Boolean, select: (Long?) -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("signal_chart", 0) }
    val maxSpan = if (history) 86400000L else 1800000L
    var span by rememberSaveable { mutableLongStateOf(if (history) maxSpan else prefs.getLong("window", 60000L)) }
    var anchor by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(history, samples.isEmpty()) {
        if (history && samples.isNotEmpty()) {
            span = (samples.last().time - samples.first().time).coerceIn(60000L, maxSpan)
        }
    }
    var locked by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val first = samples.firstOrNull()?.time ?: 0L
    val latest = samples.lastOrNull()?.time ?: first
    val window = signalWindow(first, latest, span, anchor)
    val visible = remember(samples, window) { samples.filter { it.time in window.start..window.end } }
    val prefKey = if (tab == 3) "curves_speed" else "curves_$tab"
    var active by remember(tab) {
        mutableStateOf(prefs.getStringSet(prefKey, null)?.toSet()
            ?: if (tab < 2) cellKeys.take(6).toSet() else keys.take(1).toSet())
    }
    val colors = remember(keys, tab) {
        keys.associateWith { k ->
            signalColor(tab, k, keys.indexOf(k))
        }
    }
    val lines = colors.filterKeys { it in active }
    val values = current?.radios?.get(tab)?.values.orEmpty()
    LaunchedEffect(span) {
        if (!history) {
            delay(400)
            prefs.edit().putLong("window", span).apply()
        }
    }
    LaunchedEffect(selected, window) {
        if (selected != null && selected !in window.start..window.end) select(null)
    }
    fun adjust(zoom: Float, pan: Float, focus: Float) {
        if (locked) return
        val next = (span / zoom).toLong().coerceIn(10000L, maxSpan)
        val end = window.end + ((next - span) * (1f - focus) - next * pan).toLong()
        anchor = if (end >= latest || latest - first <= next) null else maxOf(first + next, end)
        span = next
        select(null)
    }
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().background(C.Panel, RoundedCornerShape(10.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (history) "历史曲线 · 抽样显示" else if (tab == 3) "定位曲线" else "信号曲线", color = muted, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                if (anchor != null || selected != null) {
                    Text("回到最新", color = C.PowerLine, fontSize = 13.sp,
                        modifier = Modifier.clickable { anchor = null; select(null) })
                } else Text("点按读数 · 双指缩放", color = muted, fontSize = 11.sp)
            }
            SignalPlot(visible, tab, lines, window, selected, locked, interactive,
                if (expanded) 290 else 176, ::adjust, select)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns = (maxWidth.value / (94 * LocalDensity.current.fontScale)).toInt().coerceIn(1, 3)
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    keys.chunked(columns).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            row.forEach { k ->
                                val on = k in active
                                val reading = values[k]?.let {
                                    if (k.endsWith("°")) String.format(Locale.US, "%.4f", it) else it.metricText(k)
                                } ?: "—"
                                CurveToggle(k, reading, colors.getValue(k), on, Modifier.weight(1f)) {
                                    active = if (on) active - k else active + k
                                    prefs.edit().putStringSet(prefKey, active).apply()
                                }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WindowPickerButton(span, onSelect = { span = it; anchor = null; select(null) }, maxWindowMs = maxSpan)
                Spacer(Modifier.weight(1f))
                Text(selected?.signalTime() ?: "点按指标显隐", color = muted, fontSize = 11.sp)
                LockButton(locked, { locked = !locked })
                FullscreenButton(expanded, { expanded = !expanded })
            }
        }
    }
    content()
    if (expanded) Dialog(onDismissRequest = { expanded = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(C.Background).systemBarsPadding().verticalScroll(rememberScrollState())) {
            content()
        }
    }
}

// Canvas y grows down. Use signed values for both points and tick labels.
internal data class SignalAxis(val bottom: Double, val top: Double) {
    fun y(value: Double) = ((top - value) / (top - bottom)).toFloat()
    fun tick(index: Int) = top - (top - bottom) * index / 4
}

internal fun signalAxis(values: List<Double>, dbm: Boolean): SignalAxis? {
    val low = values.minOrNull() ?: return null
    val high = values.maxOrNull() ?: return null
    if (dbm) {
        val bottom = minOf(-125.0, kotlin.math.floor((low - 1) / 5) * 5)
        val top = maxOf(-85.0, kotlin.math.ceil((high + 1) / 5) * 5)
        val step = kotlin.math.ceil((top - bottom) / 4)
        return SignalAxis(bottom, bottom + 4 * step)
    }
    val pad = if (high == low) 1.0 else (high - low) * 0.08
    if (values.all { it % 1.0 == 0.0 }) {
        val step = kotlin.math.ceil((high - low + 2 * pad) / 4).coerceAtLeast(1.0)
        val center = kotlin.math.round((high + low) / 2)
        return SignalAxis(center - 2 * step, center + 2 * step)
    }
    return SignalAxis(low - pad, high + pad)
}

@Composable
private fun AxisLabels(axis: SignalAxis, right: Boolean, tint: Color) {
    Column(Modifier.fillMaxHeight().padding(start = if (right) 5.dp else 0.dp, end = if (right) 0.dp else 5.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = if (right) Alignment.Start else Alignment.End) {
        val span = axis.top - axis.bottom
        for (i in 0..4) {
            val value = axis.tick(i)
            val label = if (value % 1.0 == 0.0) value.display()
                else String.format(Locale.US, if (span < 0.1) "%.5f" else if (span < 10) "%.2f" else "%.1f", value)
            Text(label, color = tint, fontSize = 11.sp, lineHeight = 12.sp)
        }
    }
}

@Composable
private fun SignalPlot(
    data: List<SignalFrame>, tab: Int, lines: Map<String, Color>, window: SignalWindow,
    selected: Long?, locked: Boolean, interactive: Boolean, height: Int,
    adjust: (Float, Float, Float) -> Unit, select: (Long?) -> Unit,
) {
    val series = remember(data, tab, lines) {
        lines.keys.associateWith { k -> data.map { it.radios[tab].values[k] } }
    }
    val strength = remember(series) {
        signalAxis(series.filterKeys { it.endsWith(" dBm") }.values.flatten().filterNotNull(), true)
    }
    val other = remember(series) {
        signalAxis(series.filterKeys { !it.endsWith(" dBm") }.values.flatten().filterNotNull(), false)
    }
    val dual = strength != null && other != null
    val units = series.filter { (k, v) -> !k.endsWith(" dBm") && v.any { it != null } }
        .keys.map { it.substringAfterLast(' ') }.distinct().joinToString(" / ")
    val left = strength ?: other
    val duration = window.end - window.start
    val move by rememberUpdatedState(adjust)
    val inspect by rememberUpdatedState<(Float) -> Unit> { x ->
        val target = window.start + (duration * x).toLong()
        select(data.minByOrNull { abs(it.time - target) }?.time)
    }
    if (left != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(if (strength != null) "信号强度 · dBm" else units, color = if (strength != null) C.PowerLine else muted, fontSize = 11.sp)
        if (dual) Text(units, color = C.Type, fontSize = 11.sp)
    }
    Row(Modifier.fillMaxWidth().height(height.dp)) {
        if (left != null) AxisLabels(left, false, if (strength != null) C.PowerLine else muted)
        Box(Modifier.weight(1f).fillMaxHeight().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().pointerInput(interactive) {
                if (interactive) detectTapGestures { inspect(it.x / size.width) }
            }.pointerInput(interactive, locked) {
                if (interactive) awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var drag = Offset.Zero
                    var captured = false
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.any { it.isConsumed }) break
                        val pan = event.calculatePan()
                        drag += pan
                        val pinch = event.changes.count { it.pressed } > 1
                        if (!captured && !pinch && abs(drag.y) > viewConfiguration.touchSlop && abs(drag.y) > abs(drag.x)) break
                        if (pinch || abs(drag.x) > viewConfiguration.touchSlop) captured = true
                        if (captured) {
                            val focus = event.calculateCentroid(useCurrent = true)
                            if (focus != Offset.Unspecified) {
                                if (locked) inspect(focus.x / size.width)
                                else move(event.calculateZoom(), pan.x / size.width, focus.x / size.width)
                            }
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }) {
                fun x(t: Long) = size.width * (t - window.start).toFloat() / duration
                for (i in 0..4) {
                    val y = size.height * i / 4
                    val x = size.width * i / 4
                    drawLine(C.Grid, Offset(x, 0f), Offset(x, size.height))
                    drawLine(C.GridAxis, Offset(0f, y), Offset(size.width, y))
                }
                val gap = maxOf(6000L, 3L * (data.lastOrNull()?.time?.minus(data.first().time) ?: 0) / data.size.coerceAtLeast(1))
                series.forEach { (key, values) ->
                    val axis = (if (key.endsWith(" dBm")) strength else other) ?: return@forEach
                    val color = lines.getValue(key)
                    var last: Offset? = null
                    values.forEachIndexed { i, value ->
                        val point = value?.let {
                            Offset(x(data[i].time), size.height * axis.y(it))
                        }
                        if (point != null) {
                            val previous = last
                            if (previous != null && data[i].time - data[i-1].time <= gap)
                                drawLine(color, previous, point, 1.6.dp.toPx())
                            else drawCircle(color, 2.dp.toPx(), point)
                            if (data[i].time == selected) drawCircle(color, 3.dp.toPx(), point)
                        }
                        last = point
                    }
                }
                selected?.let { drawLine(C.Text, Offset(x(it), 0f), Offset(x(it), size.height)) }
            }
            if (left == null) Text(if (lines.isEmpty()) "点按下方指标显示曲线" else "所选指标暂无数据",
                color = C.Text, fontSize = 13.sp)
        }
        if (dual) AxisLabels(other, true, C.Type)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf(window.start, window.start + duration / 2, window.end).forEach {
            Text(it.signalTime(), color = muted, fontSize = 11.sp)
        }
    }
}
