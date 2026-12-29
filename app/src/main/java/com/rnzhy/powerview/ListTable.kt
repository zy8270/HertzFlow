package com.rnzhy.powerview

import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal data class ExportDays(val first: String, val end: String? = null) {
    val last get() = end ?: first
    fun pick(day: String) = if (end != null) ExportDays(day)
        else ExportDays(minOf(first, day), maxOf(first, day))

    fun hasRecords(days: Set<String>) = days.any { it in first..last }

    fun label(): String {
        fun date(key: String) = key.take(4) + "-" + key.substring(4, 6) + "-" + key.takeLast(2)
        return if (first == last) date(first) else date(first) + " – " + date(last)
    }

    // 使用本地日历加一天，跨夏令时的日期不一定有 24 小时。
    fun window(): ChartTimeline {
        fun midnight(key: String) = Calendar.getInstance().apply {
            clear()
            set(key.take(4).toInt(), key.substring(4, 6).toInt() - 1, key.takeLast(2).toInt())
        }
        return ChartTimeline(midnight(first).timeInMillis, midnight(last).apply {
            add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis - 1)
    }
}

internal interface ListTable {
    val name: String
    val header: List<String>
    fun availableDays(): Set<String>
    fun rows(window: ChartTimeline, emit: (List<String>) -> Unit)
}

// 历史记录切换制式后，可选字段可能变化。最后一个可见字段消失时回退到时间列。
internal fun visibleFields(ids: List<String>, hidden: Set<String>): Set<String> =
    ids.filterNot { it in hidden }.toSet().ifEmpty { ids.take(1).toSet() }

internal fun powerColumns(plug: Boolean, unitMa: Boolean) = linkedMapOf(
    "time" to ui("时间"), "power" to ui("功率 W"), "voltage" to ui("电压 V"),
    "current" to ui(if (unitMa) "电流 mA" else "电流 uA"), "temperature" to ui("温度 °C"),
    "state" to ui(if (plug) "开关" else "电量 %"),
)

internal fun signalColumns(keys: List<String>) = (listOf("时间") + keys + "状态").associateWith(::ui)

internal fun ListTable.onlyColumns(indices: List<Int>): ListTable {
    val source = this
    if (indices == header.indices.toList()) return source
    return object : ListTable by source {
        override val header = indices.map { source.header[it] }
        override fun rows(window: ChartTimeline, emit: (List<String>) -> Unit) {
            source.rows(window) { row -> emit(indices.map { row[it] }) }
        }
    }
}

internal class PowerTable(
    private val did: String?, private val scale: DisplayScale, private val unitMa: Boolean,
    private val interval: Long,
) : ListTable {
    override val name = if (did == null) ui("电池") else
        PlugManager.devices.value.firstOrNull { it.did == did }?.name?.takeIf { it.isNotBlank() } ?: ui("插座")
    override val header = powerColumns(did != null, unitMa).values.toList()

    override fun availableDays() = (did?.let { PlugManager.recorder(it).availableDays() }
        ?: PowerRecorder.availableDays()).toSet()

    override fun rows(window: ChartTimeline, emit: (List<String>) -> Unit) {
        val plug = did?.let(PlugManager::recorder)
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val read = if (plug != null) plug::displayPage else PowerRecorder::displayPage
        powerTableRows(window, interval, read) { emit(it.tableCells(format, scale, unitMa, did != null)) }
    }
}

internal fun powerTableRows(
    window: ChartTimeline, interval: Long,
    read: (Long, Long, Long, Int) -> List<PowerSample>, emit: (PowerSample) -> Unit,
) {
    var cursor = window.endMs + 1
    while (cursor > window.startMs) {
        val batch = read(cursor, window.startMs - 1, interval, 1024)
        batch.forEach(emit)
        if (batch.size < 1024) break
        val oldest = batch.last().timestamp
        cursor = if (interval <= 1000L) oldest else oldest / interval * interval
    }
}

internal fun PowerSample.tableCells(format: SimpleDateFormat, scale: DisplayScale, unitMa: Boolean, plug: Boolean) =
    listOf(
        format.format(Date(timestamp)),
        String.format(Locale.US, "%.2f", powerW(scale)),
        if (rawVoltageMv == PowerSample.UNSUPPORTED) "--" else String.format(Locale.US, "%.3f", voltageMv(scale) / 1000f),
        when {
            currentUa == PowerSample.UNSUPPORTED -> "--"
            unitMa -> String.format(Locale.US, "%.1f", absCurrentUa(scale) / 1000f)
            else -> String.format(Locale.US, "%.0f", absCurrentUa(scale))
        },
        if (temperatureC.isNaN()) "--" else String.format(Locale.US, "%.1f", temperatureC),
        when {
            plug -> ui(if (charging) "开" else "关")
            levelPercent < 0 -> "--"
            else -> levelPercent.toString()
        },
    )

// 定位到选定末日之后的第一行，不扫描其后数月的记录。
private fun File.untilTime(endMs: Long): Long = RandomAccessFile(this, "r").use { input ->
    var low = 0L
    var high = input.length()
    while (high - low > 65536) {
        val mid = (low + high) ushr 1
        input.seek(mid)
        input.readLine()
        val time = input.readLine()?.substringBefore(',')?.removePrefix("[")?.toLongOrNull()
        if (time != null && time <= endMs) low = input.filePointer else high = mid
    }
    input.seek(low)
    while (input.filePointer < input.length()) {
        val pos = input.filePointer
        val time = input.readLine()?.substringBefore(',')?.removePrefix("[")?.toLongOrNull() ?: continue
        if (time > endMs) return@use pos
    }
    input.filePointer
}

internal class SignalTable(
    private val tab: Int, private val interval: Long, private val keys: List<String>,
    private val files: List<File>, private val samples: List<SignalFrame>,
) : ListTable {
    override val name = PanelPage.entries.first { it.tab == tab }.title
    override val header = signalColumns(keys).values.toList()

    override fun availableDays(): Set<String> = buildSet {
        val format = SimpleDateFormat("yyyyMMdd", Locale.US)
        fun key(time: Long) = format.format(Date(time))
        for (frame in samples) if (!frame.radios.getOrNull(tab)?.name.isNullOrEmpty()) add(key(frame.time))
        // 从末尾取一天的最后一条，再跳到当天零点之前。跨天断档不标为有数据。
        for (file in files) {
            if (!file.isFile) continue
            var cursor = file.length()
            while (cursor > 0L) {
                val page = file.signalPage(cursor, Long.MAX_VALUE, 1000L, 1, tab)
                val frame = page.rows.firstOrNull() ?: break
                if (frame.radios.getOrNull(tab)?.name.isNullOrEmpty()) {
                    cursor = page.cursor
                    continue
                }
                val day = key(frame.time)
                add(day)
                val midnight = ExportDays(day).window().startMs
                if (file.signalStart >= midnight) break
                cursor = minOf(page.cursor, file.untilTime(midnight - 1))
            }
        }
    }

    override fun rows(window: ChartTimeline, emit: (List<String>) -> Unit) {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        var before = Long.MAX_VALUE
        fun append(frame: SignalFrame) {
            if (frame.time !in window.startMs..window.endMs ||
                frame.time.signalBucket(interval) >= before.signalBucket(interval)) return
            val radio = frame.radios.getOrNull(tab)?.takeIf { it.name.isNotEmpty() } ?: return
            emit(listOf(format.format(Date(frame.time))) +
                keys.map { k -> radio.values[k]?.metricText(k) ?: "—" } + radio.displayStatus())
            before = frame.time
        }
        // 与列表一致，优先取屏幕上的最新预览，按时间桶去重后再补磁盘历史。
        samples.asReversed().forEach(::append)
        for (file in files.intersecting(window).asReversed()) {
            if (!file.isFile || before <= window.startMs) continue
            var cursor = file.untilTime(minOf(window.endMs, before - 1))
            while (cursor > 0) {
                val page = file.signalPage(cursor, before, interval, 512, tab, window.startMs)
                page.rows.forEach(::append)
                cursor = page.cursor
            }
        }
    }
}

// 设置导出保留原始采样、原有单位和时间正序，按天加载，空白日期不生成任何行。
internal class RawPowerTable(
    override val name: String, private val plug: Boolean, private val scale: DisplayScale,
    private val days: () -> List<String>, private val samples: (String) -> List<PowerSample>,
) : ListTable {
    override val header = listOf("时间", "功率(W)", "电压(V)", "电流(A)", "温度(°C)", "电量(%)", "状态").map(::ui)
    override fun availableDays() = days().toSet()

    override fun rows(window: ChartTimeline, emit: (List<String>) -> Unit) {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val first = window.startMs.signalTime("yyyyMMdd")
        val last = window.endMs.signalTime("yyyyMMdd")
        for (day in availableDays().sorted()) {
            if (day !in first..last) continue
            for (s in samples(day)) {
                if (s.timestamp !in window.startMs..window.endMs) continue
                emit(listOf(
                    date.format(Date(s.timestamp)),
                    String.format(Locale.US, "%.3f", s.powerW(scale)),
                    if (s.rawVoltageMv == PowerSample.UNSUPPORTED) ""
                    else String.format(Locale.US, "%.3f", s.voltageMv(scale) / 1000f),
                    if (s.currentUa == PowerSample.UNSUPPORTED) ""
                    else String.format(Locale.US, "%.4f", s.absCurrentUa(scale) / 1_000_000f),
                    if (s.temperatureC.isNaN()) "" else String.format(Locale.US, "%.1f", s.temperatureC),
                    if (plug || s.levelPercent < 0) "" else s.levelPercent.toString(),
                    if (plug) ui(if (s.charging) "通电" else "断电") else ui(if (s.charging) "充电" else "放电"),
                ))
            }
        }
    }
}

internal fun settingsTables(scale: DisplayScale): List<ListTable> = buildList {
    add(RawPowerTable(ui("电池"), false, scale, PowerRecorder::availableDays, PowerRecorder::daySamples))
    for (device in PlugManager.devices.value) {
        val recorder = PlugManager.recorder(device.did)
        add(RawPowerTable(device.name.ifBlank { device.model }, true, DisplayScale.Identity,
            recorder::availableDays, recorder::daySamples))
    }
}
