package com.rnzhy.powerview

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlinx.coroutines.*
import java.net.InetAddress


// 显示顺序独立于已经落盘的页签编号。
private enum class ToolTab(val id: Int, val label: String) {
    PING(0, "Ping"), PORT(2, "端口"), DISCOVERY(3, "发现"),
    ROUTE(1, "路由"), RTSP(4, "RTSP"), SPEED(5, "测速"),
}

@Composable
internal fun ColumnScope.NetworkTools(foreground: Boolean, open: Boolean, showTools: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("signal_chart", 0) }
    var tab by remember(prefs) {
        val id = prefs.getInt("tool_tab", 0)
        mutableStateOf(ToolTab.entries.firstOrNull { it.id == id } ?: ToolTab.PING)
    }
    var portBusy by remember { mutableStateOf(false) }
    val state = rememberSaveableStateHolder()
    fun select(next: ToolTab) {
        tab = next
        prefs.edit().putInt("tool_tab", next.id).apply()
    }
    if (!open && !portBusy) return
    Column(if (open) Modifier.weight(1f).navigationBarsPadding() else Modifier.fillMaxWidth()) {
        if (open) Row(Modifier.fillMaxWidth().padding(bottom = 3.dp)) {
            ToolTab.entries.forEach { page ->
                val selected = tab == page
                Box(Modifier.weight(1f).selectable(selected, role = Role.Tab) { select(page) }.heightIn(min = 34.dp),
                    contentAlignment = Alignment.Center) {
                    Text(page.label, fontSize = 13.sp, color = if (selected) C.PowerLine else C.Text)
                    if (selected) Spacer(Modifier.align(Alignment.BottomCenter).width(32.dp).height(2.dp)
                        .background(C.PowerLine, addressShape))
                }
            }
        }
        // 端口页在前台切换为一行进度，保持同一个可见组件和取消入口。
        val portOpen = open && tab == ToolTab.PORT
        if (portOpen || portBusy) {
            PortScanner(compact = !portOpen, onBusy = { portBusy = it }) {
                select(ToolTab.PORT)
                if (!open) showTools()
            }
        }
        if (open && !portOpen) state.SaveableStateProvider(tab.id) {
            when (tab) {
                ToolTab.PING -> PingMonitor()
                ToolTab.ROUTE -> RoutePanel()
                ToolTab.DISCOVERY -> DeviceDiscovery()
                ToolTab.RTSP -> CameraList(foreground)
                ToolTab.SPEED -> SpeedTest()
                ToolTab.PORT -> Unit
            }
        }
    }
}

@Composable
internal fun TableScrollIndicator(horizontal: ScrollState) {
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

@Composable
internal fun ToolAction(label: String, modifier: Modifier = Modifier, active: Boolean = true,
                        enabled: Boolean = true, click: () -> Unit) {
    Box(modifier.background(if (active && enabled) C.PowerLine.copy(alpha = .15f) else C.PanelAlt,
        MaterialTheme.shapes.extraSmall).clickable(enabled, role = Role.Button, onClick = click)
        .heightIn(min = 31.dp).padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (!enabled) C.TextDim else if (active) C.PowerLine else C.Text,
            fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1)
    }
}

@Composable
private fun ProtocolMenu(udp: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    Box {
        Row(Modifier.clip(addressShape).background(C.PanelAlt)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "选择协议") {
                focus.clearFocus()
                expanded = true
            }
            .heightIn(min = addressHeight).padding(start = 7.dp, end = 3.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (udp) "UDP" else "TCP", fontSize = 13.sp, lineHeight = 17.sp, color = C.Text)
            Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(17.dp), tint = C.PowerLine)
        }
        if (expanded) DimBehindPopup()
        DropdownMenu(expanded, onDismissRequest = { expanded = false },
            containerColor = C.PanelAlt, shape = addressShape) {
            listOf("TCP", "UDP").forEach { label ->
                val isUdp = label == "UDP"
                val selected = udp == isUdp
                Row(Modifier.width(96.dp).background(if (selected) C.PowerLine.copy(alpha = .12f) else C.PanelAlt)
                    .clickable(role = Role.Button) {
                        expanded = false
                        if (!selected) onChange(isUdp)
                    }.heightIn(min = 36.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), color = if (selected) C.PowerLine else C.Text, fontSize = 13.sp)
                    if (selected) Text("✓", color = C.PowerLine, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun ScanLine(row: ScanRow) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(row.label, Modifier.width(128.dp), fontSize = 13.sp, lineHeight = 18.sp,
            color = C.Text, maxLines = 1)
        Text(row.statusText(), Modifier.weight(1f), fontSize = 13.sp, lineHeight = 18.sp,
            color = if (row.open) C.Charging else C.String, maxLines = 1)
    }
    HorizontalDivider(thickness = .5.dp, color = C.Border)
}

// 少量目标走串行连接（保留 UDP 与精确错误文案），批量目标走 NIO 并发扫描。
private const val SERIAL_PORT_LIMIT = 32

// TCP 端口输入留空时按此默认区间检测。
private const val DEFAULT_PORT_RANGE = "1~1000"

private data class PortPage(
    val draft: String = "", val port: String = DEFAULT_PORT_RANGE, val udp: Boolean = false,
    val status: String = "", val rows: List<ScanRow> = emptyList(),
)
private val portCache = ToolCache("ports", PortPage())

private fun portObservationLabel(udp: Boolean) = if (udp) "UDP 已回复" else "TCP 已连接"

// 不改变检测总数或缓存的错误信息，TCP 失败项不在端口列表里显示。
internal fun ScanRow.showInPortList(): Boolean = udp || open

// 批量扫描的开放端口按完成顺序回调；展示时按主机与端口排序，IP 主机按数值序。
internal fun portDisplayRows(rows: List<ScanRow>): List<ScanRow> = rows
    .filter { it.showInPortList() }
    .sortedWith(compareBy({ ipv4ToInt(it.host) ?: Int.MAX_VALUE }, { it.host }, { it.port }))

@Composable
private fun PortScanner(compact: Boolean, onBusy: (Boolean) -> Unit, onExpand: () -> Unit) {
    val saved = portCache.restore() ?: return
    var draft by remember { mutableStateOf(saved.draft) }
    var portInput by remember { mutableStateOf(saved.port) }
    var udp by remember { mutableStateOf(saved.udp) }
    var status by remember {
        mutableStateOf(saved.status.replace("· 开放 ", "· ${portObservationLabel(saved.udp)} "))
    }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf(0 to 0) }
    val rows = remember { saved.rows.toMutableStateList() }
    portCache.Track {
        PortPage(draft, portInput, udp,
            if (job == null) status else "已中断 · 已检测 " + progress.first + " / " + progress.second,
            rows.toList())
    }
    val choice = remember(portInput, udp) { readPortChoice(portInput, udp) }
    val scope = rememberCoroutineScope()
    SideEffect { onBusy(job != null) }
    fun clearResult() {
        rows.clear()
        status = ""
        progress = 0 to 0
    }
    fun submit(targets: List<PortTarget>, selection: PortChoice) {
        if (job != null || targets.isEmpty() || selection.error != null) return
        // 使用这次按下按钮时的值，不能读上一次组合中的输入框，尤其不能回退到空值。
        val fieldRange = selection.interval ?: servicePortRange(selection.text) ?: run {
            status = "端口需为 1–65535 的数字"
            return
        }
        // 先按跨度统计总数再展开，避免超限时先在内存里生成上千万个地址。
        val total = targets.sumOf { target ->
            val range = target.ports ?: fieldRange
            (range.last - range.first + 1).toLong()
        }
        if (total > MAX_SCAN_TARGETS) {
            status = "共 $total 个目标超出 $MAX_SCAN_TARGETS 上限，请缩小网段、指定端口或分批检测"
            return
        }
        val pairs = targets.flatMap { target -> (target.ports ?: fieldRange).map { target.host to it } }.distinct()
        if (udp && pairs.size > 1) {
            status = "UDP 仅支持单个端口"
            return
        }
        portInput = selection.text
        clearResult()
        val scanning = if (fieldRange.count() == 65535) "全端口扫描中…" else "检测中…"
        status = scanning
        val serial = pairs.size <= SERIAL_PORT_LIMIT
        job = scope.launch {
            try {
                yield()
                if (serial) {
                    val timeouts = HashMap<String, Int>()
                    for ((host, port) in pairs) {
                        val probe = withContext(Dispatchers.IO) {
                            val timeout = timeouts.getOrPut(host) {
                                runCatching { probeTimeoutMs(InetAddress.getByName(host)).toInt() }.getOrDefault(3000)
                            }
                            checkPort(host, port, udp, timeout)
                        }
                        rows.add(ScanRow(host, port, probe.state, probe.ms, udp))
                        progress = rows.size to pairs.size
                    }
                } else {
                    var done = 0
                    for ((host, group) in pairs.groupBy { it.first }) {
                        val ports = group.map { it.second }
                        val address = runCatching {
                            withContext(Dispatchers.IO) { InetAddress.getByName(host) }
                        }.getOrNull()
                        if (address == null) {
                            rows.add(ScanRow(host, 0, ProbeState.DNSFAIL))
                            done += ports.size
                            progress = done to pairs.size
                            continue
                        }
                        val timeout = probeTimeoutMs(address)
                        scanTcpPorts(address, ports, timeout,
                            parallel = if (timeout <= 1000L) 512 else 128,
                            detail = false,
                            // onOpen 在 IO 线程回调；rows 只能主线程改，否则 UI 遍历同一列表会并发修改崩溃。
                            onOpen = { probe -> scope.launch { rows.add(ScanRow(host, probe.port, ProbeState.OPEN, probe.ms)) } },
                            onProgress = { completed -> progress = (done + completed) to pairs.size })
                        done += ports.size
                        progress = done to pairs.size
                    }
                }
                val opened = rows.count { it.open }
                status = "检测完成 · ${portObservationLabel(udp)} $opened" +
                    (if (!serial) " / ${pairs.size} 个" else if (opened < pairs.size) " / ${pairs.size} 个" else "")
            } catch (e: CancellationException) {
                status = "已取消"
                throw e
            } catch (e: Exception) {
                status = "检测失败 · " + e.javaClass.simpleName
            } finally {
                job = null
            }
        }
    }
    if (compact) {
        job?.let { task ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("端口  " + progress.first + " / " + progress.second + "  ·  查看进度",
                    Modifier.weight(1f).clickable(role = Role.Button, onClick = onExpand)
                        .padding(horizontal = 4.dp, vertical = 5.dp),
                    color = C.PowerLine, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
                ToolAction("取消", active = false) { task.cancel() }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        HostAddressBar(
            draft = draft, onDraft = { draft = it },
            tool = HostTool.PORT,
            onApply = {},
            onApplyPorts = { submit(it, choice) },
            onCancel = job?.let { task -> { task.cancel() } },
            actionEnabled = choice.error == null,
            onChanged = ::clearResult,
        ) {
            ProtocolMenu(udp, job == null) { udp = it; clearResult() }
            PortInput(portInput, job == null, udp, draft, onReset = {
                portInput = DEFAULT_PORT_RANGE
                clearResult()
            }) { selected ->
                if (selected.startError(draft) == null) submit(listOf(PortTarget(draft.trim())), selected)
            }
        }
        val visibleRows by remember { derivedStateOf { portDisplayRows(rows) } }
        if (choice.error != null)
            Text(choice.error, color = C.PowerLineDischargeBright, fontSize = 12.sp)
        else if (job != null)
            Text("已检测 ${progress.first} / ${progress.second} · ${portObservationLabel(udp)} ${rows.count { it.open }}",
                color = C.PowerLine, fontSize = 12.sp, lineHeight = 17.sp)
        else if (status.isNotBlank())
            Text(status, color = C.PowerLine, fontSize = 12.sp, lineHeight = 17.sp)
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(visibleRows, key = { it.label }) { row -> ScanLine(row) }
        }
    }
}
