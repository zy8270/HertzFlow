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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.PathEffect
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

internal data class SignalReadout(
    val tab: Int, val keys: List<String>, val values: Map<String, Double>, val historical: Boolean,
) {
    val title get() = PanelPage.entries.first { it.tab == tab }.title + if (historical) ui(" · 历史") else ""

    fun reading(id: String): HeadlineValue {
        val metric = id.ifEmpty { primarySignalMetric(tab, values).orEmpty() }
        val text = values[metric]?.takeIf { it.isFinite() }?.metricText(metric) ?: "—"
        return HeadlineValue(text, metric.substringAfterLast(" ", ""), ui(metric))
    }

    @Composable
    fun Show(onTap: () -> Unit, fullscreen: Boolean, content: @Composable (HeadlineValue, Modifier) -> Unit) {
        val options = linkedMapOf("" to ui("自动选择")) + keys.associateWith { ui(it) }
        Headline(signalHeadlineKey(tab), options, "", onTap, ::reading, fullscreen, content)
    }
}

internal fun signalSessionStatus(start: Long?, last: Long?, error: String?, rate: SampleRate): String {
    if (start == null) return if (inEnglish) "Preview · " + rate.label else "实时预览 · " + rate.label + "采样"
    if (error != null) return ui("信号记录中断 · 正在重试")
    val elapsed = ((last ?: start) - start).coerceAtLeast(0L) / 1000L
    return ui("● 已记录 ") + String.format(Locale.US, "%02d:%02d:%02d",
        elapsed / 3600, elapsed / 60 % 60, elapsed % 60)
}

@Composable
internal fun ColumnScope.SignalHome(
    sourceRow: @Composable () -> Unit, settings: AppSettings, tab: Int, interactive: Boolean, gps: Boolean,
    onGpsChange: (Boolean) -> Unit, onToggleRecording: () -> Unit,
    onEnterAod: (State<SignalReadout>) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val running by SignalService.recording.collectAsState()
    val starts by SignalService.starts.collectAsState()
    val startedAt = starts[tab]
    val recording = startedAt != null
    val live by key(tab) { SignalService.recent[tab].collectAsState() }
    val readError by SignalService.failure.collectAsState()
    val writeError by key(tab) { SignalService.writeErrors[tab].collectAsState() }
    val error = writeError ?: readError
    var preview by remember(tab, recording) { mutableStateOf(emptyList<SignalFrame>()) }
    var revision by remember { mutableIntStateOf(0) }
    var files by remember(tab) { mutableStateOf<List<File>>(emptyList()) }
    var managed by remember(tab) { mutableStateOf<File?>(null) }
    var remove by remember(tab) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val active = startedAt?.let { "$it.jsonl" }
    LaunchedEffect(tab, active, revision) {
        files = withContext(Dispatchers.IO) { ctx.signalDir().panelFiles(tab, active) }
    }
    val permissions = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        revision++
        SimPanels.refresh(ctx)
        SignalService.resumeIfEnabled(ctx, gps)
    }
    val export = rememberLauncherForActivityResult(CreateDocument("text/csv")) { uri ->
        val file = managed
        if (uri != null && file != null) scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { ctx.exportSignals(file, uri) } }
            Toast.makeText(ctx, if (result.isSuccess) ui("已导出 CSV") else ui("导出失败"), Toast.LENGTH_SHORT).show()
        }
    }
    val previewVisible by PowerState.previewVisible.collectAsState()
    LaunchedEffect(tab, running, recording, gps, revision, previewVisible) {
        if (!recording && previewVisible) {
            (ctx as ComponentActivity).lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val frames = if (running) SignalService.stream else ctx.signalFrames(gps)
                frames.collect { frame ->
                    frame.forPanel(tab)?.let { preview = preview.withSample(it) }
                }
            }
        }
    }
    val allSamples = if (recording) live else preview
    val samples = remember(allSamples, tab) {
        if (tab == 2) allSamples else allSamples.filterNot { it.trafficOnly }
    }
    val fine = ctx.allowed(ACCESS_FINE_LOCATION)
    val phone = ctx.allowed(READ_PHONE_STATE)
    val enabled = ctx.locationOn()
    val notify = Build.VERSION.SDK_INT < 33 || ctx.allowed(POST_NOTIFICATIONS)
    val latest by SignalService.latest.collectAsState()
    val current = latest ?: samples.lastOrNull()
    val radio = current?.radios?.get(tab)
    val keys = remember(samples, tab) {
        signalKeys(tab, samples.flatMap { it.radios[tab].values.keys }.toSet())
    }
    var archiveKeys by remember(tab) { mutableStateOf(emptyList<String>()) }
    val speed by SignalService.measureSpeed.collectAsState()
    val recordingCoordinates = if (recording) SignalService.coordinates else gps
    val tracking = speed || recordingCoordinates
    val listMode = settings.viewMode == ViewMode.LIST
    var inspected by remember(tab, listMode) { mutableStateOf<SignalFrame?>(null) }
    LaunchedEffect(tab) {
        if (tab == 3) SignalService.measureSpeed.value = true
    }
    val wifiPage = tab == 2 && !listMode
    val connection = if (wifiPage) rememberWifiConnection() else null
    val link = if (connection?.radio != null && radio != null &&
        connection.radio.status == radio.status && connection.radio.details == radio.details) {
        val rates = radio.values.filterKeys(::isWifiTimedMetric)
        connection.copy(radio = connection.radio.copy(values = connection.radio.values + rates))
    } else connection
    val scan = if (wifiPage) rememberWifiScan(fine && enabled) else null
    val disconnected = wifiPage && link?.connected != true
    val values = (if (wifiPage) link?.radio else radio)?.values.orEmpty()
    val available = signalKeys(tab, keys.toSet() + archiveKeys + values.keys)
    val readout = SignalReadout(tab, available, values, false)
    val display = rememberUpdatedState(readout)
    readout.Show({ onEnterAod(display) }, fullscreen = false) { shown, gestures ->
        val networkStatus = if (disconnected) link?.state ?: ui("正在读取 Wi-Fi…")
            else radio?.displayStatus() ?: ui("正在读取")
        HomeReadout(shown, networkStatus, gestures, showNumber = !disconnected || shown.text != "—")
    }
    RecordingStatusRow(
        status = signalSessionStatus(startedAt, live.lastOrNull()?.time, error, settings.rates.signal),
        recording = recording,
        onToggle = onToggleRecording,
        centerOnReadout = true,
    )
    Spacer(Modifier.height(8.dp))
    sourceRow()
    Spacer(Modifier.height(10.dp))
    run {
        error?.let { Text(it, color = coral, fontSize = 13.sp) }
        if (!fine || !phone || !notify || !enabled) {
            Text(listOfNotNull(
                if (!phone) ui("读取双卡需要电话权限") else null,
                if (!fine || !enabled) ui("小区和记录需要精确位置及系统定位") else null,
                if (!notify) ui("通知可用于停止记录") else null
            ).joinToString(" · "), color = C.Function, fontSize = 12.sp)
            Row(Modifier.excludePanelSwipe().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!phone || !fine || !notify) {
                    SignalAction(ui("授权")) {
                        permissions.launch(buildList {
                            if (!phone) add(READ_PHONE_STATE)
                            if (!fine) { add(ACCESS_COARSE_LOCATION); add(ACCESS_FINE_LOCATION) }
                            if (!notify && Build.VERSION.SDK_INT >= 33) add(POST_NOTIFICATIONS)
                        }.toTypedArray())
                    }
                    SignalAction(ui("权限设置")) {
                        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:${ctx.packageName}")))
                    }
                }
                if (!enabled) SignalAction(ui("开启定位")) { ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
            }
        }
    }

    if (listMode) {
        key(tab, recording, settings.listIntervalMs) {
            SignalList(samples, tab, settings.listIntervalMs, files,
                Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) { inspected = it }
        }
        inspected?.let { frame ->
            val item = frame.radios[tab]
            AlertDialog(onDismissRequest = { inspected = null }, containerColor = C.PanelAlt,
                title = { Text(frame.time.signalTime("yyyy-MM-dd HH:mm:ss.SSS"), color = C.Text) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(signalText(frame.network), color = C.Type)
                        Text(item.displayStatus(), color = C.Variable)
                        item.values.forEach { (name, value) -> Text("${ui(name)}   ${value.display()}", color = C.Text) }
                        if (item.details.isNotEmpty()) Text(signalText(item.fullDetails()), color = C.Text)
                    }
                }, confirmButton = { SignalAction(ui("关闭")) { inspected = null } })
        }
        return
    }
    // 点选历史读数时依旧使用实时速度，避免图表跟随光标反复换位。
    val liveFrame = latest ?: samples.lastOrNull()
    val page = PanelPage.entries.first { it.tab == tab }
    val kmh = if (tracking) liveFrame?.radios?.getOrNull(3)?.values?.get("速度 km/h") else null
    val panels = page.visible(settings.panelOrders.getValue(page), link?.connected == true, false, kmh)
    val filters = rememberSaveable(saver = WifiFilters.saver) { WifiFilters() }
    val card = Modifier.fillMaxWidth().background(C.Panel, RoundedCornerShape(10.dp))
        .padding(horizontal = 10.dp, vertical = 6.dp)
    for (part in panels) key(part) {
        when (part) {
            SignalPanel.CHART -> key(tab, recording, revision) {
                SignalChart(samples, keys, tab, files, current, interactive) { archiveKeys = it }
            }
            SignalPanel.SPECTRUM, SignalPanel.HOTSPOTS ->
                filters.WifiSpectrum(requireNotNull(scan), list = part == SignalPanel.HOTSPOTS)
            SignalPanel.NEIGHBORS -> Column(card) { NeighborPanel(radio) }
            SignalPanel.INFO -> Column(card, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(ui("网络信息"), Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.Medium)
                    Text(current?.time?.signalTime().orEmpty(), color = muted, fontSize = 12.sp)
                }
                Text(current?.network?.let(::signalText) ?: ui("暂无网络数据"), color = C.Type, fontSize = 14.sp)
                HorizontalDivider(color = C.GridAxis)
                Text(radio?.displayStatus() ?: ui("暂无样本"), color = C.Variable, fontSize = 14.sp)
                val details = radio?.details.orEmpty()
                if (tab < 2 && current != null) {
                    Column(Modifier.fillMaxWidth()) { CellPanel(current, tab, true) }
                } else if (details.isNotEmpty()) {
                    Text(signalText(details), color = C.Text, fontSize = 13.sp, lineHeight = 21.sp)
                }
            }
            SignalPanel.SKY -> SatelliteSky(
                frame = liveFrame,
                tracking = tracking,
                onToggle = if (recordingCoordinates) null else ({ SignalService.measureSpeed.value = !speed }),
            )
            SignalPanel.CONNECTION -> {
                WifiInfoPanel(link, requireNotNull(scan), null)
            }
        }
        Spacer(Modifier.height(10.dp))
    }
    Column(Modifier.fillMaxWidth().background(C.Panel, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (tab == 3) {
                Text(ui("采集定位坐标"), color = C.Text, fontSize = 13.sp)
                if (recording) Text(if (SignalService.coordinates) ui("已开启") else ui("已关闭"), color = C.Variable)
                else SignalAction(if (gps) ui("已开启") else ui("已关闭"), if (gps) C.Type else C.Text) { onGpsChange(!gps) }
            }
            Spacer(Modifier.weight(1f))
            Box {
                SignalAction(ui("记录管理")) { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = C.PanelAlt) {
                    val closed = files.filter { it.name != active }.asReversed()
                    if (closed.isEmpty()) DropdownMenuItem(text = { Text(ui("暂无已结束的记录"), color = muted) }, onClick = { menu = false })
                    closed.forEach { f ->
                        DropdownMenuItem(text = { Text(f.signalStart.signalTime("yyyy-MM-dd HH:mm:ss"), color = C.Text) },
                            onClick = { managed = f; menu = false })
                    }
                }
            }
        }
    }
    Spacer(Modifier.navigationBarsPadding())
    val file = managed
    val legacy = file?.parentFile == ctx.signalDir()
    val warning = ui("旧版合并记录，删除会影响所有信号面板。")
    if (file != null && !remove) AlertDialog(onDismissRequest = { managed = null },
        containerColor = C.PanelAlt, title = { Text(file.signalStart.signalTime("yyyy-MM-dd HH:mm:ss"), color = C.Text) },
        text = { Text(if (legacy) warning else page.title, color = C.TextDim) },
        confirmButton = { SignalAction(ui("导出 CSV")) { export.launch("HertzFlow-" + (if (legacy) "signal" else page.name) + "-" + file.nameWithoutExtension + ".csv") } },
        dismissButton = { SignalAction(ui("删除记录"), coral) { remove = true } })
    if (remove && file != null) AlertDialog(onDismissRequest = { remove = false },
        containerColor = C.PanelAlt, titleContentColor = Color.White, textContentColor = C.Text,
        title = { Text(ui("删除这次信号记录？")) }, text = { Text(if (legacy) warning else ui("删除后无法恢复。")) },
        confirmButton = { SignalAction(ui("删除"), coral) {
            if (file.delete()) { managed = null; revision++ } else Toast.makeText(ctx, ui("删除失败"), Toast.LENGTH_SHORT).show()
            remove = false
        } },
        dismissButton = { SignalAction(ui("取消")) { remove = false } })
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
    WIFI_PING, PUBLIC_PING, WIFI_LOSS, PUBLIC_LOSS -> String.format(Locale.US, "%.1f", this)
    WIFI_DOWN, WIFI_UP -> when {
        this == 0.0 -> "0"
        this < 0.001 -> "<0.001"
        else -> String.format(Locale.US, if (this < 1.0) "%.3f" else "%.2f", this)
    }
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
        2 -> listOf("RSSI dBm", "链路 Mbps", "接收 Mbps", "发送 Mbps", WIFI_DOWN, WIFI_UP, WIFI_PING, PUBLIC_PING, WIFI_LOSS, PUBLIC_LOSS)
        3 -> listOf("速度 km/h", "精度 m", "海拔 m", "方向 °", "可见卫星", "参与定位", "纬度 °", "经度 °")
        else -> cellKeys
    }
    if (tab == 2) return order
    val base = order.take(6)
    return (base + order.filter { it in seen } + seen).distinct()
}

internal fun signalColor(tab: Int, key: String, index: Int): Color {
    val i = if (tab < 2) cellKeys.indexOf(key) else index
    return palette[i.coerceAtLeast(0) % palette.size]
}

private val palette = listOf(C.PowerLine, C.Type, C.Function, coral, Color(0xFFD5AAFF),
    Color(0xFFB5E584), Color(0xFFFFAADB), Color(0xFFFFB871), Color(0xFF8EAFFF),
    Color(0xFF5EE7FF), Color(0xFFEBCEB1), Color(0xFFCBDBFF), C.String, C.Variable, C.Number)

@Composable
private fun SignalChart(
    samples: List<SignalFrame>, liveKeys: List<String>, tab: Int, files: List<File>,
    current: SignalFrame?, interactive: Boolean, onKeys: (List<String>) -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("signal_chart", 0) }
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<SignalExport?>(null) }
    fun save(request: SignalExport) {
        scope.launch {
            try {
                val name = withContext(Dispatchers.IO) { request.save(ctx) }
                Toast.makeText(ctx, (if (inEnglish) "Saved to Downloads: $name" else "已保存至下载目录：$name"), Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(ctx, ui("导出失败，请检查存储权限和剩余空间"), Toast.LENGTH_SHORT).show()
            } finally {
                pending = null
            }
        }
    }
    val storage = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if (granted) pending?.let { save(it) } else pending = null
    }
    val maxSpan = Prefs.MAX_WINDOW_MS
    var span by rememberSaveable { mutableLongStateOf(prefs.getLong("window", 60000L).coerceIn(Prefs.MIN_WINDOW_MS, maxSpan)) }
    var offset by remember { mutableLongStateOf(0L) }
    var frozenEnd by remember { mutableStateOf<Long?>(null) }
    val settings by Prefs.settings.collectAsState()
    var locked by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(1000L)
            clock = System.currentTimeMillis()
        }
    }
    val latest = maxOf(clock, samples.lastOrNull()?.time ?: 0L)
    val first = minOf(files.firstOrNull()?.signalStart ?: latest, samples.firstOrNull()?.time ?: latest)
    val limit = maxHistoryOffset(latest, first, span)
    val window = ChartTimeline.endingAt((frozenEnd ?: (latest - offset.coerceAtMost(limit)))
        .coerceIn(latest - limit, latest), span)
    // 分段预读屏幕两侧。实时缓存覆盖窗口时不访问磁盘，手势移动时复用相邻数据。
    val pad = (span / 4).coerceAtLeast(1000L)
    val anchor = window.startMs / pad * pad
    val needsDisk = files.isNotEmpty() && window.startMs < (samples.firstOrNull()?.time ?: Long.MAX_VALUE)
    val generation = if (samples.size >= 900 && frozenEnd == null) samples.first().time / 30000L else 0L
    var archive by remember(files, tab) { mutableStateOf(emptyList<SignalFrame>()) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(files, tab, span, anchor, needsDisk, generation) {
        if (!needsDisk) {
            archive = emptyList()
            loading = false
            return@LaunchedEffect
        }
        loading = true
        try {
            delay(60)
            val range = ChartTimeline(anchor - pad, anchor + span + 2 * pad)
            archive = withContext(Dispatchers.IO) {
                files.chartFrames(range, tab, (span / 600).coerceAtLeast(1L)) { ensureActive() }
            }
        } catch (_: java.io.IOException) {
            archive = emptyList()
            Toast.makeText(ctx, ui("读取信号记录失败"), Toast.LENGTH_SHORT).show()
        } finally {
            loading = false
        }
    }
    val visible = remember(archive, samples, window) { mergeSignals(archive, samples, window) }
    val keys = remember(liveKeys, archive, tab) {
        signalKeys(tab, liveKeys.toSet() + archive.flatMap { it.radios[tab].values.keys })
    }
    LaunchedEffect(keys) { onKeys(keys) }
    val prefKey = if (tab == 3) "curves_speed" else "curves_$tab"
    var active by remember(tab) {
        val stored = prefs.getStringSet(prefKey, null)?.toSet()
        mutableStateOf(when {
            stored == null -> if (tab < 2) cellKeys.take(6).toSet() else keys.take(1).toSet()
            tab != 2 -> stored
            stored == setOf("频率 MHz") -> setOf("RSSI dBm")
            else -> stored - "频率 MHz"
        })
    }
    val colors = remember(keys, tab) {
        keys.associateWith { k ->
            signalColor(tab, k, keys.indexOf(k))
        }
    }
    val visibility = rememberCurveVisibility(signalHeadlineKey(tab))
    val buttons = visibility.buttons(keys)
    val lines = colors.filterKeys { it in active && it !in visibility.hidden }
    val values = current?.radios?.get(tab)?.values.orEmpty()
    LaunchedEffect(span) {
        delay(400)
        prefs.edit().putLong("window", span).apply()
    }
    var inspection by remember { mutableStateOf<SignalInspection?>(null) }
    val selected = inspection?.frame?.time
    fun select(point: SignalInspection?) { inspection = point }
    LaunchedEffect(offset, locked, settings.autoRestore) {
        if (offset > 0 && !locked && settings.autoRestore != AutoRestore.NEVER) {
            delay(settings.autoRestore.minutes * 60000L)
            offset = 0
            select(null)
        }
    }
    LaunchedEffect(interactive, locked, span, expanded, active, visibility.hidden) { select(null) }
    LaunchedEffect(inspection, frozenEnd) {
        if (inspection != null && frozenEnd == null) {
            delay(BUBBLE_TIMEOUT_MS)
            select(null)
        }
    }
    LaunchedEffect(selected, window) {
        if (selected != null && selected !in window.startMs..window.endMs) select(null)
    }
    val adjust: (ChartGesture) -> Unit = { gesture ->
        if (!locked) {
            if (gesture is ChartGesture.Zoom) span = gesture.windowMs
            offset = gesture.nextOffset(offset, maxHistoryOffset(latest, first, span))
            select(null)
        }
    }
    val content: @Composable (Boolean) -> Unit = { fullscreen ->
        Column(Modifier.fillMaxWidth().background(C.Panel, RoundedCornerShape(10.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SignalPlot(visible, tab, lines, window, inspection.takeIf { fullscreen == expanded && interactive }, locked, interactive,
                if (expanded) 290 else 176, maxSpan, adjust, loading,
                onLatest = if (offset > 0 || selected != null || frozenEnd != null) ({
                    offset = 0L
                    frozenEnd = null
                    select(null)
                }) else null, select = ::select)
            if (buttons.isNotEmpty()) BoxWithConstraints(Modifier.fillMaxWidth()) {
                val minWidth = if (inEnglish && tab == 2) 108 else 94
                val columns = (maxWidth.value / (minWidth * LocalDensity.current.fontScale)).toInt().coerceIn(1, 3)
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    buttons.chunked(columns).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            row.forEach { k ->
                                val on = k in active
                                val reading = values[k]?.let {
                                    if (k.endsWith("°")) String.format(Locale.US, "%.4f", it) else it.metricText(k)
                                } ?: "—"
                                CurveToggle(ui(k), reading, colors.getValue(k), on, Modifier.weight(1f)) {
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
                WindowPickerButton(span, onSelect = {
                    span = it
                    offset = if (locked) 0L else offset.coerceAtMost(maxHistoryOffset(latest, first, span))
                    frozenEnd = null
                    select(null)
                }, maxWindowMs = maxSpan)
                visibility.Button(keys.associateWith { ui(it) })
                Text(when {
                    offset > 0 && window.startMs == first -> ui("已到最早")
                    offset > 0 -> ui("左滑回最新")
                    buttons.isEmpty() -> ""
                    else -> ui("点按指标显隐")
                }, color = muted, fontSize = 11.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                LockButton(locked, {
                    if (locked) {
                        frozenEnd?.let { offset = (latest - it).coerceIn(0L, limit) }
                        frozenEnd = null
                    } else if (offset > 0) frozenEnd = window.endMs
                    locked = !locked
                })
                FullscreenButton(expanded, { expanded = !expanded })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(window.startMs.signalTime("MM-dd HH:mm:ss") + " – " + window.endMs.signalTime(),
                    color = C.TextDim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                SignalAction(if (pending == null) ui("导出 JSON") else ui("导出中…")) {
                    if (pending != null) return@SignalAction
                    if (visible.isEmpty() && !loading) {
                        Toast.makeText(ctx, ui("当前时间段没有数据"), Toast.LENGTH_SHORT).show()
                        return@SignalAction
                    }
                    val request = SignalExport(tab, window, lines.keys.toSet(), inspection?.frame, visible,
                        files.intersecting(window))
                    pending = request
                    if (Build.VERSION.SDK_INT < 29 && !ctx.allowed(WRITE_EXTERNAL_STORAGE)) storage.launch(WRITE_EXTERNAL_STORAGE)
                    else save(request)
                }
            }
        }
    }
    content(false)
    if (expanded) Dialog(onDismissRequest = { expanded = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(C.Background).systemBarsPadding().verticalScroll(rememberScrollState())) {
            content(true)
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
    data: List<SignalFrame>, tab: Int, lines: Map<String, Color>, window: ChartTimeline,
    inspection: SignalInspection?, locked: Boolean, interactive: Boolean, height: Int,
    maxSpan: Long, adjust: (ChartGesture) -> Unit, loading: Boolean,
    onLatest: (() -> Unit)?, select: (SignalInspection?) -> Unit,
) {
    val series = remember(data, tab, lines) {
        lines.keys.associateWith { k -> data.map { it.radios[tab].values[k] } }
    }
    val lossBands = remember(data, tab, lines) {
        if (tab == 2) pingLossBands(data, lines.keys) else emptyList()
    }
    val strength = remember(series) {
        signalAxis(series.filterKeys { it.endsWith(" dBm") }.values.flatten().filterNotNull(), true)
    }
    val other = remember(series, tab) {
        val numbers = series.filterKeys { !it.endsWith(" dBm") }.values.flatten().filterNotNull()
        if (tab == 2 && numbers.isNotEmpty()) SignalAxis(0.0, (numbers.max() * 1.08).coerceAtLeast(0.01))
        else signalAxis(numbers, false)
    }
    val dual = strength != null && other != null
    val units = series.filter { (k, v) -> !k.endsWith(" dBm") && v.any { it != null } }
        .keys.map { it.substringAfterLast(' ') }.distinct().joinToString(" / ")
    val left = strength ?: other
    val duration = window.durationMs
    val move by rememberUpdatedState(adjust)
    val currentWindow by rememberUpdatedState(window)
    val selected = inspection?.frame?.time
    val inspect by rememberUpdatedState<(Long, Float) -> Unit> { time, y ->
        select(nearestSignalPoint(data, tab, lines.keys, time)?.let { SignalInspection(it, y) })
    }
    val clear by rememberUpdatedState { select(null) }
    if (left != null || onLatest != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (strength != null) ui("信号强度 · dBm") else units,
                modifier = Modifier.weight(1f), color = if (strength != null) C.PowerLine else muted,
                fontSize = 11.sp, lineHeight = 18.sp, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (onLatest != null) {
                Text(ui("回到最新"), color = C.PowerLine, fontSize = 12.sp, lineHeight = 18.sp, maxLines = 1,
                    modifier = Modifier.padding(start = 4.dp, end = if (dual) 4.dp else 0.dp).clip(RoundedCornerShape(6.dp))
                        .background(C.PowerLine.copy(alpha = .12f))
                        .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onLatest)
                        .padding(horizontal = 10.dp))
            }
            // 双轴等宽留出居中按钮，单轴或空窗口让按钮贴右。
            if (dual) Text(units,
                modifier = Modifier.weight(1f), color = C.Type, textAlign = TextAlign.End,
                fontSize = 11.sp, lineHeight = 18.sp, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
    Row(Modifier.fillMaxWidth().height(height.dp)) {
        if (left != null) AxisLabels(left, false, if (strength != null) C.PowerLine else muted)
        Box(Modifier.weight(1f).fillMaxHeight().padding(vertical = 6.dp)
            .excludePanelSwipe().pointerInput(interactive, locked, maxSpan) {
                detectChartGestures(
                    interactive, locked, { currentWindow.durationMs }, maxSpan,
                    showBubbleAt = { x, y ->
                        inspect(currentWindow.timeAt(x, size.width.toFloat().coerceAtLeast(1f)),
                            y / size.height.coerceAtLeast(1))
                    },
                    clearInspection = { clear() },
                    currentOnGesture = { move(it) },
                )
            }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                fun x(t: Long) = window.x(t, size.width)
                var painted = 0f
                for (band in lossBands) {
                    val raw = x(band.first).coerceIn(0f, (size.width - 1f).coerceAtLeast(0f))
                    val start = maxOf(painted, raw)
                    val end = maxOf(x(band.last), raw + 1f).coerceAtMost(size.width)
                    if (end > start) drawRect(Color(0x29FF7777), Offset(start, 0f),
                        androidx.compose.ui.geometry.Size(end - start, size.height))
                    painted = end
                }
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
                    var prior: SignalFrame? = null
                    val latency = key == WIFI_PING || key == PUBLIC_PING
                    val rate = isWifiTimedMetric(key)
                    val rateGap = 1750L + 2 * ((window.endMs - window.startMs) / 600)
                    values.forEachIndexed { i, value ->
                        val frame = data[i]
                        if (!rate && frame.trafficOnly) return@forEachIndexed
                        if (rate && prior != null && !prior!!.canJoinTraffic(frame, rateGap)) last = null
                        if (rate && value == null) {
                            if (latency && frame.radios[tab].values.lostPing(key)) last = null
                            return@forEachIndexed
                        }
                        val point = value?.let {
                            Offset(x(data[i].time), size.height * axis.y(it))
                        }
                        if (point != null) {
                            val previous = last
                            if (previous != null && prior?.segment == frame.segment && frame.time - prior!!.time <= gap)
                                drawLine(color, previous, point, 1.6.dp.toPx())
                            else drawCircle(color, 2.dp.toPx(), point)
                            if (data[i].time == selected) drawCircle(color, 3.dp.toPx(), point)
                        }
                        prior = frame
                        last = point
                    }
                }
                selected?.let {
                    val cursor = x(it)
                    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
                    drawLine(C.Text, Offset(cursor, 0f), Offset(cursor, size.height), 1.dp.toPx(), pathEffect = dash)
                }
            }
            if (inspection != null && left != null) Box(Modifier.matchParentSize()) {
                SignalBubble(inspection, window, tab, lines)
            }
            if (left == null) Text(when {
                lossBands.isNotEmpty() -> ui("丢包 · 未收到回复")
                lines.isEmpty() -> ui("点按下方指标显示曲线")
                loading -> ui("读取中…")
                else -> ui("所选指标暂无数据")
            },
                color = C.Text, fontSize = 13.sp)
        }
        if (dual) AxisLabels(other, true, C.Type)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf(window.startMs, window.startMs + duration / 2, window.endMs).forEach {
            Text(it.signalTime(), color = muted, fontSize = 11.sp)
        }
    }
}


internal fun signalBubbleTop(finger: Int, height: Int, gap: Int): Int =
    finger - height - gap

private class SignalInspection(val frame: SignalFrame, val fingerY: Float)

internal fun pingLossBands(data: List<SignalFrame>, keys: Set<String>): List<LongRange> {
    val bands = mutableListOf<LongRange>()
    for (frame in data) {
        val metrics = frame.radios[2].values
        if (keys.none { metrics.lostPing(it) }) continue
        val last = bands.lastOrNull()
        if (last != null && frame.time - last.last <= 650L) {
            bands[bands.lastIndex] = last.first..(frame.time + 500L)
        } else bands.add((frame.time - 500L)..(frame.time + 500L))
    }
    return bands
}

internal fun nearestSignalPoint(data: List<SignalFrame>, tab: Int, keys: Set<String>, time: Long) =
    data.asSequence().filter { frame ->
        val values = frame.radios.getOrNull(tab)?.values.orEmpty()
        keys.any { it in values || (tab == 2 && values.lostPing(it)) }
    }.minByOrNull { abs(it.time - time) }

@Composable
private fun SignalBubble(point: SignalInspection, window: ChartTimeline, tab: Int, lines: Map<String, Color>) {
    val frame = point.frame
    val values = frame.radios[tab].values
    val shape = RoundedCornerShape(8.dp)
    val gap = with(LocalDensity.current) { 32.dp.roundToPx() }
    val position = remember(point, window, gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                popupContentSize: IntSize
            ): IntOffset {
                val x = anchorBounds.left + window.x(frame.time, anchorBounds.width.toFloat()).roundToInt()
                val finger = anchorBounds.top + (point.fingerY * anchorBounds.height).roundToInt()
                return IntOffset(
                    (x - popupContentSize.width / 2).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
                    signalBubbleTop(finger, popupContentSize.height, gap)
                )
            }
        }
    }
    Popup(popupPositionProvider = position, properties = PopupProperties(
        focusable = false, dismissOnClickOutside = false, dismissOnBackPress = false,
        clippingEnabled = false
    )) {
        Column(Modifier.widthIn(max = 200.dp).background(C.PanelAlt.copy(alpha = 0.97f), shape)
            .border(1.dp, C.GridAxis, shape).padding(horizontal = 9.dp, vertical = 5.dp)
            .verticalScroll(rememberScrollState())) {
            Text(frame.time.signalTime("HH:mm:ss.SSS"), color = C.Text, fontSize = 11.sp,
                lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
            lines.forEach { (key, color) ->
                if ((key == WIFI_PING || key == PUBLIC_PING) && values.lostPing(key)) {
                    Text(ui(key.substringBefore("延迟")) + ui(" · 丢包"), color = Color(0xFFFFABAB), fontSize = 11.sp)
                    return@forEach
                }
                val value = values[key] ?: return@forEach
                val label = if (' ' in key) ui(key).substringBeforeLast(' ') else ui(key)
                val unit = key.substringAfterLast(' ', "")
                Text("$label  ${value.metricText(key)} $unit", color = color, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }
    }
}
