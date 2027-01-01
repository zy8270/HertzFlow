package com.rnzhy.powerview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val speedCache = ToolCache("speed", SpeedReading())

private fun speedRun(id: String, nodes: List<SpeedNode>) = channelFlow {
    val progress: (SpeedReading) -> Unit = { trySend(it.copy(selection = id)) }
    if (id == SPEED_MLAB) {
        ndtSpeedTest(progress)
        return@channelFlow
    }
    val candidates = when (id) {
        SPEED_AUTO -> {
            progress(SpeedReading("选点"))
            rankSpeedNodes(nodes, progress).take(3)
        }
        SPEED_CF -> listOf(cloudflare)
        else -> nodes.filter { it.id == id }
    }
    for (node in candidates) {
        try {
            httpSpeedTest(node, progress)
            return@channelFlow
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
        }
    }
    throw IOException("当前网络无法完成测速，请换节点重试")
}.conflate()

@Composable
internal fun SpeedTest() {
    val saved = speedCache.restore() ?: return
    val context = LocalContext.current
    val directory = remember(context) { SpeedDirectory(context) }
    val limits = remember(context) { context.getSharedPreferences("speed_limits", 0) }
    var nodes by remember { mutableStateOf(directory.cached()) }
    var dial by remember { mutableStateOf(saved) }
    val id = dial.selection ?: SPEED_AUTO
    var job by remember { mutableStateOf<Job?>(null) }
    var picking by remember { mutableStateOf(false) }
    var consent by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var updated by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun snapshot() = if (job == null) dial else dial.copy(phase = "测速中断", rate = 0f)
    speedCache.Track(::snapshot)
    val choice = when (id) {
        SPEED_AUTO -> "自动优选"
        SPEED_CF -> "Cloudflare"
        SPEED_MLAB -> "M-Lab NDT7"
        else -> nodes.find { it.id == id }?.name ?: "节点已下线，请重新选择"
    }
    suspend fun refresh() {
        if (refreshing) return
        refreshing = true
        updated = ""
        try {
            nodes = directory.refresh()
            updated = "已更新"
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            updated = "更新失败，保留原列表"
        } finally {
            refreshing = false
        }
    }
    fun start() {
        if (job != null) return
        if (id == SPEED_MLAB) {
            val today = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date())
            val count = if (today == limits.getString("date", null)) limits.getInt("runs", 0) else 0
            if (count >= 40) {
                dial = dial.copy(note = "已达 M-Lab 当日测试上限")
                return
            }
            limits.edit().putString("date", today).putInt("runs", count + 1).apply()
        }
        dial = SpeedReading("连接", selection = id)
        job = scope.launch {
            try {
                yield()
                if (id == SPEED_AUTO && directory.expired()) refresh()
                speedRun(id, nodes).collect { dial = it }
            } catch (e: CancellationException) {
                dial = dial.copy(phase = "已取消", rate = 0f)
                throw e
            } catch (_: Exception) {
                dial = dial.copy(phase = "测速中断", rate = 0f, note = "节点不可用或响应超时，请换节点重试")
            } finally {
                job = null
            }
        }
    }
    val active = job != null
    val detail = when (id) {
        SPEED_AUTO -> "Cloudflare + ${nodes.size} 个 LibreSpeed 节点 · 先试速再选点"
        SPEED_MLAB -> "公开测量 · 下载、上传各约 10 秒，流量随网速变化"
        SPEED_CF -> "Cloudflare 边缘网络 · 约 10–12 MiB"
        else -> "LibreSpeed · 约 10–12 MiB"
    }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
        SpeedDial(dial, active)
        SpeedMetrics(dial, active)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).clip(addressShape).background(C.PanelAlt)
                .clickable(enabled = !active, role = Role.Button, onClickLabel = "选择测速节点") { picking = true }
                .heightIn(min = 32.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("节点", color = C.TextDim, fontSize = 12.sp)
                Spacer(Modifier.width(8.dp))
                Text(choice, Modifier.weight(1f), color = C.Text, fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(19.dp), tint = C.PowerLine)
            }
            AddressButton(when {
                active -> "取消"
                dial.phase == "等待测速" -> "测速"
                else -> "重新测速"
            }) {
                when {
                    active -> job?.cancel()
                    id == SPEED_MLAB -> consent = true
                    else -> start()
                }
            }
        }
        Column(Modifier.padding(horizontal = 3.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val site = dial.server ?: if (dial.selection == null && dial.download != null) "Cloudflare" else null
            if (site != null && id != SPEED_CF && !id.startsWith("libre:"))
                Text("本次节点 · $site", color = C.PowerLine, fontSize = 12.sp, lineHeight = 16.sp)
            dial.note?.let { Text(it, color = C.String, fontSize = 12.sp, lineHeight = 16.sp) }
            Text(detail, color = C.TextDim, fontSize = 11.sp, lineHeight = 16.sp)
        }
    }
    if (picking) SpeedPicker(nodes, id, refreshing, updated, { scope.launch { refresh() } }, { picking = false }) { next ->
        if (next != id) {
            dial = SpeedReading(selection = next)
            speedCache.save(context, dial)
        }
        picking = false
    }
    if (consent) {
        DimBehindPopup()
        AlertDialog(
            onDismissRequest = { consent = false }, containerColor = C.PanelAlt,
            title = { Text("M-Lab 公开测速", color = C.Text, fontSize = 17.sp) },
            text = { Text("M-Lab 会收集并公开你的公网 IP 和测速数据，供研究使用。下载和上传各约 10 秒，高速网络可能消耗数百 MB 流量。", color = C.Text, fontSize = 14.sp) },
            dismissButton = { TextButton({ consent = false }) { Text("取消", color = C.Text) } },
            confirmButton = { TextButton({ consent = false; start() }) { Text("同意并测速", color = C.PowerLine) } })
    }
}

@Composable
private fun SpeedPicker(
    nodes: List<SpeedNode>, id: String, refreshing: Boolean, updated: String,
    refresh: () -> Unit, close: () -> Unit, choose: (String) -> Unit,
) {
    DimBehindPopup()
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.padding(12.dp).widthIn(max = 480.dp).fillMaxWidth().fillMaxHeight(.78f)
            .clip(RoundedCornerShape(14.dp)).background(C.Panel).padding(horizontal = 12.dp, vertical = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("测速节点", Modifier.weight(1f), color = C.Text, fontWeight = FontWeight.Medium, fontSize = 16.sp)
                ToolAction("关闭", active = false, click = close)
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                item { SiteRow("自动优选", "先比延迟，再依次试下 1 MiB · 最多 3 个候选", id == SPEED_AUTO) { choose(SPEED_AUTO) } }
                item { SiteRow("Cloudflare", "全球边缘网络", id == SPEED_CF) { choose(SPEED_CF) } }
                item { SiteRow("M-Lab NDT7", "自动就近分配 · 公网 IP 和结果将公开", id == SPEED_MLAB) { choose(SPEED_MLAB) } }
                item {
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("LibreSpeed · ${nodes.size}", Modifier.weight(1f), color = C.PowerLine, fontSize = 13.sp)
                        if (updated.isNotEmpty()) Text(updated, Modifier.padding(end = 6.dp), color = C.TextDim, fontSize = 11.sp)
                        ToolAction(if (refreshing) "更新中" else "刷新", active = false, enabled = !refreshing, click = refresh)
                    }
                }
                items(nodes, key = { it.id }) { node ->
                    SiteRow(node.name, null, id == node.id) { choose(node.id) }
                }
            }
        }
    }
}

@Composable
private fun SiteRow(title: String, detail: String?, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton, onClick = onClick)
        .heightIn(min = 37.dp).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (selected) C.PowerLine else C.Text, fontSize = 13.sp, lineHeight = 17.sp)
            if (detail != null) Text(detail, color = C.TextDim, fontSize = 11.sp, lineHeight = 16.sp)
        }
        if (selected) Text("✓", Modifier.padding(start = 5.dp), color = C.PowerLine)
    }
    HorizontalDivider(thickness = .5.dp, color = C.Border)
}
