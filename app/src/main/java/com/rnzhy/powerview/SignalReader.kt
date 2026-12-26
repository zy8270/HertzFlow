@file:Suppress("DEPRECATION", "MissingPermission")

package com.rnzhy.powerview

import android.Manifest.permission.*
import android.content.Context
import android.content.pm.PackageManager
import android.location.*
import android.net.ConnectivityManager
import android.net.NetworkCapabilities.*
import android.net.wifi.WifiManager
import android.os.Build.VERSION.SDK_INT
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.telephony.*
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.util.concurrent.ConcurrentHashMap

internal data class Radio(
    val name: String,
    val status: String,
    val details: String = "",
    val values: Map<String, Double> = emptyMap(),
)
internal data class SkyPoint(val system: Int, val id: Int, val azimuth: Float,
    val elevation: Float, val strength: Float, val used: Boolean)

// Only counts go to disk. The current sky plot uses the latest GNSS callback.
internal data class SignalFrame(val time: Long, val network: String, val radios: List<Radio>,
    val sky: List<SkyPoint> = emptyList())

internal fun speedKmh(mps: Float): Double? =
    if (mps.isFinite() && mps >= 0f) mps * 3.6 else null

internal fun Context.allowed(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

internal fun Context.locationOn() = getSystemService(LocationManager::class.java)
    ?.let { LocationManagerCompat.isLocationEnabled(it) } == true

internal fun Int.validSignal() = takeUnless { it == Int.MAX_VALUE || it == Int.MIN_VALUE }
private fun Int.id() = validSignal()?.toString() ?: "—"

private fun MutableMap<String, Double>.strength(s: CellSignalStrength) {
    fun putMetric(key: String, value: Int) {
        value.validSignal()?.let { putIfAbsent(key, it.toDouble()) }
    }
    when {
        SDK_INT >= 29 && s is CellSignalStrengthNr -> {
            putMetric("SS-RSRP dBm", s.ssRsrp)
            putMetric("SS-RSRQ dB", s.ssRsrq)
            putMetric("SS-SINR dB", s.ssSinr)
            putMetric("CSI-RSRP dBm", s.csiRsrp)
            putMetric("CSI-RSRQ dB", s.csiRsrq)
            putMetric("CSI-SINR dB", s.csiSinr)
        }
        s is CellSignalStrengthLte -> {
            putMetric("RSRP dBm", if (SDK_INT >= 26) s.rsrp else s.dbm)
            if (SDK_INT >= 26) {
                putMetric("RSRQ dB", s.rsrq)
                // Older Android releases returned RSSNR in tenths of a dB.
                s.rssnr.validSignal()?.let {
                    putIfAbsent("RSSNR dB", it / if (SDK_INT >= 30) 1.0 else 10.0)
                }
                putMetric("CQI", s.cqi)
            }
            if (SDK_INT >= 29) putMetric("RSSI dBm", s.rssi)
            putMetric("TA", s.timingAdvance)
        }
        s is CellSignalStrengthWcdma -> putMetric("WCDMA dBm", s.dbm)
        s is CellSignalStrengthGsm -> putMetric("GSM dBm", s.dbm)
        else -> putMetric("信号 dBm", s.dbm)
    }
}

private fun CellInfo.role() = when {
    SDK_INT >= 28 && cellConnectionStatus == CellInfo.CONNECTION_PRIMARY_SERVING -> "主服务"
    SDK_INT >= 28 && cellConnectionStatus == CellInfo.CONNECTION_SECONDARY_SERVING -> "辅服务"
    isRegistered -> "已注册"
    else -> "邻区"
}

private fun CellInfo.describeCell(): String {
    val info = when {
        SDK_INT >= 29 && this is CellInfoNr -> (cellIdentity as CellIdentityNr).run {
            val band = if (SDK_INT >= 30) bands.joinToString("/") { "n$it" } else ""
            val ci = nci.takeUnless { it == Long.MAX_VALUE } ?: "—"
            "NR $band  PCI ${pci.id()}  TAC ${tac.id()}\nNCI $ci  NR-ARFCN ${nrarfcn.id()}"
        }
        this is CellInfoLte -> cellIdentity.run {
            val band = if (SDK_INT >= 30) bands.joinToString("/") { "B$it" } else ""
            "LTE $band  PCI ${pci.id()}  TAC ${tac.id()}\nECI ${ci.id()}  EARFCN ${earfcn.id()}"
        }
        this is CellInfoGsm -> cellIdentity.run { "GSM  CID ${cid.id()}  LAC ${lac.id()}" }
        this is CellInfoWcdma -> cellIdentity.run { "WCDMA  CID ${cid.id()}  PSC ${psc.id()}" }
        else -> javaClass.simpleName.removePrefix("CellInfo")
    }
    val dbm = if (SDK_INT >= 29) cellSignalStrength.dbm.validSignal() else null
    return "${role()}  $info" + (dbm?.let { "  $it dBm" } ?: "")
}

private fun TelephonyManager.networkLabel() = when (dataNetworkType) {
    20 -> "5G NR"
    13 -> "4G LTE"
    19 -> "LTE-A"
    18 -> "IWLAN"
    3, 8, 9, 10, 15, 17 -> "3G"
    1, 2, 16 -> "2G"
    0 -> "制式未知"
    else -> "其他制式"
}

internal fun wifiChannel(mhz: Int): Int? = when {
    mhz == 2484 -> 14
    mhz == 5935 -> 2
    mhz in 2412..2472 && (mhz - 2407) % 5 == 0 -> (mhz - 2407) / 5
    mhz in 5005..5895 && mhz % 5 == 0 -> (mhz - 5000) / 5
    mhz in 5955..7115 && mhz % 5 == 0 -> (mhz - 5950) / 5
    else -> null
}

private class SignalReader(private val app: Context) : LocationListener {
    private val location = app.getSystemService(LocationManager::class.java)
    @Volatile private var fix: Location? = null
    @Volatile private var gpsFix: Location? = null
    @Volatile private var observation: Pair<Long, List<SkyPoint>>? = null
    private val satellites = object : GnssStatus.Callback() {
        override fun onStopped() { observation = null }
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            val points = (0 until status.satelliteCount).map { i ->
                SkyPoint(status.getConstellationType(i), status.getSvid(i), status.getAzimuthDegrees(i),
                    status.getElevationDegrees(i), status.getCn0DbHz(i), status.usedInFix(i))
            }.distinctBy { it.system to it.id }
            observation = SystemClock.elapsedRealtime() to points
        }
    }
    private val cells = ConcurrentHashMap<Int, List<CellInfo>>()
    private val requested = mutableMapOf<Int, Long>()

    override fun onLocationChanged(value: Location) {
        if (value.provider == LocationManager.GPS_PROVIDER) gpsFix = value
        if (value.elapsedRealtimeNanos >= (fix?.elapsedRealtimeNanos ?: 0)) fix = value
    }
    override fun onProviderDisabled(provider: String) {}
    override fun onProviderEnabled(provider: String) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    private var tracking = false
    fun track(enabled: Boolean) {
        if (enabled == tracking) return
        if (enabled) {
            runCatching { location?.registerGnssStatusCallback(satellites, android.os.Handler(Looper.getMainLooper())) }
            for (provider in listOf("gps", "network")) runCatching {
                location?.requestLocationUpdates(provider, 2000L, 0f, this, Looper.getMainLooper())
            }
        } else {
            runCatching { location?.removeUpdates(this) }
            runCatching { location?.unregisterGnssStatusCallback(satellites) }
            observation = null
            gpsFix = null
            fix = null
        }
        tracking = enabled
    }

    private fun position(coordinates: Boolean, sky: List<SkyPoint>, observed: Boolean): Radio {
        val now = SystemClock.elapsedRealtimeNanos()
        fun Location.age() = (now - elapsedRealtimeNanos) / 1_000_000_000L
        val p = gpsFix?.takeIf { it.age() in 0..6 } ?: fix?.takeIf { it.age() in 0..10 }
        val status = if (p == null) "等待定位" else "${p.provider} · ${p.age()}s 前"
        val details = if (p != null && coordinates) "纬度 ${p.latitude}\n经度 ${p.longitude}" else ""
        return Radio("定位", status, details, buildMap {
            if (observed) {
                put("可见卫星", sky.size.toDouble())
                put("参与定位", sky.count { it.used }.toDouble())
            }
            if (p == null) return@buildMap
            if (coordinates) {
                put("纬度 °", p.latitude)
                put("经度 °", p.longitude)
            }
            if (p.hasAccuracy()) put("精度 m", p.accuracy.toDouble())
            if (p.hasSpeed() && p.age() <= 6) speedKmh(p.speed)?.let { put("速度 km/h", it) }
            if (p.hasAltitude()) put("海拔 m", p.altitude)
            if (p.hasBearing()) put("方向 °", p.bearing.toDouble())
        })
    }

    private fun wifi(): Radio {
        val w = app.getSystemService(WifiManager::class.java)
        if (w?.isWifiEnabled != true) return Radio("Wi-Fi", "未开启")
        val i = w.connectionInfo ?: return Radio("Wi-Fi", "未连接")
        if (i.rssi !in -126..0) return Radio("Wi-Fi", "未连接或信息受限")
        val ssid = i.ssid?.takeUnless { it == "<unknown ssid>" } ?: "名称受限"
        val bssid = i.bssid?.takeUnless { it == "02:00:00:00:00:00" } ?: "—"
        val channel = wifiChannel(i.frequency)?.let { " · 信道 $it" }.orEmpty()
        return Radio("Wi-Fi", ssid, "BSSID  $bssid$channel", buildMap {
            put("RSSI dBm", i.rssi.toDouble())
            if (i.frequency > 0) put("频率 MHz", i.frequency.toDouble())
            if (i.linkSpeed > 0) put("链路 Mbps", i.linkSpeed.toDouble())
            if (SDK_INT >= 29) {
                if (i.rxLinkSpeedMbps > 0) put("接收 Mbps", i.rxLinkSpeedMbps.toDouble())
                if (i.txLinkSpeedMbps > 0) put("发送 Mbps", i.txLinkSpeedMbps.toDouble())
            }
        })
    }

    private fun network(): String {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return "网络未知"
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "无默认网络"
        val type = listOf(TRANSPORT_VPN to "VPN", TRANSPORT_WIFI to "Wi-Fi",
            TRANSPORT_CELLULAR to "移动网络", TRANSPORT_ETHERNET to "以太网")
            .filter { caps.hasTransport(it.first) }.joinToString(" · ") { it.second }
        return type.ifEmpty { "其他网络" } + when {
            caps.hasCapability(NET_CAPABILITY_VALIDATED) -> " · 互联网已验证"
            caps.hasCapability(NET_CAPABILITY_CAPTIVE_PORTAL) -> " · 需要登录"
            else -> " · 互联网未验证"
        }
    }

    private fun slot(sub: SubscriptionInfo, single: Boolean, fine: Boolean): Radio {
        val id = sub.subscriptionId
        val tm = requireNotNull(app.getSystemService(TelephonyManager::class.java))
            .createForSubscriptionId(id)
        val service = when (if (SDK_INT >= 26) runCatching { tm.serviceState?.state }.getOrNull() else null) {
            ServiceState.STATE_IN_SERVICE -> "服务中"
            ServiceState.STATE_OUT_OF_SERVICE -> "无服务"
            ServiceState.STATE_EMERGENCY_ONLY -> "仅紧急呼叫"
            ServiceState.STATE_POWER_OFF -> "无线关闭"
            else -> "服务未知"
        }
        val data = when (runCatching { tm.dataState }.getOrNull()) {
            2 -> "已连接"
            1 -> "连接中"
            3 -> "暂停"
            0 -> "未连接"
            else -> "未知"
        }
        val now = SystemClock.elapsedRealtime()
        // allCellInfo aggregates subscriptions. Only use it on single-SIM devices.
        if (fine && SDK_INT >= 29 && now - (requested[id] ?: -5000L) >= 5000) {
            requested[id] = now
            runCatching {
                tm.requestCellInfoUpdate({ it.run() }, object : TelephonyManager.CellInfoCallback() {
                    override fun onCellInfo(list: MutableList<CellInfo>) { cells[id] = list.toList() }
                })
            }
        }
        val raw = if (!fine) emptyList() else cells[id]
            ?: if (single) runCatching { tm.allCellInfo }.getOrNull().orEmpty() else emptyList()
        val fresh = raw.filter { now - it.timeStamp / 1000000L in -1000..30000 }
            .sortedBy { it.role() == "邻区" }
        val values = linkedMapOf<String, Double>()
        if (SDK_INT >= 29) {
            runCatching { tm.signalStrength?.cellSignalStrengths }.getOrNull()?.forEach { values.strength(it) }
        }
        fresh.filter { it.role() != "邻区" }.forEach {
            when {
                SDK_INT >= 29 -> values.strength(it.cellSignalStrength)
                it is CellInfoLte -> values.strength(it.cellSignalStrength)
                it is CellInfoGsm -> values.strength(it.cellSignalStrength)
                it is CellInfoWcdma -> values.strength(it.cellSignalStrength)
            }
        }
        val carrier = tm.networkOperatorName.ifBlank { sub.carrierName.toString() }
        val default = if (id == SubscriptionManager.getDefaultDataSubscriptionId()) " · 默认数据卡" else ""
        val roaming = if (tm.isNetworkRoaming) " · 漫游" else ""
        val details = "${tm.networkOperator}  $service · 数据$data$roaming$default\n" +
            fresh.joinToString("\n") { it.describeCell() }.ifBlank {
                if (!fine) "查看小区需精确位置权限并开启系统定位" else "暂无可归属此卡的近期小区数据"
            }
        val rat = runCatching { tm.networkLabel() }.getOrDefault("制式未知")
        val nr = if (rat.contains("LTE") && values.keys.any { it.startsWith("SS-") }) " · 检出 NR" else ""
        return Radio("卡${sub.simSlotIndex + 1}", "$carrier · $rat$nr", details, values)
    }

    fun read(gps: Boolean, speed: Boolean): SignalFrame {
        val fine = app.allowed(ACCESS_FINE_LOCATION) && app.locationOn()
        val locating = gps || speed
        track(locating && fine)
        val observed = observation?.takeIf { tracking && SystemClock.elapsedRealtime() - it.first < 8000 }
        val sky = observed?.second.orEmpty()
        val phone = app.allowed(READ_PHONE_STATE)
        val subs = if (phone) runCatching {
            app.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList
        }.getOrNull().orEmpty() else emptyList()
        val radios = (0..1).map { slotIndex ->
            val sub = subs.find { it.simSlotIndex == slotIndex }
            when {
                !phone -> Radio("卡${slotIndex+1}", "需要电话权限")
                sub == null -> Radio("卡${slotIndex+1}", "未检测到活动 SIM")
                else -> runCatching { slot(sub, subs.size == 1, fine) }
                    .getOrElse { Radio("卡${slotIndex+1}", "系统未提供卡槽信息") }
            }
        } + runCatching { wifi() }.getOrElse { Radio("Wi-Fi", "读取受限") } +
            when {
                !locating -> Radio("定位", "卫星测速已关闭")
                !fine -> Radio("定位", "需要精确位置权限并开启系统定位")
                else -> position(gps, sky, observed != null)
            }
        return SignalFrame(System.currentTimeMillis(), runCatching { network() }.getOrDefault("网络未知"), radios, sky)
    }
}

internal fun Context.signalFrames(gps: Boolean, allowSpeed: Boolean = true) = flow {
    val reader = SignalReader(applicationContext)
    try {
        while (true) {
            emit(reader.read(gps, allowSpeed && SignalService.measureSpeed.value))
            delay(2000)
        }
    } finally {
        reader.track(false)
    }
}.flowOn(Dispatchers.IO)
