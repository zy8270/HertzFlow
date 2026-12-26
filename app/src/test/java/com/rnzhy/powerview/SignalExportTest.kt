package com.rnzhy.powerview

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.StringWriter

class SignalExportTest {
    private fun sample(ms: Long, power: Int) = SignalFrame(ms, "NR", listOf(
        Radio("卡1", "NR", values = mapOf("SS-RSRP dBm" to power.toDouble()), cells = listOf(
            CellRow("主服务", "NR", "78", "627264", "321", "123", "31561785344", power.toString(), "-12", "3"),
            CellRow("邻区", "NR", "78", "627264", "217", "—", "—", "-110", "-11", "2")
        )),
        Radio("卡2", "otherSIM"),
        Radio("Wi-Fi", "privateSSID"),
        Radio("定位", "GPS", values = mapOf("经度 °" to 103.123456))
    ))

    @Test fun windowKeepsRawSamplesAndOnlySelectedPage() {
        val file = File.createTempFile("test", ".jsonl")
        try {
            val frames = (0..4).map { sample(it * 100L, -100 - it) }
            file.writeText(frames.joinToString("\n") { it.encode() } + "\n[partial")
            assertEquals(frames, file.history())
            val out = StringWriter()
            val request = SignalExport(0, ChartTimeline(100, 300), setOf("SS-RSRP dBm"),
                frames[2], listOf(frames[1], frames[3]).map { it.copy(segment = 1L) }, listOf(file))
            assertEquals(3, request.write(out))
            val text = out.toString()
            assertFalse(text.contains("privateSSID") || text.contains("otherSIM") || text.contains("103.123456"))
            val data = JSONObject(text)
            val rows = data.getJSONArray("samples")
            assertEquals(listOf(100L, 200L, 300L), (0..2).map { rows.getJSONObject(it).getLong("timeMs") })
            val point = data.getJSONObject("snapshot")
            assertEquals(200L, point.getLong("timeMs"))
            val cell = point.getJSONArray("servingCells").getJSONObject(0)
            assertEquals(3408.96, cell.getDouble("frequencyMHz"), 0.0001)
            assertEquals(31561785344L, cell.getLong("cellId"))
            assertEquals(217, point.getJSONArray("neighbors").getJSONObject(0).getInt("pci"))
            assertEquals(2, request.copy(sources = emptyList(), visible = listOf(frames[1], frames[3])).write(StringWriter()))
        } finally {
            file.delete()
        }
    }

    @Test fun keepsWeakestTransientSampleWithoutRepeatingPlateau() {
        val dips = SignalDips()
        dips.finish(sample(0, -100))
        dips.observe(sample(200, -109))
        dips.observe(sample(350, -125))
        dips.observe(sample(400, -110))
        assertEquals(listOf(sample(350, -125)), dips.finish(sample(500, -104)))
        dips.observe(sample(600, -110))
        assertTrue(dips.finish(sample(1000, -110)).isEmpty())
    }

    @Test fun rightDragMovesSampleToRight() {
        val old = ChartTimeline.endingAt(3000, 1000)
        val offset = ChartGesture.Pan(100).nextOffset(0, 2000)
        val moved = ChartTimeline.endingAt(3000 - offset, 1000)
        assertEquals(10f, moved.x(2500, 100f) - old.x(2500, 100f), .001f)
        assertEquals(0L, ChartGesture.Pan(-100).nextOffset(offset, 2000))
    }
}
