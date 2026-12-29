package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test

class WifiSpectrumTest {
    @Test fun headerSeparatesBandFromNegotiatedGeneration() {
        assertEquals("2.4G", wifiBandTag(2437))
        assertEquals("5G", wifiBandTag(5180))
        assertEquals("6G", wifiBandTag(5935))
        assertEquals("4", wifiGenerationTag("Wi-Fi 4 · 802.11n"))
        assertEquals("5", wifiGenerationTag("Wi-Fi 5"))
        assertEquals("6", wifiGenerationTag(wifiProtocol(android.net.wifi.ScanResult.WIFI_STANDARD_11AX, 2437)))
        assertEquals("6E", wifiGenerationTag(wifiProtocol(android.net.wifi.ScanResult.WIFI_STANDARD_11AX, 5955)))
        assertEquals("7", wifiGenerationTag("Wi-Fi 7"))
        assertNull(wifiBandTag(null))
        assertNull(wifiBandTag(0))
        assertNull(wifiGenerationTag("802.11a/b/g"))
        assertNull(wifiGenerationTag(null))
    }

    @Test fun upgradedWifiLayoutPreservesManualOrderOnly() {
        val page = PanelPage.WIFI
        val old = "CONNECTION,CHART,SPECTRUM,HOTSPOTS"
        assertEquals(SignalPanel.CHART, page.visible(page.decode("auto,$old"), true, false, null).first())
        assertEquals(SignalPanel.CONNECTION, page.visible(page.decode("manual,$old"), true, false, null).first())
    }

    @Test fun layoutFollowsLiveConnectionEvenWhileInspectingHistory() {
        fun signalPanels(wifi: Boolean, connected: Boolean, inspecting: Boolean) =
            (if (wifi) PanelPage.WIFI else PanelPage.SIM1).run { visible(decode(null), connected, inspecting, null) }
        assertEquals(listOf(SignalPanel.SPECTRUM, SignalPanel.HOTSPOTS, SignalPanel.CHART), signalPanels(true, false, false))
        assertEquals(listOf(SignalPanel.CHART, SignalPanel.CONNECTION, SignalPanel.SPECTRUM, SignalPanel.HOTSPOTS),
            signalPanels(true, true, false))
        assertEquals(listOf(SignalPanel.SPECTRUM, SignalPanel.HOTSPOTS, SignalPanel.CHART, SignalPanel.CONNECTION),
            signalPanels(true, false, true))
        assertEquals(PanelPage.SIM1.defaults, signalPanels(false, true, false))
    }

    @Test fun archivedFrequencyDoesNotReappearInChart() {
        val keys = signalKeys(2, setOf("频率 MHz", "RSSI dBm"))
        assertEquals(listOf("RSSI dBm", "链路 Mbps", "接收 Mbps", "发送 Mbps", "下行 Mbps", "上行 Mbps", "网关延迟 ms", "公网延迟 ms", "网关丢包率 %", "公网丢包率 %"), keys)
        assertEquals(6, wifiChannel(2437))
    }

    @Test fun wifiStandardsAndSecurityReflectAndroidConnection() {
        assertEquals("Wi-Fi 6E · 802.11ax", wifiProtocol(android.net.wifi.ScanResult.WIFI_STANDARD_11AX, 5955))
        assertEquals("Wi-Fi 4 · 802.11n", wifiProtocol(android.net.wifi.ScanResult.WIFI_STANDARD_11N, 2437))
        assertEquals("WPA3-SAE", wifiSecurity(android.net.wifi.WifiInfo.SECURITY_TYPE_SAE))
        assertNull(wifiSecurity(-1))
    }

    private fun point(mac: String, mhz: Int, dbm: Int, name: String = "lab") =
        Hotspot(name, mac, null, dbm, mhz, 20, 0, 0, "Wi-Fi 6", false)

    @Test fun filterBeforeGroupingAndKeepHiddenNetworksSeparate() {
        val points = listOf(point("a", 5180, -40), point("b", 2412, -56),
            point("c", 2437, -72, ""), point("d", 2437, -65, ""))
        assertEquals(listOf("a","b","d","c"), points.visibleHotspots(WifiBand.entries.toSet(), true).map { it.mac })
        assertEquals(listOf("a","d","c"), points.visibleHotspots(WifiBand.entries.toSet(), false).map { it.mac })
        assertEquals(listOf("b","d","c"), points.visibleHotspots(setOf(WifiBand.LOW), false).map { it.mac })
        assertEquals(WifiBand.SIX, point("e", 5955, -40).band)
    }

    @Test fun wideChannelsUseCenterFrequenciesAndPreserveSeparation() {
        val low = point("a", 2437, -45)
        val wide = point("b", 5180, -62).copy(center = 5210, width = 80, secondCenter = 5775)
        assertEquals(listOf(2427..2447), low.spans())
        assertEquals(listOf(5170..5250, 5735..5815), wide.spans())
        assertEquals(listOf(2402..2482, 5170..5250, 5735..5815), spectrumRanges(listOf(low, wide)))
        assertEquals(36, wide.channel)
        assertEquals("80+80", wide.bandwidth)
    }

    @Test fun vendorMatchUsesLongestPrefixAndSkipsRandomizedAddresses() {
        val prefixes = mapOf("001122" to "basic", "0011223" to "specific", "021122" to "private")
        assertEquals("specific", lookupVendor("00:11:22:33:44:55", prefixes))
        assertEquals("basic", lookupVendor("00:11:22:a3:44:55", prefixes))
        assertNull(lookupVendor("02:11:22:33:44:55", prefixes))
    }
}
