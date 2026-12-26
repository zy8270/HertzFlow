package com.rnzhy.powerview

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun Context.signalDir() = File(noBackupFilesDir, "signals").apply { mkdirs() }
internal fun Long.signalTime(pattern: String = "HH:mm:ss") =
    SimpleDateFormat(pattern, Locale.US).format(Date(this))

internal fun SignalFrame.encode() = JSONArray().put(time).put(network).apply {
    radios.forEach {
        put(JSONArray().put(it.name).put(it.status).put(it.details).put(JSONObject(it.values)))
    }
}.toString()

internal fun decodeSignal(line: String): SignalFrame {
    val row = JSONArray(line)
    return SignalFrame(row.getLong(0), row.getString(1), (2 until row.length()).map {
        val radio = row.getJSONArray(it)
        val metrics = radio.getJSONObject(3)
        Radio(radio.getString(0), radio.getString(1), radio.getString(2),
            metrics.keys().asSequence().associateWith { key -> metrics.getDouble(key) })
    })
}

// A killed process may leave an incomplete final line.
private fun File.frames(consume: (SignalFrame) -> Unit) = useLines { lines ->
    lines.forEach { line -> runCatching { decodeSignal(line) }.getOrNull()?.let(consume) }
}

internal fun File.history(): List<SignalFrame> {
    val result = mutableListOf<SignalFrame>()
    var count = 0
    forEachLine { count++ }
    val stride = (count + 1199) / 1200
    var index = 0
    var last: SignalFrame? = null
    frames {
        if (index++ % stride.coerceAtLeast(1) == 0) result.add(it)
        last = it
    }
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
            frame.radios.forEach { r ->
                row(listOf(time, frame.time.toString(), frame.network, r.name, r.status, r.details) +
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
            if (Prefs.settings.value.recordSignal != true || recording.value ||
                !context.allowed(android.Manifest.permission.ACCESS_FINE_LOCATION) || !context.locationOn()) return
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(context,
                    Intent(context, SignalService::class.java).putExtra("gps", gps))
            }.onFailure { failure.value = "无法启动信号记录，请检查前台服务权限" }
        }

        fun stop(context: Context) {
            Prefs.setRecordSignal(false)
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
        if (intent?.action == STOP || Prefs.settings.value.recordSignal != true) {
            Prefs.setRecordSignal(false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (recording.value) return START_NOT_STICKY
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
                .setContentText("卡1 · 卡2 · Wi-Fi   每 2 秒记录一次")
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
        scope.launch {
            try {
                val file = File(signalDir(), name)
                file.bufferedWriter().use { writer ->
                    signalFrames(coordinates).collect {
                        writer.write(it.encode())
                        writer.newLine()
                        writer.flush()
                        latest.value = it
                        recent.value = (recent.value + it).takeLast(900)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure.value = "记录中断，请检查剩余空间和权限"
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        activeFile = null
        recording.value = false
        syncKeepAliveAfterToggle(this)
        super.onDestroy()
    }
}
