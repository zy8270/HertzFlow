package com.rnzhy.powerview

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.timeout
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
        row(listOf("时间", "时间戳(ms)", "网络", "来源", "状态", "详情") + keys)
        file.frames { frame ->
            val time = frame.time.signalTime("yyyy-MM-dd HH:mm:ss.SSS")
            frame.radios.filter { it.name.isNotEmpty() }.forEach { r ->
                row(listOf(time, frame.time.toString(), frame.network, r.name, r.status, r.fullDetails()) +
                    keys.map { r.values[it]?.toString().orEmpty() })
            }
        }
    }
}

class SignalService : Service() {
    internal companion object {
        val measureSpeed = MutableStateFlow(false)
        val latest = MutableStateFlow<SignalFrame?>(null)
        @Volatile var startedAt = 0L
            private set
        @Volatile var activeFile: String? = null
            private set

        fun resumeIfEnabled(context: Context, gps: Boolean = false) {
            if (Prefs.settings.value.userStopped || Prefs.settings.value.recordSignal != true || recording.value ||
                !context.allowed(android.Manifest.permission.ACCESS_FINE_LOCATION) || !context.locationOn()) return
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(context,
                    Intent(context, SignalService::class.java).putExtra("gps", gps))
            }.onFailure { failure.value = "无法启动信号记录，请检查前台服务权限" }
        }

        fun stop(context: Context) {
            Prefs.setRecordSignal(false)
            failure.value = null
            context.stopService(Intent(context, SignalService::class.java))
        }

        val recording = MutableStateFlow(false)
        val recent = MutableStateFlow(emptyList<SignalFrame>())
        val failure = MutableStateFlow<String?>(null)
        var coordinates = false
            private set
        const val STOP = "stopSignal"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Prefs.init(this)
        if (intent?.action == STOP) Prefs.setRecordSignal(false)
        if (Prefs.settings.value.userStopped || Prefs.settings.value.recordSignal != true) {
            failure.value = null
            stopSelf()
            return START_NOT_STICKY
        }
        if (recording.value) return START_STICKY
        failure.value = null
        coordinates = intent?.getBooleanExtra("gps", false) == true
        try {
            val channel = "signal_log"
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                getSystemService(NotificationManager::class.java)!!.createNotificationChannel(
                    NotificationChannel(channel, "信号记录", NotificationManager.IMPORTANCE_LOW))
            }
            val stop = PendingIntent.getService(this, 0,
                Intent(this, SignalService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
            val open = PendingIntent.getActivity(this, 72, Intent(this, MainActivity::class.java)
                .setAction("openSignal"), PendingIntent.FLAG_IMMUTABLE)
            startForeground(7342, NotificationCompat.Builder(this, channel)
                .setSmallIcon(R.drawable.ic_stat_power)
                .setContentTitle("信号采集中" + if (coordinates) " · 含定位坐标" else "")
                .setContentText("卡1 · 卡2 · Wi-Fi · 正在记录信号")
                .setContentIntent(open).setOngoing(true)
                .addAction(0, "停止记录", stop).build())
        } catch (_: Exception) {
            failure.value = "无法启动记录，请检查定位权限和系统定位开关"
            stopSelf()
            return START_NOT_STICKY
        }
        recent.value = emptyList()
        startedAt = System.currentTimeMillis()
        val name = "$startedAt.jsonl"
        activeFile = name
        recording.value = true
        syncKeepAliveAfterToggle(this)
        scope.launch { recordUntilStopped(name) }
        return START_STICKY
    }

    @OptIn(FlowPreview::class)
    private suspend fun recordUntilStopped(name: String) {
        retrySignalLog(
            enabled = { Prefs.settings.value.let { !it.userStopped && it.recordSignal == true } },
            interrupted = { error ->
                android.util.Log.w("SignalService", "Signal logging interrupted", error)
                failure.value = "信号记录中断，正在重试，请检查剩余空间和权限"
            }
        ) { onWrite ->
            val file = File(signalDir(), name)
            // 重试时隔开可能未写完的最后一行。
            java.io.FileOutputStream(file, true).bufferedWriter().use { writer ->
                if (file.length() > 0) writer.newLine()
                // 蜂窝低谷要到下个信号点才能确认。先显示测速点，按时间顺序落盘。
                val pending = mutableListOf<SignalFrame>()
                fun write(frame: SignalFrame) {
                    writer.write(frame.encode())
                    writer.newLine()
                }
                try {
                    signalFrames(coordinates).timeout(30.seconds).collect { frame ->
                        if (frame.trafficOnly) pending.add(frame)
                        else {
                            while (pending.isNotEmpty() && pending.first().time <= frame.time)
                                write(pending.removeAt(0))
                            write(frame)
                            writer.flush()
                            failure.value = null
                            onWrite()
                        }
                        recent.value = recent.value.withSample(frame.copy(segment = startedAt))
                    }
                } finally {
                    pending.forEach(::write)
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        activeFile = null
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
