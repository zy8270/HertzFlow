package com.rnzhy.powerview

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

// 指纹端口：覆盖路由器、摄像头/NVR、打印机、NAS、Windows、米家、投屏等常见设备。
internal val fingerprintPorts =
    listOf(22, 23, 53, 80, 443, 445, 515, 548, 554, 631, 1900, 3389, 5000, 5001, 5432, 54321, 6668, 8009, 8080, 8443, 9100)

internal data class DiscoveredDevice(
    val ip: String, val kind: String = "", val ports: List<Int> = emptyList(),
    val ms: Double? = null, val mac: String? = null, val vendor: String? = null,
)

internal fun classifyDevice(ip: String, ports: List<Int>, selfIp: String?, gatewayIp: String?): String = when {
    ip == selfIp -> "本机"
    ip == gatewayIp -> "网关/路由"
    554 in ports -> "摄像头/NVR"
    9100 in ports || 631 in ports || 515 in ports -> "打印机"
    3389 in ports -> "Windows 电脑"
    54321 in ports -> "米家设备"
    8009 in ports -> "电视/投屏"
    445 in ports -> "Windows/NAS"
    22 in ports -> "Linux/NAS"
    80 in ports || 443 in ports || 8080 in ports -> "Web 管理"
    ports.isNotEmpty() -> "未知设备"
    else -> "在线设备"
}

// 解析 /proc/net/arp，只保留已完成解析的表项。
internal fun parseArpTable(text: String): Map<String, String> = buildMap {
    text.lineSequence().drop(1).forEach { line ->
        val parts = line.trim().split(Regex("\\s+"))
        if (parts.size >= 4 && parts[2] != "0x0" &&
            Regex("^([0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}$").matches(parts[3])) {
            put(parts[0], parts[3].lowercase())
        }
    }
}

internal fun readArpTable(): Map<String, String> = runCatching {
    parseArpTable(File("/proc/net/arp").readText())
}.getOrDefault(emptyMap())

// 少量常见 OUI 前缀，用于补充厂商提示。
internal val ouiVendors = mapOf(
    "00:05:69" to "VMware", "00:0c:29" to "VMware", "00:50:56" to "VMware",
    "08:00:27" to "VirtualBox", "52:54:00" to "QEMU",
    "b8:27:eb" to "树莓派", "dc:a6:32" to "树莓派",
    "5c:cf:7f" to "乐鑫", "24:0a:c4" to "乐鑫", "30:ae:a4" to "乐鑫", "84:cc:a8" to "乐鑫",
    "28:6d:97" to "小米", "64:09:80" to "小米", "78:11:dc" to "小米",
    "44:47:cc" to "海康威视",
)

// 无需定位权限：取第一个站点本地 IPv4 所在的 /24。
internal fun localIpv4(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.interfaceAddresses.asSequence() }
        .mapNotNull { it.address as? Inet4Address }
        .firstOrNull { it.isSiteLocalAddress }
        ?.hostAddress
}.getOrNull()

internal fun defaultScanSubnet(): String {
    val ip = localIpv4() ?: return ""
    val value = ipv4ToInt(ip) ?: return ""
    return "${intToIpv4(value and (-1 shl 8))}/24"
}

internal fun discoveryHosts(subnet: String): Pair<List<String>, String?> = when {
    '/' in subnet -> expandCidr(subnet) ?: (emptyList<String>() to "网段写法无效，支持 /24 – /32")
    validPingHost(subnet) -> listOf(subnet) to null
    else -> emptyList<String>() to "请输入 /24–/32 网段或单个 IP"
}

// TCP 指纹端口优先；无开放端口再发一枚 ICMP，确认纯静默设备是否在线。
internal suspend fun probeDevice(ip: String): DiscoveredDevice? {
    val address = InetAddress.getByName(ip)
    val open = scanTcpPorts(address, fingerprintPorts, 700, parallel = fingerprintPorts.size)
    // ICMP 数据报套接字在部分系统（模拟器、受限内核）创建即抛 ErrnoException，当作无回复。
    val ms = open.minOfOrNull { it.ms ?: 0.0 } ?: runCatching { measureIcmpEcho(address) }.getOrNull()
    if (open.isEmpty() && ms == null) return null
    return DiscoveredDevice(ip, ports = open.map { it.port }.sorted(), ms = ms)
}

// 保留原来的列 ID，表头、字段设置和单元格共用下面的默认顺序。
private enum class DeviceColumn(val id: String, val minWidth: Int, val label: String = id) {
    PORTS("TCP 可达端口", 68, "端口"), LATENCY("延迟 ms", 58, "延时 ms"),
    MAC("MAC 地址", 54, "MAC"), TYPE("设备类型", 48, "类型"), VENDOR("厂商", 60),
}

private val deviceLabels = DeviceColumn.entries.associate { it.id to it.label }
internal val deviceHeaders = DeviceColumn.entries.map { it.label }
private val deviceText = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)

// 每个地址只解析一次。转为无符号数，避免 192.x 排到 10.x 前面。
internal fun discoveryDisplayRows(devices: List<DiscoveredDevice>, descending: Boolean): List<DiscoveredDevice> {
    if (devices.size < 2) return devices
    val keys = devices.associate { device ->
        val number = ipv4ToInt(device.ip)?.toUInt()?.toLong()
        device.ip to when {
            number == null -> Long.MAX_VALUE
            descending -> -number
            else -> number
        }
    }
    return devices.sortedWith(compareBy<DiscoveredDevice> { keys.getValue(it.ip) }.thenBy { it.ip })
}

// 全项都有连接记录时，端口号和由端口推断的设备类型都不展示。
// 旧缓存也走同一条展示路径，空单元格不参与端口列的宽度计算。
private val allRecordedPorts = fingerprintPorts.toSet()
internal fun DiscoveredDevice.displayCells(running: Boolean): List<String> {
    val allConnected = ports.size == allRecordedPorts.size && ports.toSet() == allRecordedPorts
    val type = when {
        allConnected -> "待核实"
        kind.isBlank() || kind == "…" -> if (running) "识别中" else "未识别"
        kind == "在线设备" -> "未识别"
        else -> kind
    }
    return DeviceColumn.entries.map { field ->
        when (field) {
            DeviceColumn.PORTS -> if (allConnected) "" else ports.joinToString(", ")
            DeviceColumn.LATENCY -> ms?.let { "%.1f".format(it) } ?: "未测得"
            DeviceColumn.MAC -> mac?.takeIf { it.isNotBlank() } ?: "未获取"
            DeviceColumn.TYPE -> type
            DeviceColumn.VENDOR -> vendor?.takeIf { it.isNotBlank() } ?: "未识别"
        }
    }
}

@Composable
private fun ColumnScope.DiscoveryTable(
    devices: List<DiscoveredDevice>, running: Boolean, descending: Boolean, onSort: () -> Unit,
) {
    val visibility = rememberListVisibility("device_discovery")
    val indices = visibility.indices(deviceLabels.keys.toList())
    val scroll = rememberScrollState()
    val vertical = rememberLazyListState()
    val rows = remember(devices, descending) { discoveryDisplayRows(devices, descending) }
    val cells = remember(rows, running) { rows.map { it.displayCells(running) } }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 128)
    // 按整张表的最长值对齐列宽，所有可见行和表头拥有同一个滚动范围。
    val widths = remember(cells, measurer, density) {
        DeviceColumn.entries.map { column ->
            val values = cells.map { it[column.ordinal] }.distinct()
            val longest = values.maxOfOrNull { value ->
                measurer.measure(value, style = deviceText, softWrap = false, maxLines = 1).size.width
            } ?: 0
            with(density) {
                maxOf((column.minWidth * fontScale.coerceAtLeast(1f)).dp, longest.toDp() + 12.dp)
            }
        }
    }
    val ipWidth = (107 * density.fontScale.coerceAtLeast(1f)).dp
    LaunchedEffect(indices, devices.isEmpty()) { scroll.scrollTo(0) }
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().excludePanelSwipe()) {
        val fixed = minOf(ipWidth, maxWidth * .48f)
        Column(Modifier.fillMaxSize()) {
            val title = if (descending) "IP 地址 ↓" else "IP 地址 ↑"
            DeviceLine(title, deviceHeaders, indices, fixed, widths, scroll) {
                onSort()
                vertical.requestScrollToItem(0)
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = vertical) {
                // 新记录插到首行时保持当前屏幕的位置，避免首个返回的 IP 一直占据顶部。
                items(rows.size) { index ->
                    key(rows[index].ip) {
                        DeviceLine(rows[index].ip, cells[index], indices, fixed, widths, scroll)
                    }
                }
            }
            TableScrollIndicator(scroll)
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        visibility.Button(deviceLabels)
        Text("仅显示已连接的 TCP 端口 · 类型为推测",
            color = C.TextDim, fontSize = 11.sp, lineHeight = 16.sp)
    }
}

@Composable
private fun DeviceLine(
    ip: String, cells: List<String>, indices: List<Int>, ipWidth: Dp, widths: List<Dp>,
    scroll: ScrollState, onSort: (() -> Unit)? = null,
) {
    val header = onSort != null
    val weight = if (header) FontWeight.Medium else FontWeight.Normal
    Row(Modifier.fillMaxWidth().background(if (header) C.PanelAlt else C.Background),
        verticalAlignment = Alignment.CenterVertically) {
        // 固定列接收横向手势，但只滚动右侧内容。过长的域名可以在列内单独滑动。
        Box(Modifier.width(ipWidth).drawBehind {
            drawLine(C.Border, Offset(size.width - .5f, 0f), Offset(size.width - .5f, size.height))
        }.scrollable(scroll, Orientation.Horizontal, reverseDirection = true)
            .then(if (onSort != null) Modifier.clickable(role = Role.Button, onClickLabel = "切换 IP 排序",
                onClick = onSort) else Modifier).padding(4.dp)) {
            Text(ip, if (header) Modifier else Modifier.horizontalScroll(rememberScrollState()), color = if (header) C.PowerLine else C.Text,
                style = deviceText, fontWeight = weight, maxLines = 1, softWrap = false)
        }
        Row(Modifier.weight(1f).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
            indices.forEach { index ->
                val field = DeviceColumn.entries[index]
                val value = cells[index]
                val color = when {
                    header -> C.PowerLine
                    field == DeviceColumn.TYPE && value == "待核实" -> C.Function
                    value.startsWith("未") || value == "识别中" -> C.TextDim
                    field == DeviceColumn.TYPE -> C.PowerLine
                    field == DeviceColumn.PORTS -> C.Variable
                    else -> C.Text
                }
                // 端口列表可能比屏幕还宽。在这列滚出视口前，保留它的列名。
                val label = if (header && field == DeviceColumn.PORTS) {
                    val before = indices.takeWhile { it != index }
                    Modifier.layout { measurable, bounds ->
                        val start = before.sumOf { widths[it].roundToPx() }
                        val title = measurable.measure(bounds.copy(minWidth = 0))
                        layout(bounds.maxWidth, title.height) {
                            val x = (scroll.value - start).coerceIn(0, bounds.maxWidth - title.width)
                            title.placeRelative(x, 0)
                        }
                    }
                } else Modifier
                Text(value, Modifier.width(widths[index]).padding(horizontal = 5.dp, vertical = 4.dp).then(label),
                    color = color, style = deviceText, fontWeight = weight, maxLines = 1, softWrap = false,
                    textAlign = if (field == DeviceColumn.LATENCY) TextAlign.End else TextAlign.Start)
            }
        }
    }
    HorizontalDivider(thickness = .5.dp, color = C.Border)
}

internal data class DiscoveryPage(
    val subnet: String? = null, val status: String = "", val devices: List<DiscoveredDevice> = emptyList(),
    val descending: Boolean = false,
) {
    // 地址、状态和表格作为同一份快照更新，避免把旧表格写到新地址下。
    fun edit(value: String): DiscoveryPage =
        if (value.trim() == subnet?.trim()) copy(subnet = value) else DiscoveryPage(value, descending = descending)

    fun restored(): DiscoveryPage {
        // 旧版改过地址后只清空了状态。无法确认归属的旧表格不能复用。
        if (devices.isNotEmpty()) {
            if (status.isBlank()) return DiscoveryPage(subnet, descending = descending)
            val targets = discoveryHosts(subnet.orEmpty().trim()).first.toSet()
            if (devices.any { it.ip !in targets }) return DiscoveryPage(subnet, descending = descending)
        }
        return copy(status = status.replace("· 在线 ", "· 记录 "))
    }
}
private val discoveryCache = ToolCache("devices", DiscoveryPage())

@Composable
internal fun DeviceDiscovery() {
    val saved = discoveryCache.restore() ?: return
    var page by remember { mutableStateOf(saved.restored()) }
    val subnet = page.subnet.orEmpty()
    var job by remember { mutableStateOf<Job?>(null) }
    var scanned by remember { mutableIntStateOf(0) }
    fun snapshot() = if (job == null) page else page.copy(status = "已中断 · 已探测 $scanned")
    discoveryCache.Track(::snapshot)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        if (page.subnet == null) page = page.edit(defaultScanSubnet())
    }
    val hosts = remember(subnet) { discoveryHosts(subnet.trim()) }
    fun begin() {
        job?.let { it.cancel(); return }
        val targets = hosts.first
        if (targets.isEmpty()) {
            page = page.copy(status = hosts.second ?: "无目标")
            return
        }
        scanned = 0
        page = page.copy(status = "扫描中…", devices = emptyList())
        job = scope.launch {
            try {
                yield()
                val self = localIpv4()
                val gateway = runCatching {
                    val cm = context.getSystemService(ConnectivityManager::class.java)
                    cm.activeNetwork?.let { network ->
                        cm.getLinkProperties(network)?.routes?.filter { it.isDefaultRoute }
                            ?.mapNotNull { it.gateway }?.let(::wifiGateway)?.hostAddress
                    }
                }.getOrNull()
                val found = mutableListOf<DiscoveredDevice>()
                // 每路探测占用约 24 个 fd（21 个 socket + Selector），16 路并发不触及进程 fd 上限。
                val slots = Semaphore(16)
                coroutineScope {
                    targets.forEach { ip ->
                        launch {
                            // 单台主机的系统级错误（ICMP 受限、fd 耗尽）只跳过该主机，不中断整个扫描。
                            val device = slots.withPermit {
                                try {
                                    withContext(Dispatchers.IO) { probeDevice(ip) }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                            }
                            scanned++
                            if (device != null) {
                                found.add(device)
                                page = page.copy(devices = page.devices + device.copy(kind = "…"))
                            }
                        }
                    }
                }
                val table = readArpTable()
                val rows = found.map { device ->
                    device.copy(
                        kind = classifyDevice(device.ip, device.ports, self, gateway),
                        mac = table[device.ip],
                        vendor = table[device.ip]?.take(8)?.let { ouiVendors[it] },
                    )
                }
                page = page.copy(status = "扫描完成 · 记录 ${rows.size} / ${targets.size}", devices = rows)
            } catch (e: CancellationException) {
                page = page.copy(status = "已取消")
                throw e
            } catch (e: Exception) {
                // ErrnoException 的 message 含具体 errno（如 socket failed: EACCES），便于定位环境限制。
                val detail = e.message?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
                page = page.copy(status = "扫描失败 · " + e.javaClass.simpleName + detail)
            } finally {
                job = null
            }
        }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            DiscoveryAddressField(subnet, job == null, hosts.second) { value ->
                val previous = page
                page = previous.edit(value)
                if (previous.subnet?.trim() != value.trim()) {
                    scanned = 0
                    // 有结果时立即更新内存快照并排队写盘，不等待下一次合并保存。
                    if (previous.devices.isNotEmpty() || previous.status.isNotBlank())
                        discoveryCache.save(context, page)
                }
            }
            if (job != null) ToolAction("停止") { begin() }
            else AddressButton("扫描", enabled = hosts.second == null) { begin() }
        }
        if (job != null)
            Text("已探测 $scanned / ${hosts.first.size} · 记录 ${page.devices.size}",
                color = C.PowerLine, fontSize = 12.sp, lineHeight = 17.sp)
        else if (page.status.isNotBlank() || hosts.second != null)
            Text(hosts.second ?: page.status, color = C.PowerLineDischargeBright.takeIf { hosts.second != null }
                ?: C.PowerLine, fontSize = 12.sp, lineHeight = 17.sp)
        DiscoveryTable(page.devices, job != null, page.descending) {
            page = page.copy(descending = !page.descending)
            discoveryCache.save(context, snapshot())
        }
    }
}

@Composable
private fun RowScope.DiscoveryAddressField(
    value: String, enabled: Boolean, error: String?, onChange: (String) -> Unit,
) {
    val history = rememberAddressHistory()
    var expanded by remember { mutableStateOf(false) }
    var edited by remember { mutableStateOf(false) }
    AddressField("IP、域名或网段", value.trim(), enabled) { expanded = true }
    if (!expanded) return
    val entries = remember(history.entries) {
        history.entries.filter { discoveryHosts(it.trim()).second == null }
    }
    fun close() {
        if (edited && value.isNotBlank() && error == null) history.addEntry(listOf(value.trim()))
        edited = false
        expanded = false
    }
    AddressEditor(
        title = "发现 · 地址", hint = "IP、域名或网段", draft = value,
        onDraft = { edited = true; onChange(it) }, info = "填写一个地址或网段",
        error = error?.takeIf { value.isNotBlank() }, action = "完成",
        enabled = value.isNotBlank() && error == null, onSubmit = ::close, onClose = ::close,
        historyRow = { pick ->
            RecentAddressList(entries, pick, onRemove = { entry ->
                if (value.trim() == entry) edited = false
                history.remove(entry)
            })
        },
    )
}
