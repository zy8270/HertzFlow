@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.rnzhy.powerview

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun wifiClipboard(fields: Map<String, String>): String =
    fields.entries.joinToString("\n") { (key, value) -> "$key：$value" }

@Composable
private fun DeviceIcon(router: Boolean) {
    Canvas(Modifier.size(30.dp)) {
        val u = size.minDimension / 30
        val line = Stroke(1.7f * u)
        if (router) {
            for (x in listOf(5f,25f)) drawLine(C.Text, Offset(x*u, 3*u), Offset(x*u, 16*u), line.width)
            drawRoundRect(C.Text, Offset(1*u,15*u), Size(28*u,10*u), CornerRadius(2*u), style = line)
            for (x in listOf(6f,10f,14f)) drawCircle(C.Type, 1*u, Offset(x*u,20*u))
        } else {
            drawRoundRect(C.Text, Offset(7*u,1*u), Size(16*u,28*u), CornerRadius(3*u), style = line)
            drawLine(C.Text, Offset(12*u,4*u), Offset(18*u,4*u), line.width)
            drawLine(C.Type, Offset(12*u,26*u), Offset(18*u,26*u), line.width)
        }
    }
}

@Composable
private fun ConnectionLine(value: String, accent: Boolean = false) {
    Text(value, color = if (accent) C.PowerLine else C.Text, fontSize = 11.sp, lineHeight = 15.sp,
        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun Field(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(label, color = muted, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.width(78.dp))
        Text(value, color = C.Variable, fontSize = 12.sp, lineHeight = 16.sp,
            textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun PublicAddress(link: WifiConnection, result: String?, onResult: (String) -> Unit, copy: () -> Unit) {
    val target = link.network
    if (!link.isDefault || target == null) {
        Field(ui("公网 / ISP"), ui("Wi-Fi 不是默认出口"))
        return
    }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember(target, link.mac) { mutableStateOf(false) }
    Field(ui("公网 / ISP"), result)
    Row(Modifier.fillMaxWidth().combinedClickable(onLongClick = copy, onLongClickLabel = ui("打开复制菜单"), onClick = {
        if (loading) return@combinedClickable
        loading = true
        scope.launch {
            try {
                onResult(ctx.queryWifiIsp(target))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onResult(ui("查询失败，请稍后重试"))
            } finally {
                loading = false
            }
        }
    }).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (result == null) ui("公网 IP / ISP") else ui("刷新公网信息"), color = muted, fontSize = 12.sp)
        Spacer(Modifier.weight(1f))
        Text(if (loading) ui("正在查询…") else ui("通过 ipinfo.io 查询  ›"), color = C.PowerLine, fontSize = 12.sp)
    }
}

internal fun wifiBandTag(mhz: Int?): String? = when (mhz) {
    in 2400..2500 -> WifiBand.LOW.label
    in 4900..5924 -> WifiBand.HIGH.label
    in 5925..7125 -> WifiBand.SIX.label
    else -> null
}

internal fun wifiGenerationTag(protocol: String?): String? =
    protocol?.substringBefore(" · ")?.takeIf { it.startsWith("Wi-Fi ") }?.removePrefix("Wi-Fi ")

@Composable
private fun WifiTag(text: String, tint: androidx.compose.ui.graphics.Color) {
    Text(text, Modifier.padding(start = 5.dp).background(tint.copy(alpha = .15f), RoundedCornerShape(5.dp))
        .padding(horizontal = 6.dp, vertical = 2.dp), color = tint, fontSize = 11.sp,
        lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
}

@Composable
internal fun WifiInfoPanel(link: WifiConnection?, scan: ScanView, sample: SignalFrame?) {
    val ctx = LocalContext.current
    val prefs = remember(ctx) { ctx.getSharedPreferences("signal_chart", 0) }
    var expanded by remember(prefs) { mutableStateOf(prefs.getBoolean("wifi_details_expanded", false)) }
    val historic = sample != null
    val radio = if (historic) sample?.radios?.getOrNull(2) else link?.radio
    val metrics = radio?.values.orEmpty()
    val frequency = metrics["频率 MHz"]?.toInt()
    fun metric(key: String, unit: String) = metrics[key]?.let { "${it.display()} $unit" } ?: "—"
    val ap = if (historic) null else scan.points.firstOrNull { it.mac.equals(link?.mac, true) }
    val band = wifiBandTag(frequency ?: ap?.frequency)
    val ssid = radio?.displayStatus()?.takeIf { it.isNotBlank() } ?: ui("名称受限")
    var publicInfo by remember(link?.network, link?.mac, ssid) { mutableStateOf<String?>(null) }
    val details = linkedMapOf<String, String>()
    fun row(label: String, value: String?) {
        if (!value.isNullOrBlank()) details[label] = value
    }
    if (historic) {
        row(ui("时间"), sample?.time?.signalTime("yyyy-MM-dd HH:mm:ss"))
        row(ui("网络"), sample?.network?.let(::signalText))
        row(ui("接入点"), radio?.details?.let(::signalText))
        metrics.forEach { (k, v) -> row(ui(k), v.display()) }
    } else if (link != null) {
        row(ui("接入点"), ap?.vendor)
        row("BSSID", link.mac)
        row(ui("标准 / 安全"), listOfNotNull(link.protocol?.substringAfter(" · ") ?: ap?.standard, link.security).joinToString(" · "))
        row(ui("频段 / 带宽"), listOfNotNull(band?.removeSuffix("G")?.plus(" GHz"),
            ap?.bandwidth?.takeUnless { it == "—" }?.let { "$it MHz" }).joinToString(" · "))
        row(ui("链路收 / 发"), metric("接收 Mbps", "Mbps") + " / " + metric("发送 Mbps", "Mbps"))
        fun rate(key: String) = metrics[key]?.let { it.metricText(key) + " Mbps" } ?: "—"
        row(ui("下行 / 上行"), rate(WIFI_DOWN) + " / " + rate(WIFI_UP))
        row("IPv4", link.ipv4)
        row("IPv6", link.ipv6)
        row(ui("IPv6 网关"), link.gateway6)
        row("DHCP", link.dhcp)
        row("DNS", link.dns)
        row(ui("私人 DNS"), link.privateDns)
        row(ui("网络接口"), link.iface)
    } else return
    val protocol = if (historic) null else link?.protocol?.substringBefore(" · ") ?: ap?.standard
    val channel = frequency?.let { wifiChannel(it) }
    val menu = remember { WifiCopyMenu() }
    menu.Display()
    val copy: () -> Unit = {
        val summary = linkedMapOf("SSID" to ssid)
        if (!historic && link != null) {
            summary[ui("网络状态")] = link.state
            summary[ui("本机")] = Build.MODEL
            summary[ui("信号")] = metric("RSSI dBm", "dBm")
            summary[ui("链路")] = metric("链路 Mbps", "Mbps")
            summary[ui("频率")] = metric("频率 MHz", "MHz")
            summary[ui("信道")] = channel?.toString() ?: "—"
            summary[ui("路由器")] = link.gateway ?: "—"
            summary[ui("协议")] = protocol ?: "—"
        }
        summary.putAll(details)
        if (!historic) summary[ui("公网 / ISP")] = if (link?.isDefault != true || link.network == null)
            ui("Wi-Fi 不是默认出口") else publicInfo ?: ui("未查询")
        menu.open(ui("Wi-Fi 网络信息"), wifiClipboard(summary))
    }
    val action = if (expanded) ui("收起") else ui("展开")
    Column(menu.track(Modifier.fillMaxWidth()).background(C.Panel, RoundedCornerShape(10.dp))
        .semantics { stateDescription = if (historic) ui("历史") else if (expanded) ui("已展开") else ui("已收起") }
        .combinedClickable(role = Role.Button, onLongClick = copy, onLongClickLabel = ui("打开复制菜单"),
            onClickLabel = if (historic) ui("打开复制菜单") else action + (if (inEnglish) " network info" else ui("网络信息")),
            onClick = {
                if (historic) copy() else {
                    expanded = !expanded
                    prefs.edit().putBoolean("wifi_details_expanded", expanded).apply()
                }
            })
        .padding(horizontal = 10.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(ssid, Modifier.weight(1f, fill = false), color = C.Text, fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                band?.let { WifiTag(it, C.PowerLine) }
                wifiGenerationTag(protocol)?.let { WifiTag(it, C.Type) }
            }
            Text(if (historic) ui("历史 · 复制") else action + (if (inEnglish) " details" else "详情"), color = C.PowerLine, fontSize = 12.sp)
            if (!historic) Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = C.PowerLine,
                modifier = Modifier.size(20.dp).turnTo(if (expanded) 180f else 0f))
        }
        HorizontalDivider(Modifier.padding(vertical = 5.dp), color = C.GridAxis)
        if (historic) {
            details.forEach { (k, v) -> Field(k, v) }
            return@Column
        }
        if (link == null) return@Column
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                DeviceIcon(false)
                ConnectionLine(ui("本机"), true)
                ConnectionLine(Build.MODEL)
                ConnectionLine(link.ipv4?.substringBefore("/") ?: "—")
            }
            Box(Modifier.fillMaxHeight().width(1.dp).background(C.GridAxis))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                ConnectionLine(metric("RSSI dBm", "dBm"), true)
                ConnectionLine(metric("链路 Mbps", "Mbps"))
                ConnectionLine(metric("频率 MHz", "MHz"))
                ConnectionLine(channel?.let { (if (inEnglish) "Ch $it" else "信道 $it") } ?: ui("信道 —"))
                Canvas(Modifier.fillMaxWidth(.82f).height(14.dp)) {
                    val y = size.height / 2
                    val w = size.width
                    drawLine(C.Type, Offset(0f,y), Offset(w,y), 1.dp.toPx())
                    for (x in listOf(0f,w)) for (dy in listOf(-1,1)) {
                        drawLine(C.Type, Offset(x,y), Offset(x + (if (x == 0f) 5 else -5).dp.toPx(), y + dy * 3.dp.toPx()), 1.dp.toPx())
                    }
                }
            }
            Box(Modifier.fillMaxHeight().width(1.dp).background(C.GridAxis))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                DeviceIcon(true)
                ConnectionLine(ui("路由器"), true)
                ConnectionLine(link.gateway ?: "—")
                ConnectionLine(protocol ?: "—")
            }
        }
        AnimatedVisibility(visible = expanded, enter = expandVertically(), exit = shrinkVertically()) {
            Column {
                HorizontalDivider(Modifier.padding(bottom = 4.dp), color = C.GridAxis)
                Field(ui("网络状态"), link.state)
                details.forEach { (k, v) -> Field(k, v) }
                HorizontalDivider(Modifier.padding(top = 4.dp), color = C.GridAxis)
                PublicAddress(link, publicInfo, { publicInfo = it }, copy)
            }
        }
    }
}
