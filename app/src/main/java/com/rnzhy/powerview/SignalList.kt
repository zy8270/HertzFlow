package com.rnzhy.powerview

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rnzhy.powerview.ui.theme.CodeColors as C
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// 与功率列表一致，最短显示间隔保留全部原始采样。
internal fun Long.signalBucket(interval: Long) = if (interval <= 1_000L) this else this / interval

internal data class SignalPage(val rows: List<SignalFrame>, val cursor: Long)

// Scan backwards on line boundaries so a long session need not be decoded into memory.
// A partial final line from an interrupted recording can be skipped.
internal fun File.signalPage(
    cursor: Long, before: Long, interval: Long, limit: Int = 150, tab: Int = 2,
    from: Long = Long.MIN_VALUE,
): SignalPage {
    val rows = ArrayList<SignalFrame>()
    var bucket = if (before == Long.MAX_VALUE) Long.MAX_VALUE else before.signalBucket(interval)
    RandomAccessFile(this, "r").use { input ->
        var end = minOf(cursor, input.length())
        var block = 65536
        while (end > 0 && rows.size < limit) {
            val start = (end - block).coerceAtLeast(0)
            val bytes = ByteArray((end - start).toInt())
            input.seek(start)
            input.readFully(bytes)
            var last = bytes.size
            for (i in bytes.lastIndex downTo -1) {
                if (i < 0 && start > 0) break
                if (i >= 0 && bytes[i] != 10.toByte()) continue
                if (last > i + 1) {
                    val line = String(bytes, i + 1, last - i - 1, Charsets.UTF_8)
                    val frame = runCatching { decodeSignal(line) }.getOrNull()
                    if (frame != null && frame.time < from) return SignalPage(rows, 0L)
                    if (frame != null && (tab == 2 || !frame.trafficOnly) && frame.time.signalBucket(interval) < bucket) {
                        bucket = frame.time.signalBucket(interval)
                        rows += frame
                    }
                }
                last = i
                if (rows.size >= limit) break
            }
            if (last == bytes.size) block *= 2
            else end = (start + last).coerceAtLeast(0)
        }
        return SignalPage(rows, end)
    }
}

internal data class SignalCursor(val index: Int, val end: Long = Long.MAX_VALUE)

internal fun List<File>.signalPage(cursor: SignalCursor, before: Long, interval: Long, limit: Int = 150, tab: Int = 2):
    Pair<List<SignalFrame>, SignalCursor> {
    val rows = mutableListOf<SignalFrame>()
    var next = cursor
    while (next.index in indices && rows.size < limit) {
        val f = get(next.index)
        val page = if (f.isFile) f.signalPage(next.end, rows.lastOrNull()?.time ?: before, interval, limit - rows.size, tab)
            else SignalPage(emptyList(), 0L)
        rows.addAll(page.rows)
        next = if (page.cursor > 0L) next.copy(end = page.cursor) else SignalCursor(next.index - 1)
    }
    return rows to next
}

@Composable
internal fun SignalList(
    samples: List<SignalFrame>, tab: Int, interval: Long, files: List<File>,
    modifier: Modifier, onDetails: (SignalFrame) -> Unit,
) {
    var fullscreen by remember { mutableStateOf(false) }
    var cursor by remember(files, interval, tab) { mutableStateOf(SignalCursor(files.lastIndex)) }
    var past by remember(files, interval, tab) { mutableStateOf(emptyList<SignalFrame>()) }
    val rows = remember(samples, interval, past) {
        (samples.asReversed() + past).distinctBy { it.time.signalBucket(interval) }
    }
    val keys = remember(rows, tab) { signalKeys(tab, rows.flatMap { it.radios[tab].values.keys }.toSet()) }
    val hScroll = rememberScrollState()
    val list = rememberLazyListState()
    val visibility = rememberListVisibility(signalHeadlineKey(tab))
    val columns = signalColumns(keys)
    val ids = columns.keys.toList()
    val indices = visibility.indices(ids)
    val widths = ids.indices.map { when (it) { 0 -> 182.dp; ids.lastIndex -> 190.dp; else -> 102.dp } }
    val width = indices.fold(24.dp) { sum, i -> sum + widths[i] }
    val loadMore by remember {
        derivedStateOf {
            val layout = list.layoutInfo
            (layout.visibleItemsInfo.lastOrNull()?.index ?: 0) >= layout.totalItemsCount - 6
        }
    }
    LaunchedEffect(files, interval, tab, loadMore, cursor) {
        if (!loadMore || cursor.index < 0) return@LaunchedEffect
        val before = rows.lastOrNull()?.time ?: Long.MAX_VALUE
        val start = cursor
        val (batch, next) = withContext(Dispatchers.IO) {
            try { files.signalPage(start, before, interval, tab = tab) }
            catch (_: java.io.IOException) { emptyList<SignalFrame>() to SignalCursor(-1) }
        }
        past = past + batch
        cursor = next
    }
    val table: @Composable (Modifier) -> Unit = { container ->
        Card(modifier = container, colors = CardDefaults.cardColors(containerColor = C.Panel),
            shape = RoundedCornerShape(10.dp)) {
            Row(Modifier.fillMaxWidth().background(C.PanelAlt), verticalAlignment = Alignment.CenterVertically) {
                if (fullscreen) BackChevronButton(onClick = { fullscreen = false })
                Row(Modifier.weight(1f).excludePanelSwipe().horizontalScroll(hScroll).padding(horizontal = 12.dp, vertical = 2.dp)) {
                    indices.forEach { i -> ListHeaderCell(columns.getValue(ids[i]), widths[i]) }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (rows.isEmpty()) Text(if (cursor.index >= 0) ui("正在读取…") else ui("暂无记录"),
                    color = C.Text, fontSize = 13.sp)
                Box(Modifier.fillMaxSize().padding(start = if (fullscreen) ChartControlHeight else 0.dp).excludePanelSwipe().horizontalScroll(hScroll)) {
                    LazyColumn(state = list, modifier = Modifier.width(width)) {
                        items(rows, key = { it.time.signalBucket(interval) }) { frame ->
                            val radio = frame.radios[tab]
                            Row(Modifier.fillMaxWidth().clickable { onDetails(frame) }
                                .padding(horizontal = 12.dp, vertical = 1.dp)) {
                                indices.forEach { i ->
                                    when (i) {
                                        0 -> ListCell(frame.time.signalTime("yyyy-MM-dd HH:mm:ss.SSS"), widths[i], muted)
                                        ids.lastIndex -> ListCell(radio.displayStatus(), widths[i], C.Text)
                                        else -> {
                                            val k = keys[i - 1]
                                            val value = radio.values[k]
                                            ListCell(value?.metricText(k) ?: "—", widths[i],
                                                if (value == null) muted else signalColor(tab, k, i - 1), i == 1)
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(color = C.Border.copy(alpha = 0.5f))
                        }
                        if (rows.isNotEmpty()) item {
                            Text(if (cursor.index < 0) ui("已到最早的记录") else ui("继续下滑加载更早的记录…"),
                                color = muted, fontSize = 11.sp, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
            }
            SampleListControls(interval, fullscreen, visibility, columns, {
                SignalTable(tab, interval, keys, files, samples).onlyColumns(indices)
            }) { fullscreen = !fullscreen }
        }
    }
    if (fullscreen) Dialog(onDismissRequest = { fullscreen = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ListFullscreen(onExit = { fullscreen = false }) { table(Modifier.fillMaxSize()) }
    } else table(modifier)
}
