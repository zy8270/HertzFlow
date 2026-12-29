@file:Suppress("DEPRECATION", "MissingPermission")

package com.rnzhy.powerview

import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeoutOrNull

internal enum class WifiBand(val label: String) {
    LOW("2.4G"), HIGH("5G"), SIX("6G")
}

internal data class Hotspot(
    val name: String, val mac: String, val vendor: String?, val level: Int,
    val frequency: Int, val width: Int, val center: Int, val secondCenter: Int,
    val standard: String, val connected: Boolean,
) {
    val band get() = when {
        frequency < 2500 -> WifiBand.LOW
        frequency < 5935 -> WifiBand.HIGH
        else -> WifiBand.SIX
    }
    val channel get() = wifiChannel(frequency)
    val label get() = name.ifBlank { ui("隐藏网络") }
    val bandwidth get() = when {
        secondCenter > 0 -> "80+80"
        width > 0 -> width.toString()
        else -> "—"
    }

    fun spans(): List<IntRange> {
        val half = if (width > 0) width / 2 else 10
        val main = center.takeIf { it > 0 && kotlin.math.abs(it - frequency) <= half } ?: frequency
        return listOf(main, secondCenter).filter { it > 0 }.distinct().map { (it - half)..(it + half) }
    }
}

internal fun List<Hotspot>.visibleHotspots(bands: Set<WifiBand>, allAps: Boolean): List<Hotspot> {
    val sorted = filter { it.band in bands }.sortedWith(compareByDescending<Hotspot> { it.level }.thenBy { it.mac })
    return if (allAps) sorted else sorted.distinctBy { if (it.name.isBlank()) it.mac to true else it.name to false }
}

internal fun lookupVendor(mac: String, prefixes: Map<String, String>): String? {
    val key = mac.replace(":", "").uppercase()
    if (key.length != 12 || key.take(2).toIntOrNull(16)?.and(3) != 0) return null
    return prefixes[key.take(9)] ?: prefixes[key.take(7)] ?: prefixes[key.take(6)]
}

private fun ScanResult.hotspot(connectedMac: String?, prefixes: Map<String, String>): Hotspot? {
    val mac = BSSID?.lowercase() ?: return null
    if (wifiChannel(frequency) == null || level !in -126..0 || mac == "02:00:00:00:00:00") return null
    val width = when (channelWidth) {
        ScanResult.CHANNEL_WIDTH_20MHZ -> 20
        ScanResult.CHANNEL_WIDTH_40MHZ -> 40
        ScanResult.CHANNEL_WIDTH_80MHZ, ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> 80
        ScanResult.CHANNEL_WIDTH_160MHZ -> 160
        ScanResult.CHANNEL_WIDTH_320MHZ -> 320
        else -> 0
    }
    val standard = if (Build.VERSION.SDK_INT >= 30) when (wifiStandard) {
        ScanResult.WIFI_STANDARD_11N -> "Wi-Fi 4"
        ScanResult.WIFI_STANDARD_11AC -> "Wi-Fi 5"
        ScanResult.WIFI_STANDARD_11AX -> if (frequency >= 5935) "Wi-Fi 6E" else "Wi-Fi 6"
        ScanResult.WIFI_STANDARD_11BE -> "Wi-Fi 7"
        ScanResult.WIFI_STANDARD_LEGACY -> "a/b/g"
        else -> "—"
    } else "—"
    val name = SSID.orEmpty().replace(Regex("[\\p{Cntrl}]"), " ").takeUnless { it == "<unknown ssid>" }.orEmpty()
    return Hotspot(name, mac, lookupVendor(mac, prefixes), level, frequency, width, centerFreq0,
        if (channelWidth == ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ) centerFreq1 else 0,
        standard, mac.equals(connectedMac, true))
}

internal data class ScanView(val points: List<Hotspot> = emptyList(), val message: String = ui("正在读取附近热点…"))

private enum class ScanEvent { REQUEST, RESULTS, STATE }

// 只在 Wi-Fi 页可见时运行，不把周围热点和 MAC 写入信号日志。
internal fun Context.wifiScans() = flow {
    val app = applicationContext
    val manager = app.getSystemService(WifiManager::class.java)
    if (manager == null) {
        emit(ScanView(message = ui("此设备不支持 Wi-Fi")))
        return@flow
    }
    val events = Channel<ScanEvent>(Channel.CONFLATED)
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            events.trySend(if (intent.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                ScanEvent.RESULTS else ScanEvent.STATE)
        }
    }
    val vendors = HashMap<String, String>()
    app.assets.open("oui.tsv").bufferedReader().useLines { lines ->
        lines.forEach { line -> vendors[line.substringBefore('\t')] = line.substringAfter('\t') }
    }
    val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).apply {
        addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
    }
    ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    try {
        var event = ScanEvent.REQUEST
        var nextRequest = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val now = SystemClock.elapsedRealtime()
            val state = when {
                !manager.isWifiEnabled -> ScanView(message = ui("请打开 Wi-Fi 以查看附近热点"))
                !app.allowed(ACCESS_FINE_LOCATION) || !app.locationOn() -> ScanView(message = ui("请允许精确位置权限并开启系统定位"))
                else -> try {
                    val request = event != ScanEvent.RESULTS && now >= nextRequest
                    if (request) nextRequest = now + 35000
                    val started = request && runCatching { manager.startScan() }.getOrDefault(false)
                    val connected = manager.connectionInfo?.bssid
                    val results = manager.scanResults.orEmpty().sortedByDescending { it.timestamp }
                        .distinctBy { it.BSSID }
                    val points = results.mapNotNull { it.hotspot(connected, vendors) }
                    val timestamp = results.firstOrNull()?.timestamp?.div(1000L)
                    val message = when {
                        points.isEmpty() && started -> ui("正在扫描附近热点…")
                        points.isEmpty() -> ui("暂无扫描结果，请稍后重试")
                        timestamp == null || timestamp <= 0L -> ui("系统缓存")
                        else -> ui("最近扫描 ") + (System.currentTimeMillis() - (now - timestamp).coerceAtLeast(0L)).signalTime()
                    }
                    ScanView(points, message)
                } catch (_: SecurityException) {
                    ScanView(message = ui("系统限制了扫描，请检查 Wi-Fi 与定位权限"))
                } catch (_: RuntimeException) {
                    ScanView(message = ui("暂时无法读取热点，稍后自动重试"))
                }
            }
            emit(state)
            val wait = if (nextRequest > now) nextRequest - now else 5000L
            event = withTimeoutOrNull(wait) { events.receive() } ?: ScanEvent.REQUEST
        }
    } finally {
        app.unregisterReceiver(receiver)
        events.close()
    }
}.flowOn(Dispatchers.IO)
