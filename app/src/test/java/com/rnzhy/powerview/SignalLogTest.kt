package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SignalLogTest {
    @Test fun notificationTitleFollowsDisplayedSource() {
        assertEquals("功率记录中", notificationTitle(false, true, true))
        assertEquals("功率记录中", notificationTitle(false, false, false))
        assertEquals("信号记录中", notificationTitle(true, true, false))
        assertEquals("信号记录中（含定位）", notificationTitle(true, true, true))
        assertEquals("信号预览", notificationTitle(true, false, false))
    }

    @Test fun notificationShowsReadingWithoutRepeatingRecordingTitle() {
        val reading = SignalReading("卡1", "-88", "dBm", 4)
        assertEquals("卡1 -88dBm", reading.notificationText(true, null))
        assertEquals("卡1 -88dBm 预览", reading.notificationText(false, null))
        assertEquals("卡1 -88dBm 重试", reading.notificationText(true, "IO"))
    }

    @Test fun signalBubbleAlwaysAboveFingerEvenOutsideWindow() {
        for (finger in -50..300) for (height in listOf(30, 100, 250)) {
            assertEquals(finger - 32, signalBubbleTop(finger, height, 32) + height)
        }
        assertEquals(-132, signalBubbleTop(0, 100, 32))
    }

    @Test fun inspectOnlyPointsOnVisibleSeries() {
        fun frame(time: Long, key: String) = SignalFrame(time, "", listOf(
            Radio("SIM", "", "", mapOf(key to -80.0))))
        val data = listOf(frame(100, "RSSI"), frame(200, "RSRP"), frame(300, "RSSI"))
        assertEquals(300L, nearestSignalPoint(data, 0, setOf("RSSI"), 210)?.time)
        assertNull(nearestSignalPoint(data, 0, emptySet(), 100))
        assertNull(nearestSignalPoint(data, 1, setOf("RSSI"), 100))
    }

    @Test fun launchPreservesEachSourceAcrossExit() {
        for (mask in 0..15) {
            val disabled = setOf("a", "b").filterIndexed { i, _ -> mask and (4 shl i) != 0 }.toSet()
            val previous = AppSettings(recordBattery = mask and 1 != 0, recordSignal = mask and 2 != 0,
                userStopped = true, disabledPlugs = disabled)
            assertEquals(previous.copy(userStopped = false), previous.forNewLaunch())
        }
        assertFalse(AppSettings().forNewLaunch().signalSelected)
        assertTrue(AppSettings(signalSelected = true).forNewLaunch().signalSelected)
        assertEquals(true, AppSettings().forNewLaunch().recordSignal)
    }

    @Test fun interruptedLogBacksOffResetsAndRespectsStop() = kotlinx.coroutines.runBlocking {
        val waits = mutableListOf<Long>()
        var attempts = 0
        retrySignalLog({ attempts < 4 }, {}, { waits.add(it) }) { onWrite ->
            attempts++
            if (attempts == 3) onWrite()
            throw java.io.IOException()
        }
        assertEquals(listOf(5000L, 10000L, 5000L), waits)
        assertEquals(4, attempts)
    }

    @Test fun overlayShowsOnlyRetryLabel() {
        assertEquals("dBm", signalOverlayUnit("dBm", true, null))
        assertEquals("dBm", signalOverlayUnit("dBm", false, null))
        assertEquals("", signalOverlayUnit("", false, null))
        assertEquals("dBm 重试", signalOverlayUnit("dBm", true, "IO"))
    }

    @Test fun recordingLabelDistinguishesPreviewAndRetry() {
        assertEquals("预览", signalRecordingLabel(false, null))
        assertEquals("重试", signalRecordingLabel(true, "IO"))
        assertEquals("记录", signalRecordingLabel(true, null))
    }

    @Test fun diagnosticTraceExpiresAndOnlyDumpsRequestedWindow() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val trace = TraceFiles(dir)
            val now = 172800000L
            trace.append(now - 86400000, "expired")
            trace.append(now - 86340000, "yesterday")
            trace.append(now - 65000, "past")
            trace.append(now - 1000, "recent")
            val normal = File(dir, "history.jsonl").apply { writeText("keep") }
            trace.prune(now)
            assertFalse(File(dir, "86400000.trace").exists())
            assertTrue(normal.exists())
            fun dump(offset: Int, duration: Int) = java.io.StringWriter().also {
                TraceFiles(dir).dump(now, offset, duration, java.io.PrintWriter(it))
            }.toString()
            assertEquals("172799000 recent", dump(0, 1).trim())
            assertEquals("172735000 past", dump(1, 1).trim())
            assertTrue("yesterday" in dump(1438, 2))
            assertTrue(dump(1440, 60).isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun distinguishRepeatedMeasurementCachedMeasurementAndStoppedSampler() {
        fun sample(frameTime: Long, measured: Long?) = SignalFrame(frameTime, "", listOf(
            Radio("卡1", "", values = mapOf("SS-RSRP dBm" to -93.0), measuredAtMs = measured)))
        val first = liveReading(sample(1000, 1000), 0, 1000, 1000)
        val cached = liveReading(sample(2000, 1000), 0, 2000, 2000)
        assertEquals(first, cached)
        val repeated = liveReading(sample(3000, 3000), 0, 3000, 3000)
        assertEquals(first.number, repeated.number)
        assertNotEquals(first, repeated)
        assertEquals(CellHealth.FRESH, repeated.health)
        assertEquals(CellHealth.WAITING, liveReading(sample(8000, 1000), 0, 8000, 8000).health)
        val expired = liveReading(sample(21000, 1000), 0, 21000, 21000)
        assertEquals(CellHealth.EXPIRED, expired.health)
        assertEquals("—", expired.number)
        assertEquals(CellHealth.STOPPED, liveReading(sample(1000, 1000), 0, 21000, 21000).health)
        assertEquals(CellHealth.UNKNOWN, liveReading(sample(21000, null), 0, 21000, 21000).health)
    }

    @Test fun onlyNewerSameMetricCanReplaceServingMeasurement() {
        val key = "SS-RSRP dBm"
        val values = mutableMapOf(key to -93.0)
        val times = mutableMapOf(key to 2000L)
        mergeCellReport(values, times, mapOf(key to -100.0), 1000, 2500)
        assertEquals(-93.0, values[key])
        mergeCellReport(values, times, mapOf(key to -106.0), 3000, 3100)
        assertEquals(-106.0, values[key])
        assertEquals(3000L, times[key])
        mergeCellReport(values, times, mapOf("RSRP dBm" to -80.0), 4000, 4100)
        assertEquals(3000L, times[key])
        val lte = mutableMapOf("RSRP dBm" to -106.0)
        mergeCellReport(lte, mutableMapOf(), mapOf(key to -93.0), 1000, 21000)
        assertFalse(key in lte)
    }

    @Test fun skyLeadsBelowTenOrWhenSpeedIsUnavailable() {
        fun locationPanels(kmh: Double?) = PanelPage.LOCATION.run { visible(decode(null), false, false, kmh) }
        val skyFirst = listOf(SignalPanel.SKY, SignalPanel.CHART, SignalPanel.INFO)
        val chartFirst = listOf(SignalPanel.CHART, SignalPanel.SKY, SignalPanel.INFO)
        for (kmh in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, -1.0, 0.0, 9.99)) {
            assertEquals(skyFirst, locationPanels(kmh))
        }
        assertEquals(chartFirst, locationPanels(10.0))
        assertEquals(chartFirst, locationPanels(72.5))
    }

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
        assertEquals(SignalReading("定位", "—", "km/h", 3), signalReading(frame, 3))
        assertEquals(SignalReading("卡2", "—", "dBm", 0), signalReading(null, 1))
    }

    @Test fun locationOverlayOnlyDisplaysSpeedIncludingRealZero() {
        fun reading(speed: Double?): SignalReading {
            val metrics = mutableMapOf("海拔 m" to 200.0, "精度 m" to 12.0)
            if (speed != null) metrics["速度 km/h"] = speed
            val radios = List(4) { Radio("定位", "", values = metrics) }
            return signalReading(SignalFrame(1L, "", radios), 3)
        }
        assertEquals(SignalReading("定位", "—", "km/h", 3), reading(null))
        assertEquals("—", reading(Double.NaN).number)
        assertEquals("0.0", reading(0.0).number)
        assertEquals("54.2", reading(54.2).number)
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

    @Test fun signalPanAccumulatesSmallDeltasAndReturnsToLive() {
        val limit = maxHistoryOffset(1200000, 0L, 300000)
        var offset = 0L
        repeat(40) { offset = ChartGesture.Pan(6000).nextOffset(offset, limit) }
        assertEquals(240000L, offset)
        assertEquals(ChartGesture.Pan(240000).nextOffset(0, limit), offset)
        repeat(20) { offset = ChartGesture.Pan(-6000).nextOffset(offset, limit) }
        assertEquals(120000L, offset)
        assertEquals(0L, ChartGesture.Pan(-150000).nextOffset(offset, limit))
        assertEquals(limit, ChartGesture.Pan(1200000).nextOffset(offset, limit))
    }

    @Test fun zoomKeepsLiveEdgeOrHistoryCenterForBothSources() {
        val zoom = ChartGesture.Zoom(60000, 120000)
        assertEquals(0L, zoom.nextOffset(0, 900000))
        assertEquals(150000L, zoom.nextOffset(30000, 900000))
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
