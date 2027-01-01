package com.rnzhy.powerview

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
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

private val kindColors = listOf("本机", "网关/路由", "摄像头/NVR", "打印机", "Windows 电脑",
    "米家设备", "电视/投屏", "Windows/NAS", "Linux/NAS", "Web 管理")

@Composable
private fun DeviceLine(device: DiscoveredDevice?) {
    val header = device == null
    Row(Modifier.fillMaxWidth().background(if (header) C.PanelAlt else C.Background)
        .padding(horizontal = 3.dp, vertical = if (header) 3.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(device?.ip ?: "IP 地址", Modifier.width(100.dp), color = if (header) C.PowerLine else C.Text,
            fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1)
        val kind = device?.kind.orEmpty()
        val vendor = device?.vendor?.let { " · $it" }.orEmpty()
        Text(kind + vendor, Modifier.weight(1f),
            color = when {
                header -> C.PowerLine
                kind in kindColors -> C.PowerLine
                else -> C.TextDim
            },
            fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(device?.ms?.let { "%.1f ms".format(it) } ?: "延迟", Modifier.width(58.dp),
            color = if (header) C.PowerLine else C.TextDim, fontSize = 12.sp, lineHeight = 16.sp,
            maxLines = 1, softWrap = false)
    }
    if (device != null && (device.ports.isNotEmpty() || device.mac != null)) {
        Row(Modifier.fillMaxWidth().padding(start = 103.dp, bottom = 2.dp)) {
            Text(device.ports.joinToString(" · ").ifEmpty { "无常用端口" }, Modifier.weight(1f),
                color = C.Variable, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(device.mac ?: "", Modifier.padding(start = 8.dp),
                color = C.TextDim, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1)
        }
    }
    HorizontalDivider(thickness = .5.dp, color = C.Border)
}

@Composable
internal fun DeviceDiscovery() {
    var subnet by rememberSaveable { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var scanned by remember { mutableIntStateOf(0) }
    val devices = remember { mutableStateListOf<DiscoveredDevice>() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        if (subnet.isBlank()) subnet = defaultScanSubnet()
    }
    val hosts = remember(subnet) { discoveryHosts(subnet.trim()) }
    fun begin() {
        job?.let { it.cancel(); return }
        val targets = hosts.first
        if (targets.isEmpty()) {
            status = hosts.second ?: "无目标"
            return
        }
        devices.clear()
        scanned = 0
        status = "扫描中…"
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
                                devices.add(device.copy(kind = "…"))
                            }
                        }
                    }
                }
                val table = readArpTable()
                devices.clear()
                found.sortedBy { ipv4ToInt(it.ip) ?: 0 }
                    .forEach { device ->
                        devices.add(device.copy(
                            kind = classifyDevice(device.ip, device.ports, self, gateway),
                            mac = table[device.ip],
                            vendor = table[device.ip]?.take(8)?.let { ouiVendors[it] },
                        ))
                    }
                status = "扫描完成 · 在线 ${devices.size} / ${targets.size}"
            } catch (e: CancellationException) {
                status = "已取消"
                throw e
            } catch (e: Exception) {
                // ErrnoException 的 message 含具体 errno（如 socket failed: EACCES），便于定位环境限制。
                val detail = e.message?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
                status = "扫描失败 · " + e.javaClass.simpleName + detail
            } finally {
                job = null
            }
        }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(subnet, { subnet = it; status = "" },
                Modifier.weight(1f).background(C.PanelAlt, addressShape)
                    .heightIn(min = addressHeight).padding(horizontal = 7.dp, vertical = 4.dp),
                enabled = job == null, singleLine = true, cursorBrush = SolidColor(C.PowerLine),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, autoCorrectEnabled = false),
                textStyle = TextStyle(color = C.Text, fontSize = 13.sp, lineHeight = 17.sp),
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (subnet.isBlank())
                            Text("192.168.3.0/24", color = C.TextDim, fontSize = 12.sp, lineHeight = 17.sp)
                        field()
                    }
                })
            ToolAction(if (job != null) "停止" else "扫描", active = job == null,
                enabled = job != null || hosts.second == null) { begin() }
        }
        if (job != null)
            Text("已探测 $scanned / ${hosts.first.size} · 在线 ${devices.size}",
                color = C.PowerLine, fontSize = 12.sp, lineHeight = 17.sp)
        else if (status.isNotBlank() || hosts.second != null)
            Text(hosts.second ?: status, color = C.PowerLineDischargeBright.takeIf { hosts.second != null }
                ?: C.PowerLine, fontSize = 12.sp, lineHeight = 17.sp)
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            item { DeviceLine(null) }
            items(devices, key = { it.ip }) { device ->
                DeviceLine(device)
            }
        }
        Text("探测 ${fingerprintPorts.size} 个常用端口识别设备类型 · MAC 来自系统 ARP 表",
            Modifier.padding(vertical = 3.dp), color = C.TextDim, fontSize = 11.sp, lineHeight = 15.sp)
    }
}