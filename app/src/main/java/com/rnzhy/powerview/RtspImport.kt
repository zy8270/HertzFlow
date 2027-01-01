package com.rnzhy.powerview

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

internal fun invalidStreamLine(input: String): Int? {
    val bad = input.lineSequence().map { it.trim() }.indexOfFirst { it.isNotEmpty() && streamLabel(it) == null }
    return if (bad < 0) null else bad + 1
}

internal fun mergeStreams(saved: List<String>, input: String): List<String> =
    (saved + input.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }).distinct()

internal fun nextStreamHistory(previous: List<String>, input: String): List<String> {
    if (input.isBlank() || invalidStreamLine(input) != null) return previous
    val entry = mergeStreams(emptyList(), input).joinToString("\n")
    // 路径、密码和参数区分大小写。
    return (listOf(entry) + previous.filterNot { it == entry }).take(HISTORY_LIMIT)
}

// 保持字符偏移和换行不变，便于框选和修改。输入不完整时遮住整行。
internal fun maskedStreams(input: String): String = input.split('\n').joinToString("\n") { line ->
    val raw = line.trim()
    if (streamLabel(raw) == null) return@joinToString "•".repeat(line.length)
    val start = line.indexOf("rtsp://") + 7
    val authorityEnd = line.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) line.length else it }
    val at = line.lastIndexOf('@', authorityEnd)
    val query = line.indexOfAny(charArrayOf('?', '#'), authorityEnd)
    buildString {
        line.forEachIndexed { i, c ->
            append(if (i in start until at || (query >= 0 && i > query)) '•' else c)
        }
    }
}

private val maskedAddresses = VisualTransformation {
    TransformedText(AnnotatedString(maskedStreams(it.text)), OffsetMapping.Identity)
}

@Composable
internal fun RtspImportBar(
    busy: Boolean, draft: String, onDraft: (String) -> Unit,
    history: List<String>, onHistory: (List<String>) -> Unit, onImport: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var recordOnClose by remember { mutableStateOf(false) }
    var errorLine by remember { mutableStateOf<Int?>(null) }
    val count = remember(draft) { draft.lineSequence().count { it.isNotBlank() } }
    fun submit() {
        if (busy) return
        errorLine = invalidStreamLine(draft)
        expanded = count == 0 || errorLine != null
        if (!expanded) {
            recordOnClose = false
            onHistory(nextStreamHistory(history, draft))
            onImport()
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        AddressField("点击输入 RTSP 地址", if (count == 0) "" else "待导入 · $count 行", !busy) { expanded = true }
        AddressButton("导入", !busy, importing = true, onClick = ::submit)
    }
    if (expanded) AddressEditor(
        title = "RTSP 地址", hint = "每行一个 rtsp:// 地址，可粘贴多行", draft = draft,
        onDraft = { errorLine = null; recordOnClose = true; onDraft(it) },
        info = "$count 行", error = errorLine?.let { "第 $it 行无效" },
        action = "导入", enabled = !busy && count > 0, onSubmit = ::submit,
        onClose = {
            if (recordOnClose) onHistory(nextStreamHistory(history, draft))
            recordOnClose = false
            expanded = false
        },
        mask = maskedAddresses,
        historyRow = { pick ->
            RecentAddressList(history, pick, onRemove = { entry ->
                if (nextStreamHistory(emptyList(), draft).firstOrNull() == entry) recordOnClose = false
                onHistory(history - entry)
            }, label = { streamLabel(it).orEmpty() })
        },
    )
}
