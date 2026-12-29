package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test

class PublicPingTest {
    @Test fun addresses() {
        assertEquals(listOf("qq.com", "douyin.com", "taobao.com"), defaultPingHosts)
        for (host in defaultPingHosts + listOf("192.0.2.1", "2001:db8::1", "a-b.example.com"))
            assertTrue(host, validPingHost(host))
        for (bad in listOf("", " ", "999.9.1.1", "https://example.com", "x.com:443", "x..com", "-x.com", "a.cn/"))
            assertFalse(bad, validPingHost(bad))
    }

    @Test fun failoverAndRetry() {
        val order = PingOrder()
        assertEquals(0, order.select(0))
        order.completed(false, 1000)
        assertEquals(1, order.select(1000))
        order.completed(false, 2000)
        assertEquals(2, order.select(2000))
        order.completed(true, 3000)
        assertEquals(2, order.select(60999))
        assertEquals(0, order.select(61000))
        repeat(3) { order.completed(false, 62000L + it) }
        assertEquals(0, order.select(65000))
    }

    @Test fun rollingLoss() {
        val window = PacketWindow(PUBLIC_PING, PUBLIC_LOSS)
        fun sample(ms: Double?) = mutableMapOf<String, Double>().also { window.record(it, ms) }
        assertFalse(emptyMap<String, Double>().lostPing(PUBLIC_PING))
        assertFalse(sample(460.0).lostPing(PUBLIC_PING))
        val loss = sample(null)
        assertTrue(loss.lostPing(PUBLIC_PING))
        assertFalse(PUBLIC_PING in loss)
        assertEquals(50.0, loss.getValue(PUBLIC_LOSS), 0.01)
        repeat(29) { sample(15.0) }
        assertEquals(0.0, sample(12.0).getValue(PUBLIC_LOSS), 0.01)
        window.clear()
        assertEquals(100.0, sample(null).getValue(PUBLIC_LOSS), 0.01)
    }

    @Test fun independentLossBands() {
        fun point(time: Long, missed: Boolean): SignalFrame {
            val values = mutableMapOf(WIFI_PING to 1.0, WIFI_LOSS to 0.0, PUBLIC_LOSS to 20.0)
            if (!missed) values[PUBLIC_PING] = 24.0
            return Radio("Wi-Fi", "AP", values = values).trafficPoint(time, "Wi-Fi")!!
        }
        val data = listOf(point(1000, false), point(2000, true), point(3010, true), point(4000, false))
        assertEquals(listOf(1500L..3510L), pingLossBands(data, setOf(PUBLIC_PING)))
        assertTrue(pingLossBands(data, setOf(WIFI_PING, WIFI_LOSS)).isEmpty())
        assertEquals(2000L, nearestSignalPoint(data, 2, setOf(PUBLIC_PING), 2000)?.time)
        assertEquals(1.0, data[1].radios[2].values.getValue(WIFI_PING), 0.01)
    }
}
