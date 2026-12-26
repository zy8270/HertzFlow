package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SignalLogTest {
    @Test fun overlayFollowsTheSelectedRadioAndKeepsTheMinusSign() {
        val frame = SignalFrame(1, "5G", listOf(
            Radio("卡1", "", values = mapOf("SS-RSRP dBm" to -93.0, "RSRP dBm" to -112.0)),
            Radio("卡2", "", values = mapOf("RSRP dBm" to -113.0)),
            Radio("Wi-Fi", "", values = mapOf("RSSI dBm" to -68.0)),
            Radio("定位", "", values = mapOf("精度 m" to 6.5, "纬度 °" to 30.0))
        ))
        assertEquals(SignalReading("卡1", "-93", "dBm", 4), signalReading(frame, 0))
        assertEquals(SignalReading("卡2", "-113", "dBm", 2), signalReading(frame, 1))
        assertEquals(SignalReading("Wi-Fi", "-68", "dBm", 3), signalReading(frame, 2))
        assertEquals(SignalReading("定位", "6.5", "m", 3), signalReading(frame, 3))
        assertEquals(SignalReading("卡2", "—", "dBm", 0), signalReading(null, 1))
    }

    @Test fun strongerSignalDrawsHigherAndTicksMatch() {
        val axis = requireNotNull(signalAxis(listOf(-85.0, -105.0, -130.0), true))
        assertTrue(axis.y(-85.0) < axis.y(-105.0))
        assertTrue(axis.y(-105.0) < axis.y(-130.0))
        assertTrue(axis.tick(0) > axis.tick(4))
        for (i in 0..4) assertEquals(i / 4f, axis.y(axis.tick(i)), 0.00001f)
        val quality = requireNotNull(signalAxis(listOf(-11.0, 7.0), false))
        assertTrue(quality.y(7.0) < quality.y(-11.0))
        assertNull(signalAxis(emptyList(), true))
    }

    @Test fun signalWindowFollowsLiveAndBoundsHistory() {
        assertEquals(SignalWindow(90000, 150000), signalWindow(10000, 150000, 60000, null))
        assertEquals(SignalWindow(10000, 70000), signalWindow(10000, 150000, 60000, 20000))
        assertEquals(SignalWindow(30000, 90000), signalWindow(10000, 150000, 60000, 90000))
        assertEquals(SignalWindow(90000, 150000), signalWindow(140000, 150000, 60000, 10000))
    }

    @Test fun signalControlsStayOrderedWhenRadioTypeChanges() {
        val keys = signalKeys(0, setOf("CQI", "SS-RSRQ dB", "RSRP dBm"))
        assertEquals(listOf("SS-RSRP dBm", "SS-RSRQ dB", "SS-SINR dB",
            "RSRP dBm", "RSRQ dB", "RSSNR dB", "CQI"), keys)
        assertEquals("RSSI dBm", signalKeys(2, emptySet()).first())
        assertEquals("速度 km/h", signalKeys(3, emptySet()).first())
    }

    @Test fun skyOrientationAndSpeedUnits() {
        assertEquals("🇨🇳" to "北斗", skySystems.values.first())
        assertEquals("🇺🇸" to "GPS", skySystems[1])
        assertEquals(-1f, skyPosition(0f, 0f).second, 0.0001f)
        assertEquals(1f, skyPosition(90f, 0f).first, 0.0001f)
        assertEquals(0.5f, skyPosition(180f, 45f).second, 0.0001f)
        assertEquals(0f, skyPosition(255f, 90f).first, 0.0001f)
        assertEquals(36.0, speedKmh(10f)!!, 0.0001)
        assertEquals(0.0, speedKmh(0f)!!, 0.0001)
        assertNull(speedKmh(-1f))
        assertNull(speedKmh(Float.NaN))
    }

    @Test fun listReadsEverySampleInReverseAcrossPages() {
        val file = File.createTempFile("signal", ".jsonl")
        try {
            file.bufferedWriter().use { writer ->
                repeat(1300) { i ->
                    writer.appendLine(SignalFrame(i * 2000L, "移动网络", listOf(
                        Radio("定位", "已定位", values = mapOf("速度 km/h" to i.toDouble())))).encode())
                }
                writer.append("[partial")
            }
            val first = file.signalPage(Long.MAX_VALUE, Long.MAX_VALUE, 1000L, 900)
            val next = file.signalPage(first.cursor, first.rows.last().time, 1000L, 900)
            assertEquals(0L, next.cursor)
            assertEquals((1299 downTo 0).map { it * 2000L }, (first.rows + next.rows).map { it.time })
            val coarse = file.signalPage(Long.MAX_VALUE, Long.MAX_VALUE, 10000L, 5)
            assertEquals(listOf(1299, 1294, 1289, 1284, 1279), coarse.rows.map { (it.time / 2000).toInt() })
        } finally {
            file.delete()
        }
    }

    @Test fun unavailableValuesAreGaps() {
        assertNull(Int.MAX_VALUE.validSignal())
        assertNull(Int.MIN_VALUE.validSignal())
        assertEquals(0, 0.validSignal())
        assertEquals(-109, (-109).validSignal())
    }

    @Test fun wifiChannelHandlesBandEdges() {
        assertEquals(1, wifiChannel(2412))
        assertEquals(14, wifiChannel(2484))
        assertEquals(36, wifiChannel(5180))
        assertEquals(2, wifiChannel(5935))
        assertEquals(1, wifiChannel(5955))
        assertNull(wifiChannel(-1))
    }

    @Test fun csvEscapesNamesAndPreservesNumbers() {
        assertEquals("\"a\"\"b,c\"", csvField("a\"b,c"))
        assertEquals("\"'=1+1\"", csvField("=1+1"))
        assertEquals("\"-94.5\"", csvField("-94.5"))
    }

    @Test fun dualSimAndLocationSurviveAnInterruptedWrite() {
        val frame = SignalFrame(123L, "Wi-Fi", listOf(
            Radio("卡1", "NR", "主服务\nPCI 12", mapOf("SS-RSRP dBm" to -92.0)),
            Radio("卡2", "LTE", values = mapOf("RSRQ dB" to -11.0)),
            Radio("Wi-Fi", "test,ap"),
            Radio("定位", "GPS", values = mapOf("经度 °" to 103.123456))
        ))
        val file = File.createTempFile("signal", ".jsonl")
        try {
            file.writeText(frame.encode() + "\n[123,")
            assertEquals(listOf(frame), file.history())
            file.bufferedWriter().use { out ->
                repeat(2400) { out.appendLine(frame.copy(time = it.toLong()).encode()) }
            }
            val history = file.history()
            assertTrue(history.size <= 1201)
            assertEquals(0L, history.first().time)
            assertEquals(2399L, history.last().time)
        } finally {
            file.delete()
        }
    }
}
