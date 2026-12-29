package com.rnzhy.powerview

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.TRANSPORT_VPN
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.net.TrafficStats
import android.os.Build
import android.os.SystemClock
import java.io.File

internal const val WIFI_DOWN = "下行 Mbps"
internal const val WIFI_UP = "上行 Mbps"

@Suppress("DEPRECATION", "MissingPermission")
internal fun ConnectivityManager.wifiLink(): Pair<Network, NetworkCapabilities>? {
    fun find(network: Network): Pair<Network, NetworkCapabilities>? {
        val caps = getNetworkCapabilities(network) ?: return null
        if (!caps.hasTransport(TRANSPORT_WIFI) || caps.hasTransport(TRANSPORT_VPN)) return null
        return network to caps
    }
    return activeNetwork?.let(::find) ?: allNetworks.firstNotNullOfOrNull(::find)
}

internal data class WifiCounters(val source: String, val ms: Long, val rx: Long, val tx: Long)

// 两个时钟共享起点，正常调度抖动不累积，休眠后不补采。
internal class SampleClock {
    var due = 0L
        private set

    fun tick(now: Long, period: Long): Boolean {
        if (now < due) return false
        due = if (due == 0L || now - due >= period / 2) now + period else due + period
        return true
    }
}

internal fun isWifiTimedMetric(key: String) = key == WIFI_DOWN || key == WIFI_UP || key == WIFI_PING || key == PUBLIC_PING ||
    key == WIFI_LOSS || key == PUBLIC_LOSS

// 保留旧记录的四个固定槽位。单独的测速点不重复写入 SIM、RSSI 或定位值。
internal val SignalFrame.trafficOnly get() = radios.size == 4 && radios[0].name.isEmpty() &&
    radios[1].name.isEmpty() && radios[3].name.isEmpty() && radios[2].name == "Wi-Fi" &&
    radios[2].values.isNotEmpty() && radios[2].values.keys.all(::isWifiTimedMetric)

internal fun SignalFrame.signalOnly(): SignalFrame {
    val wifi = radios[2]
    if (wifi.values.keys.none(::isWifiTimedMetric)) return this
    return copy(radios = radios.toMutableList().apply {
        this[2] = wifi.copy(values = wifi.values.filterKeys { !isWifiTimedMetric(it) })
    })
}

internal fun SignalFrame.canJoinTraffic(next: SignalFrame, maxGap: Long): Boolean =
    segment == next.segment && next.time - time in 0..maxGap &&
        radios[2].status == next.radios[2].status && radios[2].details == next.radios[2].details

internal fun Radio.trafficPoint(time: Long, network: String): SignalFrame? {
    val rates = values.filterKeys(::isWifiTimedMetric)
    if (rates.isEmpty()) return null
    val blank = Radio("", "")
    return SignalFrame(time, network, listOf(blank, blank, copy(values = rates), blank))
}

internal class WifiTraffic {
    private var previous: WifiCounters? = null
    private var latest = emptyMap<String, Double>()
    private var accessPoint: String? = null

    fun update(now: WifiCounters?): Map<String, Double> {
        val last = previous
        previous = now?.takeIf { it.rx >= 0 && it.tx >= 0 }
        val valid = previous
        latest = if (last == null || valid == null || last.source != valid.source ||
            valid.ms <= last.ms || valid.rx < last.rx || valid.tx < last.tx) emptyMap()
        else {
            // 每字节 8 bit，毫秒换算为秒，Mbps 使用十进制。
            val factor = 0.008 / (valid.ms - last.ms)
            mapOf(WIFI_DOWN to (valid.rx - last.rx) * factor, WIFI_UP to (valid.tx - last.tx) * factor)
        }
        return latest
    }

    fun sample(cm: ConnectivityManager?, ap: String?, scheduled: Boolean): Map<String, Double> {
        if (ap == null || ap != accessPoint) {
            accessPoint = ap
            update(null)
        }
        // 基站回调只刷新信号，不能把测速周期切成几毫秒的碎片。
        if (ap == null || !scheduled) return latest
        return update(runCatching {
            val network = cm?.wifiLink()?.first ?: return@runCatching null
            val iface = cm.getLinkProperties(network)?.interfaceName ?: return@runCatching null
            if (iface.isBlank() || '/' in iface || iface == "." || iface == "..") return@runCatching null
            val rx: Long
            val tx: Long
            if (Build.VERSION.SDK_INT >= 31) {
                rx = TrafficStats.getRxBytes(iface)
                tx = TrafficStats.getTxBytes(iface)
            } else {
                // 旧系统仅在开放该接口计数时读取。禁止用全机总流量代替。
                val dir = File("/sys/class/net/$iface/statistics")
                rx = File(dir, "rx_bytes").readText().trim().toLong()
                tx = File(dir, "tx_bytes").readText().trim().toLong()
            }
            WifiCounters("${network.networkHandle}/$iface", SystemClock.elapsedRealtime(), rx, tx)
        }.getOrNull())
    }
}
