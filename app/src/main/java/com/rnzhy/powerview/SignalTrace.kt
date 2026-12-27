package com.rnzhy.powerview

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.*
import java.io.File
import java.io.PrintWriter
import java.util.concurrent.atomic.AtomicReferenceArray

// 一分钟一个文件。按桶起点过期，最多提前不足一分钟清理，永不导出超龄日志。
internal class TraceFiles(private val dir: File) {
    private val minute = 60_000L
    private val day = 1440 * minute

    private fun files(now: Long): List<Pair<Long, File>> = dir.listFiles().orEmpty().mapNotNull { f ->
        if (f.extension != "trace") return@mapNotNull null
        val start = f.nameWithoutExtension.toLongOrNull() ?: return@mapNotNull null
        if (start <= now - day || start > now) {
            f.delete()
            null
        } else start to f
    }

    @Synchronized fun prune(now: Long) { files(now) }

    @Synchronized fun append(now: Long, line: String) {
        dir.mkdirs()
        File(dir, (now / minute * minute).toString() + ".trace").appendText("$now $line\n")
    }

    @Synchronized fun dump(now: Long, minutesAgo: Int, minutes: Int, out: PrintWriter) {
        val end = now - minutesAgo.coerceIn(0, 1440) * minute
        val start = maxOf(now - day, end - minutes.coerceIn(1, 60) * minute)
        files(now).filter { it.first <= end && it.first + minute > start }
            .sortedBy { it.first }.forEach { (_, file) ->
                file.forEachLine { line ->
                    val time = line.substringBefore(' ').toLongOrNull()
                    if (time != null && time in start..end) out.println(line)
                }
            }
    }
}

// 只保留诊断数字，绝不持有整帧、位置、运营商、小区标识或异常消息。
internal object SignalTrace {
    private val sources = AtomicReferenceArray<String>(2)
    @Volatile private var files: TraceFiles? = null
    @Volatile private var target: String? = null
    @Volatile private var painted: String? = null
    @Volatile private var pending = false
    @Volatile private var lastRetry = "-"
    @Volatile private var lastError = "-"
    @Volatile private var failedWrites = 0

    fun sample(slot: Int, cell: Double?, cellMs: Long?, report: Double?, reportMs: Long?,
               callback: Boolean, key: String?, value: Double?, measured: Long?) {
        if (slot !in 0..1 || !Prefs.settings.value.overlayEnabled) return
        sources.set(slot, "t=" + SystemClock.elapsedRealtime() + " cell=$cell@$cellMs " +
            (if (callback) "callback" else "poll") + "=$report@$reportMs " +
            "selected=" + key?.substringBefore(' ') + ":$value@$measured")
    }

    fun retry(slot: Int) { lastRetry = "$slot@" + SystemClock.elapsedRealtime() }
    fun error(slot: Int, code: String) { lastError = "$slot:$code@" + SystemClock.elapsedRealtime() }

    private fun mark(s: SignalReading) =
        s.source.lastOrNull().toString() + ":" + s.number + "@" + s.measuredAtMs + ":" + s.health +
            "/" + SystemClock.elapsedRealtime()

    fun render(s: SignalReading?, deferred: Boolean) {
        pending = deferred
        if (s?.health == null) {
            target = null
            painted = null
        } else target = mark(s)
    }

    fun draw(s: SignalReading) { painted = mark(s) }

    fun start(context: Context) {
        if (files != null) return
        val app = context.applicationContext
        val store = TraceFiles(File(app.noBackupFilesDir, "cell-overlay"))
        files = store
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            var lastMinute = -1L
            var active = false
            while (isActive) {
                val now = System.currentTimeMillis()
                val settings = Prefs.settings.value
                val enabled = settings.overlayEnabled && settings.signalSelected
                try {
                    if (lastMinute != now / 60000) {
                        store.prune(now)
                        lastMinute = now / 60000
                    }
                    if (enabled) {
                        val slot = app.getSharedPreferences("signal_chart", 0).getInt("tab", 0)
                        val foreground = PowerState.appForeground.value
                        if (slot in 0..1 && (!foreground || active)) {
                            val frame = SignalService.latest.value
                            val s = liveReading(frame, slot, now, SystemClock.elapsedRealtime())
                            store.append(now, "ms=" + SystemClock.elapsedRealtime() +
                                " fg=$foreground sim=" + (slot + 1) + " rec=" + SignalService.recording.value +
                                " frame=" + frame?.time + " " + sources.get(slot) +
                                " live=" + s.number + ":" + s.health + " render=$target draw=$painted" +
                                " deferred=$pending retry=$lastRetry err=$lastError")
                        }
                        active = !foreground && slot in 0..1
                    } else active = false
                } catch (_: Exception) { failedWrites++ }
                delay(1000L)
            }
        }
    }

    fun dump(args: Array<out String>, out: PrintWriter) {
        out.println("hf-signal v1 wall=epoch_ms ms=elapsed_ms render/draw=sim:dbm@measurement:health/elapsed failed=$failedWrites")
        val ago = args.getOrNull(1)?.toIntOrNull() ?: 0
        val span = args.getOrNull(2)?.toIntOrNull() ?: 10
        files?.dump(System.currentTimeMillis(), ago, span, out)
    }
}
