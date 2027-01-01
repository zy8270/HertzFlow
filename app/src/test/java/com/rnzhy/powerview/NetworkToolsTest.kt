package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test

class NetworkToolsTest {
    @Test fun labelsHideCredentialsAndQueries() {
        assertEquals("camera.test:554/Streaming/Channels/101",
            streamLabel("rtsp://user:pass@camera.test:554/Streaming/Channels/101?token=secret"))
        assertNull(streamLabel("http://example.org"))
        assertNull(streamLabel("rtsp://"))
        assertNull(streamLabel("rtsp://camera.test:65536"))
    }

    @Test fun parsesAndroidIcmp() {
        val reply = "64 bytes from 192.0.2.1: icmp_seq=1 ttl=64 time=1.52 ms"
        assertEquals(1.52, echoMs(reply)!!, 0.001)
        assertEquals("192.0.2.1", hopAddress(reply))
        assertEquals("10.0.0.1", hopAddress("From 10.0.0.1 icmp_seq=1 Time to live exceeded"))
        assertNull(hopAddress("PING 192.0.2.1 · 100% packet loss"))
    }

    @Test fun skipPrivateAndSharedAddresses() {
        listOf("172.16.0.1","172.31.0.1","100.64.0.1","100.127.0.1","192.168.0.1","10.1.2.3","127.0.0.1").forEach {
            assertTrue(localHop(it))
        }
        assertFalse(localHop("172.32.0.1"))
    }

    @Test fun missingResponsesCountAsLoss() {

        val bad = Reply(status = "超时")
        val good = parseReply("192.0.2.1", "64 bytes from 192.0.2.1: ttl=63 time=1.52 ms")
        assertEquals("63", good.ttl)
        assertEquals("192.0.2.1", good.from)
        val down = PingRow("test").next(bad, 100, "").next(bad, 1100, "")
        assertEquals(100.0, down.loss, 0.001)
        assertEquals(2L, down.streak)
        val up = down.next(good, 2300, "").next(good, 3300, "")
        assertEquals(50.0, up.loss, 0.001)
        assertEquals(2200L, up.maxDown)
        assertEquals(0L, up.streak)
        assertEquals(2L, up.worst)
        assertEquals(16, up.cells().size)
    }
}
