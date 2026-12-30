@file:Suppress("DEPRECATION", "MissingPermission")

package com.rnzhy.powerview

import android.Manifest.permission.*
import android.content.Context
import android.content.pm.PackageManager
import android.location.*
import android.net.ConnectivityManager
import android.net.NetworkCapabilities.*
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build.VERSION.SDK_INT
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.telephony.*
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

internal data class Radio(
    val name: String,
    val status: String,
    val details: String = "",
    val values: Map<String, Double> = emptyMap(),
    val cells: List<CellRow> = emptyList(),
    // 仅供实时悬浮窗使用。与系统开机时间同一时基，不落盘。
    val measuredAtMs: Long? = null,
)
internal data class SkyPoint(val system: Int, val id: Int, val azimuth: Float,
    val elevation: Float, val strength: Float, val used: Boolean)

// Only counts go to disk. The current sky plot uses the latest GNSS callback.
internal data class SignalFrame(val time: Long, val network: String, val radios: List<Radio>,
    val sky: List<SkyPoint> = emptyList(), val segment: Long = 0L)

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

internal fun nrMHz(channel: Int): Double? = when (channel) {
    // 3GPP TS 38.104 Table 5.4.2.1-1
    in 0..599999 -> channel * 5 / 1000.0
    in 600000..2016666 -> (3000000 + (channel - 600000) * 15) / 1000.0
    in 2016667..3279165 -> (24250080 + (channel - 2016667) * 60) / 1000.0
    else -> null
}

internal data class CellRow(
    val role: String, val rat: String, val band: String, val channel: String,
    val pci: String, val tac: String, val ci: String, val power: String,
    val quality: String, val sinr: String,
) {
    val frequency get() = if (rat == "NR") channel.toIntOrNull()?.let(::nrMHz) else null
    fun fields() = listOf(role, rat, band, channel, pci, tac, ci, power, quality, sinr)
}

private fun CellInfo.row(): CellRow {
    val role = role()
    return when {
        SDK_INT >= 29 && this is CellInfoNr -> {
            val s = cellSignalStrength as CellSignalStrengthNr
            (cellIdentity as CellIdentityNr).run {
                val band = if (SDK_INT >= 30) bands.joinToString("/") else ""
                CellRow(role, "NR", band.ifBlank { "—" }, nrarfcn.id(), pci.id(), tac.id(),
                    nci.takeUnless { it == Long.MAX_VALUE }?.toString() ?: "—",
                    s.ssRsrp.id(), s.ssRsrq.id(), s.ssSinr.id())
            }
        }
        this is CellInfoLte -> {
            val s = cellSignalStrength
            cellIdentity.run {
                val band = if (SDK_INT >= 30) bands.joinToString("/") else ""
                CellRow(role, "LTE", band.ifBlank { "—" }, earfcn.id(), pci.id(), tac.id(), ci.id(),
                    (if (SDK_INT >= 26) s.rsrp else s.dbm).id(),
                    if (SDK_INT >= 26) s.rsrq.id() else "—",
                    if (SDK_INT >= 26) s.rssnr.validSignal()?.let {
                        (it / if (SDK_INT >= 30) 1.0 else 10.0).display()
                    } ?: "—" else "—")
            }
        }
        this is CellInfoGsm -> cellIdentity.run {
            CellRow(role, "GSM", "—", arfcn.id(), bsic.id(), lac.id(), cid.id(), cellSignalStrength.dbm.id(), "—", "—")
        }
        this is CellInfoWcdma -> cellIdentity.run {
            CellRow(role, "WCDMA", "—", uarfcn.id(), psc.id(), lac.id(), cid.id(), cellSignalStrength.dbm.id(), "—", "—")
        }
        else -> CellRow(role, javaClass.simpleName.removePrefix("CellInfo"), "—", "—", "—", "—", "—", "—", "—", "—")
    }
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

internal fun WifiInfo.asRadio(): Radio {
    val name = ssid?.removeSurrounding("\"")?.takeUnless { it.isBlank() || it == "<unknown ssid>" } ?: "名称受限"
    val ap = bssid?.takeUnless { it == "02:00:00:00:00:00" } ?: "—"
    val channel = wifiChannel(frequency)?.let { " · 信道 $it" }.orEmpty()
    return Radio("Wi-Fi", name, "BSSID  $ap$channel", buildMap {
        if (rssi in -126..0) put("RSSI dBm", rssi.toDouble())
        if (frequency > 0) put("频率 MHz", frequency.toDouble())
        if (linkSpeed > 0) put("链路 Mbps", linkSpeed.toDouble())
        if (SDK_INT >= 29) {
            if (rxLinkSpeedMbps > 0) put("接收 Mbps", rxLinkSpeedMbps.toDouble())
            if (txLinkSpeedMbps > 0) put("发送 Mbps", txLinkSpeedMbps.toDouble())
        }
    })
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
    private data class Update(val id: Int, val cells: List<CellInfo>?, val strength: SignalStrength? = null)
    private val strengths = mutableMapOf<Int, SignalStrength>()
    private val updates = Channel<Update>(Channel.BUFFERED)
    private val cells = mutableMapOf<Int, List<CellInfo>>()
    private val requested = mutableMapOf<Int, Long>()
    private val listeners = mutableMapOf<Int, Pair<TelephonyManager, PhoneStateListener>>()
    private var registeredIds = emptySet<Int>()
    private var listenForCells = false
    private val retryAfter = mutableMapOf<Int, Long>()
    private val renew = mutableSetOf<Int>()

    // PhoneStateListener 必须在有 Looper 的线程构造。监听和缓存都按订阅隔离。
    private suspend fun listen(subs: List<SubscriptionInfo>, fine: Boolean) {
        val ids = subs.map { it.subscriptionId }.toSet()
        val reset = ids != registeredIds || fine != listenForCells
        if (!reset && renew.isEmpty()) return
        val targets = if (reset) ids else renew.intersect(ids)
        renew.clear()
        withContext(Dispatchers.Main.immediate) {
            for (id in if (reset) listeners.keys.toList() else targets) {
                val (tm, listener) = listeners.remove(id) ?: continue
                runCatching { tm.listen(listener, PhoneStateListener.LISTEN_NONE) }
            }
            if (reset) {
                cells.clear()
                strengths.clear()
                requested.clear()
                retryAfter.clear()
            }
            registeredIds = ids
            listenForCells = fine
            for (id in targets) runCatching {
                val tm = requireNotNull(app.getSystemService(TelephonyManager::class.java))
                    .createForSubscriptionId(id)
                val listener = object : PhoneStateListener() {
                    override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                        updates.trySend(Update(id, null, signalStrength))
                    }
                    override fun onCellInfoChanged(info: MutableList<CellInfo>?) {
                        if (info != null) updates.trySend(Update(id, info.toList()))
                    }
                }
                val events = PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or
                    (if (fine) PhoneStateListener.LISTEN_CELL_INFO else 0)
                // 后台系统若拒绝小区权限，仍然保留按卡的信号监听。
                try {
                    tm.listen(listener, events)
                } catch (denied: SecurityException) {
                    if (!fine) throw denied
                    tm.listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
                }
                listeners[id] = tm to listener
            }
        }
    }

    suspend fun awaitUpdate(timeoutMs: Long) {
        val event = updates.tryReceive().getOrNull()
            ?: withTimeoutOrNull(timeoutMs) { updates.receive() } ?: return
        if (event.id !in registeredIds) return
        if (listenForCells && event.cells != null) cells[event.id] = event.cells
        event.strength?.let { strengths[event.id] = it }
    }

    suspend fun close() {
        wifiPing.close()
        updates.close()
        track(0L)
        withContext(NonCancellable) { listen(emptyList(), false) }
    }

    override fun onLocationChanged(value: Location) {
        if (value.provider == LocationManager.GPS_PROVIDER) gpsFix = value
        if (value.elapsedRealtimeNanos >= (fix?.elapsedRealtimeNanos ?: 0)) fix = value
    }
    override fun onProviderDisabled(provider: String) {}
    override fun onProviderEnabled(provider: String) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    private var trackingMs = 0L
    fun track(intervalMs: Long) {
        if (intervalMs == trackingMs) return
        if (intervalMs > 0L) {
            if (trackingMs == 0L) runCatching { location?.registerGnssStatusCallback(satellites, android.os.Handler(Looper.getMainLooper())) }
            for (provider in listOf("gps", "network")) runCatching {
                location?.requestLocationUpdates(provider, intervalMs, 0f, this, Looper.getMainLooper())
            }
        } else {
            runCatching { location?.removeUpdates(this) }
            runCatching { location?.unregisterGnssStatusCallback(satellites) }
            observation = null
            gpsFix = null
            fix = null
        }
        trackingMs = intervalMs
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

    private val wifiTraffic = WifiTraffic()
    private val wifiPing = WifiPingSampler(app)
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)

    fun stopWifi() {
        wifiPing.reset()
        wifiTraffic.update(null)
    }

    fun wifi(scheduled: Boolean): Radio = runCatching { readWifi(scheduled) }.getOrElse {
        wifiPing.reset()
        wifiTraffic.update(null)
        Radio("Wi-Fi", "读取受限")
    }

    @Suppress("DEPRECATION", "MissingPermission")
    private fun readWifi(scheduled: Boolean): Radio {
        val w = app.getSystemService(WifiManager::class.java)
        val enabled = w?.isWifiEnabled == true
        val i = if (enabled) w?.connectionInfo else null
        if (i == null || (i.supplicantState != android.net.wifi.SupplicantState.COMPLETED && i.rssi !in -126..0)) {
            wifiPing.reset()
            wifiTraffic.update(null)
            return Radio("Wi-Fi", if (enabled) "未连接" else "未开启")
        }
        val radio = i.asRadio()
        val ap = radio.status + "/" + i.bssid
        val rates = wifiTraffic.sample(connectivity, ap, scheduled) + wifiPing.sample(connectivity, ap, scheduled)
        return if (rates.isEmpty()) radio else radio.copy(values = radio.values + rates)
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
        val state = if (SDK_INT >= 26) runCatching { tm.serviceState?.state }.getOrNull() else null
        val service = when (state) {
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
        if (fine && SDK_INT >= 29 && now - (requested[id] ?: -1000L) >= 1000) {
            requested[id] = now
            runCatching {
                tm.requestCellInfoUpdate({ it.run() }, object : TelephonyManager.CellInfoCallback() {
                    override fun onCellInfo(list: MutableList<CellInfo>) { updates.trySend(Update(id, list.toList())) }
                    override fun onError(errorCode: Int, detail: Throwable?) {
                        SignalTrace.error(sub.simSlotIndex + 1, "request-$errorCode")
                    }
                })
            }.onFailure { SignalTrace.error(sub.simSlotIndex + 1, it.javaClass.simpleName) }
        }
        // 单卡可直接读取系统最新小区快照。双卡只使用该订阅自己的回调。
        val cached = if (fine) cells[id].orEmpty() else emptyList()
        val system = if (fine && single) runCatching { tm.allCellInfo }.getOrNull().orEmpty() else emptyList()
        fun List<CellInfo>.servingTime() = filter { it.role() != "邻区" }.maxOfOrNull { it.timeStamp } ?: -1L
        val raw = if (system.isNotEmpty() && system.servingTime() >= cached.servingTime()) system else cached
        val fresh = raw.filter { now - it.timeStamp / 1_000_000L in -1000..6000 }
            .sortedBy { when (it.role()) {
                "主服务" -> 0
                "已注册" -> 1
                "辅服务" -> 2
                else -> 3
            } }
        val values = linkedMapOf<String, Double>()
        val times = mutableMapOf<String, Long>()
        // 只给当前小区首次提供的指标打时间戳，邻区和其他制式不能刷新主读数。
        fresh.filter { it.role() != "邻区" }.forEach {
            when {
                SDK_INT >= 29 -> values.strength(it.cellSignalStrength)
                it is CellInfoLte -> values.strength(it.cellSignalStrength)
                it is CellInfoGsm -> values.strength(it.cellSignalStrength)
                it is CellInfoWcdma -> values.strength(it.cellSignalStrength)
            }
            val stamp = it.timeStamp / 1_000_000L
            for (key in values.keys) times.putIfAbsent(key, stamp)
        }
        val cellKey = primarySignalMetric(0, values)
        val cellPower = values[cellKey]
        val cellTime = times[cellKey]
        var reportPower: Double? = null
        var reportTime: Long? = null
        var fromCallback = false
        if (SDK_INT >= 29) {
            val callback = strengths[id]
            val polled = runCatching { tm.signalStrength }.getOrNull()
            val report = when {
                callback == null -> polled
                polled == null -> callback
                SDK_INT >= 30 && callback.timestampMillis >= polled.timestampMillis -> callback
                else -> polled
            }
            if (report != null) {
                val stamp = if (SDK_INT >= 30) report.timestampMillis.takeIf { it in 1..now + 1000 } else null
                val metrics = linkedMapOf<String, Double>()
                report.cellSignalStrengths.forEach { metrics.strength(it) }
                reportPower = metrics[primarySignalMetric(0, metrics)]
                reportTime = stamp
                fromCallback = report === callback
                mergeCellReport(values, times, metrics, stamp, now)
            }
        }
        val carrier = tm.networkOperatorName.ifBlank { sub.carrierName.toString() }
        val default = if (id == SubscriptionManager.getDefaultDataSubscriptionId()) " · 默认数据卡" else ""
        val roaming = if (tm.isNetworkRoaming) " · 漫游" else ""
        val rows = fresh.mapNotNull { runCatching { it.row() }.getOrNull() }
        val details = "${tm.networkOperator}  $service · 数据$data$roaming$default" + when {
            !fine -> "\n查看小区需精确位置权限并开启系统定位"
            rows.isEmpty() -> "\n暂无可归属此卡的近期小区数据"
            else -> ""
        }
        val rat = runCatching { tm.networkLabel() }.getOrDefault("制式未知")
        val nr = if (rat.contains("LTE") && values.keys.any { it.startsWith("SS-") }) " · 检出 NR" else ""
        val key = primarySignalMetric(0, values)
        val measured = times[key]
        SignalTrace.sample(sub.simSlotIndex, cellPower, cellTime, reportPower, reportTime,
            fromCallback, key, values[key], measured)
        // 回调长时间静默时重新绑定一次，限制重试频率，避免请求风暴。
        if (fine && state == ServiceState.STATE_IN_SERVICE) {
            if (cellHealth(measured, now) == CellHealth.FRESH) {
                retryAfter[id] = measured!! + CELL_STALE_MS
            } else if (now >= retryAfter.getOrPut(id) { now + CELL_STALE_MS }) {
                SignalTrace.retry(sub.simSlotIndex + 1)
                renew.add(id)
                retryAfter[id] = now + 30000L
            }
        }
        return Radio("卡${sub.simSlotIndex + 1}", "$carrier · $rat$nr", details, values, rows, measured)
    }

    suspend fun read(gps: Boolean, speed: Boolean, intervalMs: Long, scheduled: Boolean, tabs: Set<Int>): SignalFrame {
        val fine = app.allowed(ACCESS_FINE_LOCATION) && app.locationOn()
        val locating = 3 in tabs && (gps || speed)
        track(if (locating && fine) intervalMs else 0L)
        val observed = observation?.takeIf { trackingMs > 0L && SystemClock.elapsedRealtime() - it.first < 8000 }
        val sky = observed?.second.orEmpty()
        val phone = app.allowed(READ_PHONE_STATE)
        val subs = if (phone) runCatching {
            app.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList
        }.getOrNull().orEmpty() else emptyList()
        listen(subs.filter { it.simSlotIndex in tabs }, fine)
        val radios = (0..1).map { slotIndex ->
            val sub = subs.find { it.simSlotIndex == slotIndex }
            when {
                slotIndex !in tabs -> Radio("", "")
                !phone -> Radio("卡${slotIndex+1}", "需要电话权限")
                sub == null -> Radio("卡${slotIndex+1}", "未检测到活动 SIM")
                else -> runCatching { slot(sub, subs.size == 1, fine) }
                    .onFailure { SignalTrace.error(slotIndex + 1, it.javaClass.simpleName) }
                    .getOrElse { Radio("卡${slotIndex+1}", "系统未提供卡槽信息") }
            }
        } + (if (2 in tabs) wifi(scheduled) else Radio("", "")) +
            when {
                3 !in tabs -> Radio("", "")
                !locating -> Radio("定位", "卫星测速已关闭")
                !fine -> Radio("定位", "需要精确位置权限并开启系统定位")
                else -> position(gps, sky, observed != null)
            }
        return SignalFrame(System.currentTimeMillis(), runCatching { network() }.getOrDefault("网络未知"), radios, sky)
    }
}

internal fun Context.signalTabIndex() = SimPanels.slots.value.visibleSignalTab(
    getSharedPreferences("signal_chart", 0).getInt("tab", 0).coerceIn(0, 3)
)

internal fun Context.signalFrames(gps: Boolean, allowSpeed: Boolean = true, forRecording: Boolean = false) = flow {
    val reader = SignalReader(applicationContext)
    try {
        val signals = SampleClock()
        val traffic = SampleClock()
        var dips = SignalDips()
        var previous = emptySet<Int>()
        while (currentCoroutineContext().isActive) {
            val start = SystemClock.elapsedRealtime()
            val interval = Prefs.settings.value.rates.signal.intervalMs
            val preview = !forRecording || (Prefs.settings.value.signalSelected && PowerState.previewVisible.value)
            val enabled = if (forRecording) SignalService.starts.value.keys else emptySet()
            val tabs = if (preview) enabled + signalTabIndex() else enabled
            if (2 in previous && 2 !in tabs) reader.stopWifi()
            val changed = tabs != previous
            if (changed) dips = SignalDips()
            previous = tabs
            val signalDue = signals.tick(start, interval) || changed
            val trafficDue = traffic.tick(start, 1000L) && 2 in tabs
            if (trafficDue && !signalDue) {
                val wifi = reader.wifi(true)
                val time = System.currentTimeMillis()
                SignalService.latest.value?.let { previous ->
                    val old = previous.signalOnly()
                    val source = old.radios[2]
                    val current = if (source.status == wifi.status && source.details == wifi.details)
                        source.copy(values = source.values + wifi.values.filterKeys(::isWifiTimedMetric))
                    else wifi
                    SignalService.latest.value = old.copy(radios = old.radios.toMutableList().apply { this[2] = current })
                    wifi.trafficPoint(time, old.network)?.let { emit(it) }
                }
            } else {
                val live = reader.read(if (forRecording) SignalService.coordinates else gps,
                    allowSpeed && SignalService.measureSpeed.value, interval, trafficDue, tabs)
                SignalService.latest.value = live
                val frame = if (trafficDue) live else live.signalOnly()
                if (signalDue) {
                    dips.finish(frame).forEach { dip ->
                        emit(dip.copy(radios = dip.radios.take(2) + listOf(Radio("", ""), Radio("", "")), sky = emptyList()))
                    }
                    emit(frame)
                } else {
                    dips.observe(frame)
                }
            }
            reader.awaitUpdate(minOf(signals.due, traffic.due) - SystemClock.elapsedRealtime())
        }
    } finally {
        reader.close()
    }
}.flowOn(Dispatchers.IO)
