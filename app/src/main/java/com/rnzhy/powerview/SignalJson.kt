package com.rnzhy.powerview

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.Writer

private fun CellRow.json() = JSONObject().apply {
    put("role", role)
    put("rat", rat)
    put("band", band)
    put("channel", channel.toIntOrNull() ?: JSONObject.NULL)
    put("frequencyMHz", frequency ?: JSONObject.NULL)
    put(when (rat) { "GSM" -> "bsic"; "WCDMA" -> "psc"; else -> "pci" }, pci.toIntOrNull() ?: JSONObject.NULL)
    put(if (rat == "NR" || rat == "LTE") "tac" else "lac", tac.toIntOrNull() ?: JSONObject.NULL)
    put("cellId", ci.toLongOrNull() ?: JSONObject.NULL)
    val prefix = if (rat == "NR") "SS-" else ""
    put(if (rat == "NR" || rat == "LTE") "${prefix}RSRP dBm" else "dBm", power.toDoubleOrNull() ?: JSONObject.NULL)
    put("${prefix}RSRQ dB", quality.toDoubleOrNull() ?: JSONObject.NULL)
    put(if (rat == "NR") "SS-SINR dB" else "RSSNR dB", sinr.toDoubleOrNull() ?: JSONObject.NULL)
}

private fun SignalFrame.pageJson(tab: Int) = JSONObject().apply {
    val radio = radios[tab]
    put("timeMs", time)
    put("network", network)
    put("source", radio.name)
    put("status", radio.status)
    put("details", radio.details)
    put("metrics", JSONObject(radio.values))
    if (tab < 2) {
        put("servingCells", JSONArray(radio.cells.filter { it.role != "邻区" }.map { it.json() }))
        put("neighbors", JSONArray(radio.cells.filter { it.role == "邻区" }.map { it.json() }))
    }
    if (tab == 3 && sky.isNotEmpty()) put("satellites", JSONArray(sky.map {
        JSONObject().put("system", it.system).put("id", it.id).put("azimuth", it.azimuth.toDouble())
            .put("elevation", it.elevation.toDouble()).put("cn0", it.strength.toDouble()).put("used", it.used)
    }))
}

internal data class SignalExport(
    val tab: Int, val window: ChartTimeline, val active: Set<String>,
    val current: SignalFrame?, val visible: List<SignalFrame>, val sources: List<File>,
) {
    fun write(out: Writer): Int {
        out.write("{\"startMs\":${window.startMs},\"endMs\":${window.endMs},\"visibleMetrics\":")
        out.write(JSONArray(active.toList()).toString())
        out.write(",\"snapshot\":")
        val snapshot = current?.takeIf { it.time in window.startMs..window.endMs } ?: visible.lastOrNull()
        out.write(snapshot?.pageJson(tab)?.toString() ?: "null")
        out.write(",\"samples\":[")
        var count = 0
        var lastTime = Long.MIN_VALUE
        fun append(frame: SignalFrame) {
            if (frame.time !in window.startMs..window.endMs || tab !in frame.radios.indices) return
            if (tab != 2 && frame.trafficOnly) return
            lastTime = frame.time
            if (count++ > 0) out.write(",")
            out.write(frame.pageJson(tab).toString())
        }
        val sky = if (tab == 3) visible.filter { it.sky.isNotEmpty() }.associateBy { it.time } else emptyMap()
        for (file in sources) {
            file.signalRange(window) { frame -> append(sky[frame.time] ?: frame) }
        }
        // 未写入文件的预览位于历史之后，不能再追加来自文件的抽样点。
        visible.filter { it.segment == 0L || (it.trafficOnly && it.time > lastTime) }.forEach(::append)
        out.write("],\"count\":$count}")
        return count
    }

    @Suppress("DEPRECATION")
    fun save(ctx: Context): String {
        val label = listOf("SIM1", "SIM2", "WiFi", "GNSS")[tab]
        val name = "HertzFlow-${label}-${window.startMs.signalTime("yyyyMMdd-HHmmss")}-${window.endMs.signalTime("yyyyMMdd-HHmmss-SSS")}.json"
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = ctx.contentResolver
            val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            try {
                requireNotNull(resolver.openOutputStream(uri)).bufferedWriter().use { check(write(it) > 0) }
                check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) > 0)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            val file = File(dir, name.removeSuffix(".json") + "-${System.currentTimeMillis()}.json")
            check(file.createNewFile())
            try {
                file.bufferedWriter().use { check(write(it) > 0) }
            } catch (e: Exception) {
                file.delete()
                throw e
            }
            return file.name
        }
        return name
    }
}
