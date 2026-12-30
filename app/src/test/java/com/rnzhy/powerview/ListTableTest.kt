package com.rnzhy.powerview

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.createTempDirectory

class ListTableTest {
    @Test fun orderSurvivesMissingMetricsAndNewFieldsAppend() {
        val saved = mergeFieldOrder(listOf("a", "b", "c"), listOf("c", "a"))
        assertEquals(listOf("c", "b", "a"), saved)
        assertEquals(listOf("c", "a", "d"), orderedFields(listOf("a", "d", "c"), saved))
        assertEquals(listOf("a", "b"), orderedFields(listOf("a", "b"), emptyList()))
    }

    @Test fun reorderedSignalFieldsExportInDisplayOrder() {
        val ids = signalColumns(listOf(WIFI_PING)).keys.toList()
        val order = ids.moved(2, 0)
        assertEquals(listOf(2, 0, 1), columnIndices(ids, order, emptySet()))
        val indices = columnIndices(ids, order, setOf("时间"))
        val table = SignalTable(2, 1000L, listOf(WIFI_PING), emptyList(), listOf(sample(123))).onlyColumns(indices)
        val rows = mutableListOf<List<String>>()
        table.rows(ChartTimeline(1, 200), rows::add)
        assertEquals(listOf(ui("状态"), ui(WIFI_PING)), table.header)
        assertEquals(listOf(listOf("A&B", "1.2")), rows)
    }

    @Test fun powerOrderIndependentOfCurrentUnitsAndVisibility() {
        val ids = powerColumns(false, true).keys.toList()
        val order = ids.moved(3, 0)
        assertEquals(listOf(3, 0, 1, 2, 4, 5), columnIndices(powerColumns(false, false).keys.toList(), order, emptySet()))
        assertEquals(listOf(3, 0, 2, 4, 5), columnIndices(ids, order, setOf("power")))
    }

    @Test fun allListColumnsStartVisibleAndTimeIsFallback() {
        val ids = signalColumns(listOf(WIFI_PING, PUBLIC_LOSS)).keys.toList()
        assertEquals(ids.toSet(), visibleFields(ids, emptySet()))
        assertEquals(setOf("时间"), visibleFields(ids, ids.toSet()))
        assertEquals(powerColumns(false, true).keys, powerColumns(false, false).keys)
    }

    @Test fun exportedColumnsMatchVisibleHeaderAndValues() {
        val table = SignalTable(2, 1000L, listOf(WIFI_PING), emptyList(), listOf(sample(123)))
            .onlyColumns(listOf(1, 2))
        val rows = mutableListOf<List<String>>()
        table.rows(ChartTimeline(1, 200), rows::add)
        assertEquals(listOf(ui(WIFI_PING), ui("状态")), table.header)
        assertEquals(listOf(listOf("1.2", "A&B")), rows)
    }

    @Test fun calendarIncludesBothDaysInEitherDirection() {
        val range = ExportDays("20260301").pick("20260228")
        assertEquals(ExportDays("20260228").pick("20260301"), range)
        assertEquals("20260228 00:00:00.000", range.window().startMs.signalTime("yyyyMMdd HH:mm:ss.SSS"))
        assertEquals("20260301 23:59:59.999", range.window().endMs.signalTime("yyyyMMdd HH:mm:ss.SSS"))
        assertEquals(ExportDays("20260101"), range.pick("20260101"))
    }

    @Test fun powerPagesMatchListBucketsAcrossMidnight() {
        val dir = createTempDirectory().toFile()
        val store = DailySampleStore(dir, "test")
        try {
            val window = ExportDays("20261231").pick("20270101").window()
            val start = window.startMs
            val end = window.endMs
            fun add(time: Long) { store.add(time, 4010, -12340, 2.5f, 23f, 60, true) }
            add(start - 1)
            for (i in 0..2299) add(start + i * 2500L)
            add(end)
            add(end + 1)
            val rows = mutableListOf<PowerSample>()
            powerTableRows(window, 5000L, store::displayPage, rows::add)
            assertEquals(1151, rows.size)
            assertEquals(end, rows.first().timestamp)
            assertEquals(start + 2500L, rows.last().timestamp)
            assertEquals(rows, store.displayPage(end + 1, start - 1, 5000L, 3000))
            val fmt = SimpleDateFormat("yyyyMMdd", Locale.US)
            assertEquals(listOf("20270101", "2.50", "4.010", "12.3", "23.0", "60"),
                rows.first().tableCells(fmt, DisplayScale.Identity, true, false))
            assertEquals(ui("开"), rows.first().tableCells(fmt, DisplayScale.Identity, false, true).last())
            rows.clear()
            powerTableRows(window, 1000L, store::displayPage, rows::add)
            assertEquals(2301, rows.size)
            assertEquals(start, rows.last().timestamp)
        } finally { store.flush(); dir.deleteRecursively() }
    }

    private fun sample(t: Long) = SignalFrame(t, "network", listOf(
        Radio("卡1", "private"), Radio("卡2", "other"),
        Radio("Wi-Fi", "A&B", values = mapOf(WIFI_PING to 1.2)), Radio("定位", "GPS")
    ))

    @Test fun signalRangeSkipsOtherSourcesAndDuplicatesAcrossPages() {
        val dir = createTempDirectory().toFile()
        try {
            val files = listOf(1L, 1001L).map { start ->
                File(dir, "$start.jsonl").apply {
                    bufferedWriter().use { out ->
                        for (i in start until start + 1000) out.appendLine(sample(i).encode())
                    }
                }
            }
            val keys = listOf(WIFI_PING)
            val rows = mutableListOf<List<String>>()
            val table = SignalTable(2, 1000L, keys, files, listOf(sample(1677), sample(1678)))
            table.rows(ChartTimeline(123, 1677), rows::add)
            assertEquals(1555, rows.size)
            assertEquals(1677L.signalTime("yyyy-MM-dd HH:mm:ss.SSS"), rows.first().first())
            assertEquals(123L.signalTime("yyyy-MM-dd HH:mm:ss.SSS"), rows.last().first())
            assertTrue(rows.all { it.size == 3 && it.last() == "A&B" && it[1] == "1.2" })
            rows.clear()
            SignalTable(2, 5000L, keys, files, emptyList()).rows(ChartTimeline(123, 1677), rows::add)
            assertEquals(1, rows.size)
            assertEquals(1677L.signalTime("yyyy-MM-dd HH:mm:ss.SSS"), rows.single().first())
        } finally { dir.deleteRecursively() }
    }

    @Test fun calendarReadsSignalDaysIncludingPreviewAndSkipsGaps() {
        val dir = createTempDirectory().toFile()
        try {
            fun midnight(key: String) = ExportDays(key).window().startMs
            val start = midnight("20261230")
            val file = File(dir, "$start.jsonl")
            file.bufferedWriter().use { out ->
                repeat(1500) { out.appendLine(sample(start + it * 1000L).encode()) }
                out.appendLine(sample(midnight("20270101")).encode())
                out.appendLine(sample(midnight("20270102")).forPanel(2)!!.encode())
                out.append("[partial")
            }
            val wifi = SignalTable(2, 1000L, listOf(WIFI_PING), listOf(file), listOf(sample(midnight("20270104"))))
            val sim = SignalTable(0, 1000L, emptyList(), listOf(file), emptyList())
            val available = wifi.availableDays()
            assertEquals(setOf("20261230", "20270101", "20270102", "20270104"), available)
            assertEquals(setOf("20261230", "20270101"), sim.availableDays())
            assertFalse(ExportDays("20261231").hasRecords(available))
            assertTrue(ExportDays("20261231", "20270103").hasRecords(available))
        } finally { dir.deleteRecursively() }
    }

    @Test fun settingsCombinesDaysButKeepsRawDeviceSheetsSeparate() {
        val range = ExportDays("20261230", "20270101")
        val visited = mutableListOf<String>()
        fun source(plug: Boolean, vararg dates: String) = RawPowerTable("Test", plug, DisplayScale.Identity,
            { dates.toList() }, { day ->
                visited += day
                val t = ExportDays(day).window().startMs
                listOf(0L, 100L).map { PowerSample(t + it, 4000, -1000000, 4f, 23f, 45, true) }
            })
        val tables = listOf(source(false, "20261230", "20270101"), source(true, "20270101"), source(true, "20270102"))
        assertEquals(setOf("20261230", "20270101", "20270102"), tables.flatMapTo(mutableSetOf()) { it.availableDays() })
        val out = ByteArrayOutputStream()
        assertEquals(6L, XlsxExporter.writeTables(out, tables, range.window()))
        assertEquals(listOf("20261230", "20270101", "20270101"), visited)
        val sheetRows = mutableListOf<Int>()
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(zip.readBytes().inputStream())
                if (entry.name.startsWith("xl/worksheets/")) sheetRows += xml.getElementsByTagName("row").length
                if (entry.name == "xl/workbook.xml") {
                    val sheets = xml.getElementsByTagName("sheet")
                    assertEquals("Test", sheets.item(0).attributes.getNamedItem("name").nodeValue)
                    assertEquals("Test 2", sheets.item(1).attributes.getNamedItem("name").nodeValue)
                }
            }
        }
        assertEquals(listOf(5, 3), sheetRows)
    }

    @Test fun workbookRollsOverAndEscapesStatusText() {
        val out = ByteArrayOutputStream()
        val table = SignalTable(2, 1000L, listOf(WIFI_PING), emptyList(), (1L..5L).map(::sample))
        assertEquals(5L, XlsxExporter.writeTables(out, listOf(table), ChartTimeline(1, 5), 2))
        val sheets = mutableListOf<Int>()
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val bytes = zip.readBytes()
                val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(bytes.inputStream())
                if (entry.name.startsWith("xl/worksheets/")) {
                    sheets += xml.getElementsByTagName("row").length
                    assertTrue(xml.documentElement.textContent.contains("A&B"))
                    assertFalse(xml.documentElement.textContent.contains("private"))
                }
            }
        }
        assertEquals(listOf(3, 3, 2), sheets)
    }
}
