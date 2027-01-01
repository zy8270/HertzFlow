package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test

class PanelLanguageTest {
    private fun plug(id: String) = MiDevice(id, "客厅", "test", "", "", "", false)

    @Test fun panelIdsSurviveDeviceChanges() {
        val plugs = (1..45).map { plug(it.toString()) }
        val items = homePanels(plugs + plugs.first())
        assertEquals(51, items.size)
        assertEquals(items.size, items.distinctBy { it.id }.size)
        for (tab in 0..3) assertEquals(tab, selectedPanel(items, true, tab, "45").page?.tab)
        assertEquals("plug_45", selectedPanel(items, false, 3, "45").id)
        assertEquals("battery", selectedPanel(items, false, 0, "gone").id)
        assertEquals("battery", selectedPanel(items, false, 2, null).id)
    }

    @Test fun manualChoiceOverridesSystem() {
        assertFalse(useEnglish("", "zh"))
        assertTrue(useEnglish("", "en"))
        assertTrue(useEnglish("", "fr"))
        assertTrue(useEnglish("en", "zh"))
        assertFalse(useEnglish("zh", "en"))
    }

    @Test fun languageSwitchKeepsSelectionAndDataKeys() {
        val before = AppLanguage.english.value
        try {
            AppLanguage.english.value = false
            val original = homePanels(listOf(plug("1")))
            val readout = SignalReadout(2, listOf(WIFI_PING), mapOf(WIFI_PING to 5.2), false)
            assertEquals("网关延迟 ms", readout.reading(WIFI_PING).label)
            AppLanguage.english.value = true
            val english = homePanels(listOf(plug("1")))
            assertEquals(original.map { it.id }, english.map { it.id })
            assertEquals(listOf("SIM 1", "SIM 2", "Wi-Fi", "Location", "Tools", "Battery", "客厅"), english.map { it.label })
            assertEquals("Recording power", notificationTitle(false, true, false))
            assertEquals("Gateway ms", readout.reading(WIFI_PING).label)
            assertEquals("5.2", readout.reading(WIFI_PING).text)
            assertEquals("Power", Metric.POWER.label)
            assertEquals("Wi-Fi · Internet verified", signalText("Wi-Fi · 互联网已验证"))
            assertEquals("移动网络", Radio("Wi-Fi", "移动网络", "BSSID  00").displayStatus())
            assertTrue(signalKeys(2, emptySet()).all { key -> ui(key).none { it in '一'..'鿿' } })
            AppLanguage.english.value = false
            assertEquals("功率", Metric.POWER.label)
            assertEquals("卡 1", PanelPage.SIM1.title)
        } finally {
            AppLanguage.english.value = before
        }
    }
}
