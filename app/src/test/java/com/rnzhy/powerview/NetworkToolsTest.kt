package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test

class NetworkToolsTest {
    @Test fun onlySuccessfulTcpRowsDisplayPortNumbers() {
        for (state in ProbeState.entries) {
            val row = ScanRow("192.0.2.1", 443, state)
            assertEquals(state == ProbeState.OPEN, row.showInPortList())
            assertTrue(row.copy(udp = true).showInPortList())
        }
    }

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
        assertEquals(15, up.cells().size)
        assertEquals(good.ip, up.cells().first())
        assertFalse(up.cells().contains("●"))
    }

    @Test fun pingSnapshotRestoresDataWithoutRestartingOrCountingOfflineTime() {
        val failed = Reply(ip = "127.0.0.1", status = "超时")
        val previous = PingRow("localhost").next(failed, 100, "08:01:01").next(failed, 1100, "08:01:02")
        val page = PingPage("localhost", true, listOf(previous), reachableFirst = true, running = true)
        val gson = com.google.gson.Gson()
        val restored = gson.fromJson(gson.toJson(page), PingPage::class.java)
        assertEquals(page.draft, restored.draft)
        assertTrue(restored.filter)
        assertTrue(restored.reachableFirst)
        assertFalse(restored.running)
        assertEquals(previous.copy(lastFailureAt = null), restored.rows.single())
        val continued = restored.rows.single().next(failed, 900000, "08:16:01")
        assertEquals(3L, continued.sent)
        assertEquals(1000L, continued.maxDown)
        assertEquals(2000L, continued.next(failed, 901000, "08:16:02").maxDown)
    }

    @Test fun reachableFirstPreservesInputAndUsesLatestReplyAndNumericAddress() {
        val ok = Reply(ms = 1.0)
        val bad = Reply(status = "超时")
        val failed = PingRow("127.0.0.1").next(ok, 0, "").next(bad, 10, "")
        val restored = PingRow("127.0.0.2").next(bad, 0, "").next(ok, 10, "")
        val other = PingRow("127.0.0.10").next(ok, 0, "")
        val high = PingRow("192.0.2.25").next(ok, 0, "")
        val rows = listOf(failed, high, other, restored)
        assertEquals(listOf(restored, other, high, failed), pingDisplayRows(rows, false, true))
        assertEquals(listOf(restored, failed), pingDisplayRows(rows, true, true))
        assertEquals(listOf(failed, high, other, restored), pingDisplayRows(rows, false, false))
    }

    @Test fun portRowsDisplaySortedByHostAndPort() {
        val rows = listOf(
            ScanRow("192.0.2.10", 443, ProbeState.OPEN, 1.0),
            ScanRow("192.0.2.2", 8080, ProbeState.OPEN, 1.0),
            ScanRow("192.0.2.2", 80, ProbeState.OPEN, 1.0),
            ScanRow("example.org", 22, ProbeState.OPEN, 1.0),
            ScanRow("192.0.2.2", 81, ProbeState.CLOSED),
        )
        assertEquals(
            listOf("192.0.2.2:80", "192.0.2.2:8080", "192.0.2.10:443", "example.org:22"),
            portDisplayRows(rows).map { it.label })
    }
}
