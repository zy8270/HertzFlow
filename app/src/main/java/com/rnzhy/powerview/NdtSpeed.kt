package com.rnzhy.powerview

import kotlinx.coroutines.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

private const val LOCATE = "https://locate.measurementlab.net/v2/nearest/ndt/ndt7"
private const val PROTOCOL = "net.measurementlab.ndt.v7"

internal data class NdtSite(val city: String, val download: String, val upload: String)

// Locate 的临时 URL 只驻留内存，不把令牌写入缓存、日志或界面。
internal fun ndtSite(raw: String): NdtSite {
    val results = JSONObject(raw).getJSONArray("results")
    for (i in 0 until results.length()) {
        val entry = results.optJSONObject(i) ?: continue
        val paths = entry.optJSONObject("urls") ?: continue
        fun endpoint(direction: String): String? {
            val path = "/ndt/v7/$direction"
            val url = paths.optString("wss://$path")
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            val host = uri.host ?: return null
            if (uri.scheme != "wss" || uri.path != path || uri.userInfo != null || uri.port !in listOf(-1, 443) ||
                !(host.endsWith(".measurement-lab.org") || host.endsWith(".measurementlab.net") ||
                    host.endsWith(".mlab-oti.measurement-lab.org")) || uri.rawQuery?.contains("access_token=") != true) return null
            return url
        }
        val down = endpoint("download") ?: continue
        val up = endpoint("upload") ?: continue
        return NdtSite(entry.optJSONObject("location")?.optString("city").orEmpty(), down, up)
    }
    throw IOException("没有可用的 NDT7 节点")
}

internal fun ndtUploadMbps(message: JSONObject): Double? {
    val info = message.optJSONObject("AppInfo") ?: return null
    val micros = info.optLong("ElapsedTime")
    val bytes = info.optLong("NumBytes")
    return if (micros > 0 && bytes > 0) bytes * 8.0 / micros else null
}

private data class Sample(val rate: Double, val rtt: Double?)

// 按 NDT7 协议接收二进制下载数据，上传速率只使用服务端实际接收的字节数。
private suspend fun ndtStage(url: String, upload: Boolean, progress: (Double, Double?) -> Unit): Sample =
    coroutineScope {
        val opened = CompletableDeferred<Long>()
        val closed = CompletableDeferred<Unit>()
        val received = AtomicLong()
        val serverRate = AtomicLong()
        val rttUs = AtomicLong()
        val request = Request.Builder().url(url).header("Sec-WebSocket-Protocol", PROTOCOL).build()
        val ws = speedClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (response.header("Sec-WebSocket-Protocol") == PROTOCOL) opened.complete(System.nanoTime())
                else opened.completeExceptionally(IOException("协议不匹配"))
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (!upload) received.addAndGet(bytes.size.toLong())
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > 65536) return
                val packet = runCatching { JSONObject(text) }.getOrNull() ?: return
                val latency = packet.optJSONObject("TCPInfo")?.optLong("MinRTT") ?: 0
                if (latency > 0) rttUs.set(latency)
                if (upload) ndtUploadMbps(packet)?.let { serverRate.set(it.toBits()) }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (code == 1000 || code == 1001) closed.complete(Unit)
                else closed.completeExceptionally(IOException("NDT7 会话中断"))
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val error = IOException("NDT7 连接失败")
                opened.completeExceptionally(error)
                closed.completeExceptionally(error)
            }
        })
        try {
            val start = withTimeoutOrNull(8000) { opened.await() } ?: throw IOException("连接超时")
            val writer = if (upload) launch(Dispatchers.IO) {
                var chunk = Random.nextBytes(8192).toByteString()
                var sent = 0L
                while (isActive && !closed.isCompleted && System.nanoTime() - start < 10_000_000_000L) {
                    if (ws.queueSize() > chunk.size * 8L) {
                        delay(2)
                    } else {
                        if (!ws.send(chunk)) break
                        sent += chunk.size
                        if (chunk.size < 131072 && sent > chunk.size * 32L)
                            chunk = Random.nextBytes(chunk.size * 2).toByteString()
                    }
                }
            } else null
            try {
                var sample: Sample
                do {
                    val done = withTimeoutOrNull(120) { closed.await() } != null
                    val elapsed = (System.nanoTime() - start).coerceAtLeast(1L)
                    val rate = if (upload) Double.fromBits(serverRate.get()) else received.get() * 8000.0 / elapsed
                    sample = Sample(rate, rttUs.get().takeIf { it > 0 }?.div(1000.0))
                    progress(rate, sample.rtt)
                    if (done) break
                } while (elapsed < 13_000_000_000L)
                if (sample.rate <= 0) throw IOException("没有收到有效样本")
                sample
            } finally {
                writer?.cancelAndJoin()
            }
        } finally {
            ws.cancel()
        }
    }

internal suspend fun ndtSpeedTest(display: (SpeedReading) -> Unit) {
    display(SpeedReading("选择节点", server = "M-Lab NDT7"))
    val site = ndtSite(speedJson(LOCATE))
    val name = listOf("M-Lab", site.city).filter { it.isNotBlank() }.joinToString(" · ")
    val reading = SpeedReading("下载", server = name)
    display(reading)
    val down = ndtStage(site.download, false) { rate, latency ->
        display(reading.copy(rate = rate.toFloat(), latency = latency))
    }
    val sending = reading.copy(phase = "上传", latency = down.rtt, download = down.rate)
    display(sending)
    val up = ndtStage(site.upload, true) { rate, latency ->
        display(sending.copy(rate = rate.toFloat(), latency = down.rtt ?: latency))
    }
    display(sending.copy(phase = "测速完成", rate = up.rate.toFloat(), upload = up.rate, latency = down.rtt ?: up.rtt))
}
