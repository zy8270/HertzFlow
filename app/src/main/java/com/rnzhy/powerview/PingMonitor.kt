package com.rnzhy.powerview

import android.os.SystemClock
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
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
    @Transient val lastFailureAt: Long? = null, val maxDown: Long = 0, val clock: String = "—",
    val downMs: Long = 0,
) {
    val failed get() = sent - success
    val displayIp get() = last.ip.takeUnless { it == "—" } ?: host
    val loss get() = 100.0 * failed / sent.coerceAtLeast(1)
    fun next(reply: Reply, now: Long, time: String): PingRow {
        val ok = reply.ms != null
        val run = if (ok) 0L else streak + 1
        // 暂停和进程退出期间没有采样，不能算作网络连续故障时间。
        val elapsed = downMs + (now - (lastFailureAt ?: now)).coerceAtLeast(0L)
        return copy(last = reply, sent = sent + 1, success = success + if (ok) 1 else 0,
            totalMs = totalMs + (reply.ms ?: 0.0), streak = run, worst = maxOf(run, worst),
            lastFailureAt = if (ok) null else now, downMs = if (ok) 0 else elapsed,
            maxDown = maxOf(maxDown, elapsed), clock = time)
    }

    fun cells() = listOf(
        displayIp,
        last.ms?.let { "%.2f".format(it) } ?: "—",
        if (success == 0L) "—" else "%.2f".format(totalMs / success),
        "%.2f".format(loss), success.toString(), failed.toString(), sent.toString(),
        streak.toString(), worst.toString(), "%.1f s".format(maxDown / 1000.0),
        last.status, clock, last.ttl, host, last.from,
    )
}

// 字段仍用原名称匹配用户的列顺序与显隐设置。状态点是 IP 单元格的一部分。
private enum class PingField(val label: String, val width: Int, val caption: String = label) {
    IP("IP 地址", 118), LAST("最后 Ping ms", 58, "最新 ms"), AVG("平均 Ping ms", 58, "平均 ms"),
    LOSS("失败率 %", 54, "丢包 %"), SUCCESS("成功次数", 48, "成功"), FAILED("失败次数", 48, "失败"),
    SENT("总发送数", 70, "已发送"), STREAK("连续失败次数", 96), WORST("最大连续失败次数", 120),
    DOWNTIME("最大连续失败时间", 120), DETAIL("最后 Ping 状态", 104),
    TIME("最后 Ping 时刻", 100), TTL("最后 TTL", 76), HOST("主机名", 106), FROM("响应 IP 地址", 126),
}

private val fields = PingField.entries.map { it.label }
private val captions = PingField.entries.map { it.caption }
internal data class PingPage(
    val draft: String = "", val filter: Boolean = false, val rows: List<PingRow> = emptyList(),
    val reachableFirst: Boolean = false,
    @Transient val running: Boolean = false,
)
private val pingCache = ToolCache("ping", PingPage())

// 只对显示顺序排序。采样结果始终按原始目标下标写回，不受筛选和换序影响。
internal fun pingDisplayRows(rows: List<PingRow>, filter: Boolean, reachableFirst: Boolean): List<PingRow> {
    val visible = if (filter) rows.filter { it.failed > 0 } else rows
    if (!reachableFirst) return visible
    val addresses = visible.associate { row ->
        row.host to (ipv4ToInt(row.displayIp)?.toUInt()?.toLong() ?: Long.MAX_VALUE)
    }
    return visible.sortedWith(compareBy<PingRow> { it.last.ms == null }
        .thenBy { addresses[it.host] }.thenBy { it.displayIp })
}

@Composable
internal fun PingMonitor() {
    val saved = pingCache.restore() ?: return
    val context = LocalContext.current
    var draft by remember { mutableStateOf(saved.draft) }
    var filter by remember { mutableStateOf(saved.filter) }
    var reachableFirst by remember { mutableStateOf(saved.reachableFirst) }
    val rows = remember { saved.rows.map { it.copy(lastFailureAt = null) }.toMutableStateList() }
    // 每次应用都创建新一轮，即使地址完全相同也取消旧协程并立即重发。
    var round by remember { mutableStateOf(if (saved.running) Any() else null) }
    fun snapshot() = PingPage(draft, filter, rows.toList(), reachableFirst, round != null)
    pingCache.Track { snapshot() }
    val visibility = rememberListVisibility("ping_monitor")
    val indices = visibility.indices(fields)
    val horizontal = rememberScrollState()
    val vertical = rememberLazyListState()
    val active = round
    LaunchedEffect(active) {
        if (active == null) return@LaunchedEffect
        val hosts = rows.map { it.host }
        val clock = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
        hosts.forEachIndexed { index, host ->
            launch {
                while (isActive && active === round) {
                    val start = SystemClock.elapsedRealtime()
                    val result = withContext(Dispatchers.IO) { probeSlots.withPermit { probe(host) } }
                    if (active !== round) break
                    val now = SystemClock.elapsedRealtime()
                    rows[index] = rows[index].next(result, now, clock.format(Date()))
                    delay((1000 - (now - start)).coerceAtLeast(100))
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        HostAddressBar(draft, { draft = it }, HostTool.PING, onApply = { targets ->
            round = Any()
            rows.clear()
            rows.addAll(targets.map { PingRow(it) })
            vertical.requestScrollToItem(0)
            pingCache.save(context, snapshot())
        })
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val cellWidths = PingField.entries.map { field ->
            val size = when (field) {
                PingField.IP -> (rows.maxOfOrNull { it.last.ip.length } ?: 0) * 7 + 21
                PingField.HOST -> (rows.maxOfOrNull { it.host.length } ?: 0) * 8 + 12
                PingField.FROM -> (rows.maxOfOrNull { it.last.from.length } ?: 0) * 8 + 12
                else -> 0
            }
            (maxOf(field.width, size) * scale).dp
        }
        val visible = pingDisplayRows(rows.toList(), filter, reachableFirst)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().excludePanelSwipe()) {
            // 超长域名跟随表格滚动，以免遮住其它列。
            val pin = indices.size > 1 && indices.first() == PingField.IP.ordinal && cellWidths[PingField.IP.ordinal] <= maxWidth * .42f
            Column(Modifier.fillMaxSize()) {
                PingCells(captions, indices, cellWidths, horizontal, pin, null, reachableFirst) {
                    reachableFirst = !reachableFirst
                    vertical.requestScrollToItem(0)
                    pingCache.save(context, snapshot())
                }
                if (rows.isNotEmpty() && visible.isEmpty()) {
                    Text("当前没有丢包记录", Modifier.padding(10.dp), fontSize = 12.sp, color = C.TextDim)
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = vertical) {
                    items(visible) { row ->
                        PingCells(remember(row) { row.cells() }, indices, cellWidths, horizontal, pin, row)
                    }
                }
                TableScrollIndicator(horizontal)
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            visibility.Button(fields.associateWith { it })
            val replied = rows.count { it.last.ms != null }
            val lost = rows.count { it.streak > 0 }
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("回复 " + replied + "/" + rows.size, color = if (replied > 0) C.Charging else C.TextDim, fontSize = 12.sp)
                if (lost > 0) Text("未回复 $lost", color = C.PowerLineDischargeBright, fontSize = 12.sp)
            }
            ToolAction("仅丢包", active = filter) { filter = !filter }
            ToolAction(if (round == null && rows.isNotEmpty()) "继续" else "暂停", enabled = rows.isNotEmpty()) {
                if (round == null) {
                    rows.indices.forEach { i ->
                        if (rows[i].lastFailureAt != null) rows[i] = rows[i].copy(lastFailureAt = null)
                    }
                    round = Any()
                } else {
                    round = null
                }
                pingCache.save(context, snapshot())
            }
        }
    }
}

@Composable
private fun PingCells(
    cells: List<String>, indices: List<Int>, widths: List<androidx.compose.ui.unit.Dp>,
    scroll: ScrollState, pin: Boolean, row: PingRow?,
    sorted: Boolean = false, onSort: (() -> Unit)? = null,
) {
    @Composable fun Cell(index: Int) {
        val field = PingField.entries[index]
        val color = when {
            row == null -> C.PowerLine
            field == PingField.LOSS && row.failed > 0 -> C.PowerLineDischargeBright
            else -> C.Text
        }
        val sortHeader = field == PingField.IP && onSort != null
        val modifier = if (field == PingField.IP && onSort != null) {
            Modifier.clickable(role = Role.Button, onClickLabel = if (sorted) "恢复输入顺序" else "可达优先",
                onClick = onSort).semantics { stateDescription = if (sorted) "可达优先" else "输入顺序" }
        } else Modifier
        Row(Modifier.width(widths[index]).then(modifier).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (field == PingField.IP) {
                val waiting = row == null || row.sent == 0L
                val ok = row?.last?.ms != null
                val tint = when {
                    sortHeader && sorted -> C.Charging
                    waiting -> C.TextDim
                    ok -> Color(0xFF36D39B)
                    else -> C.PowerLineDischargeBright
                }
                Box(Modifier.size(8.dp).semantics {
                    if (row != null) contentDescription = if (waiting) "等待" else if (ok) "成功" else "失败"
                }.then(if (waiting) Modifier.border(1.dp, tint, CircleShape) else Modifier.background(tint, CircleShape)))
                Spacer(Modifier.width(5.dp))
            }
            Text(cells[index], Modifier.weight(1f, fill = !sortHeader), color = color, maxLines = 1, softWrap = false,
                fontSize = 12.sp, lineHeight = 16.sp,
                fontWeight = if (row == null) FontWeight.Medium else FontWeight.Normal,
                textAlign = when (field) {
                    PingField.IP, PingField.FROM, PingField.HOST, PingField.DETAIL -> TextAlign.Start
                    else -> TextAlign.End
                })
            if (sortHeader) {
                Text(if (sorted) "↑ 可达优先" else "↕", Modifier.padding(start = 4.dp),
                    color = if (sorted) C.Charging else C.PowerLine, fontSize = if (sorted) 10.sp else 13.sp,
                    lineHeight = 16.sp, maxLines = 1)
            }
        }
    }
    Row(Modifier.fillMaxWidth().background(if (row == null) C.PanelAlt else C.Background)) {
        if (pin) Cell(0)
        Row(Modifier.weight(1f).horizontalScroll(scroll)) {
            indices.forEach { if (!pin || it != 0) Cell(it) }
        }
    }
    HorizontalDivider(thickness = .5.dp, color = C.Border)
}
