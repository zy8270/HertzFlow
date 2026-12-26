package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.io.File
import java.io.StringWriter
import kotlin.io.path.createTempDirectory

class SignalArchiveTest {
    @Test fun wifiUsesElapsedMillisecondsAndRejectsCounterDiscontinuities() {
        val rate = WifiTraffic()
        assertTrue(rate.update(WifiCounters("a", 0, 0, 0)).isEmpty())
        assertEquals(mapOf(WIFI_DOWN to 8.0, WIFI_UP to 2.0),
            rate.update(WifiCounters("a", 250, 250000, 62500)))
        assertEquals(0.0, rate.update(WifiCounters("a", 380, 250000, 62500))[WIFI_UP])
        assertTrue(rate.update(WifiCounters("b", 400, 999999, 999999)).isEmpty())
        assertTrue(rate.update(WifiCounters("b", 500, 50, 0)).isEmpty())
        assertTrue(rate.update(WifiCounters("b", 500, 60, 10)).isEmpty())
        assertTrue(rate.update(WifiCounters("b", 510, -1, -1)).isEmpty())
        assertTrue(rate.update(WifiCounters("b", 520, 90, 900)).isEmpty())
        assertTrue(rate.update(null).isEmpty())
        assertTrue(rate.update(WifiCounters("b", 660, 900, 9000)).isEmpty())
    }

    @Test fun wifiHistoryRetainsBothPeaksAndJsonIncludesHiddenRates() {
        val dir = createTempDirectory().toFile()
        try {
            val file = File(dir, "1000.jsonl")
            file.bufferedWriter().use { out ->
                repeat(10) { i ->
                    val radio = Radio("Wi-Fi", "AP", values = mapOf("RSSI dBm" to -60.0,
                        WIFI_DOWN to if (i == 4) 25.0 else 0.0, WIFI_UP to if (i == 7) 11.5 else 0.0))
                    out.appendLine(SignalFrame(1000L + 100 * i, "Wi-Fi", List(3) { radio }).encode())
                }
            }
            val window = ChartTimeline(1000, 1900)
            val files = listOf(file)
            val chart = files.chartFrames(window, 2, 1000)
            assertEquals(listOf(1000L, 1400L, 1700L, 1900L), chart.map { it.time })
            val out = StringWriter()
            assertEquals(10, SignalExport(2, window, setOf("RSSI dBm"), null, chart, files).write(out))
            val samples = JSONObject(out.toString()).getJSONArray("samples")
            assertEquals(11.5, samples.getJSONObject(7).getJSONObject("metrics").getDouble(WIFI_UP), 0.001)
        } finally { dir.deleteRecursively() }
    }

    private fun frame(ms: Long, dbm: Double = -99.0) =
        SignalFrame(ms, "移动网络", listOf(Radio("卡1", "服务中", values = mapOf("SS-RSRP dBm" to dbm))))

    @Test fun rangeIncludesTwoSessionsWithoutJoiningGapsOrDuplicatingTail() {
        val dir = createTempDirectory().toFile()
        try {
            val first = File(dir, "1000.jsonl")
            val second = File(dir, "90100.jsonl")
            first.bufferedWriter().use { out ->
                repeat(890) { out.appendLine(frame(1000L + 100 * it).encode()) }
                out.write("[incomplete")
            }
            second.writeText(listOf(90100L, 90200L, 90300L).joinToString("\n") { frame(it).encode() })
            val files = dir.signalFiles(second.name)
            val range = ChartTimeline(89800L, 90200L)
            val archive = files.chartFrames(range, 0, 1)
            assertEquals(listOf(89800L, 89900L, 90100L, 90200L), archive.map { it.time })
            assertEquals(listOf(1000L, 1000L, 90100L, 90100L), archive.map { it.segment })
            val merged = mergeSignals(archive, archive.takeLast(2), range)
            assertEquals(archive, merged)
            val export = SignalExport(0, range, emptySet(), null, merged, files)
            val writer = StringWriter()
            assertEquals(4, export.write(writer))
            val samples = JSONObject(writer.toString()).getJSONArray("samples")
            assertEquals(archive.map { it.time }, (0..3).map { samples.getJSONObject(it).getLong("timeMs") })
            val (page, cursor) = files.signalPage(SignalCursor(1), Long.MAX_VALUE, 1000L, 4)
            assertEquals(listOf(90300L, 90200L, 90100L, 89900L), page.map { it.time })
            assertEquals(89800L, files.signalPage(cursor, page.last().time, 1000L, 1).first.single().time)
            assertTrue(files.chartFrames(ChartTimeline(89901L, 90099L), 0, 1).isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun wideWindowRetainsDipsAndNarrowWindowReadsOriginalPoints() {
        val dir = createTempDirectory().toFile()
        try {
            val file = File(dir, "1000.jsonl")
            file.bufferedWriter().use { out ->
                repeat(3000) { out.appendLine(frame(1000L + 100 * it, if (it == 2356) -130.0 else -94.0).encode()) }
            }
            val files = listOf(file)
            val wide = files.chartFrames(ChartTimeline(1000L, 301000L), 0, 10000L)
            assertTrue(wide.size < 100)
            assertTrue(wide.any { it.time == 236600L })
            val zoom = files.chartFrames(ChartTimeline(236000L, 237000L), 0, 1)
            assertEquals((0..10).map { 236000L + it * 100 }, zoom.map { it.time })
            assertEquals("移动网络", zoom.first().network)
        } finally { dir.deleteRecursively() }
    }
}
