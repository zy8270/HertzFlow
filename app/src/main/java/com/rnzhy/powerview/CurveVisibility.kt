package com.rnzhy.powerview

import android.content.SharedPreferences
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import org.json.JSONArray
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rnzhy.powerview.ui.theme.CodeColors as C

internal fun defaultHiddenMetrics(source: String): Set<String> =
    if (source == signalHeadlineKey(2)) setOf(PUBLIC_LOSS) else emptySet()

internal fun orderedFields(ids: List<String>, order: List<String>): List<String> =
    if (order.isEmpty()) ids else order.filter { it in ids } + ids.filterNot { it in order }

// 切换网络制式后，暂时缺失的指标仍保留原来的位置。
internal fun mergeFieldOrder(previous: List<String>, next: List<String>): List<String> =
    next.toMutableList().apply {
        previous.forEachIndexed { index, id ->
            if (id !in next) add(index.coerceAtMost(size), id)
        }
    }

internal fun columnIndices(ids: List<String>, order: List<String>, hidden: Set<String>): List<Int> {
    val shown = visibleFields(ids, hidden)
    return orderedFields(ids, order).filter { it in shown }.map(ids::indexOf)
}

// 按钮可见性独立于曲线的点选状态。使用原始指标键，不保存翻译后的文字。
internal class FieldVisibility(
    private val prefs: SharedPreferences, private val source: String, private val list: Boolean,
) {
    private val defaults = if (list) emptySet() else defaultHiddenMetrics(source)
    var hidden by mutableStateOf(prefs.getStringSet(source, null)?.toSet() ?: defaults)
        private set

    // 发现页改版只切换排序键，保留之前选择隐藏的列。
    private val orderKey = if (list && source == "device_discovery") "order:$source:v2" else "order:$source"
    private var order by mutableStateOf(runCatching {
        val array = JSONArray(prefs.getString(orderKey, "[]"))
        List(array.length()) { array.getString(it) }.distinct()
    }.getOrDefault(emptyList()))

    fun buttons(ids: List<String>) = orderedFields(ids, order).filterNot { it in hidden }

    fun indices(ids: List<String>) = columnIndices(ids, order, hidden)

    private fun saveOrder(next: List<String>) {
        order = if (next.isEmpty()) emptyList() else mergeFieldOrder(order, next)
        prefs.edit().putString(orderKey, JSONArray(order).toString()).apply()
    }

    private fun save(next: Set<String>) {
        hidden = next
        prefs.edit().putStringSet(source, next).apply()
    }

    @Composable
    fun Button(labels: Map<String, String>) {
        if (labels.isEmpty()) return
        var open by remember(source) { mutableStateOf(false) }
        val title = ui(if (list) "显示列表字段" else "显示指标按钮")
        val visible = if (list) visibleFields(labels.keys.toList(), hidden) else labels.keys - hidden
        Box(Modifier.size(ChartControlHeight).clip(RoundedCornerShape(7.dp)).background(C.PanelAlt)
            .clickable(role = Role.Button) { open = true }, contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_chart_eye), title, Modifier.size(18.dp), tint = C.Text)
        }
        if (open) DimBehindPopup()
        if (open) AlertDialog(
            onDismissRequest = { open = false },
            containerColor = C.PanelAlt,
            title = { Text(title, color = C.Text, fontSize = 18.sp) },
            text = {
                Column {
                    Text(ui(if (source == "device_discovery") "IP 地址固定在左侧。勾选要显示的列，长按拖动排序。"
                        else if (source == "ping_monitor") "勾选要显示的列，长按拖动排序。" else if (list) "列表只导出勾选的字段，至少保留一列。"
                        else "取消勾选会隐藏按钮和曲线，数据仍会记录。"), color = C.TextDim, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    val scroll = rememberScrollState()
                    val height = with(LocalDensity.current) { maxOf(44.dp, 38.sp.toDp()) }
                    Column(Modifier.verticalScroll(scroll)) {
                        SortableRows(orderedFields(labels.keys.toList(), order), scroll, height,
                            idOf = { it }, onOrder = ::saveOrder,
                            interaction = { id ->
                                val shown = id in visible
                                Modifier.toggleable(shown, enabled = !list || !shown || visible.size > 1,
                                    role = Role.Checkbox) { show ->
                                    val current = hidden - visible
                                    save(if (show) current - id else current + id)
                                }
                            },
                        ) { id ->
                            val shown = id in visible
                            Text(labels.getValue(id), Modifier.weight(1f), color = C.Text, fontSize = 14.sp,
                                lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Checkbox(checked = shown, enabled = !list || !shown || visible.size > 1, onCheckedChange = null,
                                colors = CheckboxDefaults.colors(checkedColor = C.PowerLine,
                                    uncheckedColor = C.TextDim, checkmarkColor = C.Panel))
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { save(defaults); saveOrder(emptyList()) }) {
                Text(ui("恢复默认"), color = C.Text)
            } },
            confirmButton = { TextButton(onClick = { open = false }) {
                Text(ui("完成"), color = C.PowerLine)
            } }
        )
    }
}

@Composable
internal fun rememberCurveVisibility(source: String): FieldVisibility {
    val ctx = LocalContext.current
    return remember(ctx, source) { FieldVisibility(ctx.getSharedPreferences("hidden_curve_buttons", 0), source, list = false) }
}

@Composable
internal fun rememberListVisibility(source: String): FieldVisibility {
    val ctx = LocalContext.current
    return remember(ctx, source) { FieldVisibility(ctx.getSharedPreferences("hidden_list_columns", 0), source, list = true) }
}
