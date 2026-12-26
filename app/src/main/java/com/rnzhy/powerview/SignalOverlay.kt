package com.rnzhy.powerview

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import java.util.Locale

internal data class SignalReading(val source: String, val number: String, val unit: String, val bars: Int)

internal fun signalReading(frame: SignalFrame?, tab: Int): SignalReading {
    val radio = frame?.radios?.getOrNull(tab)
    val source = radio?.name ?: listOf("卡1", "卡2", "Wi-Fi", "定位")[tab]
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
        values["速度 km/h"]?.let { return SignalReading(source, it.metricText("速度 km/h"), "km/h", level) }
        return SignalReading(source, meters?.let { String.format(Locale.US, "%.1f", it) } ?: "—", "m", level)
    }
    val dbm = listOf("SS-RSRP dBm", "RSRP dBm", "CSI-RSRP dBm", "RSSI dBm",
        "GSM dBm", "WCDMA dBm", "信号 dBm").firstNotNullOfOrNull { values[it] }?.toInt()
    // Approximate bars only. The displayed dBm is always the unmodified reading.
    val thresholds = if (tab == 2) listOf(-80, -70, -60) else listOf(-115, -105, -95)
    val bars = if (dbm == null) 0 else 1 + thresholds.count { dbm >= it }
    return SignalReading(source, dbm?.toString() ?: "—", "dBm", bars)
}

internal fun Context.currentSignalReading(): SignalReading {
    val tab = getSharedPreferences("signal_chart", 0).getInt("tab", 0).coerceIn(0, 3)
    val frame = SignalService.latest.value?.takeIf { System.currentTimeMillis() - it.time in 0..10000 }
    return signalReading(frame, tab)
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
        val h = bounds.height() * 0.88f
        for (i in 0..3) {
            paint.color = if (i < count) 0xFF80DCFF.toInt() else 0xFF818C98.toInt()
            val left = bounds.left + step * (i + 0.12f)
            val bottom = bounds.top + h
            canvas.drawRoundRect(left, bottom - h * (i+1) / 4, left + step * 0.72f,
                bottom, step * 0.15f, step * 0.15f, paint)
        }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
