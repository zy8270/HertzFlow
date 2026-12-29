package com.rnzhy.powerview

import android.content.SharedPreferences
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

// 按钮可见性独立于曲线的点选状态。使用原始指标键，不保存翻译后的文字。
internal class FieldVisibility(
    private val prefs: SharedPreferences, private val source: String, private val list: Boolean,
) {
    private val defaults = if (list) emptySet() else defaultHiddenMetrics(source)
    var hidden by mutableStateOf(prefs.getStringSet(source, null)?.toSet() ?: defaults)
        private set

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
        if (open) AlertDialog(
            onDismissRequest = { open = false },
            containerColor = C.PanelAlt,
            title = { Text(title, color = C.Text, fontSize = 18.sp) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(ui(if (list) "列表只导出勾选的字段，至少保留一列。"
                        else "取消勾选会隐藏按钮和曲线，数据仍会记录。"), color = C.TextDim, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    labels.forEach { (id, label) ->
                        val shown = id in visible
                        val enabled = !list || !shown || visible.size > 1
                        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp)
                            .toggleable(shown, enabled = enabled, role = Role.Checkbox) { show ->
                                val current = hidden - visible
                                save(if (show) current - id else current + id)
                            }, verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f), color = C.Text, fontSize = 14.sp)
                            Checkbox(checked = shown, enabled = enabled, onCheckedChange = null,
                                colors = CheckboxDefaults.colors(checkedColor = C.PowerLine,
                                    uncheckedColor = C.TextDim, checkmarkColor = C.Panel))
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { save(defaults) }) {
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
