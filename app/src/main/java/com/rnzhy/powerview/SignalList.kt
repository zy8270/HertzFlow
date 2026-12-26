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

internal data class SignalPage(val rows: List<SignalFrame>, val cursor: Long)

// Scan backwards on line boundaries so a long session need not be decoded into memory.
// A partial final line from an interrupted recording can be skipped.
internal fun File.signalPage(cursor: Long, before: Long, interval: Long, limit: Int = 150): SignalPage {
    val rows = ArrayList<SignalFrame>()
    var bucket = if (before == Long.MAX_VALUE) Long.MAX_VALUE else before / interval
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
                    if (frame != null && frame.time / interval < bucket) {
                        bucket = frame.time / interval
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

@Composable
internal fun SignalList(
    samples: List<SignalFrame>, tab: Int, interval: Long, source: File?,
    history: Boolean, modifier: Modifier, onDetails: (SignalFrame) -> Unit,
) {
    var fullscreen by remember { mutableStateOf(false) }
    var page by remember(source, interval) { mutableStateOf(SignalPage(emptyList(), Long.MAX_VALUE)) }
    val recent = remember(samples, interval, history) {
        if (history) emptyList() else samples.asReversed().distinctBy { it.time / interval }
    }
    val rows = remember(recent, page) {
        (recent + page.rows).distinctBy { it.time / interval }
    }
    val keys = remember(rows, tab) { signalKeys(tab, rows.flatMap { it.radios[tab].values.keys }.toSet()) }
    val hScroll = rememberScrollState()
    val list = rememberLazyListState()
    val width = 176.dp + 102.dp * keys.size + 190.dp
    val loadMore by remember {
        derivedStateOf {
            val layout = list.layoutInfo
            (layout.visibleItemsInfo.lastOrNull()?.index ?: 0) >= layout.totalItemsCount - 6
        }
    }
    LaunchedEffect(source, interval, loadMore, page.cursor) {
        if (source == null || !loadMore || page.cursor == 0L) return@LaunchedEffect
        val before = rows.lastOrNull()?.time ?: Long.MAX_VALUE
        val next = withContext(Dispatchers.IO) {
            runCatching { source.signalPage(page.cursor, before, interval) }
                .getOrElse { SignalPage(emptyList(), 0L) }
        }
        page = SignalPage(page.rows + next.rows, next.cursor)
    }
    val table: @Composable (Modifier) -> Unit = { container ->
        Card(modifier = container, colors = CardDefaults.cardColors(containerColor = C.Panel),
            shape = RoundedCornerShape(10.dp)) {
            Row(Modifier.fillMaxWidth().background(C.PanelAlt), verticalAlignment = Alignment.CenterVertically) {
                if (fullscreen) BackChevronButton(onClick = { fullscreen = false })
                Row(Modifier.weight(1f).horizontalScroll(hScroll).padding(horizontal = 12.dp, vertical = 7.dp)) {
                    ListHeaderCell("时间", 152.dp)
                    keys.forEach { ListHeaderCell(it, 102.dp) }
                    ListHeaderCell("状态", 190.dp)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (rows.isEmpty()) Text(if (source != null && page.cursor != 0L) "正在读取…" else "暂无记录",
                    color = C.Text, fontSize = 13.sp)
                Box(Modifier.fillMaxSize().horizontalScroll(hScroll)) {
                    LazyColumn(state = list, modifier = Modifier.width(width)) {
                        items(rows, key = { it.time / interval }) { frame ->
                            val radio = frame.radios[tab]
                            Row(Modifier.fillMaxWidth().clickable { onDetails(frame) }
                                .padding(horizontal = 12.dp, vertical = 6.dp)) {
                                ListCell(frame.time.signalTime("yyyy-MM-dd HH:mm:ss"), 152.dp, muted)
                                keys.forEachIndexed { index, k ->
                                    val value = radio.values[k]
                                    ListCell(value?.metricText(k) ?: "—", 102.dp,
                                        if (value == null) muted else signalColor(tab, k, index), index == 0)
                                }
                                ListCell(radio.status, 190.dp, C.Text)
                            }
                            HorizontalDivider(color = C.Border.copy(alpha = 0.5f))
                        }
                        if (rows.isNotEmpty()) item {
                            Text(if (source == null || page.cursor == 0L) "已到最早的记录" else "继续下滑加载更早的记录…",
                                color = muted, fontSize = 11.sp, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
            }
            SampleListControls(interval, fullscreen) { fullscreen = !fullscreen }
        }
    }
    if (fullscreen) Dialog(onDismissRequest = { fullscreen = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ListFullscreen(onExit = { fullscreen = false }) { table(Modifier.fillMaxSize()) }
    } else table(modifier)
}
