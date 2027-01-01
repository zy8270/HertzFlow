package com.rnzhy.powerview

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ToolImportTest {
    @Test fun streamHistoryKeepsBatchesAndDoesNotMixWithPlainAddressHistory() {
        val first = "rtsp://demo:Pass@camera.test/live?token=one"
        val second = "rtsp://camera.test/stream2"
        val entry = "$first\n$second"
        val rows = nextStreamHistory(emptyList(), " $first \r\n \r\n$second\n$first")
        assertEquals(listOf(entry), rows)
        assertEquals(rows, nextStreamHistory(rows, entry))
        assertEquals(rows, nextStreamHistory(rows, "\n  "))
        assertEquals(rows, nextStreamHistory(rows, "$second\nrtsp://"))
        assertEquals("camera.test/live", streamLabel(first))
        assertEquals(2, nextStreamHistory(rows, entry.replace("Pass", "pass")).size)
        val latest = (1..22).fold(rows) { history, i -> nextStreamHistory(history, "$second/$i") }
        assertEquals(20, latest.size)
        assertEquals("$second/22", latest.first())
        assertEquals(emptyList<String>(), nextAddressHistory(emptyList(), listOf(first)))
    }

    @Test fun importHandlesSpacingDuplicatesAndOriginalLineNumbers() {
        val a = "rtsp://camera.test/main"
        val b = "rtsp://camera.test/second"
        val text = "  $a  \r\n\r\n$b\n$b  \n"
        assertNull(invalidStreamLine(text))
        assertEquals(listOf(a, b), mergeStreams(listOf(a), text))
        assertEquals(3, invalidStreamLine("$a\n \nhttps://camera.test\n$b"))
    }

    @Test fun maskedEditingPreservesCursorAndHidesCredentials() {
        val text = "rtsp://login:password@camera.test/main?key=secret\r\nrtsp://broken:pass@\n"
        val masked = maskedStreams(text)
        assertEquals(text.length, masked.length)
        assertEquals(text.indexOf('\n'), masked.indexOf('\n'))
        assertTrue(masked.contains("camera.test/main"))
        listOf("login", "password", "secret", "broken", "pass").forEach { assertFalse(masked.contains(it)) }
    }

    @Test fun localTcpResponds() {
        val local = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 1, local).use { server ->
            val probe = checkPort("127.0.0.1", server.localPort, false, 3000)
            assertEquals(ProbeState.OPEN, probe.state)
            assertNotNull(probe.ms)
        }
    }

    @Test fun localUdpReplyIsRecognized() {
        val local = InetAddress.getByName("127.0.0.1")
        DatagramSocket(0, local).use { server ->
            server.soTimeout = 3000
            val response = FutureTask<Int> {
                val input = DatagramPacket(ByteArray(8), 8)
                server.receive(input)
                server.send(DatagramPacket(byteArrayOf(1), 1, input.socketAddress))
                input.length
            }
            Thread(response).start()
            assertEquals(ProbeState.OPEN, checkPort("127.0.0.1", server.localPort, true, 3000).state)
            assertEquals(1, response.get(3, TimeUnit.SECONDS))
        }
    }

    @Test fun uploadSamplesRespectTheTimeAndDataBudget() {
        assertEquals(0, extraUploadBytes(1200.0))
        assertEquals(0, extraUploadBytes(Double.NaN))
        assertEquals(384_000, extraUploadBytes(500.0))
        assertEquals(2_000_000, UPLOAD_SAMPLE_BYTES + extraUploadBytes(15.0))
    }

    @Test fun blankPortMeansFullRangeScan() {
        assertEquals(1..65535, servicePortRange(""))
        assertEquals(1..65535, servicePortRange("  "))
        assertEquals(554..554, servicePortRange(" 554 "))
        assertEquals(443..443, servicePortRange("443"))
        assertNull(servicePortRange("0"))
        assertNull(servicePortRange("65536"))
        assertNull(servicePortRange("bad"))
    }
}
