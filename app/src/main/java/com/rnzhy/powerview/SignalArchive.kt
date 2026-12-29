package com.rnzhy.powerview

import java.io.File
import java.io.RandomAccessFile

internal val File.signalStart get() = nameWithoutExtension.toLongOrNull() ?: 0L

internal fun File.signalFiles(active: String?): List<File> =
    (listFiles().orEmpty().filter { it.extension == "jsonl" && it.signalStart > 0 && it.length() > 0 } +
        listOfNotNull(active?.let { File(this, it) })).distinct().sortedBy { it.signalStart }

internal fun List<File>.intersecting(window: ChartTimeline) = filterIndexed { i, f ->
    f.signalStart <= window.endMs && (getOrNull(i + 1)?.signalStart ?: Long.MAX_VALUE) > window.startMs
}

private fun String.sampleTime() = substringBefore(',').removePrefix("[").toLongOrNull()

// 旧版和新版日志都以毫秒时间戳开头。二分定位后按 UTF-8 顺序读，跳过最后的残行。
internal fun File.signalRange(window: ChartTimeline, check: () -> Unit = {}, accept: (SignalFrame) -> Unit) {
    val offset = RandomAccessFile(this, "r").use { input ->
        var low = 0L
        var high = input.length()
        while (high - low > 65536) {
            check()
            val mid = (low + high) ushr 1
            input.seek(mid)
            input.readLine()
            val time = input.readLine()?.sampleTime()
            if (time != null && time < window.startMs) low = input.filePointer else high = mid
        }
        low
    }
    val segment = signalStart
    inputStream().use { stream ->
        stream.channel.position(offset)
        stream.bufferedReader().use { reader ->
            while (true) {
                check()
                val line = reader.readLine() ?: break
                val time = line.sampleTime() ?: continue
                if (time > window.endMs) break
                if (time < window.startMs) continue
                val frame = runCatching { decodeSignal(line) }.getOrNull() ?: continue
                accept(frame.copy(segment = segment))
            }
        }
    }
}

// 宽窗口每个时间桶保留起点、极值与终点。放大后重新按范围读取原始点。
internal fun List<File>.chartFrames(
    window: ChartTimeline, tab: Int, bucketMs: Long, check: () -> Unit = {},
): List<SignalFrame> {
    val result = mutableListOf<SignalFrame>()
    var first: SignalFrame? = null
    var last: SignalFrame? = null
    var min: SignalFrame? = null
    var max: SignalFrame? = null
    var peakDown: SignalFrame? = null
    var peakUp: SignalFrame? = null
    var peakPing: SignalFrame? = null
    var peakPublic: SignalFrame? = null
    var peakGatewayLoss: SignalFrame? = null
    var peakPublicLoss: SignalFrame? = null
    var lostGateway: SignalFrame? = null
    var lostPublic: SignalFrame? = null
    var low = Double.POSITIVE_INFINITY
    var high = Double.NEGATIVE_INFINITY
    fun flush() {
        result.addAll(listOfNotNull(first, min, max, peakDown, peakUp, peakPing, peakPublic,
            peakGatewayLoss, peakPublicLoss, lostGateway, lostPublic, last).distinctBy { it.time }.sortedBy { it.time })
        first = null
        last = null
        min = null
        max = null
        peakDown = null
        peakUp = null
        peakPing = null
        peakPublic = null
        peakGatewayLoss = null
        peakPublicLoss = null
        lostGateway = null
        lostPublic = null
        low = Double.POSITIVE_INFINITY
        high = Double.NEGATIVE_INFINITY
    }
    for (file in intersecting(window)) {
        if (!file.isFile) continue
        file.signalRange(window, check) { frame ->
            if (tab != 2 && frame.trafficOnly) return@signalRange
            val prev = last
            if (prev != null && (prev.time / bucketMs != frame.time / bucketMs ||
                    frame.time - prev.time > SAMPLE_GAP_MS)) flush()
            if (first == null) first = frame
            last = frame
            val values = frame.radios.getOrNull(tab)?.values.orEmpty()
            if (tab == 2) {
                if ((values[WIFI_DOWN] ?: -1.0) > (peakDown?.radios?.get(tab)?.values?.get(WIFI_DOWN) ?: -1.0)) peakDown = frame
                if (values.lostPing(WIFI_PING)) lostGateway = frame
                if (values.lostPing(PUBLIC_PING)) lostPublic = frame
                if ((values[WIFI_LOSS] ?: 0.0) > (peakGatewayLoss?.radios?.get(tab)?.values?.get(WIFI_LOSS) ?: 0.0)) peakGatewayLoss = frame
                if ((values[PUBLIC_LOSS] ?: 0.0) > (peakPublicLoss?.radios?.get(tab)?.values?.get(PUBLIC_LOSS) ?: 0.0)) peakPublicLoss = frame
                if ((values[PUBLIC_PING] ?: -1.0) > (peakPublic?.radios?.get(tab)?.values?.get(PUBLIC_PING) ?: -1.0)) peakPublic = frame
                if ((values[WIFI_PING] ?: -1.0) > (peakPing?.radios?.get(tab)?.values?.get(WIFI_PING) ?: -1.0)) peakPing = frame
                if ((values[WIFI_UP] ?: -1.0) > (peakUp?.radios?.get(tab)?.values?.get(WIFI_UP) ?: -1.0)) peakUp = frame
            }
            val power = values[primarySignalMetric(tab, values)] ?: return@signalRange
            if (power < low) { low = power; min = frame }
            if (power > high) { high = power; max = frame }
        }
        flush()
    }
    return result
}

internal fun mergeSignals(archive: List<SignalFrame>, recent: List<SignalFrame>, window: ChartTimeline) =
    (archive.asSequence() + recent.asSequence()).filter { it.time in window.startMs..window.endMs }
        .associateBy { it.time }.values.sortedBy { it.time }
