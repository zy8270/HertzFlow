package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test

class HomeDisplayTest {
    @Test fun hotspotCopyKeepsRowsAndIncludesOffscreenColumns() {
        val ap = Hotspot("A中\nB\tC", "aa:bb:cc:dd:ee:ff", "厂商", -60, 2412, 20, 0, 0, "Wi-Fi 4", true)
        val other = ap.copy(name = "another network", mac = "00:11:22:33:44:55")
        val text = hotspotTableText(listOf(ap, other))
        assertEquals(3, text.lines().size)
        assertTrue(text.lines()[1].contains("A中 B C"))
        assertTrue(text.lines()[2].contains(other.mac))
        assertTrue(text.lines().last().endsWith("Wi-Fi 4"))
        assertEquals(listOf("A中 B C", ap.mac, "厂商", "-60", "2412", "1", "20", "Wi-Fi 4"),
            ap.copyText().split("\t"))
    }

    @Test fun signalFullscreenUsesTheSelectedMetricAndSource() {
        val values = mapOf("SS-RSRP dBm" to -105.0, "SS-SINR dB" to 7.0)
        val sim = SignalReadout(1, values.keys.toList(), values, false)
        assertEquals("卡 2", sim.title)
        assertEquals(HeadlineValue("-105", "dBm", "SS-RSRP dBm"), sim.reading(""))
        assertEquals("7", sim.reading("SS-SINR dB").text)
        assertEquals("—", sim.reading("RSRQ dB").text)
        val gps = SignalReadout(3, emptyList(), mapOf("速度 km/h" to 12.5), true)
        assertEquals("定位 · 历史", gps.title)
        assertEquals(HeadlineValue("12.5", "km/h", "速度 km/h"), gps.reading(""))
        assertEquals("", gps.reading("可见卫星").unit)
    }

    @Test fun clipboardKeepsNetworkNameAndMultilineDetails() {
        val fields = linkedMapOf("SSID" to "5G / 家", "DNS" to "1.1.1.1\n::1")
        assertEquals("SSID：5G / 家\nDNS：1.1.1.1\n::1", wifiClipboard(fields))
    }

    @Test fun ordersPersistIndependentlyAndIgnoreUnknownPanels() {
        val pages = PanelPage.entries
        assertEquals(4, pages.map { it.key }.distinct().size)
        val saved = pages.associate { it.key to it.decode(null).move(0, 1).encode() }
        for (page in pages) {
            val manual = page.decode(saved[page.key])
            assertFalse(manual.automatic)
            assertEquals(page.defaults[1], manual.panels.first())
            assertEquals(manual, manual.move(0, -1))
            assertEquals(page.defaults, page.decode(null).panels)
        }
        val sim = PanelPage.SIM2.decode("manual,NEIGHBORS,SKY,NEIGHBORS,OLD")
        assertEquals(listOf(SignalPanel.NEIGHBORS, SignalPanel.CHART, SignalPanel.INFO), sim.panels)
    }

    @Test fun manualOrdersSurviveConnectionAndSpeedChanges() {
        val gps = PanelPage.LOCATION
        val fixed = gps.decode(null).move(2,-2)
        assertEquals(fixed.panels, gps.visible(fixed,false,false,null))
        assertEquals(fixed.panels, gps.visible(fixed,false,true,60.0))
        val wifi = PanelPage.WIFI
        val order = wifi.decode(null).move(0,2)
        assertEquals(order.panels - SignalPanel.CONNECTION, wifi.visible(order,false,false,null))
        assertEquals(order.panels, wifi.visible(order,true,false,null))
        assertEquals(order.panels, wifi.visible(order,false,true,null))
    }

    @Test fun choosingAnotherMetricOnlyUnfreezesItsOwnSource() {
        val state = HeadlineState()
        val sample = HeadlineValue("-105", "dBm", "RSRP dBm")
        state.frozen["signal_0"] = sample
        state.frozen["signal_1"] = sample
        state.select("signal_0","RSSNR dB")
        assertNull(state.frozen["signal_0"])
        assertEquals(sample, state.frozen["signal_1"])
        assertNull(state.choices["signal_1"])
    }

    @Test fun batteryCalibrationAndPlugFallbackMatchChartUnits() {
        val battery = PowerInfo(PowerDirection.DISCHARGING, ChargingType.NONE, 4.0, 8000,
            4000, 4000, -500, 82, 26.5, false, false, 0)
        val scale = DisplayScale(2f, 1000f)
        val sample = PowerSample(0, 4000, -500, 0.002f, 26.5f, 82)
        Metric.entries.forEach {
            assertEquals(sample.valueOf(it,scale), batteryValue(battery,scale,it)!!, 0.0001f)
        }
        val plug = PowerSample(0, 220000, 1500000, 330f, 35f)
        assertEquals(220f, plugValue(null,plug,Metric.VOLTAGE))
        assertEquals(1.5f, plugValue(null,plug,Metric.CURRENT))
        assertNull(plugValue(null,plug,Metric.LEVEL))
        assertNull(plugValue(null,plug.copy(currentUa = PowerSample.UNSUPPORTED),Metric.CURRENT))
    }
}
