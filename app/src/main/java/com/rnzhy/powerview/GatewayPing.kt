package com.rnzhy.powerview

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants.*
import android.system.StructTimeval
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.ByteBuffer
import kotlinx.coroutines.*

internal const val WIFI_PING = "网关延迟 ms"

internal fun wifiGateway(routes: List<InetAddress>): InetAddress? {
    val usable = routes.filterNot { it.isAnyLocalAddress || it.isLoopbackAddress || it.isMulticastAddress }
    return usable.firstOrNull { it is Inet4Address } ?: usable.firstOrNull { it is Inet6Address }
}

internal fun echoRequest(v6: Boolean, token: Long): ByteArray =
    ByteBuffer.allocate(16).put(if (v6) 128.toByte() else 8.toByte()).put(0)
        .putShort(0).putShort(0).putShort(1).putLong(token).array()

internal fun matchesEcho(bytes: ByteArray, count: Int, v6: Boolean, token: Long): Boolean =
    count == 16 && bytes.size >= count && bytes[0].toInt() and 255 == (if (v6) 129 else 0) &&
        bytes[1].toInt() == 0 && ByteBuffer.wrap(bytes).getLong(8) == token

private data class Target(val network: Network, val address: InetAddress)

// Linux 的 ICMP 数据报套接字负责标识符和校验和。限定实际 Wi-Fi 网络和回复来源。
private fun Target.ping(onSent: () -> Unit): Double? {
    val v6 = address is Inet6Address
    val fd = Os.socket(if (v6) AF_INET6 else AF_INET, SOCK_DGRAM, if (v6) IPPROTO_ICMPV6 else IPPROTO_ICMP)
    try {
        network.bindSocket(fd)
        val timeout = StructTimeval.fromMillis(800)
        Os.setsockoptTimeval(fd, SOL_SOCKET, SO_RCVTIMEO, timeout)
        Os.setsockoptTimeval(fd, SOL_SOCKET, SO_SNDTIMEO, timeout)
        Os.connect(fd, address, 0)
        val token = SystemClock.elapsedRealtimeNanos()
        val request = echoRequest(v6, token)
        val reply = ByteArray(64)
        val start = SystemClock.elapsedRealtimeNanos()
        if (Os.write(fd, request, 0, request.size) != request.size) return null
        onSent()
        val count = Os.read(fd, reply, 0, reply.size)
        val ms = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
        return ms.takeIf { it in 0.0..800.0 && matchesEcho(reply, count, v6, token) }
    } finally {
        Os.close(fd)
    }
}

internal const val PUBLIC_PING = "公网延迟 ms"
internal val defaultPingHosts = listOf("qq.com", "douyin.com", "taobao.com")

internal fun Context.pingPreferences() = getSharedPreferences("wifi_ping", Context.MODE_PRIVATE)

internal fun Context.pingHosts(): List<String> {
    val prefs = pingPreferences().all
    return defaultPingHosts.mapIndexed { i, host -> prefs["host$i"] as? String ?: host }
}

private val hostLabel = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")

internal fun validPingHost(host: String): Boolean {
    if (host.length !in 1..253) return false
    if (':' in host) return host.all { it in "0123456789abcdefABCDEF:." } &&
        runCatching { InetAddress.getByName(host) is Inet6Address }.getOrDefault(false)
    val parts = host.split('.')
    if (host.all { it.isDigit() || it == '.' }) return parts.size == 4 &&
        parts.all { it.length in 1..3 && it.toIntOrNull() in 0..255 }
    return parts.size >= 2 && parts.all(hostLabel::matches)
}

internal class PingOrder {
    private var index = 0
    private var retryAt = 0L
    fun select(now: Long): Int {
        if (now >= retryAt) index = 0
        return index
    }
    fun completed(success: Boolean, now: Long) {
        if (success) return
        if (index == 0) retryAt = now + 60_000L
        index = (index + 1) % defaultPingHosts.size
    }
}

private data class WifiPath(val network: Network, val gateway: InetAddress?, val ap: String)

internal const val WIFI_LOSS = "网关丢包率 %"
internal const val PUBLIC_LOSS = "公网丢包率 %"

// 只有已发送的探测才写丢包率。有丢包率而无延迟的样本表示本次未收到回包。
internal class PacketWindow(private val latency: String, private val loss: String) {
    private val missed = ArrayDeque<Boolean>()
    fun clear() = missed.clear()
    fun record(values: MutableMap<String, Double>, ms: Double?) {
        if (missed.size == 30) missed.removeFirst()
        missed.addLast(ms == null)
        values[loss] = missed.count { it } * 100.0 / missed.size
        if (ms != null) values[latency] = ms
    }
}

internal fun Map<String, Double>.lostPing(key: String): Boolean = when (key) {
    WIFI_PING, WIFI_LOSS -> WIFI_LOSS in this && WIFI_PING !in this
    PUBLIC_PING, PUBLIC_LOSS -> PUBLIC_LOSS in this && PUBLIC_PING !in this
    else -> false
}

private class Probe(val start: Long) {
    @Volatile var sent = false
    @Volatile var result: Double? = null
    lateinit var job: Job
}

internal class WifiPingSampler(private val app: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var path: WifiPath? = null
    private var hosts = emptyList<String>()
    private var order = PingOrder()
    private val gatewayLoss = PacketWindow(WIFI_PING, WIFI_LOSS)
    private val publicLoss = PacketWindow(PUBLIC_PING, PUBLIC_LOSS)
    private var local: Probe? = null
    private var remote: Probe? = null
    private var latest = emptyMap<String, Double>()

    fun reset() {
        local?.job?.cancel()
        remote?.job?.cancel()
        local = null
        remote = null
        gatewayLoss.clear()
        publicLoss.clear()
        path = null
        order = PingOrder()
        latest = emptyMap()
    }

    fun close() = scope.cancel()

    private fun launchProbe(now: Long, network: Network, resolve: () -> InetAddress): Probe {
        val probe = Probe(now)
        probe.job = scope.launch {
            probe.result = runCatching {
                val ip = resolve()
                ensureActive()
                Target(network, ip).ping { probe.sent = true }
            }.getOrNull()
        }
        return probe
    }

    // 每秒收取上一轮结果。DNS 和两种 ICMP 探测均不阻塞采样线程。
    fun sample(cm: ConnectivityManager?, ap: String, scheduled: Boolean): Map<String, Double> {
        if (!scheduled) return if (path?.ap == ap) latest else emptyMap()
        val next = runCatching {
            val network = cm?.wifiLink()?.first ?: return@runCatching null
            val routes = cm.getLinkProperties(network)?.routes.orEmpty()
            val ip = wifiGateway(routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway })
            WifiPath(network, ip, ap)
        }.getOrNull()
        if (path != next) reset()
        if (next == null) return emptyMap()
        path = next
        val configured = app.pingHosts()
        if (hosts != configured) {
            remote?.job?.cancel()
            remote = null
            publicLoss.clear()
            hosts = configured
            order = PingOrder()
        }
        val now = SystemClock.elapsedRealtime()
        val values = mutableMapOf<String, Double>()
        val priorLocal = local
        if (priorLocal == null || priorLocal.job.isCompleted || now - priorLocal.start >= 1900L) {
            if (priorLocal != null && priorLocal.sent && now - priorLocal.start < 2750L) {
                gatewayLoss.record(values, priorLocal.result)
            }
            priorLocal?.job?.cancel()
            local = next.gateway?.let { ip -> launchProbe(now, next.network) { ip } }
        }
        val previous = remote
        if (previous != null && (previous.job.isCompleted || now - previous.start >= 1900L)) {
            previous.job.cancel()
            val ms = previous.result.takeIf { now - previous.start < 2750L }
            order.completed(ms != null, now)
            if (previous.sent && now - previous.start < 2750L) publicLoss.record(values, ms)
            remote = null
        }
        if (remote == null) {
            val host = hosts[order.select(now)]
            remote = launchProbe(now, next.network) { next.network.getByName(host) }
        }
        latest = values
        return latest
    }
}
