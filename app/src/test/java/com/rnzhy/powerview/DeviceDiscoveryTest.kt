package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test

class DeviceDiscoveryTest {
    @Test fun discoveryColumnsUseTheRequestedOrder() {
        val row = DiscoveredDevice("192.0.2.2", "测试类型", listOf(80, 443), 15.5, "02:00:00:00:00:01", "示例")
        assertEquals(listOf("端口", "延时 ms", "MAC", "类型", "厂商"), deviceHeaders)
        assertEquals(listOf("80, 443", "%.1f".format(15.5), row.mac, row.kind, row.vendor), row.displayCells(false))
    }

    @Test fun ipSortingIsNumericInBothDirectionsAndPreservesEachRow() {
        val rows = listOf("192.0.2.10", "192.0.2.2", "10.0.0.10", "192.0.2.100", "192.0.2.1")
            .mapIndexed { index, ip -> DiscoveredDevice(ip, vendor = "样本$index") }
        val expected = listOf(rows[2], rows[4], rows[1], rows[0], rows[3])
        assertEquals(expected, discoveryDisplayRows(rows, false))
        assertEquals(expected.reversed(), discoveryDisplayRows(rows, true))
        assertEquals("192.0.2.10", rows.first().ip)
        val partial = DiscoveryPage("192.0.2.0/24", "已中断 · 已探测 8", rows - rows[2], descending = true)
        val restored = partial.restored()
        assertEquals(expected.drop(1).reversed(), discoveryDisplayRows(restored.devices, restored.descending))
        assertTrue(restored.edit("192.0.2.1").descending)
    }

    @Test fun displayCellsKeepLongPortListsAndExplainPendingType() {
        val ports = (1001..1021).toList()
        val device = DiscoveredDevice(ip = "192.0.2.3", kind = "…", ports = ports)
        val cells = device.displayCells(running = false)
        assertEquals("识别中", device.displayCells(running = true)[3])
        assertEquals("未识别", cells[3])
        assertEquals(ports.joinToString(", "), cells[0])
        assertEquals("未获取", cells[2])
        assertTrue(cells.none { '\n' in it })
        val known = device.copy(kind = "打印机", ports = emptyList(), mac = "02:00:00:00:00:01", vendor = "示例")
        assertEquals(listOf("", "未测得", known.mac, "打印机", "示例"), known.displayCells(false))
    }

    @Test fun allConnectionsAreShownAsUnverifiedEvenForCachedDeviceType() {
        val ports = fingerprintPorts.sorted()
        val row = DiscoveredDevice("192.0.2.7", "摄像头/NVR", ports)
        val fields = row.displayCells(running = false)
        assertEquals("待核实", fields[3])
        assertEquals("", fields[0])
        assertEquals(fields, row.copy(kind = "…").displayCells(running = true))
        assertFalse(fields.any { "摄像头" in it })
        assertEquals("未识别", row.copy(kind = "在线设备", ports = emptyList()).displayCells(false)[3])
        assertEquals("", row.copy(kind = "在线设备", ports = emptyList()).displayCells(false)[0])
        assertEquals("80, 443", row.copy(ports = listOf(80, 443)).displayCells(false)[0])
    }

    @Test fun changingTargetDropsRowsAndStatusTogether() {
        val before = DiscoveryPage("192.0.2.0/24", "已中断 · 已探测 8", listOf(DiscoveredDevice("192.0.2.7")))
        assertEquals(before, before.edit(before.subnet!!))
        assertEquals(before.devices, before.edit(" 192.0.2.0/24 ").devices)
        for (value in listOf("198.51.100.0/24", "192.0.2.7", "", "192.0.")) {
            val changed = before.edit(value)
            assertEquals(DiscoveryPage(value), changed)
            assertEquals(changed, changed.restored())
            assertTrue(changed.edit(before.subnet).devices.isEmpty())
        }
    }

    @Test fun restoringOldSnapshotsRejectsMixedTargetsAndKeepsValidRows() {
        val cached = DiscoveryPage("192.0.2.0/24", "扫描完成 · 在线 1 / 254", listOf(DiscoveredDevice("192.0.2.7")))
        val restored = cached.restored()
        assertEquals(cached.devices, restored.devices)
        assertEquals("扫描完成 · 记录 1 / 254", restored.status)
        assertEquals(restored, restored.restored())
        assertEquals(DiscoveryPage(cached.subnet), cached.copy(status = "").restored())
        val wrongTarget = cached.copy(subnet = "198.51.100.0/24")
        assertEquals(DiscoveryPage(wrongTarget.subnet), wrongTarget.restored())
    }

    @Test fun classifyPrefersSpecificSignatures() {
        assertEquals("本机", classifyDevice("192.0.2.9", listOf(80), "192.0.2.9", "192.0.2.1"))
        assertEquals("网关/路由", classifyDevice("192.0.2.1", listOf(80, 443), "192.0.2.9", "192.0.2.1"))
        assertEquals("摄像头/NVR", classifyDevice("192.0.2.4", listOf(554, 80), null, null))
        assertEquals("打印机", classifyDevice("192.0.2.5", listOf(9100), null, null))
        assertEquals("Windows 电脑", classifyDevice("192.0.2.6", listOf(3389, 445), null, null))
        assertEquals("米家设备", classifyDevice("192.0.2.7", listOf(54321), null, null))
        assertEquals("电视/投屏", classifyDevice("192.0.2.8", listOf(8009), null, null))
        assertEquals("Windows/NAS", classifyDevice("192.0.2.10", listOf(445), null, null))
        assertEquals("Linux/NAS", classifyDevice("192.0.2.11", listOf(22), null, null))
        assertEquals("Web 管理", classifyDevice("192.0.2.12", listOf(443), null, null))
        assertEquals("未知设备", classifyDevice("192.0.2.13", listOf(12345), null, null))
        assertEquals("在线设备", classifyDevice("192.0.2.14", emptyList(), null, null))
    }

    @Test fun arpParsingKeepsCompletedEntriesOnly() {
        val text = "IP address       HW type     Flags       HW address            Mask     Device\n" +
            "192.168.3.1      0x1         0x2         AA:BB:CC:DD:EE:FF     *        wlan0\n" +
            "192.168.3.9      0x1         0x0         00:00:00:00:00:00     *        wlan0\n" +
            "192.168.3.8      0x1         0x2         ff:ff:ff:ff:ff        *        wlan0\n"
        val table = parseArpTable(text)
        assertEquals("aa:bb:cc:dd:ee:ff", table["192.168.3.1"])
        assertFalse(table.containsKey("192.168.3.9"))
        assertFalse(table.containsKey("192.168.3.8"))
    }

    @Test fun ipv4HelpersRoundTrip() {
        assertEquals(0x01020304, ipv4ToInt("1.2.3.4"))
        assertEquals("192.168.3.254", intToIpv4(ipv4ToInt("192.168.3.254")!!))
        assertNull(ipv4ToInt("192.168.3"))
        assertNull(ipv4ToInt("192.168.03.1"))
        assertNull(ipv4ToInt("192.168.3.256"))
    }

    @Test fun discoveryHostsValidateSubnetOrIp() {
        assertEquals((1..254).map { "192.0.2.$it" }, discoveryHosts("192.0.2.5/24").first)
        assertEquals(listOf("10.0.2.2"), discoveryHosts("10.0.2.2").first)
        assertNotNull(discoveryHosts("192.0.2.5/23").second)
        assertNotNull(discoveryHosts("not a host").second)
    }
}
