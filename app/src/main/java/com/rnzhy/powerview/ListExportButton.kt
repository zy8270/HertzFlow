package com.rnzhy.powerview

import android.Manifest.permission.WRITE_EXTERNAL_STORAGE
import android.os.Build
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlinx.coroutines.*

private var writingTable by mutableStateOf(false)

@Composable
internal fun TableExportAction(
    tables: () -> List<ListTable>, button: @Composable (Boolean, () -> Unit) -> Unit,
) {
    val activity = LocalActivity.current as ComponentActivity
    var picker by remember { mutableStateOf<List<ListTable>?>(null) }
    var pending by remember { mutableStateOf<Pair<List<ListTable>, ExportDays>?>(null) }
    fun notify(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    fun export() {
        val (source, days) = pending ?: return
        pending = null
        if (writingTable) return
        writingTable = true
        activity.lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    XlsxExporter.saveTables(activity, source, days) { ensureActive() }
                }
                notify(when {
                    file == null -> ui("所选日期没有记录")
                    inEnglish -> "Saved to Downloads: " + file
                    else -> "已保存至下载目录：" + file
                })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notify(ui("导出失败，请检查存储权限和剩余空间"))
            } finally {
                writingTable = false
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) export() else {
            pending = null
            notify(ui("未授予存储权限，无法导出"))
        }
    }
    button(writingTable) { if (!writingTable) picker = tables() }
    picker?.let { sources ->
        val available by produceState<Set<String>?>(null, sources) {
            try {
                value = withContext(Dispatchers.IO) { sources.flatMapTo(mutableSetOf()) { it.availableDays() } }
            } catch (_: java.io.IOException) {
                picker = null
                notify(ui("读取记录失败，请重试"))
            }
        }
        ExportDatePickerDialog(available, onDismiss = { picker = null }, onRange = { days ->
            picker = null
            pending = sources to days
            if (Build.VERSION.SDK_INT < 29 && !activity.allowed(WRITE_EXTERNAL_STORAGE))
                permission.launch(WRITE_EXTERNAL_STORAGE)
            else export()
        })
    }
}

@Composable
internal fun ListExportButton(table: () -> ListTable) {
    TableExportAction({ listOf(table()) }) { busy, open ->
        Box(Modifier.size(ChartControlHeight).clip(RoundedCornerShape(7.dp)).background(C.PanelAlt)
            .clickable(enabled = !busy, role = Role.Button, onClick = open),
            contentAlignment = Alignment.Center) {
            if (busy) CircularProgressIndicator(Modifier.size(15.dp), color = C.PowerLine, strokeWidth = 1.5.dp)
            else Icon(painterResource(R.drawable.ic_list_export), ui("导出"), Modifier.size(17.dp), tint = C.Text)
        }
    }
}
