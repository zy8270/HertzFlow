package com.rnzhy.powerview

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rnzhy.powerview.ui.theme.CodeColors as C
import java.net.UnknownHostException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private data class SavedRoute(val host: String, val status: String, val hops: List<RouteHop>)
private data class RoutePage(val draft: String = "", val tables: List<SavedRoute> = emptyList())
private val routeCache = ToolCache("routes", RoutePage())

private class RouteTable(val host: String, saved: SavedRoute? = null) {
    val hops = saved?.hops.orEmpty().toMutableStateList()
    var status by mutableStateOf(saved?.status ?: "等待中")

    fun snapshot() = SavedRoute(host,
        if (status == "等待中" || status == "追踪中") "已中断" else status, hops.toList())
}

// 所有表格在启动任务前按输入顺序创建。共享跳点只查询一次位置。
private suspend fun followRoutes(tables: List<RouteTable>) = coroutineScope {
    val routes = Semaphore(4)
    val lookups = Semaphore(3)
    val locations = mutableMapOf<String, Deferred<String>>()
    suspend fun locate(ip: String): String = locations.getOrPut(ip) {
        async(Dispatchers.IO) { lookups.withPermit { locationOf(ip) } }
    }.await()

    tables.forEach { table ->
        launch {
            try {
                routes.withPermit {
                    table.status = "追踪中"
                    val reached = traceRoute(table.host, table.hops, ::locate)
                    table.status = if (reached) "已到达" else "未到达"
                }
            } catch (e: CancellationException) {
                table.status = "已取消"
                throw e
            } catch (_: UnknownHostException) {
                table.status = "地址解析失败"
            } catch (_: Exception) {
                table.status = "追踪失败"
            }
        }
    }
}

@Composable
internal fun RoutePanel() {
    val saved = routeCache.restore() ?: return
    var draft by remember { mutableStateOf(saved.draft) }
    var tables by remember { mutableStateOf(saved.tables.map { RouteTable(it.host, it) }) }
    routeCache.Track { RoutePage(draft, tables.map { it.snapshot() }) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    fun begin(hosts: List<String>) {
        if (job != null) return
        val next = hosts.map { RouteTable(it) }
        tables = next
        scroll.requestScrollToItem(0)
        job = scope.launch {
            try {
                yield()
                followRoutes(next)
            } finally {
                job = null
            }
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        HostAddressBar(
            draft = draft, onDraft = { draft = it },
            tool = HostTool.ROUTE,
            onApply = ::begin,
            onCancel = job?.let { task -> { task.cancel() } },
            onChanged = { tables = emptyList() },
        )
        Text("每行一个目标 · 最多 30 跳 · 公网 IP 由 ipwho.is 估算位置",
            Modifier.padding(vertical = 3.dp), color = C.TextDim, fontSize = 11.sp, lineHeight = 15.sp)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(tables, key = { it.host }) { table ->
                RouteDetails(table)
            }
        }
    }
}

@Composable
private fun RouteDetails(table: RouteTable) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(table.host, Modifier.weight(1f).padding(end = 6.dp), color = C.PowerLine,
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 17.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val statusColor = when (table.status) {
                "已到达" -> C.Charging
                "追踪中" -> C.PowerLine
                "已取消", "等待中" -> C.TextDim
                else -> C.String
            }
            Text(table.hops.size.toString() + " 跳 · " + table.status,
                color = statusColor, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Column(Modifier.fillMaxWidth().excludePanelSwipe().horizontalScroll(rememberScrollState())
            .width(IntrinsicSize.Max)) {
            RouteLine("跳", "IP 地址", "耗时", "位置（估算）", header = true)
            table.hops.forEach { hop ->
                val place = hop.place ?: if (table.status == "追踪中") "查询位置…" else "位置未知"
                RouteLine(hop.ttl.toString(), hop.address, hop.elapsed, place)
            }
        }
    }
}

@Composable
private fun RouteLine(ttl: String, address: String, time: String, place: String, header: Boolean = false) {
    val foreground = if (header) C.PowerLine else C.Text
    Row(Modifier.fillMaxWidth().then(if (header) Modifier.background(C.PanelAlt) else Modifier)
        .padding(horizontal = 3.dp, vertical = 3.dp)) {
        Text(ttl, Modifier.width(24.dp), color = C.PowerLine, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
        Text(address, Modifier.width(114.dp), color = foreground, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
        Text(time, Modifier.width(74.dp), color = foreground, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
        Text(place, color = foreground, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, softWrap = false)
    }
    HorizontalDivider(thickness = .5.dp, color = C.Border)
}
