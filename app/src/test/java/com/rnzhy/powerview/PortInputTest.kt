package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test

class PortInputTest {
    private fun choice(text: String) = readPortChoice(text, udp = false)

    @Test fun blankAndSingleRetainLegacyFormat() {
        assertEquals(PortChoice(""), choice("~"))
        assertEquals(PortChoice("443"), choice("443~"))
        assertEquals(PortChoice("443"), choice("443"))
        assertEquals(PortChoice("443"), choice("0443~443"))
    }

    @Test fun intervalIsInclusiveAndSurvivesSavedText() {
        val parsed = choice("12345~12348")
        assertEquals(12345..12348, parsed.interval)
        assertEquals(4, parsed.interval?.count())
        assertEquals(parsed, choice(parsed.text))
        assertEquals(1..65535, choice("1~65535").interval)
    }

    @Test fun invalidNumbersDoNotBecomeABlankChoice() {
        for (draft in listOf("0", "65536", "x", "2~1", "1~0", "~65535", "1~65536", "10~-2", "1~2~3")) {
            assertNotNull(draft, choice(draft).error)
            assertNull(choice(draft).interval)
        }
    }

    @Test fun udpKeepsOneField() {
        assertNotNull(readPortChoice("~", true).error)
        assertNotNull(readPortChoice("10~11", true).error)
        assertEquals(PortChoice("123"), readPortChoice("123~", true))
    }

    @Test fun popupBlankRunsAllPortsAndCannotOverridePortsFromTheAddress() {
        assertNull(choice("~").startError("127.0.0.1"))
        assertNotNull(choice("2~1").startError("127.0.0.1"))
        assertNotNull(choice("80").startError(""))
        assertNotNull(choice("80").startError("127.0.0.1:443"))
        assertNotNull(choice("80").startError("127.0.0.1\n192.0.2.1"))
        assertNull(choice("80").startError("192.0.2.1"))
    }

    @Test fun popupIntervalRunsAgainstAnyAddressOrDomain() {
        val selection = choice("50001~50003")
        assertEquals(listOf(50001, 50002, 50003), selection.interval?.toList())
        for (address in listOf("127.0.0.1", "::1", "192.0.2.1", "example.org")) {
            assertNull(address, selection.startError(address))
        }
        assertNotNull(selection.startError(""))
        assertNotNull(selection.startError("127.0.0.1/24"))
        assertNotNull(selection.startError("127.0.0.1:443"))
        assertNotNull(selection.startError("127.0.0.1\n192.0.2.1"))
    }
}
