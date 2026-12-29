package com.rnzhy.powerview

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 列表和设置共用的流式 Excel 导出器，空表不写入文件。 */
object XlsxExporter {
    // 列表导出按页读取，直接压缩写出，多日数据不在内存里拼成整张表。
    internal fun writeTables(
        output: OutputStream, tables: List<ListTable>, window: ChartTimeline, maxDataRows: Int = 1_048_575,
        checkActive: () -> Unit = {},
    ): Long {
        val sheets = mutableListOf<String>()
        var count = 0L
        ZipOutputStream(output.buffered()).use { zip ->
            val writer = zip.bufferedWriter()
            var number = 0
            fun row(cells: List<String>, style: Int) {
                number++
                writer.write("<row r=\"" + number + "\">")
                cells.forEachIndexed { col, text -> writer.write(cell(col, number, text, style)) }
                writer.write("</row>")
            }
            fun finishSheet() {
                writer.write("</sheetData></worksheet>")
                writer.flush()
                zip.closeEntry()
            }
            for (table in tables) {
                number = 0
                table.rows(window) { cells ->
                    if (count % 128 == 0L) checkActive()
                    if (number == 0 || number > maxDataRows) {
                        if (number > 0) finishSheet()
                        sheets += uniqueSheetName(table.name, sheets)
                        zip.putNextEntry(ZipEntry("xl/worksheets/sheet" + sheets.size + ".xml"))
                        writer.write("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
                        number = 0
                        row(table.header, 1)
                    }
                    row(cells, 0)
                    count++
                }
                if (number > 0) finishSheet()
            }
            if (count > 0) {
                zip.putText("[Content_Types].xml", contentTypes(sheets.size))
                zip.putText("_rels/.rels", rootRels())
                zip.putText("xl/workbook.xml", workbook(sheets))
                zip.putText("xl/_rels/workbook.xml.rels", workbookRels(sheets.size))
                zip.putText("xl/styles.xml", styles())
            }
        }
        return count
    }

    internal fun saveTables(
        context: Context, tables: List<ListTable>, days: ExportDays, checkActive: () -> Unit,
    ): String? {
        val safeName = tables.singleOrNull()?.name.orEmpty().filter { it.isLetterOrDigit() || it == '-' }.take(36).ifEmpty { "data" }
        val range = days.first + if (days.first == days.last) "" else "-" + days.last
        val name = "HertzFlow_" + safeName + "_" + range + "_" + System.currentTimeMillis().signalTime("HHmmssSSS") + ".xlsx"
        val window = days.window()
        var saved = false
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, MIME_XLSX)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            try {
                val rows = requireNotNull(resolver.openOutputStream(uri)).use {
                    writeTables(it, tables, window, checkActive = checkActive)
                }
                if (rows == 0L) return null
                checkActive()
                check(resolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null) > 0)
                saved = true
            } finally {
                if (!saved) resolver.delete(uri, null, null)
            }
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            val file = File(dir, name)
            check(file.createNewFile())
            try {
                if (writeTables(file.outputStream(), tables, window, checkActive = checkActive) == 0L) return null
                saved = true
            } finally {
                if (!saved) file.delete()
            }
        }
        return name
    }

    private fun uniqueSheetName(name: String, used: List<String>): String {
        val base = name.replace(Regex("""[:\\\\/?*\[\]]"""), "_").trim().trim('\'').ifBlank { ui("设备") }
        var suffix = ""
        var index = 2
        while (true) {
            val candidate = base.take(31 - suffix.length).trimEnd('\'') + suffix
            if (used.none { it.equals(candidate, ignoreCase = true) }) return candidate
            suffix = " " + index++
        }
    }

    private fun ZipOutputStream.putText(path: String, content: String) {
        putNextEntry(ZipEntry(path))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun contentTypes(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
        append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        append("""<Default Extension="xml" ContentType="application/xml"/>""")
        append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
        append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
        for (i in 1..sheetCount) {
            append("""<Override PartName="/xl/worksheets/sheet$i.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
        }
        append("</Types>")
    }

    private fun rootRels(): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>""" +
            """</Relationships>"""

    private fun workbook(sheets: List<String>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" """)
        append("""xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""")
        append("<sheets>")
        sheets.forEachIndexed { i, sheet ->
            append("""<sheet name="${xmlEscape(sheet)}" sheetId="${i + 1}" r:id="rId${i + 1}"/>""")
        }
        append("</sheets></workbook>")
    }

    private fun workbookRels(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        for (i in 1..sheetCount) {
            append("""<Relationship Id="rId$i" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet$i.xml"/>""")
        }
        append("""<Relationship Id="rId${sheetCount + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        append("</Relationships>")
    }

    /** 最小样式表：0=常规，1=加粗（表头）。 */
    private fun styles(): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""" +
            """<fonts count="2"><font><sz val="11"/><name val="Calibri"/></font>""" +
            """<font><b/><sz val="11"/><name val="Calibri"/></font></fonts>""" +
            """<fills count="1"><fill><patternFill patternType="none"/></fill></fills>""" +
            """<borders count="1"><border/></borders>""" +
            """<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>""" +
            """<cellXfs count="2"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>""" +
            """<xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/></cellXfs>""" +
            """</styleSheet>"""

    /** 单个单元格：数字型直接写 <v>，其它用 inlineStr。 */
    private fun cell(col: Int, row: Int, text: String, style: Int): String {
        val ref = columnName(col) + row
        val isNumber = text.firstOrNull()?.let { it.isDigit() || it == '-' } == true &&
            text.toDoubleOrNull()?.isFinite() == true
        return if (isNumber) {
            """<c r="$ref" s="$style"><v>$text</v></c>"""
        } else {
            """<c r="$ref" s="$style" t="inlineStr"><is><t>${xmlEscape(text)}</t></is></c>"""
        }
    }

    private fun columnName(index: Int): String {
        var i = index
        val sb = StringBuilder()
        while (true) {
            sb.insert(0, ('A' + (i % 26)))
            i = i / 26 - 1
            if (i < 0) break
        }
        return sb.toString()
    }

    private fun xmlEscape(s: String): String = s.filter { it >= ' ' || it == '\n' || it == '\t' }
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    // ---------------------------------------------------------------- 落盘

    private const val MIME_XLSX =
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
}
