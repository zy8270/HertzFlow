package com.rnzhy.powerview

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.time.Duration.Companion.seconds
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun Context.signalDir() = File(noBackupFilesDir, "signals").apply { mkdirs() }
internal fun Long.signalTime(pattern: String = "HH:mm:ss") =
    SimpleDateFormat(pattern, Locale.US).format(Date(this))

internal fun List<SignalFrame>.withSample(frame: SignalFrame): List<SignalFrame> {
    val rows = this + frame
    return (if (isNotEmpty() && last().time > frame.time) rows.sortedBy { it.time } else rows).takeLast(900)
}

internal fun SignalFrame.encode() = JSONArray().put(time).put(network).apply {
    radios.forEach {
        val radio = JSONArray().put(it.name).put(it.status).put(it.details).put(JSONObject(it.values))
        if (it.cells.isNotEmpty()) radio.put(JSONArray(it.cells.map { cell -> JSONArray(cell.fields()) }))
        put(radio)
    }
}.toString()

internal fun decodeSignal(line: String): SignalFrame {
    val row = JSONArray(line)
    return SignalFrame(row.getLong(0), row.getString(1), (2 until row.length()).map {
        val radio = row.getJSONArray(it)
        val metrics = radio.getJSONObject(3)
        Radio(radio.getString(0), radio.getString(1), radio.getString(2),
            metrics.keys().asSequence().associateWith { key -> metrics.getDouble(key) },
            radio.optJSONArray(4)?.let { cells ->
                List(cells.length()) { j ->
                    val c = cells.getJSONArray(j)
                    CellRow(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                        c.getString(5), c.getString(6), c.getString(7), c.getString(8), c.getString(9))
                }
            }.orEmpty())
    })
}

// A killed process may leave an incomplete final line.
internal fun File.frames(consume: (SignalFrame) -> Unit) = useLines { lines ->
    lines.forEach { line -> runCatching { decodeSignal(line) }.getOrNull()?.let(consume) }
}

internal fun File.history(): List<SignalFrame> {
    val result = mutableListOf<SignalFrame>()
    var count = 0
    forEachLine { count++ }
    // 每组保留首帧与两张卡的最低点，避免等距抽样丢掉短时衰落。
    val stride = if (count <= 1200) 1 else (count + 399) / 400
    var first: SignalFrame? = null
    val weakest = arrayOfNulls<SignalFrame>(2)
    val power = DoubleArray(2) { Double.POSITIVE_INFINITY }
    fun flush() {
        first?.let { start ->
            result.addAll((listOf(start) + weakest.filterNotNull()).distinctBy { it.time }.sortedBy { it.time })
        }
        first = null
        weakest.fill(null)
        power.fill(Double.POSITIVE_INFINITY)
    }
    var last: SignalFrame? = null
    var index = 0
    frames { sample ->
        if (first == null) first = sample
        for (slot in 0..1) {
            val values = sample.radios.getOrNull(slot)?.values ?: continue
            val value = values[primarySignalMetric(slot, values)] ?: continue
            if (value < power[slot]) {
                weakest[slot] = sample
                power[slot] = value
            }
        }
        if (++index % stride == 0) flush()
        last = sample
    }
    flush()
    last?.let { if (result.lastOrNull() !== it) result.add(it) }
    return result
}

internal fun csvField(text: String): String {
    val safe = if (text.trimStart().firstOrNull() in listOf('=', '+', '-', '@') &&
        text.toDoubleOrNull() == null) "'$text" else text
    return "\"" + safe.replace("\"", "\"\"") + "\""
}

internal fun Context.exportSignals(file: File, uri: Uri) {
    val keys = linkedSetOf<String>()
    file.frames { frame -> frame.radios.forEach { keys.addAll(it.values.keys) } }
    requireNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { out ->
        out.write("\uFEFF")
        fun row(fields: List<String>) {
            out.write(fields.joinToString(",") { csvField(it) })
            out.newLine()
        }
        row((listOf("时间", "时间戳(ms)", "网络", "来源", "状态", "详情") + keys).map(::ui))
        file.frames { frame ->
            val time = frame.time.signalTime("yyyy-MM-dd HH:mm:ss.SSS")
            frame.radios.filter { it.name.isNotEmpty() }.forEach { r ->
                row(listOf(time, frame.time.toString(), signalText(frame.network), ui(r.name), r.displayStatus(), signalText(r.fullDetails())) +
                    keys.map { r.values[it]?.toString().orEmpty() })
            }
        }
    }
}

class SignalService : Service() {
    internal companion object {
        val measureSpeed = MutableStateFlow(false)
        val latest = MutableStateFlow<SignalFrame?>(null)
        val starts = MutableStateFlow<Map<Int, Long>>(emptyMap())
        val recent = List(4) { MutableStateFlow(emptyList<SignalFrame>()) }
        val stream = MutableSharedFlow<SignalFrame>(replay = 1, extraBufferCapacity = 16)
        val writeErrors = List(4) { MutableStateFlow<String?>(null) }
        fun errorFor(tab: Int) = writeErrors[tab].value ?: failure.value
        fun isRecording(tab: Int) = starts.value.containsKey(tab)

        fun syncSessions(gps: Boolean) {
            val old = starts.value
            val next = Prefs.settings.value.sessionStarts(old, System.currentTimeMillis())
            coordinates = gps && 3 in next
            starts.value = next
            signalTabs.filter { old[it] != next[it] }.forEach {
                recent[it].value = emptyList()
                writeErrors[it].value = null
            }
        }

        fun resumeIfEnabled(context: Context, gps: Boolean = false) {
            if (Prefs.settings.value.userStopped || Prefs.settings.value.recordSignal != true || recording.value ||
                !context.allowed(android.Manifest.permission.ACCESS_FINE_LOCATION) || !context.locationOn()) return
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(context,
                    Intent(context, SignalService::class.java).putExtra("gps", gps))
            }.onFailure { failure.value = ui("无法启动信号记录，请检查前台服务权限") }
        }

        fun stop(context: Context) {
            failure.value = null
            context.stopService(Intent(context, SignalService::class.java))
        }

        val recording = MutableStateFlow(false)
        val failure = MutableStateFlow<String?>(null)
        @Volatile var coordinates = false
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Prefs.init(this)
        if (Prefs.settings.value.userStopped || Prefs.settings.value.recordSignal != true) {
            failure.value = null
            stopSelf()
            return START_NOT_STICKY
        }
        if (recording.value) return START_STICKY
        failure.value = null
        coordinates = intent?.getBooleanExtra("gps", false) == true && Prefs.settings.value.recordsSignal(3)
        try {
            val notification = ChargingPowerService.notificationForSignalStart() ?: run {
                val channel = "signal_log"
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    getSystemService(NotificationManager::class.java)!!.createNotificationChannel(
                        NotificationChannel(channel, ui("信号记录"), NotificationManager.IMPORTANCE_LOW))
                }
                val open = PendingIntent.getActivity(this, 72, Intent(this, MainActivity::class.java)
                    .setAction("openSignal"), PendingIntent.FLAG_IMMUTABLE)
                NotificationCompat.Builder(this, channel)
                    .setSmallIcon(R.drawable.ic_stat_power)
                    .setContentTitle(ui("信号采集中") + if (coordinates) ui(" · 含定位坐标") else "")
                    .setContentText(PanelPage.entries.filter { SimPanels.slots.value.showsPanel(it.tab) && Prefs.settings.value.recordsSignal(it.tab) }.joinToString(" · ") { it.title })
                    .setContentIntent(open).setOngoing(true)
                    .addAction(0, ui("关闭"), MainActivity.closeRequest(this)).build()
            }
            startForeground(ChargingPowerService.NOTIFICATION_ID, notification)
        } catch (_: Exception) {
            failure.value = ui("无法启动记录，请检查定位权限和系统定位开关")
            stopSelf()
            return START_NOT_STICKY
        }
        syncSessions(coordinates)
        recording.value = true
        syncKeepAliveAfterToggle(this)
        signalTabs.forEach { tab ->
            scope.launch {
                starts.map { it[tab] }.distinctUntilChanged().collectLatest { start ->
                    if (start != null) writeSession(tab, start)
                }
            }
        }
        scope.launch { recordUntilStopped() }
        return START_STICKY
    }

    @OptIn(FlowPreview::class)
    private suspend fun recordUntilStopped() {
        retrySignalLog(
            enabled = { Prefs.settings.value.let { !it.userStopped && it.recordSignal == true } },
            interrupted = { error ->
                android.util.Log.w("SignalService", "Signal logging interrupted", error)
                failure.value = ui("信号记录中断，正在重试，请检查剩余空间和权限")
            }
        ) { onWrite ->
            signalFrames(false, forRecording = true).timeout(30.seconds).collect { frame ->
                stream.emit(frame)
                failure.value = null
                onWrite()
            }
        }
    }

    // 每个面板独立打开和关闭文件。单个文件写入失败时，其他面板继续记录。
    private suspend fun writeSession(tab: Int, start: Long) {
        var lastTime = start - 1
        retrySignalLog(
            enabled = { starts.value[tab] == start && !Prefs.settings.value.userStopped },
            interrupted = {
                writeErrors[tab].value = ui("信号记录中断，正在重试，请检查剩余空间和权限")
            }
        ) { onWrite ->
            val file = File(signalDir().panelDir(tab), "$start.jsonl")
            java.io.FileOutputStream(file, true).bufferedWriter().use { writer ->
                if (file.length() > 0) writer.newLine()
                stream.collect { frame ->
                    if (frame.time <= lastTime || starts.value[tab] != start) return@collect
                    val sample = frame.forPanel(tab)?.copy(segment = start) ?: return@collect
                    writer.write(sample.encode())
                    writer.newLine()
                    writer.flush()
                    lastTime = frame.time
                    recent[tab].update { rows ->
                        if (starts.value[tab] == start) rows.withSample(sample) else rows
                    }
                    writeErrors[tab].value = null
                    onWrite()
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        starts.value = emptyMap()
        recent.forEach { it.value = emptyList() }
        writeErrors.forEach { it.value = null }
        coordinates = false
        recording.value = false
        syncKeepAliveAfterToggle(this)
        super.onDestroy()
    }
}

internal suspend fun retrySignalLog(
    enabled: () -> Boolean,
    interrupted: (Exception) -> Unit,
    waitForRetry: suspend (Long) -> Unit = { delay(it) },
    collectLog: suspend (onWrite: () -> Unit) -> Unit
) {
    var retryMs = 5000L
    while (currentCoroutineContext().isActive && enabled()) {
        try {
            collectLog { retryMs = 5000L }
            error("Signal stream ended")
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (!enabled()) return
            interrupted(e)
        }
        waitForRetry(retryMs)
        retryMs = (retryMs * 2).coerceAtMost(60000L)
    }
}

internal fun AppSettings.sessionStarts(old: Map<Int, Long>, now: Long) =
    signalTabs.filter(::recordsSignal).associateWith { old[it] ?: now }

internal fun File.panelDir(tab: Int) = File(this, PanelPage.entries.first { it.tab == tab }.name).apply { mkdirs() }

internal fun File.panelFiles(tab: Int, active: String?) =
    (signalFiles(null) + panelDir(tab).signalFiles(active)).sortedBy { it.signalStart }

internal fun SignalFrame.forPanel(tab: Int): SignalFrame? {
    if (radios.getOrNull(tab)?.name.isNullOrEmpty()) return null
    return copy(radios = radios.mapIndexed { index, radio -> if (index == tab) radio else Radio("", "") },
        sky = if (tab == 3) sky else emptyList())
}
