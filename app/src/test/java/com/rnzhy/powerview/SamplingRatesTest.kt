package com.rnzhy.powerview

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class SamplingRatesTest {
    @Test fun ratesPersistIndependently() {
        val data = mutableMapOf<String, Long>()
        fun read() = SamplingRates.load { key, default -> data[key] ?: default }
        assertEquals(SamplingRates(), read())
        data["sample_rate_ms"] = 3000L
        assertEquals(SamplingRates(SampleRate(30), SampleRate(30), SampleRate.SLOW), read())
        data["sample_rate_ms"] = 500L
        assertEquals(SamplingRates(SampleRate(5), SampleRate(5), SampleRate.SLOW), read())
        val rates = SamplingRates(SampleRate(1), SampleRate(3), SampleRate.NORMAL)
        rates.save { key, ms -> data[key] = ms }
        assertEquals(rates, read())
        read().copy(signal = SampleRate(1)).save { key, ms -> data[key] = ms }
        assertEquals(rates.copy(signal = SampleRate(1)), read())
    }

    @Test fun everySliderStepSurvivesReload() {
        val data = mutableMapOf<String, Long>()
        for (n in 1..30) {
            val rate = SampleRate(n)
            assertEquals(n * 100L, rate.intervalMs)
            val rates = SamplingRates(rate, SampleRate(31 - n), SampleRate(n % 30 + 1))
            rates.save { key, ms -> data[key] = ms }
            assertEquals(rates, SamplingRates.load { key, default -> data[key] ?: default })
        }
        assertEquals("0.1 秒", SampleRate(1).label)
        assertEquals("1.7 秒", SampleRate(17).label)
        assertEquals("3.0 秒", SampleRate(30).label)
        assertEquals(SampleRate.NORMAL, SampleRate.fromMs(0))
        assertEquals(SampleRate.NORMAL, SampleRate.fromMs(3100))
    }

    @Test fun rawSignalPagesKeepSamplesWithinOneSecond() {
        val file = File.createTempFile("signal", ".jsonl")
        try {
            val times = (0..19).map { it * 100L }
            file.writeText(times.joinToString("\n") { SignalFrame(it, "", emptyList()).encode() })
            val first = file.signalPage(Long.MAX_VALUE, Long.MAX_VALUE, 1000, 7)
            val next = file.signalPage(first.cursor, first.rows.last().time, 1000)
            assertEquals(times.reversed(), (first.rows + next.rows).map { it.time })
            assertEquals(1, file.signalPage(Long.MAX_VALUE, Long.MAX_VALUE, 5000).rows.size)
        } finally {
            file.delete()
        }
    }

    @Test fun cellularOverlayNeverSubstitutesRssiForRsrp() {
        val rssi = mapOf("RSSI dBm" to -80.0)
        fun reading(metrics: Map<String, Double>) = signalReading(
            SignalFrame(1L, "", listOf(Radio("卡1", "NR", values = metrics))), 0).number
        assertEquals("—", reading(rssi))
        assertEquals("-105", reading(rssi + ("SS-RSRP dBm" to -105.0)))
        assertEquals("-107", reading(rssi + ("RSRP dBm" to -107.0)))
    }
}
