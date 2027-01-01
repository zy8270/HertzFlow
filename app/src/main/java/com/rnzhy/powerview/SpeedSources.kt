package com.rnzhy.powerview

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import org.json.JSONArray
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal const val SPEED_AUTO = "auto"
internal const val SPEED_CF = "cloudflare"
internal const val SPEED_MLAB = "ndt7"
private const val DIRECTORY = "https://librespeed.org/backend-servers/servers.php"
private const val MIB = 1_048_576

internal data class SpeedNode(
    val id: String, val name: String, val ping: String, val down: String, val up: String,
)

private const val CF_BASE = "https://speed.cloudflare.com/"
internal val cloudflare = SpeedNode(SPEED_CF, "Cloudflare", CF_BASE + "__down?bytes=1",
    CF_BASE + "__down", CF_BASE + "__up")

// 目录只接收同站 HTTPS 路径。连接时再检查实际解析的地址，不允许跳转到内网。
internal fun parseLibreServers(json: String): List<SpeedNode> {
    val array = JSONArray(json)
    return (0 until minOf(array.length(), 128)).mapNotNull { index ->
        val entry = array.optJSONObject(index) ?: return@mapNotNull null
        val base = (entry.optString("server").trimEnd('/') + "/").toHttpUrlOrNull() ?: return@mapNotNull null
        val name = entry.optString("name").trim()
        val id = entry.optInt("id", -1)
        if (!base.isHttps || base.port != 443 || base.username.isNotEmpty() || base.password.isNotEmpty() ||
            base.query != null || base.fragment != null || id < 0 || name.isBlank() || name.length > 110 ||
            name.any { it.isISOControl() } || !base.host.contains('.') || base.host.endsWith(".local") ||
            base.host.all { it.isDigit() || it == '.' }) return@mapNotNull null
        fun url(key: String): String? {
            val path = entry.optString(key)
            if (path.isEmpty() || path.startsWith('/') || ".." in path ||
                path.any { !it.isLetterOrDigit() && it !in "/._-" }) return null
            return base.newBuilder().addPathSegments(path).build().toString()
        }
        SpeedNode("libre:$id", name, url("pingURL") ?: return@mapNotNull null,
            url("dlURL") ?: return@mapNotNull null, url("ulURL") ?: return@mapNotNull null)
    }.distinctBy { it.id }.distinctBy { it.down }
}

internal val speedClient by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS).callTimeout(22, TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).filterNot { ip ->
                ip.isSiteLocalAddress || ip.isLinkLocalAddress || ip.isLoopbackAddress ||
                    ip.isMulticastAddress || ip.isAnyLocalAddress ||
                    (ip.address.size == 16 && (ip.address[0].toInt() and 0xfe) == 0xfc)
            }.ifEmpty { throw UnknownHostException("没有可用公网地址") }
        }).build()
}

private suspend fun <T> speedRequest(request: Request, timeoutMs: Long, read: (Response) -> T): T =
    suspendCancellableCoroutine { cont ->
        val call = speedClient.newCall(request)
        call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWith(Result.failure(e))
            override fun onResponse(call: Call, response: Response) {
                cont.resumeWith(runCatching {
                    response.use {
                        if (!it.isSuccessful)
                            throw IOException("节点未返回测速数据")
                        read(it)
                    }
                })
            }
        })
    }

internal suspend fun speedJson(url: String): String =
    speedRequest(Request.Builder().url(url).build(), 5500) { response ->
        val source = response.body!!.source()
        if (source.request(256 * 1024L)) throw IOException("目录过大")
        source.readUtf8()
    }

// 随包目录取自 LibreSpeed 公开列表。刷新失败保留上一份有效目录。
internal class SpeedDirectory(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("speed_servers", 0)
    fun cached(): List<SpeedNode> {
        val cached = prefs.getString("json", null)
        if (cached != null) runCatching { parseLibreServers(cached) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        return app.assets.open("librespeed-servers.json").bufferedReader().use { parseLibreServers(it.readText()) }
    }
    suspend fun refresh(): List<SpeedNode> {
        val raw = speedJson(DIRECTORY)
        val nodes = parseLibreServers(raw)
        if (nodes.isEmpty()) throw IOException("目录为空")
        prefs.edit().putString("json", raw).putLong("updated", System.currentTimeMillis()).apply()
        return nodes
    }
    fun expired() = System.currentTimeMillis() - prefs.getLong("updated", 0) !in 0L..86_400_000L
}

private suspend fun SpeedNode.transfer(
    size: Int, upload: Boolean = false, timeout: Long = 20_000, progress: (Float) -> Unit = {},
): Double {
    val pingOnly = size == 0
    val url = when {
        upload -> up
        pingOnly -> ping
        id == SPEED_CF -> "$down?bytes=$size"
        else -> "$down?ckSize=${size / MIB}"
    }
    val request = Request.Builder().url(url + (if ('?' in url) "&" else "?") + "r=" + System.nanoTime())
        .header("Cache-Control", "no-cache").header("Accept-Encoding", "identity")
    val buffer = ByteArray(32 * 1024)
    val start = System.nanoTime()
    var last = start
    fun tick(bytes: Int) {
        val now = System.nanoTime()
        if (now - last >= 100_000_000L) {
            progress(bytes * 8000f / (now - start))
            last = now
        }
    }
    if (upload) request.post(object : RequestBody() {
        override fun contentType() = "application/octet-stream".toMediaType()
        override fun contentLength() = size.toLong()
        override fun writeTo(sink: BufferedSink) {
            var sent = 0
            while (sent < size) {
                val slice = minOf(buffer.size, size - sent)
                sink.write(buffer, 0, slice)
                sent += slice
                tick(sent)
            }
        }
    })
    return speedRequest(request.build(), timeout) { response ->
        val body = response.body!!
        // LibreSpeed 的 empty.php 可能携带默认 HTML 类型，但响应体为空。
        if (response.header("Content-Type").orEmpty().contains("text/html", true) &&
            !body.source().exhausted()) throw IOException("节点返回网页")
        val stream = body.byteStream()
        var total = 0
        val maxBytes = if (upload || pingOnly) 65536 else size
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("节点响应不符")
            if (!upload && !pingOnly) tick(total)
        }
        if (!upload && !pingOnly && total != size) throw IOException("下载样本不完整")
        (System.nanoTime() - start) / 1e6
    }
}

private suspend fun <T> trySpeed(block: suspend () -> T): T? = try {
    block()
} catch (e: IOException) {
    currentCoroutineContext().ensureActive()
    null
}

// 连通性初选只请求小响应。候选依次试下相同的 1 MiB，避免并发抢占带宽。
internal suspend fun rankSpeedNodes(nodes: List<SpeedNode>, update: (SpeedReading) -> Unit): List<SpeedNode> =
    coroutineScope {
        val slots = Semaphore(6)
        val candidates = (listOf(cloudflare) + nodes).distinctBy { it.id }
        val reachable = candidates.map { node ->
            async {
                slots.withPermit {
                    trySpeed { node to node.transfer(0, timeout = 2400) }
                }
            }
        }.awaitAll().filterNotNull().sortedBy { it.second }.map { it.first }
        if (reachable.isEmpty()) throw IOException("没有可用节点")
        if (reachable.size == 1) return@coroutineScope reachable
        val finalists = reachable.take(3)
        val scores = finalists.mapNotNull { node ->
            update(SpeedReading("节点比速", server = node.name))
            trySpeed { node to node.transfer(MIB, timeout = 3500) }
        }
        (scores.sortedBy { it.second }.map { it.first } + reachable).distinctBy { it.id }
    }

internal suspend fun httpSpeedTest(node: SpeedNode, display: (SpeedReading) -> Unit) {
    var reading = SpeedReading("延迟检测", server = node.name)
    display(reading)
    node.transfer(0, timeout = 4500)
    val latency = List(3) { node.transfer(0, timeout = 4500) }.sorted()[1]
    reading = reading.copy(phase = "下载", latency = latency)
    display(reading)
    val size = 10 * MIB
    val down = size * .008 / node.transfer(size) { display(reading.copy(rate = it)) }
    reading = reading.copy(download = down, rate = down.toFloat())
    display(reading)
    delay(350)
    reading = reading.copy(phase = "上传", rate = 0f)
    display(reading)
    suspend fun upload(bytes: Int) = node.transfer(bytes, upload = true) { display(reading.copy(rate = it)) }
    val first = trySpeed { upload(UPLOAD_SAMPLE_BYTES) }
    if (first == null) {
        display(reading.copy(phase = "下载完成", note = "上传失败，已保留下载结果"))
        return
    }
    val extra = extraUploadBytes(first)
    val second = if (extra == 0) null else trySpeed { extra * .008 / upload(extra) }
    val up = second ?: (UPLOAD_SAMPLE_BYTES * .008 / first)
    display(reading.copy(phase = if (second == null) "上传估算" else "测速完成", upload = up, rate = up.toFloat(),
        note = if (second == null) "上传按 128 KB 样本估算" else null))
}
