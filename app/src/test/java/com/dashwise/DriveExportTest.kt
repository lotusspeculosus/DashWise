package com.dashwise

import com.dashwise.drive.Health
import com.dashwise.drive.TripSummary
import com.dashwise.log.DriveExport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.ZipInputStream

/** Export of drives: which ones belong together, what is in the zip and what is not. */
class DriveExportTest {
    private val zone = ZoneId.of("Europe/Brussels")
    private lateinit var dir: File

    @Before fun setUp() { dir = java.nio.file.Files.createTempDirectory("export").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun at(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()

    private fun log(stamp: String, prefix: String = "log_", text: String = "timestamp,rpm\n1,900\n") =
        File(dir, "$prefix$stamp.csv").apply { writeText(text) }

    private fun trip(start: String, minutes: Int, km: Double, log: File?, warnings: List<String> = emptyList()) = TripSummary(
        start = at(start), end = at(start) + minutes * 60_000L, distanceKm = km, avgSpeed = 84.5, maxSpeed = 120.0, maxRpm = 4260.0,
        maxCoolant = 92.0, maxIat = 20.0, maxBoost = 1.26, avgStftWarm = 0.0, avgLtftWarm = 7.1, warmUpS = 534,
        health = Health(restV = 12.1, crankV = 9.7, runV = 14.1, dtcs = emptyList()), warnings = warnings,
        cooldownCutShortS = null, logFile = log?.name, maxOil = 97.0, fuelUsedL = 2.97, carId = "car-1",
    )

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> = ZipInputStream(bytes.inputStream()).use { z ->
        generateSequence { z.nextEntry }.associate { it.name to z.readBytes() }
    }

    private fun export(drives: List<com.dashwise.log.LoggedDrive>, debug: List<File> = emptyList()): Map<String, ByteArray> {
        val out = ByteArrayOutputStream()
        DriveExport.write(out, drives, debug, zone, carName = { if (it == "car-1") "Swift & Co <Sport>" else null })
        return unzip(out.toByteArray())
    }

    @Test
    fun tripsAndLogsAreJoinedAndSorted() {
        val a = log("20261219_133944"); val b = log("20261220_130720"); val loose = log("20261219_163114", text = "timestamp,elapsed_ms,rpm\n" + "a,1000,900,${"FF".repeat(3000)}\n" + "b,41250,900,\nc,42") // cut off row
        val drives = DriveExport.drives(
            listOf(a, b, loose),
            listOf(trip("2026-12-20T13:07:20", 34, 48.6, b), trip("2026-12-19T13:39:44", 47, 57.7, a), trip("2026-12-15T13:12:16", 22, 22.2, null)),
        )
        assertEquals(4, drives.size)
        assertEquals(listOf(b, loose, a, null), drives.map { it.file })
        assertNull("no trip for a short start", drives[1].trip)
        assertEquals("length from the last row", 41_250L, drives[1].durationMs)
        assertEquals(0L, DriveExport.durationOf(log("20261201_000000", text = "timestamp,elapsed_ms,rpm\n")))
        assertEquals(128.5, drives.sumOf { it.km }, 0.001)
    }

    @Test
    fun theLastEveningMinuteStillBelongsToThatDay() {
        val drives = DriveExport.drives(
            emptyList(), listOf(trip("2026-12-18T23:59:00", 30, 10.0, null), trip("2026-12-19T00:01:00", 30, 10.0, null)),
        )
        val one = DriveExport.between(drives, LocalDate.of(2026, 12, 18), LocalDate.of(2026, 12, 18), zone)
        assertEquals(listOf(at("2026-12-18T23:59:00")), one.map { it.start })
        assertEquals(2, DriveExport.between(drives, LocalDate.of(2026, 12, 18), LocalDate.of(2026, 12, 19), zone).size)
        assertEquals("DashWise_2026-12-18.zip", DriveExport.fileName(one, zone))
        assertEquals("DashWise_2026-12-18_2026-12-19.zip", DriveExport.fileName(drives, zone))
    }

    @Test
    fun simulatorDrivesAndTheRunningLogAreLeftOut() {
        val real = log("20261220_130720"); val sim = log("20261220_120000", "sim_"); val running = log("20261220_170000")
        val drives = DriveExport.exportable(DriveExport.drives(listOf(real, sim, running), emptyList()), recording = running)
        assertEquals(listOf(real), drives.map { it.file })
    }

    @Test
    fun theZipHoldsTheLogsUnchangedAndOneRowPerDrive() {
        val b = log("20261220_130720", text = "timestamp,rpm\n2026-12-20T13:07:22,1310.0\n")
        // two trips in one log (engine restarted while recording by hand): the file is in the zip once
        val zip = export(
            DriveExport.drives(listOf(b), listOf(trip("2026-12-20T13:07:20", 34, 48.6, b, listOf("Oil < 5 & hot")), trip("2026-12-20T13:45:14", 2, 0.6, b))),
        )
        assertEquals(setOf("drives.xlsx", "logs/log_20261220_130720.csv"), zip.keys)
        assertEquals(b.readText(), zip["logs/log_20261220_130720.csv"]!!.decodeToString())
        val sheet = unzip(zip["drives.xlsx"]!!)["xl/worksheets/sheet1.xml"]!!.decodeToString()
        assertEquals(3, Regex("<row ").findAll(sheet).count())
        assertTrue("text is escaped", sheet.contains("Swift &amp; Co &lt;Sport&gt;") && sheet.contains("Oil &lt; 5 &amp; hot"))
        assertTrue("numbers are numbers", sheet.contains("<v>48.6</v>"))
        // for checking the file with a real spreadsheet program
        System.getProperty("java.io.tmpdir")?.let { File(it, "dashwise_drives_test.xlsx").writeBytes(zip["drives.xlsx"]!!) }
    }

    @Test
    fun theDebugLogIsLimitedToTheseDaysAndScrubbed() {
        val drives = DriveExport.drives(emptyList(), listOf(trip("2026-12-20T13:07:20", 34, 48.6, null)))
        val old = File(dir, "debug_log.1.txt").apply { writeText("2026-12-19 10:00:00.000 ELM     > 010C\n  at yesterday\n") }
        val now = File(dir, "debug_log.txt").apply {
            writeText("2026-12-20 13:00:00.000 LINK    Ready(address=02:1A:2B:3C:4D:5E)\njava.io.IOException\n  at today\n2026-12-21 09:00:00.000 APP     later\n")
        }
        assertFalse("only when asked", export(drives).containsKey("debug_log.txt"))
        val text = export(drives, listOf(old, now))["debug_log.txt"]!!.decodeToString()
        assertTrue(text.contains("Ready(address=BT-") && text.contains("at today"))
        assertFalse(text.contains("02:1A") || text.contains("yesterday") || text.contains("later"))
    }

    @Test
    fun theDebugLogOfADrivePastMidnightIsComplete() {
        val debug = File(dir, "debug_log.txt").apply { writeText("2026-12-19 23:58:00.000 A one\n2026-12-20 00:10:00.000 A two\n2026-12-21 00:10:00.000 A three\n") }
        val text = export(DriveExport.drives(emptyList(), listOf(trip("2026-12-19T23:50:00", 30, 20.0, null))), listOf(debug)).getValue("debug_log.txt").decodeToString()
        assertTrue("one" in text && "two" in text)
        assertFalse("three" in text)
    }

    @Test
    fun aDeletedLogDoesNotStopTheExport() {
        val a = log("20261219_133944"); val b = log("20261220_130720")
        val drives = DriveExport.drives(listOf(a, b), emptyList())
        a.delete()
        assertEquals(setOf("drives.xlsx", "logs/log_20261220_130720.csv"), export(drives).keys)
    }
}
