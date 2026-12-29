package com.rnzhy.powerview

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rnzhy.powerview.ui.theme.CodeColors
import java.util.Calendar
import java.util.Locale

/**
 * 导出日期选择日历。
 *
 * 蓝色标记有记录的日期，空白日期也可作为范围边界。
 */
@Composable
internal fun ExportDatePickerDialog(
    availableDays: Set<String>?,
    onDismiss: () -> Unit,
    onRange: (ExportDays) -> Unit,
) {
    // 默认定位到最近有数据的月份
    var range by remember { mutableStateOf<ExportDays?>(null) }
    val today = remember { System.currentTimeMillis().signalTime("yyyyMMdd") }
    val latestDay = remember(availableDays) { availableDays?.maxOrNull() }
    val canExport = range?.hasRecords(availableDays.orEmpty()) == true
    val initCal = remember(latestDay) {
        Calendar.getInstance().apply {
            if (latestDay != null && latestDay.length == 8) {
                set(
                    latestDay.substring(0, 4).toInt(),
                    latestDay.substring(4, 6).toInt() - 1,
                    1,
                )
            }
        }
    }
    var year by remember(initCal) { mutableIntStateOf(initCal.get(Calendar.YEAR)) }
    var month by remember(initCal) { mutableIntStateOf(initCal.get(Calendar.MONTH)) }

    val cal = remember(year, month) {
        Calendar.getInstance().apply {
            set(year, month, 1)
        }
    }
    val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
    // 周一为一周起点（中国习惯）
    val firstDayOfWeek = cal.get(Calendar.DAY_OF_WEEK).let { if (it == Calendar.SUNDAY) 7 else it - 1 }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CodeColors.PanelAlt,
        title = {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = {
                    if (month == 0) {
                        year -= 1
                        month = 11
                    } else {
                        month -= 1
                    }
                }) { Text("‹", fontSize = 18.sp) }
                Text(
                    text = String.format(Locale.US, ui("%d年%d月"), year, month + 1),
                    color = CodeColors.Text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    if (month == 11) {
                        year += 1
                        month = 0
                    } else {
                        month += 1
                    }
                }) { Text("›", fontSize = 18.sp) }
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).animateContentSize(tween(PANEL_MS))) {
                // 星期表头
                Row(Modifier.fillMaxWidth()) {
                    listOf(ui("一"), ui("二"), ui("三"), ui("四"), ui("五"), ui("六"), ui("日")).forEach { w ->
                        Text(
                            text = w,
                            color = CodeColors.TextDim,
                            fontSize = 10.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                // 日期网格
                Column(Modifier.enterPanel(year to month)) {
                    val cells = firstDayOfWeek - 1 + daysInMonth
                    val rows = (cells + 6) / 7
                    for (r in 0 until rows) {
                        Row(Modifier.fillMaxWidth()) {
                            for (c in 0 until 7) {
                                val index = r * 7 + c
                                val day = index - (firstDayOfWeek - 1) + 1
                                if (day < 1 || day > daysInMonth) {
                                    Spacer(Modifier.weight(1f).aspectRatio(1f))
                                    continue
                                }
                                val dayKey = String.format(Locale.US, "%04d%02d%02d", year, month + 1, day)
                                val hasData = availableDays?.contains(dayKey) == true
                                val enabled = !availableDays.isNullOrEmpty() && dayKey <= today
                                val status = ui(if (hasData) "有数据" else "无数据")
                                val endpoint = dayKey == range?.first || dayKey == range?.last
                                val inside = range?.let { dayKey in it.first..it.last } == true
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .aspectRatio(1f)
                                        .padding(2.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                endpoint -> CodeColors.PowerLine.copy(alpha = .13f)
                                                inside -> CodeColors.PowerLine.copy(alpha = .08f)
                                                else -> Color.Transparent
                                            },
                                        )
                                        .then(if (endpoint) Modifier.border(1.dp, CodeColors.PowerLine, CircleShape) else Modifier)
                                        .semantics { if (availableDays != null) stateDescription = status }
                                        .clickable(enabled = enabled) { range = range?.pick(dayKey) ?: ExportDays(dayKey) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = day.toString(),
                                        color = when {
                                            hasData -> CodeColors.PowerLine
                                            dayKey > today -> CodeColors.LineNumber.copy(alpha = .5f)
                                            else -> CodeColors.TextDim
                                        },
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = if (hasData) FontWeight.Bold else FontWeight.Normal,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(ui("有数据"), color = CodeColors.PowerLine, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(ui("无数据"), Modifier.padding(start = 14.dp), color = CodeColors.TextDim, fontSize = 12.sp)
                }
                Spacer(Modifier.height(6.dp))
                Text(when {
                    availableDays == null -> ui("正在读取…")
                    availableDays.isEmpty() -> ui("还没有任何记录")
                    range == null -> ui("点一天导出当天，再点另一天选取日期范围")
                    range?.end == null -> range?.label().orEmpty() + ui(" · 可再选一天")
                    else -> range?.label().orEmpty()
                }, color = CodeColors.Text, fontSize = 12.sp, lineHeight = 17.sp)
                if (!availableDays.isNullOrEmpty()) {
                    Text(if (range != null && !canExport) ui("所选日期没有记录") else ui("导出时自动跳过无数据的时段"),
                        color = CodeColors.TextDim, fontSize = 12.sp, lineHeight = 17.sp)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = canExport, onClick = { range?.let(onRange) }) { Text(ui("导出")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(ui("取消")) }
        },
    )
}
