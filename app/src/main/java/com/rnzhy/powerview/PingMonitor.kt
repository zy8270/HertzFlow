package com.rnzhy.powerview

import android.os.SystemClock
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.*
import java.text.SimpleDateFormat
import java.util.*

// 批量网段扫描时限制并发进程数，避免一次拉起几百个 ping。
private val probeSlots = Semaphore(24)

internal data class Reply(val ip: String = "—", val from: String = "—", val ms: Double? = null,
                          val ttl: String = "—", val status: String = "等待")

internal fun parseReply(ip: String, output: String): Reply {
    val ms = echoMs(output)
    val from = Regex("""(?i)\bfrom\s+([a-f0-9.:]+)""").find(output)?.groupValues?.get(1)?.removeSuffix(":")
    val ttl = Regex("""(?i)\b(?:ttl|hlim)=(\d+)""").find(output)?.groupValues?.get(1)
    return Reply(ip, from ?: "—", ms, ttl ?: "—", when {
        ms != null -> "成功"
        "unreachable" in output.lowercase() -> "不可达"
        "packet loss" in output -> "超时"
        else -> "探测失败"
    })
}

private fun probe(host: String): Reply = try {
    val ip = InetAddress.getByName(host)
    val address = ip.hostAddress ?: "—"
    // Android 9 上的系统 ping6 可能在应用进程内退出；直接复用网关的 ICMP 测量。
    if (ip is Inet6Address && android.os.Build.VERSION.SDK_INT <= 28) {
        val ms = measureIcmpEcho(ip)
        if (ms == null) Reply(address, status = "无回复")
        else Reply(address, address, ms, status = "成功")
    } else parseReply(address, echo(ip, 64))
} catch (_: UnknownHostException) { Reply(status = "解析失败") }
  catch (_: Exception) { Reply(status = "探测失败") }

internal data class PingRow(
    val host: String, val last: Reply = Reply(), val sent: Long = 0, val success: Long = 0,
    val totalMs: Double = 0.0, val streak: Long = 0, val worst: Long = 0,
    val failedSince: Long? = null, val maxDown: Long = 0, val clock: String = "—",
) {
    val failed get() = sent - success
    val loss get() = 100.0 * failed / sent.coerceAtLeast(1)
    fun next(reply: Reply, now: Long, time: String): PingRow {
        val ok = reply.ms != null
        val run = if (ok) 0L else streak + 1
        return copy(last = reply, sent = sent + 1, success = success + if (ok) 1 else 0,
            totalMs = totalMs + (reply.ms ?: 0.0), streak = run, worst = maxOf(run, worst),
            failedSince = if (ok) null else failedSince ?: now,
            maxDown = maxOf(maxDown, now - (failedSince ?: now)), clock = time)
    }

    fun cells() = listOf(host, if (sent == 0L) "○" else "●", last.ip, last.from,
        success.toString(), failed.toString(), "%.1f s".format(maxDown / 1000.0),
        streak.toString(), worst.toString(), "%.2f".format(loss), sent.toString(), last.status,
        clock, last.ms?.let { "%.2f".format(it) } ?: "—", last.ttl,
        if (success == 0L) "—" else "%.2f".format(totalMs / success))
}

private val headers = listOf("主机名","状态","IP 地址","响应 IP 地址","成功次数","失败次数",
    "最大连续失败时间","连续失败次数","最大连续失败次数","失败率 %","总发送数","最后 Ping 状态",
    "最后 Ping 时刻","最后 Ping ms","最后 TTL","平均 Ping ms")
// 以原有字段名读写显隐和排序设置；窄屏表头用短名称。
private val pingOrder = listOf(0, 1, 13, 15, 9, 4, 5, 10, 7, 8, 6, 11, 12, 14, 2, 3)
private val captions = headers.toMutableList().apply {
    this[13] = "最新 ms"
    this[15] = "平均 ms"
    this[9] = "丢包 %"
    this[10] = "已发送"
}
private val widths = listOf(106, 36, 126, 126, 72, 72, 120, 96, 120, 58, 70, 104, 100, 62, 76, 62)

@Composable
internal fun PingMonitor() {
    var filter by remember { mutableStateOf(false) }
    val rows = remember { mutableStateListOf<PingRow>() }
    val visibility = rememberListVisibility("ping_monitor")
    val fields = pingOrder.map { headers[it] }
    val indices = visibility.indices(fields).map { pingOrder[it] }
    val horizontal = rememberScrollState()
    val hosts = rows.map { it.host }
    LaunchedEffect(hosts) {
        val clock = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
        hosts.forEachIndexed { index, host ->
            launch {
                while (isActive) {
                    val start = SystemClock.elapsedRealtime()
                    val result = withContext(Dispatchers.IO) { probeSlots.withPermit { probe(host) } }
                    if (rows.getOrNull(index)?.host != host) break
                    val now = SystemClock.elapsedRealtime()
                    rows[index] = rows[index].next(result, now, clock.format(Date()))
                    delay((1000 - (now - start)).coerceAtLeast(100))
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        HostAddressBar(HostTool.PING, onApply = { targets ->
            val old = rows.associateBy { it.host }
            rows.clear()
            rows.addAll(targets.map { old[it] ?: PingRow(it) })
        })
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val sizes = widths.toMutableList()
        sizes[0] = maxOf(widths[0], (hosts.maxOfOrNull { it.length } ?: 0) * 8 + 12)
        sizes[2] = maxOf(126, (rows.maxOfOrNull { it.last.ip.length } ?: 0) * 8 + 12)
        sizes[3] = maxOf(126, (rows.maxOfOrNull { it.last.from.length } ?: 0) * 8 + 12)
        val cellWidths = sizes.map { (it * scale).dp }
        val visible = rows.filter { !filter || it.failed > 0 }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().excludePanelSwipe()) {
            // 超长域名跟随表格滚动，以免遮住其它列。
            val pin = indices.size > 1 && indices.first() == 0 && cellWidths[0] <= maxWidth * .42f
            Column(Modifier.fillMaxSize()) {
                PingCells(captions, indices, cellWidths, horizontal, pin, null)
                if (rows.isNotEmpty() && visible.isEmpty()) {
                    Text("当前没有丢包记录", Modifier.padding(10.dp), fontSize = 12.sp, color = C.TextDim)
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(visible, key = { it.host }) { row ->
                        PingCells(remember(row) { row.cells() }, indices, cellWidths, horizontal, pin, row)
                    }
                }
                Spacer(Modifier.fillMaxWidth().height(2.dp).drawBehind {
                    val range = horizontal.maxValue
                    drawRect(C.Border)
                    if (range > 0) {
                        val width = size.width * horizontal.viewportSize / (horizontal.viewportSize + range.toFloat())
                        drawRect(C.PowerLine.copy(alpha = .7f),
                            topLeft = Offset((size.width - width) * horizontal.value / range, 0f),
                            size = Size(width, size.height))
                    }
                })
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            visibility.Button(fields.associateWith { it })
            val replied = rows.count { it.last.ms != null }
            Text("回复 " + replied + "/" + rows.size, color = if (replied > 0) C.Charging else C.TextDim, fontSize = 12.sp)
            val lost = rows.count { it.streak > 0 }
            if (lost > 0) Text("未回复 $lost", color = C.PowerLineDischargeBright, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            ToolAction("仅丢包", active = filter) { filter = !filter }
        }
    }
}

@Composable
private fun PingCells(
    cells: List<String>, indices: List<Int>, widths: List<androidx.compose.ui.unit.Dp>,
    scroll: ScrollState, pin: Boolean, row: PingRow?,
) {
    @Composable fun Cell(index: Int) {
        val color = when {
            row == null -> C.PowerLine
            index == 1 && row.sent == 0L -> C.TextDim
            index == 1 -> if (row.last.ms != null) Color(0xFF36D39B) else C.PowerLineDischargeBright
            index == 9 && row.failed > 0 -> C.PowerLineDischargeBright
            else -> C.Text
        }
        Text(cells[index], Modifier.width(widths[index]).padding(horizontal = 4.dp, vertical = 4.dp),
            color = color, maxLines = 1, softWrap = false, fontSize = 12.sp, lineHeight = 16.sp,
            fontWeight = if (row == null) FontWeight.Medium else FontWeight.Normal,
            textAlign = when (index) {
                1 -> TextAlign.Center
                0, 2, 3, 11 -> TextAlign.Start
                else -> TextAlign.End
            })
    }
    Row(Modifier.fillMaxWidth().background(if (row == null) C.PanelAlt else C.Background)) {
        if (pin) Cell(0)
        Row(Modifier.weight(1f).horizontalScroll(scroll)) {
            indices.forEach { if (!pin || it != 0) Cell(it) }
        }
    }
    HorizontalDivider(thickness = .5.dp, color = C.Border)
}
