package com.rnzhy.powerview

import org.junit.Assert.assertEquals
import org.junit.Test

class PowerDemandTest {
    private val devices = listOf("a", "b")
    private val off = AppSettings(recordBattery = false, disabledPlugs = devices.toSet())

    @Test fun hiddenPanelsDoNotPreview() {
        for (did in devices + "") {
            assertEquals(PowerDemand(false, null), off.copy(miActiveDid = did).powerDemand(devices, false))
        }
    }

    @Test fun previewOnlySelectedSource() {
        val plug = off.copy(miActiveDid = "a")
        assertEquals(PowerDemand(false, "a"), plug.powerDemand(devices, true))
        assertEquals(PowerDemand(false, null), plug.copy(signalSelected = true).powerDemand(devices, true))
        assertEquals(PowerDemand(true, null), off.powerDemand(devices, true))
        assertEquals(PowerDemand(true, null), plug.powerDemand(emptyList(), true))
    }

    @Test fun recordingContinuesWithoutDuplicatePreview() {
        val on = AppSettings(miActiveDid = "a", recordBattery = true, disabledPlugs = setOf("b"))
        for (visible in listOf(true, false)) {
            assertEquals(PowerDemand(true, null), on.powerDemand(devices, visible))
        }
        assertEquals(PowerDemand(true, "b"), on.copy(miActiveDid = "b").powerDemand(devices, true))
    }
}
