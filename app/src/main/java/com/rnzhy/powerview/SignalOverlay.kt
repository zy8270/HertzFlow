package com.rnzhy.powerview

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

internal fun signalOverlayUnit(unit: String, recording: Boolean, failure: String?) =
    if (recording && failure != null) "$unit ${ui("重试")}".trimStart() else unit

private fun signalNotificationUnit(unit: String, recording: Boolean, failure: String?) =
    if (recording && failure == null) unit else "$unit ${signalRecordingLabel(recording, failure)}".trimStart()

internal fun signalRecordingLabel(recording: Boolean, failure: String?) = when {
    !recording -> ui("预览")
    failure != null -> ui("重试")
    else -> ui("记录")
}

internal data class SignalReading(
    val source: String, val number: String, val unit: String, val bars: Int,
    val measuredAtMs: Long? = null, val health: CellHealth? = null,
)

internal fun SignalReading.notificationText(recording: Boolean, failure: String?): String =
    "$source $number${signalNotificationUnit(unit, recording, failure)}"

internal const val CELL_STALE_MS = 6000L
internal const val SIGNAL_TIMEOUT_MS = 10000L
internal enum class CellHealth { FRESH, WAITING, UNKNOWN, EXPIRED, STOPPED }

internal fun cellHealth(stamp: Long?, elapsed: Long): CellHealth = when {
    stamp == null || stamp <= 0 || stamp > elapsed + 1000 -> CellHealth.UNKNOWN
    elapsed - stamp > SIGNAL_TIMEOUT_MS -> CellHealth.EXPIRED
    elapsed - stamp > CELL_STALE_MS -> CellHealth.WAITING
    else -> CellHealth.FRESH
}

// 同名指标优先取更新的实测值；旧 NR 缓存不能盖住当前 LTE 服务小区。
internal fun mergeCellReport(
    values: MutableMap<String, Double>, times: MutableMap<String, Long>,
    report: Map<String, Double>, stamp: Long?, now: Long,
) {
    val hasCellPower = primarySignalMetric(0, values) != null
    if (hasCellPower && stamp != null && now - stamp > CELL_STALE_MS) return
    for ((key, value) in report) {
        if (key in values && (stamp == null || stamp <= (times[key] ?: 0L))) continue
        values[key] = value
        if (stamp != null) times[key] = stamp
    }
}

// 卡槽不能在 RSRP 缺测时悄悄换成宽带 RSSI。Wi-Fi 的主读数才是 RSSI。
private val cellularPower = listOf("SS-RSRP dBm", "RSRP dBm", "CSI-RSRP dBm",
    "GSM dBm", "WCDMA dBm", "信号 dBm")

internal fun primarySignalMetric(tab: Int, values: Map<String, Double>): String? = when (tab) {
    3 -> "速度 km/h"
    2 -> "RSSI dBm"
    else -> cellularPower.firstOrNull { it in values }
}

internal fun signalReading(frame: SignalFrame?, tab: Int): SignalReading {
    val radio = frame?.radios?.getOrNull(tab)
    val source = ui(radio?.name ?: listOf("卡1", "卡2", "Wi-Fi", "定位")[tab])
    val values = radio?.values.orEmpty()
    if (tab == 3) {
        val meters = values["精度 m"]
        val level = when {
            meters == null -> 0
            meters <= 5 -> 4
            meters <= 15 -> 3
            meters <= 50 -> 2
            else -> 1
        }
        val speed = values["速度 km/h"]?.takeIf { it.isFinite() && it >= 0.0 }
        return SignalReading(source, speed?.metricText("速度 km/h") ?: "—", "km/h", level)
    }
    val dbm = primarySignalMetric(tab, values)?.let { values[it] }?.toInt()
    // Approximate bars only. The displayed dBm is always the unmodified reading.
    val thresholds = if (tab == 2) listOf(-80, -70, -60) else listOf(-115, -105, -95)
    val bars = if (dbm == null) 0 else 1 + thresholds.count { dbm >= it }
    return SignalReading(source, dbm?.toString() ?: "—", "dBm", bars, radio?.measuredAtMs)
}

internal fun Context.signalOverlayReading(frame: SignalFrame?): SignalReading {
    val tab = signalTabIndex()
    val choice = headlinePreferences().getString(signalHeadlineKey(tab), "").orEmpty()
    return selectedSignalReading(frame, tab, choice, System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime())
}

internal fun selectedSignalReading(
    frame: SignalFrame?, tab: Int, choice: String, now: Long, elapsed: Long,
): SignalReading {
    val base = liveReading(frame, tab, now, elapsed)
    if (choice.isEmpty()) return base
    val values = frame?.radios?.getOrNull(tab)?.values.orEmpty()
    val reading = SignalReadout(tab, emptyList(), values, false).reading(choice)
    val stale = frame == null || now - frame.time !in 0..SIGNAL_TIMEOUT_MS ||
        base.health == CellHealth.EXPIRED || base.health == CellHealth.STOPPED
    return base.copy(number = if (stale) "—" else reading.text, unit = reading.unit)
}

internal fun Context.currentSignalReading(): SignalReading {
    val tab = signalTabIndex()
    return liveReading(SignalService.latest.value, tab, System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime())
}

internal fun liveReading(frame: SignalFrame?, tab: Int, now: Long, elapsed: Long): SignalReading {
    if (frame != null && now - frame.time !in 0..SIGNAL_TIMEOUT_MS) {
        return signalReading(null, tab).copy(health = if (tab < 2) CellHealth.STOPPED else null)
    }
    val reading = signalReading(frame, tab)
    if (tab >= 2) return reading
    val state = cellHealth(reading.measuredAtMs, elapsed)
    return if (state == CellHealth.EXPIRED) reading.copy(number = "—", bars = 0, health = state)
        else reading.copy(health = state)
}

internal class SignalBars : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var count = 0
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    override fun draw(canvas: Canvas) {
        val step = bounds.width() / 4f
        val h = bounds.height().toFloat()
        val bottom = bounds.bottom.toFloat()
        for (i in 0..3) {
            paint.color = if (i < count) 0xFF80DCFF.toInt() else 0xFF818C98.toInt()
            val left = bounds.left + step * (i + 0.12f)
            canvas.drawRoundRect(left, bottom - h * (i+1) / 4, left + step * 0.72f,
                bottom, step * 0.15f, step * 0.15f, paint)
        }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
