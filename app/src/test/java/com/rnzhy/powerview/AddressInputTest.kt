package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test

class AddressInputTest {
    @Test fun commonSeparatorsAndDeduplication() {
        val text = "  host.test，192.0.2.8\r\n HOST.test\t  192.0.2.8, 192.0.2.7 \n"
        listOf(HostTool.PING, HostTool.ROUTE).forEach { tool ->
            val batch = parseAddresses(text, tool)
            assertNull(batch.error)
            assertEquals(listOf("host.test", "192.0.2.8", "192.0.2.7"), batch.addresses)
        }
        val ports = parsePortTargets(text)
        assertNull(ports.error)
        assertEquals(listOf("host.test", "192.0.2.8", "192.0.2.7"), ports.targets.map { it.host })
        ports.targets.forEach { assertNull(it.ports) }
    }

    @Test fun invalidEntryRetainsLineNumberAndPreventsPartialSubmission() {
        val bad = parseAddresses("host.test\n\n192.0.2.1,192.0.2.500", HostTool.PING)
        assertTrue(bad.addresses.isEmpty())
        assertTrue(bad.error.orEmpty().contains("第 3 行"))
        val portBad = parsePortTargets("host.test\n\n192.0.2.1,192.0.2.500")
        assertTrue(portBad.targets.isEmpty())
        assertTrue(portBad.error.orEmpty().contains("第 3 行"))
        assertTrue(parseAddresses(" ,\n ", HostTool.PING).addresses.isEmpty())
    }

    @Test fun ipv6ValidationFollowsToolSupport() {
        val text = "127.0.0.1\n::1"
        assertEquals(2, parseAddresses(text, HostTool.PING).addresses.size)
        assertNotNull(parseAddresses(text, HostTool.ROUTE).error)
        val targets = parsePortTargets(text).targets
        assertEquals(listOf("127.0.0.1", "::1"), targets.map { it.host })
        targets.forEach { assertNull(it.ports) }
    }

    @Test fun popupStartsAtTheEndOfTheLastLine() {
        listOf("", "127.0.0.1", "one.test\ntwo.test", "rtsp://camera.test/画面\n").forEach { input ->
            val field = editAtEnd(input)
            assertEquals(input, field.text)
            assertEquals(input.length, field.selection.start)
            assertEquals(input.length, field.selection.end)
        }
    }

    @Test fun pingAndRouteLimitsCountDistinctEntriesInInputOrder() {
        val names = (1..16).joinToString("\n") { "host$it.test" }
        assertEquals(names.lines(), parseAddresses("$names\nhost1.test", HostTool.ROUTE).addresses)
        assertNotNull(parseAddresses("$names\nextra.test", HostTool.ROUTE).error)
        val many = (1..254).joinToString("\n") { "192.0.2.$it" }
        assertEquals(254, parseAddresses(many, HostTool.PING).addresses.size)
        assertNotNull(parseAddresses("$many\nextra.test", HostTool.PING).error)
    }

    @Test fun cidrAndRangesExpandForSweepTools() {
        assertEquals((1..254).map { "192.0.2.$it" }, parseAddresses("192.0.2.5/24", HostTool.PING).addresses)
        assertEquals(listOf("192.0.2.1", "192.0.2.2", "192.0.2.3"),
            parseAddresses("192.0.2.1 ~ 192.0.2.3", HostTool.PING).addresses)
        assertNotNull(parseAddresses("192.0.2.5/23", HostTool.PING).error)
        assertNotNull(parseAddresses("192.0.2.5/abc", HostTool.PING).error)
        assertNotNull(parseAddresses("192.0.2.9~192.0.2.1", HostTool.PING).error)
        assertNotNull(parseAddresses("192.0.2.1/24", HostTool.ROUTE).error)
        assertNotNull(parseAddresses("192.0.2.1~192.0.2.3", HostTool.ROUTE).error)
        assertEquals(listOf("192.0.2.1", "192.0.2.2", "192.0.2.3"),
            parsePortTargets("192.0.2.1~192.0.2.3").targets.map { it.host })
    }

    @Test fun portSyntaxParsesTargetsAndPortRanges() {
        val single = parsePortTargets("192.0.2.1:22").targets.single()
        assertEquals("192.0.2.1", single.host)
        assertEquals(22..22, single.ports)
        val subnet = parsePortTargets("192.0.2.0/24:53").targets
        assertEquals(254, subnet.size)
        subnet.forEach { assertEquals(53..53, it.ports) }
        val range = parsePortTargets("192.0.2.1:22 ~ 192.0.2.9:22").targets
        assertEquals((1..9).map { "192.0.2.$it" }, range.map { it.host })
        range.forEach { assertEquals(22..22, it.ports) }
        val ports = parsePortTargets("192.0.2.1:1~192.0.2.1:65535").targets.single()
        assertEquals("192.0.2.1", ports.host)
        assertEquals(1..65535, ports.ports)
        assertNotNull(parsePortTargets("192.0.2.1:1~192.0.2.9:100").error)
        assertNotNull(parsePortTargets("192.0.2.1:70000").error)
        assertNotNull(parsePortTargets("192.0.2.999:22").error)
    }

    @Test fun pingRejectsPortSyntax() {
        assertNotNull(parseAddresses("192.0.2.1:22", HostTool.PING).error)
    }

    @Test fun historyPreservesBatchesAndMovesDuplicatesToFront() {
        val first = listOf("one.test", "two.test")
        val entries = nextAddressHistory(emptyList(), first)
        val updated = nextAddressHistory(entries, listOf("three.test"))
        val recent = nextAddressHistory(updated, listOf("ONE.TEST", "two.test"))
        assertEquals(2, recent.size)
        assertEquals(listOf("ONE.TEST", "two.test"), parseAddresses(recent.first(), HostTool.PING).addresses)
        assertEquals("three.test", recent.last())
    }

    @Test fun historySkipsEmptyInvalidAndCredentialInputsAndLimitsStorage() {
        val saved = (1..21).fold(emptyList<String>()) { entries, i ->
            nextAddressHistory(entries, listOf("host$i.test"))
        }
        assertEquals(20, saved.size)
        assertEquals("host21.test", saved.first())
        assertEquals("host2.test", saved.last())
        assertEquals(saved, nextAddressHistory(saved, emptyList()))
        assertEquals(saved, nextAddressHistory(saved, listOf("rtsp://user:pass@camera.test")))
        assertEquals(saved, nextAddressHistory(saved, listOf("host.test", "192.0.2.999")))
    }

    @Test fun rawSyntaxHistoryStoresWhatWasTyped() {
        val saved = nextEntryHistory(emptyList(), listOf("192.0.2.5/24", "192.0.2.1:22~192.0.2.9:22"))
        assertEquals(listOf("192.0.2.5/24\n192.0.2.1:22~192.0.2.9:22"), saved)
        assertEquals(saved, nextEntryHistory(saved, listOf(" ", "")))
        val again = nextEntryHistory(saved, listOf("192.0.2.5/24"))
        assertEquals(2, again.size)
        assertEquals("192.0.2.5/24", again.first())
    }
}