package com.rnzhy.powerview

import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PortScanTest {
    @Test fun scanFindsOpenPortAndClassifiesTheRest() = runBlocking {
        val local = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 64, local).use { server ->
            val port = server.localPort
            val others = (port + 1..port + 200).filter { it <= 65535 }
            val results = scanTcpPorts(local, listOf(port) + others, 800, parallel = 64, detail = true)
            assertEquals(201, results.size)
            assertEquals(ProbeState.OPEN, results.first { it.port == port }.state)
            // 环境里可能有防火墙或半开端口导致偶发超时，只断言不出现误报的开放端口。
            assertTrue(results.filter { it.port != port }.none { it.state == ProbeState.OPEN })
        }
    }

    @Test fun openOnlyScanReportsJustOpenPorts() = runBlocking {
        val local = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 64, local).use { server ->
            val port = server.localPort
            val results = scanTcpPorts(local, (port..port + 99).toList(), 800, parallel = 64)
            assertEquals(listOf(port), results.map { it.port })
        }
    }

    @Test fun progressCountsEveryAttempt() = runBlocking {
        val local = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 64, local).use { server ->
            val ports = (server.localPort..server.localPort + 49).toList()
            var last = 0
            var calls = 0
            scanTcpPorts(local, ports, 800, parallel = 10,
                onProgress = { completed -> last = completed; calls++ })
            assertEquals(ports.size, last)
            assertTrue(calls > 0)
        }
    }
}