package com.rnzhy.powerview

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rnzhy.powerview.ui.theme.CodeColors as C
import org.json.JSONArray

internal const val HISTORY_LIMIT = 20
private const val VISIBLE_HISTORY_ROWS = 5

internal fun nextAddressHistory(previous: List<String>, addresses: List<String>): List<String> {
    if (addresses.isEmpty() || addresses.any { !validPingHost(it) }) return previous
    val entry = addresses.joinToString("\n")
    return (listOf(entry) + previous.filterNot { it.equals(entry, ignoreCase = true) }).take(HISTORY_LIMIT)
}

// 网段、区间和 ip:port 原样保存，不做展开。
internal fun nextEntryHistory(previous: List<String>, lines: List<String>): List<String> {
    val entry = lines.filter { it.isNotBlank() }.joinToString("\n")
    if (entry.isEmpty()) return previous
    return (listOf(entry) + previous.filterNot { it.equals(entry, ignoreCase = true) }).take(HISTORY_LIMIT)
}

internal class AddressHistory(private val prefs: SharedPreferences) {
    var entries by mutableStateOf(runCatching {
        val saved = JSONArray(prefs.getString("recent", "[]"))
        List(minOf(saved.length(), HISTORY_LIMIT)) { saved.getString(it) }
    }.getOrDefault(emptyList()))
        private set

    private fun save(next: List<String>) {
        if (next == entries) return
        entries = next
        prefs.edit().putString("recent", JSONArray(next).toString()).apply()
    }

    fun add(addresses: List<String>) = save(nextAddressHistory(entries, addresses))
    fun addEntry(lines: List<String>) = save(nextEntryHistory(entries, lines))
    fun remove(entry: String) = save(entries - entry)
}

@Composable
internal fun rememberAddressHistory(): AddressHistory {
    val context = LocalContext.current
    return remember(context) { AddressHistory(context.getSharedPreferences("tool_address_history", 0)) }
}

@Composable
internal fun AddressHistoryList(
    history: AddressHistory, tool: HostTool, onPick: (String) -> Unit, onRemove: (String) -> Unit,
) {
    val entries = remember(history.entries, tool) {
        history.entries.filter { entry ->
            if (tool == HostTool.PORT) parsePortTargets(entry).targets.isNotEmpty()
            else parseAddresses(entry, tool).addresses.isNotEmpty()
        }
    }
    RecentAddressList(entries, onPick, onRemove)
}

@Composable
internal fun RecentAddressList(
    entries: List<String>, onPick: (String) -> Unit, onRemove: (String) -> Unit,
    label: (String) -> String = { it },
) {
    if (entries.isEmpty()) return
    val scroll = rememberLazyListState()
    // 先对齐到整像素，再算五行的高度。分隔线绘制在行内。
    val rowHeight = with(LocalDensity.current) {
        maxOf(28.dp, 16.sp.toDp() + 10.dp).roundToPx().toDp()
    }
    LaunchedEffect(entries.first()) { scroll.scrollToItem(0) }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text("历史", color = C.TextDim, fontSize = 11.sp, lineHeight = 15.sp,
            modifier = Modifier.padding(end = 7.dp, top = 6.dp))
        LazyColumn(
            modifier = Modifier.weight(1f).heightIn(max = rowHeight * VISIBLE_HISTORY_ROWS)
                .clip(addressShape).background(C.Panel),
            state = scroll,
            flingBehavior = rememberSnapFlingBehavior(scroll, SnapPosition.Start),
        ) {
            items(entries) { entry ->
                val addresses = entry.lines()
                Row(Modifier.fillMaxWidth().height(rowHeight).drawBehind {
                    if (entry != entries.last()) {
                        val y = size.height - .5f
                        drawLine(C.Border, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                    }
                }, verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).fillMaxHeight()
                        .clickable(role = Role.Button, onClickLabel = "替换输入") { onPick(entry) }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(addresses.joinToString("，", transform = label), Modifier.weight(1f), color = C.Variable,
                            fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (addresses.size > 1) Text(addresses.size.toString() + " 个", Modifier.padding(start = 6.dp),
                            color = C.TextDim, fontSize = 11.sp, lineHeight = 15.sp)
                    }
                    Box(Modifier.width(32.dp).fillMaxHeight().clickable(role = Role.Button,
                        onClickLabel = "删除这条历史") { onRemove(entry) }, contentAlignment = Alignment.Center) {
                        Text("×", color = C.TextDim, fontSize = 15.sp, lineHeight = 16.sp)
                    }
                }
            }
        }
    }
}
