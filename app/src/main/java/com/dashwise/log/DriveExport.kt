package com.dashwise.log

import com.dashwise.PrivacyScrubber
import com.dashwise.drive.TripSummary
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One drive: its log file, its trip summary, or both (a log may be deleted, a short start has no trip). */
data class LoggedDrive(val start: Long, val durationMs: Long, val file: File?, val trip: TripSummary?) {
    val km: Double get() = trip?.distanceKm ?: 0.0
    val key: String get() = "$start ${file?.name}"
    fun day(zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
    /** The day it ended: the next one for a drive past midnight. */
    fun lastDay(zone: ZoneId): LocalDate = Instant.ofEpochMilli(start + durationMs).atZone(zone).toLocalDate()
}

/**
 * Export of drives as one zip: the CSV log of every drive (logs/), drives.xlsx with one summary row
 * per drive, and – only if asked – the debug log of those days with private details removed.
 * Kept free of Android so it can be tested.
 */
object DriveExport {
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    private val NAME = Regex("(?:log|sim)_(\\d{8}_\\d{6})\\.csv")

    /** When the log was started, from its name (the file date is when it ended). */
    fun startOf(file: File, zone: ZoneId = ZoneId.systemDefault()): Long =
        NAME.matchEntire(file.name)?.let { m ->
            runCatching { LocalDateTime.parse(m.groupValues[1], STAMP).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
        } ?: file.lastModified()

    /** Length of a log, from "elapsed_ms" in its last complete row (the file date changes when it is copied). */
    fun durationOf(file: File): Long = try {
        java.io.RandomAccessFile(file, "r").use { f ->
            val tail = ByteArray(minOf(f.length(), 4_096L).toInt())
            f.seek(f.length() - tail.size)
            f.readFully(tail)
            tail.decodeToString().substringBeforeLast('\n', "").substringAfterLast('\n').split(',').getOrNull(1)?.toLongOrNull() ?: 0
        }
    } catch (e: java.io.IOException) {
        0
    }

    /** Newest first. Every trip is a drive; a log that belongs to no trip is one too. */
    fun drives(files: List<File>, trips: List<TripSummary>): List<LoggedDrive> {
        val byName = files.associateBy { it.name }
        val fromTrips = trips.map { LoggedDrive(it.start, it.durationS * 1000, it.logFile?.let(byName::get), it) }
        val used = fromTrips.mapNotNull { it.file }.toSet()
        val fromFiles = files.filter { it !in used }.map { f ->
            LoggedDrive(startOf(f), durationOf(f), f, null)
        }
        return (fromTrips + fromFiles).sortedByDescending { it.start }
    }

    /** Simulator drives and the log being written now are left out. */
    fun exportable(drives: List<LoggedDrive>, recording: File?): List<LoggedDrive> =
        drives.filter { d -> d.file == null || (d.file != recording && !d.file.name.startsWith("sim_")) }

    fun between(drives: List<LoggedDrive>, from: LocalDate, to: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<LoggedDrive> =
        drives.filter { it.day(zone) in from..to }

    private fun files(drives: List<LoggedDrive>) = drives.mapNotNull { it.file }.distinct()

    /**
     * Expected size of the zip in bytes, from real drives: logs shrink to about 16 %, the debug log to
     * about 13 % of at most ~1.2 kB for every second of these drives.
     */
    fun estimate(drives: List<LoggedDrive>, debugBytes: Long): Long {
        val debug = minOf(debugBytes.toDouble(), drives.sumOf { it.durationMs } * 1.2)
        return (files(drives).sumOf { it.length() } * 0.16 + debug * 0.13).toLong() + 6_000
    }

    fun fileName(drives: List<LoggedDrive>, zone: ZoneId = ZoneId.systemDefault()): String {
        val days = drives.map { it.day(zone) }
        val first = days.minOrNull() ?: return "DashWise.zip"
        val last = days.max()
        return if (first == last) "DashWise_$first.zip" else "DashWise_${first}_$last.zip"
    }

    /**
     * Writes the zip. [debugLogs] oldest first, empty to leave the debug log out; [carName] gives the
     * name of a car id. [checkpoint] is called between files and may throw to stop.
     */
    fun write(
        out: OutputStream,
        drives: List<LoggedDrive>,
        debugLogs: List<File> = emptyList(),
        zone: ZoneId = ZoneId.systemDefault(),
        carName: (String) -> String? = { null },
        checkpoint: () -> Unit = {},
    ) {
        ZipOutputStream(out.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("drives.xlsx"))
            zip.write(DriveSheet.build(drives.sortedBy { it.start }, zone, carName))
            zip.closeEntry()
            for (f in files(drives)) {
                checkpoint()
                if (!f.exists()) continue // deleted meanwhile
                zip.putNextEntry(ZipEntry("logs/${f.name}").apply { time = f.lastModified() })
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            if (debugLogs.isNotEmpty()) {
                val days = drives.flatMap { listOf(it.day(zone), it.lastDay(zone)) }.map { it.toString() }.toSet()
                zip.putNextEntry(ZipEntry("debug_log.txt"))
                var keep = false // lines without a date (stack traces) belong to the line before
                for (f in debugLogs) {
                    checkpoint()
                    f.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            if (DATED.containsMatchIn(line)) keep = line.take(10) in days
                            if (keep) zip.write((PrivacyScrubber.scrubLine(line) + "\n").toByteArray())
                        }
                    }
                }
                zip.closeEntry()
            }
        }
    }

    private val DATED = Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:")
}
