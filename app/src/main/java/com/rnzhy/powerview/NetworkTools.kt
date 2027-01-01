package com.rnzhy.powerview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.input.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlinx.coroutines.*
import java.net.InetAddress


@Composable
internal fun NetworkTools(foreground: Boolean) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Row(Modifier.fillMaxWidth().padding(bottom = 3.dp)) {
        listOf("Ping", "路由", "端口", "发现", "RTSP", "测速").forEachIndexed { i, label ->
            val selected = tab == i
            Box(Modifier.weight(1f).selectable(selected, role = Role.Tab) { tab = i }.heightIn(min = 34.dp),
                contentAlignment = Alignment.Center) {
                Text(label, fontSize = 13.sp, color = if (selected) C.PowerLine else C.Text)
                if (selected) Spacer(Modifier.align(Alignment.BottomCenter).width(32.dp).height(2.dp)
                    .background(C.PowerLine, addressShape))
            }
        }
    }
    val state = rememberSaveableStateHolder()
    state.SaveableStateProvider(tab) {
        when (tab) {
            0 -> PingMonitor()
            1 -> RoutePanel()
            2 -> PortScanner()
            3 -> DeviceDiscovery()
            4 -> CameraList(foreground)
            else -> SpeedTest()
        }
    }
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
private fun PortInput(value: String, enabled: Boolean, onChange: (String) -> Unit) {
    BasicTextField(value, onChange, Modifier.width(78.dp).excludePanelSwipe().background(C.PanelAlt, addressShape)
        .heightIn(min = addressHeight).padding(horizontal = 7.dp, vertical = 4.dp),
        enabled = enabled, singleLine = true, cursorBrush = SolidColor(C.PowerLine),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false),
        textStyle = TextStyle(color = C.Text, fontSize = 13.sp, lineHeight = 17.sp),
        decorationBox = { field ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isBlank()) Text("全部端口", color = C.TextDim, fontSize = 12.sp, lineHeight = 17.sp)
                field()
            }
        })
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

@Composable
internal fun PortScanner() {
    var portInput by rememberSaveable { mutableStateOf("") }
    var udp by rememberSaveable { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf(0 to 0) }
    val rows = remember { mutableStateListOf<ScanRow>() }
    val range = remember(portInput) { servicePortRange(portInput) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    fun clearResult() {
        rows.clear()
        status = ""
        progress = 0 to 0
    }
    fun submit(targets: List<PortTarget>) {
        job?.let { it.cancel(); return }
        if (targets.isEmpty()) return
        val fieldRange = range ?: run {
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
        clearResult()
        val scanning = if (fieldRange.count() > 1) "全端口扫描中…" else "检测中…"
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
                            onOpen = { rows.add(ScanRow(host, it.port, ProbeState.OPEN, it.ms)) },
                            onProgress = { completed -> progress = (done + completed) to pairs.size })
                        done += ports.size
                        progress = done to pairs.size
                    }
                }
                val opened = rows.count { it.open }
                status = "检测完成 · 开放 $opened" +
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
    Column(Modifier.fillMaxSize().imePadding()) {
        HostAddressBar(
            tool = HostTool.PORT,
            onApply = {},
            onApplyPorts = ::submit,
            onCancel = job?.let { task -> { task.cancel() } },
            actionEnabled = range != null,
            onChanged = ::clearResult,
        ) {
            ProtocolMenu(udp, job == null && range?.count() == 1) { udp = it; clearResult() }
            PortInput(portInput, job == null) { portInput = it; clearResult() }
        }
        if (range == null)
            Text("端口需为 1–65535 的数字；留空检测全部端口", color = C.PowerLineDischargeBright, fontSize = 12.sp)
        if (job != null)
            Text("已检测 ${progress.first} / ${progress.second} · 开放 ${rows.count { it.open }}",
                color = C.PowerLine, fontSize = 12.sp, lineHeight = 17.sp)
        else if (status.isNotBlank())
            Text(status, color = C.PowerLine, fontSize = 12.sp, lineHeight = 17.sp)
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(rows, key = { it.label }) { row ->
                ScanLine(row)
            }
        }
    }
}

@Composable
private fun SpeedTest() {
    var dial by remember { mutableStateOf(SpeedReading()) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    fun submit() {
        job?.let { it.cancel(); return }
        dial = SpeedReading()
        job = scope.launch {
            try {
                yield()
                measureSpeed { dial = it }
            } catch (e: CancellationException) {
                dial = dial.copy(phase = "已取消", rate = 0f)
                throw e
            } catch (_: Exception) {
                dial = dial.copy(phase = "测速中断", rate = 0f)
            } finally {
                job = null
            }
        }
    }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
        SpeedDial(dial, job != null)
        SpeedMetrics(dial, job != null)
        Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Cloudflare", color = C.Text, fontSize = 13.sp, lineHeight = 18.sp)
                Text(if (dial.phase == "上传估算") "上传按 128 KB 样本估算" else "约 10–12 MB · HTTP 延迟取中位数",
                    color = C.TextDim, fontSize = 11.sp, lineHeight = 16.sp)
            }
            AddressButton(when {
                job != null -> "取消"
                dial.phase == "等待测速" -> "测速"
                else -> "重新测速"
            }) { submit() }
        }
    }
}