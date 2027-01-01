package com.rnzhy.powerview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rnzhy.powerview.ui.theme.CodeColors as C

// 仍使用原来的字符串缓存。留空和单个数字沿用旧版格式。
internal data class PortChoice(val text: String, val interval: IntRange? = null, val error: String? = null)

internal fun readPortChoice(text: String, udp: Boolean): PortChoice {
    val first = text.substringBefore('~').trim()
    val last = text.substringAfter('~', "").trim()
    fun invalid(reason: String) = PortChoice(text, error = reason)
    fun number(s: String) = s.toIntOrNull()?.takeIf { it in 1..65535 && s.all { c -> c in '0'..'9' } }
    if (first.isEmpty() && last.isEmpty()) {
        return if (udp) invalid("请填写 UDP 端口") else PortChoice("")
    }
    if (first.isEmpty()) return invalid("请填写起始端口")
    val start = number(first) ?: return invalid("起始端口应为 1–65535 的整数")
    if (last.isEmpty()) return PortChoice(start.toString())
    val end = number(last) ?: return invalid("结束端口应为 1–65535 的整数")
    if (start == end) return PortChoice(start.toString())
    if (udp) return invalid("UDP 仅支持单个端口")
    if (end < start) return invalid("结束端口不能小于起始端口")
    return PortChoice("$start~$end", interval = start..end)
}

// 弹窗按本次选择的端口启动，留空即全端口扫描。带内嵌端口的地址和多目标不能覆盖本次选择。
internal fun PortChoice.startError(address: String): String? = when {
    error != null -> error
    address.isBlank() -> "请先填写地址"
    !validPingHost(address.trim()) -> "请在地址栏只填一个 IP 或域名，不带端口"
    else -> null
}

@Composable
internal fun PortInput(
    value: String, enabled: Boolean, udp: Boolean, address: String,
    onReset: () -> Unit, onStart: (PortChoice) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.widthIn(min = 76.dp, max = 120.dp).clip(addressShape).background(C.PanelAlt)
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = "编辑端口") { expanded = true }
        .heightIn(min = addressHeight).padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(value.ifBlank { if (udp) "端口" else "全部端口" }, Modifier.weight(1f, fill = false),
            color = if (value.isBlank()) C.TextDim else C.Text, fontSize = 12.sp, lineHeight = 17.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(painterResource(R.drawable.ic_expand_input), null, Modifier.size(13.dp), tint = C.TextDim)
    }
    if (!expanded || !enabled) return
    DimBehindPopup()
    Dialog(onDismissRequest = { expanded = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // TCP 端口留空时预填默认区间 1~1000，可直接开始检测；已有值或 UDP 原样展示。
        val (defaultStart, defaultEnd) = if (value.isBlank() && !udp) "1" to "1000" else "" to ""
        var start by rememberSaveable(stateSaver = TextFieldValue.Saver) {
            mutableStateOf(editAtEnd(value.substringBefore('~').ifEmpty { defaultStart }))
        }
        var end by rememberSaveable(stateSaver = TextFieldValue.Saver) {
            mutableStateOf(editAtEnd(value.substringAfter('~', "").ifEmpty { defaultEnd }))
        }
        val startFocus = rememberPopupFocus()
        val endFocus = remember { FocusRequester() }
        val choice = readPortChoice(start.text + "~" + end.text, udp)
        val interval = choice.interval
        val error = choice.startError(address)
        fun startCheck() {
            if (!expanded || error != null) return
            expanded = false
            onStart(choice)
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Box(Modifier.matchParentSize().pointerInput(Unit) {
                detectTapGestures { expanded = false }
            })
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 12.dp, vertical = 8.dp).widthIn(max = 440.dp).fillMaxWidth()
                .clip(RoundedCornerShape(14.dp)).background(C.Panel)
                .pointerInput(Unit) { detectTapGestures { } }
                .border(1.dp, C.GridAxis, RoundedCornerShape(14.dp))
                .verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (udp) "UDP 端口" else "TCP 端口区间", Modifier.weight(1f),
                        fontSize = 16.sp, color = C.Text, fontWeight = FontWeight.Medium)
                    ToolAction("清空", active = false, enabled = start.text.isNotEmpty() || end.text.isNotEmpty()) {
                        start = editAtEnd("")
                        end = editAtEnd("")
                        startFocus.requestFocus()
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    PortNumberField(if (udp) "端口" else "起始端口", start, startFocus,
                        next = if (udp) null else endFocus, onDraft = { start = it }, onDone = ::startCheck)
                    if (!udp) {
                        Text("~", color = C.Text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                        PortNumberField("结束端口", end, endFocus, next = null,
                            onDraft = { end = it }, onDone = ::startCheck)
                    }
                }
                val empty = start.text.isEmpty() && end.text.isEmpty()
                val hint = when {
                    empty -> if (udp) "请输入端口" else "留空检测全部 1~65535 端口"
                    error != null -> error
                    interval != null -> "共 ${interval.count()} 个端口，含起止端口"
                    else -> "只检测端口 ${choice.text}"
                }
                Text(hint, fontSize = 12.sp, lineHeight = 16.sp,
                    color = if (!empty && error != null) C.PowerLineDischargeBright else C.TextDim)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (empty && value.isNotEmpty() && !udp) {
                        ToolAction("恢复默认", active = false) {
                            expanded = false
                            onReset()
                        }
                        Spacer(Modifier.weight(1f))
                    }
                    ToolAction("取消", active = false) { expanded = false }
                    AddressButton("开始检测", enabled = error == null, onClick = ::startCheck)
                }
            }
        }
    }
}

@Composable
private fun RowScope.PortNumberField(
    label: String, value: TextFieldValue, focus: FocusRequester, next: FocusRequester?,
    onDraft: (TextFieldValue) -> Unit, onDone: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    BasicTextField(value, onValueChange = { input ->
        if (input.text.all { it in '0'..'9' }) onDraft(input)
    }, modifier = Modifier.weight(1f).focusRequester(focus).onFocusChanged { focused = it.isFocused }
        .semantics { contentDescription = label }.background(C.PanelAlt, addressShape)
        .border(1.dp, if (focused) C.PowerLine else C.GridAxis, addressShape)
        .heightIn(min = 34.dp).padding(horizontal = 9.dp, vertical = 6.dp),
        singleLine = true, cursorBrush = SolidColor(C.PowerLine),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false,
            imeAction = if (next != null) ImeAction.Next else ImeAction.Go),
        keyboardActions = KeyboardActions(onNext = { next?.requestFocus() }, onGo = { onDone() }),
        textStyle = TextStyle(color = C.Text, fontSize = 14.sp, lineHeight = 20.sp),
        decorationBox = { inner ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.text.isEmpty()) Text(label, color = C.TextDim, fontSize = 13.sp)
                inner()
            }
        })
}
