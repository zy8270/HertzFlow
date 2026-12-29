package com.rnzhy.powerview

import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class GatewayPingTest {
    @Test fun chooseWifiDefaultGatewayOnly() {
        val v4 = InetAddress.getByName("192.168.1.1")
        val v6 = InetAddress.getByName("fe80::1")
        assertNull(wifiGateway(emptyList()))
        assertNull(wifiGateway(listOf(InetAddress.getByName("0.0.0.0"), InetAddress.getByName("::"))))
        assertEquals(v4, wifiGateway(listOf(v6, v4)))
        assertEquals(v6, wifiGateway(listOf(v6)))
    }

    @Test fun echoMustMatchFamilyAndToken() {
        for (v6 in listOf(false, true)) {
            val packet = echoRequest(v6, 1234L)
            assertEquals(if (v6) 128 else 8, packet[0].toInt() and 255)
            assertFalse(matchesEcho(packet, packet.size, v6, 1234L))
            packet[0] = if (v6) 129.toByte() else 0
            assertTrue(matchesEcho(packet, 16, v6, 1234L))
            assertFalse(matchesEcho(packet, 15, v6, 1234L))
            assertFalse(matchesEcho(packet, 16, v6, 1235L))
            assertFalse(matchesEcho(packet, 16, !v6, 1234L))
        }
    }

    @Test fun latencyUsesOneSecondSamplesAndNoSyntheticZero() {
        val radio = Radio("Wi-Fi", "AP", values = mapOf("RSSI dBm" to -58.0, WIFI_PING to 2.36))
        val frame = decodeSignal(radio.trafficPoint(1000L, "Wi-Fi")!!.encode())
        assertEquals(mapOf(WIFI_PING to 2.36), frame.radios[2].values)
        assertFalse(frame.signalOnly().radios[2].values.containsKey(WIFI_PING))
        assertEquals("2.4", 2.36.metricText(WIFI_PING))
        assertNull(Radio("Wi-Fi", "AP").trafficPoint(2000L, "Wi-Fi"))
    }
}
