package com.rnzhy.powerview

import kotlinx.coroutines.*
import java.io.IOException
import java.net.*
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import org.json.JSONObject
import kotlin.system.measureNanoTime

internal fun echo(ip: InetAddress, ttl: Int): String {
    val cmd = if (ip is Inet6Address) "/system/bin/ping6" else "/system/bin/ping"
    val p = ProcessBuilder(cmd, "-n", "-c", "1", "-W", "1", "-w", "2", "-t", ttl.toString(), ip.hostAddress!!)
        .redirectErrorStream(true).start()
    return try { p.inputStream.bufferedReader().use { it.readText() } } finally { p.destroy() }
}

internal fun echoMs(output: String) = Regex("""time[=<]\s*([\d.]+)\s*ms""").find(output)?.groupValues?.get(1)?.toDoubleOrNull()
internal fun hopAddress(output: String) =
    Regex("""(?i)\bfrom\s+(\d{1,3}(?:\.\d{1,3}){3})\b""").find(output)?.groupValues?.get(1)

internal fun localHop(ip: String): Boolean {
    val (a,b,c) = ip.split('.').map { it.toInt() }
    return a in listOf(0,10,127) || a >= 224 || (a == 100 && b in 64..127) ||
        (a == 169 && b == 254) || (a == 172 && b in 16..31) ||
        (a == 192 && (b == 168 || b == 0)) || (a == 198 && (b in 18..19 || b == 51 && c == 100)) ||
        (a == 203 && b == 0 && c == 113)
}

private fun connection(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
    connectTimeout = 4500
    readTimeout = 6000
    useCaches = false
    instanceFollowRedirects = false
}

internal fun locationOf(ip: String): String {
    if (localHop(ip)) return "内网或保留地址"
    return runCatching {
        val con = connection("https://ipwho.is/$ip?lang=zh-CN")
        try {
            val data = JSONObject(con.inputStream.bufferedReader().use { it.readText() })
            listOf("country","region","city").map { data.optString(it) }.distinct()
                .filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "未知位置" }
        } finally { con.disconnect() }
    }.getOrDefault("位置查询失败")
}

internal data class RouteHop(val ttl: Int, val address: String, val elapsed: String, val place: String? = null)

internal suspend fun traceRoute(
    host: String, hops: MutableList<RouteHop>, locate: suspend (String) -> String,
): Boolean = coroutineScope {
    val target = withContext(Dispatchers.IO) {
        InetAddress.getAllByName(host).filterIsInstance<Inet4Address>().firstOrNull() ?: throw UnknownHostException()
    }
    var reached = false
    for (ttl in 1..30) {
        val out = withContext(Dispatchers.IO) { echo(target, ttl) }
        val ip = hopAddress(out)
        if (ip == null) {
            if (!out.contains("packet loss")) error("ping unavailable")
            hops.add(RouteHop(ttl, "*", "超时", "位置未知"))
            continue
        }
        val time = echoMs(out)
        val hop = RouteHop(ttl, ip, time?.let { "$it ms" } ?: "—")
        val index = hops.size
        hops.add(hop)
        launch { hops[index] = hop.copy(place = locate(ip)) }
        if (ip == target.hostAddress && time != null) {
            reached = true
            break
        }
    }
    reached
}

internal const val UPLOAD_SAMPLE_BYTES = 128_000

// 先用小包计时，慢速链路只用首包；第二次采样控制在约 1.5 秒，合计不超过 2 MB。
internal fun extraUploadBytes(firstMs: Double): Int {
    if (!firstMs.isFinite() || firstMs <= 0 || firstMs >= 1000.0) return 0
    return (UPLOAD_SAMPLE_BYTES * 1500.0 / firstMs).toInt().coerceIn(256_000, 2_000_000 - UPLOAD_SAMPLE_BYTES)
}

internal suspend fun measureSpeed(display: (SpeedReading) -> Unit) {
    var reading = SpeedReading("延迟检测")
    suspend fun transfer(size: Int, upload: Boolean = false): Double = withContext(Dispatchers.IO) {
        val path = if (upload) "__up" else "__down?bytes=$size"
        val con = connection("https://speed.cloudflare.com/$path")
        con.setRequestProperty("Accept-Encoding", "identity")
        val buffer = ByteArray(32768)
        val start = System.nanoTime()
        var last = start
        suspend fun progress(bytes: Int) {
            ensureActive()
            val now = System.nanoTime()
            if (size > 1 && now - last >= 100_000_000L) {
                last = now
                val rate = bytes * 8000f / (now - start)
                withContext(Dispatchers.Main) { display(reading.copy(rate = rate)) }
            }
        }
        try {
            if (upload) {
                con.doOutput = true
                con.setFixedLengthStreamingMode(size)
                con.outputStream.use { out ->
                    var sent = 0
                    while (sent < size) {
                        val n = minOf(size - sent, buffer.size)
                        out.write(buffer, 0, n)
                        sent += n
                        progress(sent)
                    }
                }
            }
            check(con.responseCode in 200..299)
            con.inputStream.use { stream ->
                var bytes = 0
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    bytes += n
                    check(bytes <= size + 65536)
                    if (!upload) progress(bytes)
                }
                if (!upload) check(bytes == size)
            }
            (System.nanoTime() - start) / 1e6
        } finally { con.disconnect() }
    }
    display(reading)
    transfer(1)
    reading = reading.copy(phase = "下载", latency = List(3) { transfer(1) }.sorted()[1])
    display(reading)
    val download = 80_000.0 / transfer(10_000_000)
    reading = reading.copy(download = download, rate = download.toFloat())
    display(reading)
    delay(500)
    reading = reading.copy(phase = "上传", rate = 0f)
    display(reading)
    val firstMs = transfer(UPLOAD_SAMPLE_BYTES, true)
    val firstRate = UPLOAD_SAMPLE_BYTES * .008 / firstMs
    val extra = extraUploadBytes(firstMs)
    val secondRate = if (extra == 0) null else try {
        display(reading.copy(rate = firstRate.toFloat()))
        extra * .008 / transfer(extra, true)
    } catch (_: java.io.IOException) {
        currentCoroutineContext().ensureActive()
        null
    }
    val upload = secondRate ?: firstRate
    display(reading.copy(phase = if (secondRate == null) "上传估算" else "上传", upload = upload, rate = upload.toFloat()))
}

internal enum class ProbeState { OPEN, CLOSED, TIMEOUT, UNREACH, DNSFAIL }

internal data class PortProbe(val port: Int, val state: ProbeState, val ms: Double? = null) {
    val open get() = state == ProbeState.OPEN
}

internal data class ScanRow(val host: String, val port: Int, val state: ProbeState,
                            val ms: Double? = null, val udp: Boolean = false) {
    val open get() = state == ProbeState.OPEN
    val label get() = if (port > 0) "$host:$port" else host
}

internal fun ScanRow.statusText(): String = when (state) {
    ProbeState.OPEN -> (if (udp) "收到回复" else "已连接") + (ms?.let { " · %.1f ms".format(it) } ?: "")
    ProbeState.CLOSED -> if (udp) "端口不可达" else "拒绝连接"
    ProbeState.TIMEOUT -> if (udp) "无回复，无法判断" else "超时，无回复"
    ProbeState.UNREACH -> "主机不可达"
    ProbeState.DNSFAIL -> "地址解析失败"
}

// 留空扫描 1–65535 全部端口；非空输入只接受一个合法端口号。返回 null 表示输入无效。
internal fun servicePortRange(input: String): IntRange? {
    val value = input.trim()
    if (value.isEmpty()) return 1..65535
    val port = value.toIntOrNull()
    return if (port != null && port in 1..65535 && value.all { it in '0'..'9' }) port..port else null
}

// 内网目标用短超时加速网段与全端口扫描；公网保留完整等待。
internal fun probeTimeoutMs(address: InetAddress): Long =
    if (address.hostAddress?.let(::localHop) == true) 1000L else 3000L

internal fun checkService(host: String, port: Int, udp: Boolean, timeoutMs: Int = 3000): Double {
    require(port in 1..65535)
    val destination = InetSocketAddress(InetAddress.getByName(host), port)
    val elapsed = measureNanoTime {
        if (udp) {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.connect(destination)
                socket.send(DatagramPacket(byteArrayOf(0), 1, destination))
                socket.receive(DatagramPacket(ByteArray(1), 1))
            }
        } else {
            Socket().use { it.connect(destination, timeoutMs) }
        }
    }
    return elapsed / 1e6
}

// 每个服务单独处理网络错误，某一个拒绝连接时仍保留另一个的结果。
internal fun checkPort(host: String, port: Int, udp: Boolean, timeoutMs: Int = 3000): PortProbe = try {
    PortProbe(port, ProbeState.OPEN, checkService(host, port, udp, timeoutMs))
} catch (_: PortUnreachableException) {
    PortProbe(port, ProbeState.CLOSED)
} catch (_: NoRouteToHostException) {
    PortProbe(port, ProbeState.UNREACH)
} catch (_: ConnectException) {
    PortProbe(port, ProbeState.CLOSED)
} catch (_: SocketTimeoutException) {
    PortProbe(port, ProbeState.TIMEOUT)
} catch (_: UnknownHostException) {
    PortProbe(port, ProbeState.DNSFAIL)
} catch (_: IOException) {
    PortProbe(port, ProbeState.UNREACH)
}

// NIO 非阻塞连接扫描：单线程挂起数百连接，支撑网段与全端口扫描。
// detail 为 false 时只收集开放端口；onOpen 在扫描过程中逐个回调。
internal suspend fun scanTcpPorts(
    address: InetAddress, ports: List<Int>, timeoutMs: Long, parallel: Int = 512,
    detail: Boolean = false, onOpen: (PortProbe) -> Unit = {}, onProgress: (Int) -> Unit = {},
): List<PortProbe> = withContext(Dispatchers.IO) {
    val results = mutableListOf<PortProbe>()
    val pending = HashMap<SocketChannel, Pair<Int, Long>>()
    val selector = Selector.open()
    var cursor = 0
    var completed = 0
    var lastProgress = 0L
    fun record(probe: PortProbe) {
        completed++
        if (probe.open) {
            results.add(probe)
            onOpen(probe)
        } else if (detail) results.add(probe)
    }
    fun drop(channel: SocketChannel) {
        pending.remove(channel)
        runCatching { channel.keyFor(selector)?.cancel() }
        runCatching { channel.close() }
    }
    try {
        while (true) {
            while (pending.size < parallel && cursor < ports.size) {
                val port = ports[cursor++]
                val channel = SocketChannel.open().apply { configureBlocking(false) }
                val start = System.nanoTime()
                try {
                    if (channel.connect(InetSocketAddress(address, port))) {
                        drop(channel)
                        record(PortProbe(port, ProbeState.OPEN, (System.nanoTime() - start) / 1e6))
                        continue
                    }
                } catch (_: IOException) {
                    drop(channel)
                    record(PortProbe(port, ProbeState.CLOSED))
                    continue
                }
                pending[channel] = port to start
                channel.register(selector, SelectionKey.OP_CONNECT)
            }
            if (pending.isEmpty()) break
            ensureActive()
            val earliest = pending.values.minOf { it.second + timeoutMs * 1_000_000 }
            selector.select(((earliest - System.nanoTime()) / 1_000_000).coerceIn(1, 100))
            val keys = selector.selectedKeys().iterator()
            while (keys.hasNext()) {
                val key = keys.next()
                keys.remove()
                val channel = key.channel() as SocketChannel
                val slot = pending[channel] ?: continue
                val ms = (System.nanoTime() - slot.second) / 1e6
                try {
                    if (!channel.finishConnect()) continue
                    drop(channel)
                    record(PortProbe(slot.first, ProbeState.OPEN, ms))
                } catch (_: IOException) {
                    drop(channel)
                    record(PortProbe(slot.first, ProbeState.CLOSED))
                }
            }
            val expired = pending.entries.toList()
                .filter { it.value.second < System.nanoTime() - timeoutMs * 1_000_000 }
            for ((channel, slot) in expired) {
                drop(channel)
                record(PortProbe(slot.first, ProbeState.TIMEOUT))
            }
            val now = System.nanoTime()
            if (now - lastProgress >= 150_000_000L) {
                lastProgress = now
                onProgress(completed)
            }
        }
        if (completed > 0) onProgress(completed)
        results
    } finally {
        pending.keys.forEach { runCatching { it.close() } }
        runCatching { selector.close() }
    }
}
