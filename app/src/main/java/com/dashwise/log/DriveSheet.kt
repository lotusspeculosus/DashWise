package com.dashwise.log

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The summary as a small Excel file, one row per drive. A real .xlsx instead of a CSV, because numbers
 * and dates in a CSV are misread by spreadsheets that use a decimal comma ("6.1" becomes 6 January).
 */
internal object DriveSheet {
    private enum class Style(val id: Int) { PLAIN(0), HEADER(1), DATE(2), TIME(3), ONE(4), TWO(5), WHOLE(6) }

    private class Column(val title: String, val width: Int, val style: Style, val value: (Row) -> Any?)
    private class Row(val d: LoggedDrive, val zone: ZoneId, val car: (String) -> String?) {
        fun time(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime().toSecondOfDay() / 86_400.0
    }

    private val COLUMNS = listOf(
        Column("Date", 12, Style.DATE) { ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), it.d.day(it.zone)) },
        Column("Start", 8, Style.TIME) { it.time(it.d.start) },
        Column("Minutes", 9, Style.ONE) { it.d.durationMs / 60_000.0 },
        Column("Distance (km)", 13, Style.ONE) { it.d.trip?.distanceKm },
        Column("Fuel (L)", 9, Style.TWO) { it.d.trip?.fuelUsedL },
        Column("L/100 km", 10, Style.ONE) { it.d.trip?.avgL100 },
        Column("Fuel cost", 10, Style.TWO) { it.d.trip?.fuelCost },
        Column("Average speed (km/h)", 20, Style.WHOLE) { it.d.trip?.avgSpeed },
        Column("Top speed (km/h)", 16, Style.WHOLE) { it.d.trip?.maxSpeed },
        Column("Highest rpm", 12, Style.WHOLE) { it.d.trip?.maxRpm },
        Column("Peak boost (bar)", 16, Style.TWO) { it.d.trip?.maxBoost },
        Column("Highest coolant (°C)", 19, Style.WHOLE) { it.d.trip?.maxCoolant },
        Column("Highest oil (°C)", 16, Style.WHOLE) { it.d.trip?.maxOil },
        Column("Highest intake air (°C)", 22, Style.WHOLE) { it.d.trip?.maxIat },
        Column("Warm-up (minutes)", 17, Style.ONE) { it.d.trip?.warmUpS?.let { s -> s / 60.0 } },
        Column("Long-term fuel trim, warm (%)", 28, Style.ONE) { it.d.trip?.avgLtftWarm },
        Column("Short-term fuel trim, warm (%)", 28, Style.ONE) { it.d.trip?.avgStftWarm },
        Column("Battery before start (V)", 23, Style.TWO) { it.d.trip?.health?.restV },
        Column("Measured with ignition on", 25, Style.PLAIN) { r ->
            r.d.trip?.health?.takeIf { it.restV != null }?.let { if (it.restIgnitionOn) "yes" else "no" }
        },
        Column("Battery during start (V)", 23, Style.TWO) { it.d.trip?.health?.crankV },
        Column("Charging (V)", 12, Style.TWO) { it.d.trip?.health?.runV },
        Column("Trouble codes", 14, Style.PLAIN) { it.d.trip?.health?.dtcs?.joinToString(" ")?.ifEmpty { "none" } },
        Column("Remarks", 30, Style.PLAIN) { r ->
            r.d.trip?.let { it.health.problems + it.warnings }?.joinToString("; ")?.ifEmpty { null }
        },
        Column("Car", 16, Style.PLAIN) { r -> r.d.trip?.carId?.let(r.car) },
        Column("Log file", 26, Style.PLAIN) { it.d.file?.name },
    )

    fun build(drives: List<LoggedDrive>, zone: ZoneId, car: (String) -> String?): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun part(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n$xml").toByteArray())
                zip.closeEntry()
            }
            part("[Content_Types].xml", TYPES)
            part("_rels/.rels", "<Relationships xmlns=\"$PKG\"><Relationship Id=\"rId1\" Type=\"$REL/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>")
            part("xl/workbook.xml", "<workbook xmlns=\"$MAIN\" xmlns:r=\"$REL\"><sheets><sheet name=\"Drives\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>")
            part(
                "xl/_rels/workbook.xml.rels",
                "<Relationships xmlns=\"$PKG\"><Relationship Id=\"rId1\" Type=\"$REL/worksheet\" Target=\"worksheets/sheet1.xml\"/>" +
                    "<Relationship Id=\"rId2\" Type=\"$REL/styles\" Target=\"styles.xml\"/></Relationships>",
            )
            part("xl/styles.xml", STYLES)
            part("xl/worksheets/sheet1.xml", sheet(drives.map { Row(it, zone, car) }))
        }
        return bytes.toByteArray()
    }

    private fun sheet(rows: List<Row>) = buildString {
        append("<worksheet xmlns=\"$MAIN\"><sheetViews><sheetView workbookViewId=\"0\">")
        append("<pane xSplit=\"2\" ySplit=\"1\" topLeftCell=\"C2\" activePane=\"bottomRight\" state=\"frozen\"/></sheetView></sheetViews><cols>")
        COLUMNS.forEachIndexed { i, c -> append("<col min=\"${i + 1}\" max=\"${i + 1}\" width=\"${c.width}\" customWidth=\"1\"/>") }
        append("</cols><sheetData><row r=\"1\">")
        COLUMNS.forEachIndexed { i, c -> cell(i, 1, Style.HEADER, c.title) }
        append("</row>")
        rows.forEachIndexed { n, row ->
            append("<row r=\"${n + 2}\">")
            COLUMNS.forEachIndexed { i, c -> cell(i, n + 2, c.style, c.value(row)) }
            append("</row>")
        }
        append("</sheetData><autoFilter ref=\"A1:${column(COLUMNS.size - 1)}${rows.size + 1}\"/></worksheet>")
    }

    private fun StringBuilder.cell(col: Int, row: Int, style: Style, value: Any?) {
        val at = "r=\"${column(col)}$row\" s=\"${style.id}\""
        when (value) {
            null -> return
            is Number -> if (value.toDouble().isFinite()) append("<c $at><v>$value</v></c>")
            else -> append("<c $at t=\"inlineStr\"><is><t>${escape(value.toString())}</t></is></c>")
        }
    }

    /** 0 → A, 25 → Z, 26 → AA. */
    private fun column(i: Int): String = (if (i >= 26) ('A' + i / 26 - 1).toString() else "") + ('A' + i % 26)

    private fun escape(s: String) = s.filter { it >= ' ' }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private const val MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val PKG = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val APP = "application/vnd.openxmlformats-officedocument.spreadsheetml"
    private const val TYPES = "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        "<Override PartName=\"/xl/workbook.xml\" ContentType=\"$APP.sheet.main+xml\"/>" +
        "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"$APP.worksheet+xml\"/>" +
        "<Override PartName=\"/xl/styles.xml\" ContentType=\"$APP.styles+xml\"/></Types>"
    // Number formats in the order of [Style]; 14 = the reader's own short date, 20 = h:mm.
    private val STYLES = "<styleSheet xmlns=\"$MAIN\"><numFmts count=\"1\"><numFmt numFmtId=\"164\" formatCode=\"0.0\"/></numFmts>" +
        "<fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font><font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>" +
        "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>" +
        "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>" +
        "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs><cellXfs count=\"7\">" +
        listOf(0 to 0, 0 to 1, 14 to 0, 20 to 0, 164 to 0, 2 to 0, 1 to 0).joinToString("") { (fmt, font) ->
            "<xf numFmtId=\"$fmt\" fontId=\"$font\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\" applyFont=\"1\"/>"
        } + "</cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>"
}
