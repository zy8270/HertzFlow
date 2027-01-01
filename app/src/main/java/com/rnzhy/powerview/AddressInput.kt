package com.rnzhy.powerview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlinx.coroutines.flow.first

internal val addressHeight = 29.dp
internal val addressShape = RoundedCornerShape(6.dp)

@Composable
internal fun AddressButton(label: String, enabled: Boolean = true, importing: Boolean = false, onClick: () -> Unit) {
    val color = if (enabled) C.Background else C.TextDim
    Row(Modifier.clip(addressShape).background(if (enabled) C.PowerLine else C.Border)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .heightIn(min = addressHeight).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (importing) Icon(painterResource(R.drawable.ic_list_export), null, Modifier.size(15.dp), tint = color)
        Text(label, color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp, maxLines = 1)
    }
}

@Composable
internal fun RowScope.AddressField(
    hint: String, summary: String, enabled: Boolean, onClick: () -> Unit,
) {
    Row(Modifier.weight(1f).clip(addressShape).background(C.PanelAlt)
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = "展开地址编辑器", onClick = onClick)
        .heightIn(min = addressHeight).padding(horizontal = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(summary.ifBlank { hint }, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontSize = 13.sp, lineHeight = 17.sp, color = if (summary.isEmpty()) C.TextDim else C.Text)
        Icon(painterResource(R.drawable.ic_expand_input), null, Modifier.size(14.dp), tint = C.TextDim)
    }
}

internal fun editAtEnd(text: String) = TextFieldValue(text, selection = TextRange(text.length))

@Composable
internal fun rememberPopupFocus(): FocusRequester {
    val focus = remember { FocusRequester() }
    val window = LocalWindowInfo.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        // 等待 Dialog 自己的窗口就绪，避免旧窗口收起键盘时丢失本次请求。
        snapshotFlow { window.isWindowFocused }.first { it }
        focus.requestFocus()
        withFrameNanos { }
        keyboard?.show()
    }
    return focus
}

@Composable
internal fun AddressEditor(
    title: String, hint: String, draft: String, onDraft: (String) -> Unit, info: String, error: String?,
    action: String, enabled: Boolean, onSubmit: () -> Unit, onClose: () -> Unit,
    mask: VisualTransformation? = null, historyRow: @Composable ((String) -> Unit) -> Unit = {},
) {
    DimBehindPopup()
    Dialog(onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            securePolicy = if (mask == null) SecureFlagPolicy.Inherit else SecureFlagPolicy.SecureOn)) {
        var reveal by remember { mutableStateOf(false) }
        val focus = rememberPopupFocus()
        // 仅在打开弹窗或选择历史时定位到末尾，保留手动选区和输入法组合文本。
        var fieldValue by remember { mutableStateOf(editAtEnd(draft)) }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // 全屏 Dialog 的空白区域也属于窗口，单独处理遮罩点击。
            Box(Modifier.matchParentSize().pointerInput(onClose) { detectTapGestures { onClose() } })
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 12.dp, vertical = 8.dp)
                .widthIn(max = 560.dp).fillMaxWidth().heightIn(max = 400.dp)
                .clip(RoundedCornerShape(14.dp)).background(C.Panel)
                .pointerInput(Unit) { detectTapGestures { } }
                .border(1.dp, C.GridAxis, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), fontSize = 16.sp, color = C.Text, fontWeight = FontWeight.Medium)
                    ToolAction("收起", active = false, click = onClose)
                }
                BasicTextField(value = fieldValue, onValueChange = { next ->
                    val changed = next.text != fieldValue.text
                    fieldValue = next
                    if (changed) onDraft(next.text)
                },
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth().focusRequester(focus)
                        .background(C.PanelAlt, RoundedCornerShape(8.dp))
                        .border(1.dp, if (error == null) C.PowerLine.copy(alpha = .48f) else C.Discharging,
                            RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 7.dp),
                    textStyle = TextStyle(color = C.Text, fontSize = 14.sp, lineHeight = 20.sp),
                    cursorBrush = SolidColor(C.PowerLine),
                    visualTransformation = if (mask == null || reveal) VisualTransformation.None else mask,
                    keyboardOptions = KeyboardOptions(keyboardType = if (mask == null) KeyboardType.Text else KeyboardType.Password,
                        autoCorrectEnabled = false, imeAction = ImeAction.Default),
                    decorationBox = { field ->
                        Box(Modifier.fillMaxWidth()) {
                            if (draft.isEmpty()) Text(hint, color = C.TextDim, fontSize = 13.sp, lineHeight = 19.sp)
                            field()
                        }
                    })
                historyRow { entry ->
                    reveal = false
                    fieldValue = editAtEnd(entry)
                    if (entry != draft) onDraft(entry)
                    focus.requestFocus()
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(error ?: info, Modifier.weight(1f), color = if (error == null) C.TextDim else C.PowerLineDischargeBright,
                        fontSize = 12.sp, lineHeight = 16.sp)
                    if (mask != null) ToolAction(if (reveal) "隐藏原文" else "显示原文", active = reveal) { reveal = !reveal }
                    AddressButton(action, enabled, importing = mask != null, onClick = onSubmit)
                }
            }
        }
    }
}

internal enum class HostTool(val title: String, val action: String) {
    PING("Ping", "应用"), ROUTE("路由追踪", "追踪"), PORT("端口检测", "检测")
}

internal data class HostBatch(val addresses: List<String>, val error: String? = null)

private val hostSeparator = Regex("[\\s,，、;；]+")
// 允许区间写成 "a ~ b"：先合并波浪线两侧的空白，再按分隔符拆分。
private val rangeSpaces = Regex("\\s*~\\s*")
private fun normalizedLine(line: String) = line.replace(rangeSpaces, "~")

private class AddressFormatException(message: String) : Exception(message)

internal const val MAX_SWEEP_HOSTS = 254
internal const val MAX_SCAN_TARGETS = 65_535

// ---------- IPv4 与目标展开 ----------

internal fun ipv4ToInt(text: String): Int? {
    val parts = text.split('.')
    if (parts.size != 4) return null
    var value = 0
    for (part in parts) {
        if (part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' }) return null
        if (part != "0" && part.first() == '0') return null
        val number = part.toInt()
        if (number > 255) return null
        value = value shl 8 or number
    }
    return value
}

internal fun intToIpv4(value: Int) =
    "${value ushr 24 and 255}.${value ushr 16 and 255}.${value ushr 8 and 255}.${value and 255}"

// (地址列表, 错误)。返回 null 表示不含 '/'，不是网段写法。
internal fun expandCidr(text: String): Pair<List<String>, String?>? {
    val slash = text.indexOf('/')
    if (slash < 0) return null
    val ip = ipv4ToInt(text.take(slash)) ?: return emptyList<String>() to "网段格式无效"
    val prefix = text.substring(slash + 1).trim().toIntOrNull()
        ?: return emptyList<String>() to "网段格式无效"
    if (prefix !in 24..32) return emptyList<String>() to "网段仅支持 /24 – /32"
    val size = 1 shl (32 - prefix)
    val network = ip and (-1 shl (32 - prefix))
    val from = if (size >= 4) network + 1 else network
    val to = if (size >= 4) network + size - 2 else network + size - 1
    return (from..to).map(::intToIpv4) to null
}

// "ip:port"、"域名:port"、"ip"；含多个冒号按 IPv6 处理（端口走端口输入框）。null 表示写法无效。
internal fun splitHostPort(token: String): Pair<String, IntRange?>? {
    val colon = token.indexOf(':')
    if (colon < 0) return token to null
    if (token.indexOf(':', colon + 1) >= 0) return token to null
    val digits = token.substring(colon + 1)
    val port = digits.toIntOrNull() ?: return null
    if (colon == 0 || port !in 1..65535 || digits.any { it !in '0'..'9' }) return null
    return token.substring(0, colon) to port..port
}

// 端口检测目标：端口为 null 时使用端口输入框（留空即全端口扫描）。
internal data class PortTarget(val host: String, val ports: IntRange? = null)
internal data class PortBatch(val targets: List<PortTarget>, val error: String? = null)

internal fun portTargetLabel(target: PortTarget): String = target.host + (target.ports?.let { ports ->
    if (ports.first == ports.last) ":${ports.first}" else ":${ports.first}–${ports.last}"
} ?: "")

// Ping / 路由工具的地址解析：支持 /24–/32 网段与 "a~b" IPv4 区间，自动展开并去重。
internal fun parseAddresses(text: String, tool: HostTool): HostBatch {
    if (tool == HostTool.PORT) return HostBatch(emptyList()) // 端口检测使用 parsePortTargets
    return try {
        val limit = if (tool == HostTool.ROUTE) 16 else MAX_SWEEP_HOSTS
        val unique = linkedMapOf<String, String>()
        text.lineSequence().forEachIndexed { index, line ->
            for (raw in normalizedLine(line).split(hostSeparator)) {
                val token = raw.trim()
                if (token.isEmpty()) continue
                fun fail(message: String): Nothing = throw AddressFormatException("第 ${index + 1} 行$message")
                fun add(host: String) {
                    val key = host.lowercase()
                    // 重复地址不占名额，只有新地址才受上限约束。
                    if (key !in unique && unique.size >= limit) fail("每次最多 $limit 个地址")
                    unique.putIfAbsent(key, host)
                }
                when {
                    '/' in token -> {
                        if (tool == HostTool.ROUTE) fail("不支持网段写法")
                        val (hosts, error) = expandCidr(token) ?: fail("请填写 IP 或域名")
                        error?.let { fail(it) }
                        hosts.forEach(::add)
                    }
                    '~' in token -> {
                        if (tool == HostTool.ROUTE) fail("不支持区间写法")
                        val sides = token.split('~', limit = 2).map { it.trim() }
                        val from = ipv4ToInt(sides.first()) ?: fail("区间仅支持 IPv4 地址")
                        val to = ipv4ToInt(sides.last()) ?: fail("区间仅支持 IPv4 地址")
                        if (to < from) fail("区间终点小于起点")
                        if (to - from >= MAX_SWEEP_HOSTS) fail("区间跨度最大 $MAX_SWEEP_HOSTS 个地址")
                        (from..to).forEach { add(intToIpv4(it)) }
                    }
                    validPingHost(token) && !(tool == HostTool.ROUTE && ':' in token) -> add(token)
                    tool != HostTool.ROUTE && splitHostPort(token)?.first?.let { validPingHost(it) } == true ->
                        fail("Ping 不支持端口，请到端口检测")
                    else -> fail("请填写" + if (tool == HostTool.ROUTE) "IPv4 或域名" else "IP 或域名")
                }
            }
        }
        HostBatch(unique.values.toList())
    } catch (e: AddressFormatException) {
        HostBatch(emptyList(), e.message)
    }
}

// 端口检测的地址解析：ip:port、/24 网段、a~b 区间与端口区间 1~65535。
internal fun parsePortTargets(text: String): PortBatch = try {
    val unique = linkedMapOf<String, PortTarget>()
    text.lineSequence().forEachIndexed { index, line ->
        for (raw in normalizedLine(line).split(hostSeparator)) {
            val token = raw.trim()
            if (token.isEmpty()) continue
            fun fail(message: String): Nothing = throw AddressFormatException("第 ${index + 1} 行$message")
            fun add(host: String, ports: IntRange?) {
                val key = host.lowercase() + "|" + (ports?.first ?: 0)
                if (key !in unique && unique.size >= MAX_SWEEP_HOSTS) fail("每次最多 $MAX_SWEEP_HOSTS 个地址")
                unique.putIfAbsent(key, PortTarget(host, ports))
            }
            when {
                '~' in token -> {
                    val sides = token.split('~', limit = 2).map { it.trim() }
                    val left = splitHostPort(sides.first()) ?: fail("区间写法无效")
                    val right = splitHostPort(sides.last()) ?: fail("区间写法无效")
                    val from = ipv4ToInt(left.first) ?: fail("区间仅支持 IPv4 地址")
                    val to = ipv4ToInt(right.first) ?: fail("区间仅支持 IPv4 地址")
                    if (to < from) fail("区间终点小于起点")
                    if (to - from >= MAX_SWEEP_HOSTS) fail("区间跨度最大 $MAX_SWEEP_HOSTS 个地址")
                    // Pair 属性跨模块，提取局部值后才能智能转换。
                    val leftPorts = left.second
                    val rightPorts = right.second
                    when {
                        // 同一主机 × 端口区间，如 192.0.2.1:1~192.0.2.1:65535
                        from == to && leftPorts != null && rightPorts != null && leftPorts != rightPorts ->
                            add(left.first,
                                minOf(leftPorts.first, rightPorts.first)..maxOf(leftPorts.last, rightPorts.last))
                        // 主机区间 × 两端不一致的端口，含义不明
                        from != to && leftPorts != null && rightPorts != null &&
                            leftPorts.first != rightPorts.first -> fail("区间两端端口不一致")
                        else -> {
                            val ports = leftPorts ?: rightPorts
                            (from..to).forEach { add(intToIpv4(it), ports) }
                        }
                    }
                }
                '/' in token -> {
                    val (host, ports) = splitHostPort(token) ?: fail("网段写法无效")
                    val (hosts, error) = expandCidr(host) ?: fail("网段仅支持 /24 – /32")
                    error?.let { fail(it) }
                    hosts.forEach { add(it, ports) }
                }
                else -> {
                    val (host, ports) = splitHostPort(token) ?: fail("请填写 IP、网段或 ip:端口")
                    if (!validPingHost(host)) fail("请填写 IP 或域名")
                    add(host, ports)
                }
            }
        }
    }
    PortBatch(unique.values.toList())
} catch (e: AddressFormatException) {
    PortBatch(emptyList(), e.message)
}

@Composable
internal fun HostAddressBar(
    tool: HostTool, onApply: (List<String>) -> Unit, onApplyPorts: ((List<PortTarget>) -> Unit)? = null,
    onCancel: (() -> Unit)? = null, actionEnabled: Boolean = true, onChanged: () -> Unit = {},
    options: @Composable RowScope.() -> Unit = {},
) {
    var draft by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var recordOnClose by rememberSaveable { mutableStateOf(false) }
    val history = rememberAddressHistory()
    val batch = remember(draft, tool) { parseAddresses(draft, tool) }
    val portBatch = remember(draft) { if (tool == HostTool.PORT) parsePortTargets(draft) else PortBatch(emptyList()) }
    val hosts = batch.addresses
    val targets = portBatch.targets
    val ping = tool == HostTool.PING
    val port = tool == HostTool.PORT
    val hint = when (tool) {
        HostTool.ROUTE -> "IPv4 或域名"
        HostTool.PORT -> "IP、网段或 ip:端口"
        else -> "IP 或域名"
    }
    val error = portBatch.error ?: batch.error
    val summary = when {
        error != null -> error
        port -> when {
            targets.isEmpty() -> ""
            targets.size == 1 -> portTargetLabel(targets[0])
            else -> "${targets.size} 个目标"
        }
        hosts.size <= 1 -> hosts.firstOrNull().orEmpty()
        else -> "${hosts.size} 个地址"
    }
    val focus = LocalFocusManager.current
    fun open() {
        focus.clearFocus()
        expanded = true
    }
    fun replace(value: String) {
        draft = value
        recordOnClose = true
        onChanged()
    }
    // 网段、区间和 ip:port 原样保存，避免把展开后的几百个地址写进历史。
    fun record() {
        if (port || '/' in draft || '~' in draft) history.addEntry(draft.lines())
        else history.add(hosts)
    }
    fun close() {
        if (recordOnClose) record()
        recordOnClose = false
        expanded = false
    }
    fun applyTargets() {
        focus.clearFocus()
        if (port) {
            if (targets.isEmpty()) open()
            else {
                history.addEntry(draft.lines())
                onApplyPorts?.invoke(targets)
            }
        } else if (hosts.isEmpty()) open()
        else {
            history.add(hosts)
            onApply(hosts)
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        AddressField(hint, summary, onCancel == null, onClick = ::open)
        options()
        if (onCancel != null) ToolAction("取消", click = onCancel)
        else AddressButton(tool.action, enabled = actionEnabled, onClick = ::applyTargets)
    }
    if (expanded) {
        AddressEditor(
            title = tool.title + " · 地址",
            hint = when (tool) {
                HostTool.ROUTE -> "每行一个 IPv4 地址或域名"
                HostTool.PORT -> "$hint，可用换行、空格或逗号分隔；支持 192.0.2.0/24、192.0.2.1~192.0.2.9 与 192.0.2.1:1~192.0.2.1:65535"
                else -> "$hint，可用换行、空格或逗号分隔，支持 /24 网段与 ~ 区间"
            },
            draft = draft, onDraft = ::replace,
            info = when {
                port -> "${targets.size} 个目标 · 端口可写在地址里，留空用输入框端口"
                ping -> "${hosts.size} / $MAX_SWEEP_HOSTS 个地址 · 自动去重 · 支持网段与区间"
                else -> "${hosts.size} / 16 个目标 · 每个目标一张表"
            },
            error = error, action = if (ping) "应用" else "完成",
            enabled = if (port) targets.isNotEmpty() else hosts.isNotEmpty(),
            onSubmit = { close(); if (ping) applyTargets() }, onClose = ::close,
            historyRow = { pick ->
                AddressHistoryList(history, tool, onPick = pick) { entry ->
                    if (entry.lines() == draft.lines()) recordOnClose = false
                    history.remove(entry)
                }
            })
    }
}