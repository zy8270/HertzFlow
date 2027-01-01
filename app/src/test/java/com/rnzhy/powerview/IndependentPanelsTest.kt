package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class IndependentPanelsTest {
    @Test fun everyCombinationRestoresWithoutResettingOtherSessions() {
        for (mask in 0..15) {
            var settings = AppSettings(recordSignal = false)
            val wanted = signalTabs.filter { mask and (1 shl it) != 0 }.toSet()
            wanted.forEach { settings = settings.withSignalRecording(it, true) }
            val restored = settings.forNewLaunch()
            assertEquals(wanted.isNotEmpty(), restored.recordSignal)
            val starts = restored.sessionStarts(emptyMap(), 100L)
            assertEquals(wanted, starts.keys)
            signalTabs.forEach { tab ->
                val after = restored.withSignalRecording(tab, tab !in wanted).sessionStarts(starts, 200L)
                assertEquals(starts - tab, after - tab)
                assertEquals(if (tab in wanted) null else 200L, after[tab])
            }
        }
        assertEquals(signalTabs, AppSettings(recordSignal = true).sessionStarts(emptyMap(), 1L).keys)
    }

    @Test fun statusUsesOnlyTheSelectedSession() {
        val rate = SampleRate(20)
        val starts = AppSettings(recordSignal = true).sessionStarts(mapOf(0 to 1000L), 3601000L)
        assertEquals(ui("● 已记录 ") + "01:01:02", signalSessionStatus(starts[0], 3663000L, null, rate))
        assertEquals(ui("● 已记录 ") + "00:01:02", signalSessionStatus(starts[1], 3663000L, null, rate))
        assertEquals(ui("● 已记录 ") + "00:00:00", signalSessionStatus(starts[2], null, null, rate))
        assertEquals(ui("信号记录中断 · 正在重试"), signalSessionStatus(starts[3], null, "error", rate))
        assertTrue(signalSessionStatus(null, 3663000L, null, rate).contains(rate.label))
    }

    @Test fun aPanelLogOnlyContainsItsOwnRadio() {
        val sample = SignalFrame(100, "NR", listOf(Radio("卡1", "one"), Radio("卡2", "two"),
            Radio("Wi-Fi", "ssid", values = mapOf("RSSI dBm" to -50.0, WIFI_PING to 22.0)),
            Radio("定位", "gps", values = mapOf("经度 °" to 103.0))))
        for (tab in signalTabs) {
            val frame = decodeSignal(sample.forPanel(tab)!!.encode())
            assertEquals(listOf(sample.radios[tab]), frame.radios.filter { it.name.isNotEmpty() })
            assertFalse(frame.trafficOnly)
        }
        val traffic = sample.radios[2].trafficPoint(101, "Wi-Fi")!!
        assertTrue(traffic.forPanel(2)!!.trafficOnly)
        assertNull(traffic.forPanel(0))
        assertNull(traffic.forPanel(3))
    }

    @Test fun legacyLogsAreSharedAndNewFilesAreSeparate() {
        val dir = createTempDirectory().toFile()
        try {
            File(dir, "1.jsonl").writeText("legacy")
            for (tab in signalTabs) File(dir.panelDir(tab), "2.jsonl").writeText(tab.toString())
            for (tab in signalTabs) {
                assertEquals(listOf("legacy", tab.toString()), dir.panelFiles(tab, null).map { it.readText() })
                assertEquals(dir.panelDir(tab), dir.panelFiles(tab, "3.jsonl").last().parentFile)
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun dragUsesStableIdsAndAppendsNewDevices() {
        val first = MiDevice("1", "a", "", "", "", "", false)
        val old = homePanels(listOf(first)).map { it.id }
        val order = old.moved(6, 0)
        assertEquals("plug_1", order.first())
        assertEquals(old, order.moved(0, 6))
        val updated = homePanels(listOf(first.copy(did = "2"), first.copy(name = "b")), order)
        assertEquals(order + "plug_2", updated.map { it.id })
        assertEquals(order.drop(1), homePanels(emptyList(), order).map { it.id })
    }

    @Test fun onlyEnabledSimSlotsAppearAndSelectionAlwaysResolves() {
        for (slots in listOf(emptySet(), setOf(0), setOf(1), setOf(0, 1))) {
            val panels = homePanels(emptyList(), slots = slots)
            assertEquals(slots + setOf(2, 3), panels.mapNotNull { it.page?.tab }.toSet())
            assertEquals("battery", panels.first().id)
            assertEquals("tools", panels.last().id)
            for (preferred in 0..3) {
                val tab = slots.visibleSignalTab(preferred)
                assertEquals(tab, selectedPanel(panels, true, tab, null).page?.tab)
                if (preferred in slots || preferred >= 2) assertEquals(preferred, tab)
                else assertEquals(slots.firstOrNull() ?: 2, tab)
            }
        }
    }

    @Test fun reenabledSimKeepsItsPositionAfterReorderingOtherPanels() {
        val original = homePanels(emptyList()).map { it.id }.moved(2, 3)
        val visible = homePanels(emptyList(), original, setOf(0)).map { it.id }.moved(0, 2)
        val saved = visible.withHiddenSims(original)
        assertEquals(signalHeadlineKey(1), saved[3])
        assertEquals(visible, homePanels(emptyList(), saved, setOf(0)).map { it.id })
        assertEquals(saved, homePanels(emptyList(), saved).map { it.id })
    }

    @Test fun swipeUsesVisibleOrderAndStopsAtEnds() {
        val panels = homePanels(emptyList(), listOf("battery", signalHeadlineKey(1)), setOf(1))
        val first = panels.first()
        assertEquals("battery", first.id)
        val second = panels.swipeTarget(first, -64f, 5f, 48f)!!
        assertEquals(1, second.page?.tab)
        assertEquals(first, panels.swipeTarget(second, 75f, 3f, 48f))
        assertEquals(2, panels.swipeTarget(second, -80f, 5f, 48f)?.page?.tab)
        assertNull(panels.swipeTarget(first, 80f, 2f, 48f))
        assertNull(panels.swipeTarget(panels.last(), -80f, 2f, 48f))
        assertNull(panels.swipeTarget(first, -30f, 1f, 48f))
        assertNull(panels.swipeTarget(first, -70f, 72f, 48f))
    }

    @Test fun onlyPublicLossButtonIsHiddenByDefault() {
        val hidden = defaultHiddenMetrics(signalHeadlineKey(2))
        assertEquals(setOf(PUBLIC_LOSS), hidden)
        val visible = signalKeys(2, emptySet()) - hidden
        assertEquals(9, visible.size)
        assertTrue(WIFI_LOSS in visible)
        assertTrue(visible.containsAll(listOf(WIFI_PING, PUBLIC_PING, WIFI_UP, WIFI_DOWN)))
        for (source in listOf(signalHeadlineKey(0), signalHeadlineKey(1), signalHeadlineKey(3),
            powerHeadlineKey(null), powerHeadlineKey("1"))) assertTrue(defaultHiddenMetrics(source).isEmpty())
    }

    @Test fun refreshKeepsLocalOrderEvenWhenADeviceTemporarilyDisappears() {
        fun plug(id: String) = MiDevice(id, "same", "", "", "", "", false)
        val order = listOf("b", "a", "c")
        val refreshed = listOf(plug("c"), plug("a"), plug("b").copy(name = "new"))
        assertEquals(order, updatedPlugOrder(order, refreshed))
        val next = updatedPlugOrder(order, listOf(plug("e"), plug("c"), plug("d"), plug("a")))
        assertEquals(order + listOf("d", "e"), next)
        assertEquals(next, updatedPlugOrder(next, refreshed.reversed() + plug("a")))
        assertEquals(updatedPlugOrder(emptyList(), refreshed), updatedPlugOrder(emptyList(), refreshed.reversed()))
    }

    @Test fun plugRowSeparatesRecordingFromPowerAndSwitchState() {
        val live = PlugLive("a", true, PlugReading(220f, .1f, 22f, 220, 100, 22), 20f, "LAN", 5, 1)
        assertEquals("22.0 W", plugRowReading(live, true))
        assertNull(plugRowReading(live, false))
        assertNull(plugRowReading(live.copy(switchOn = false), false))
        assertNull(plugRowReading(null, false))
        assertEquals("—", plugRowReading(live.copy(transport = "离线"), true))
        assertEquals("—", plugRowReading(null, true))
    }

    @Test fun stoppedPlugOnlyPollsTheSwitch() {
        val profile = PlugProfile("test", 2, 1, 5, 6, 5, 7, 5, 8, 5, 9, 1f, 1f, 1f)
        assertEquals(listOf(2 to 1), profile.pollProperties(false))
        assertEquals(profile.propRefs, profile.pollProperties(true))
        assertTrue(profile.copy(switchPiid = -1).pollProperties(false).isEmpty())
    }
}
