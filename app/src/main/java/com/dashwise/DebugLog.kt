package com.dashwise

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Persistent debug log on the tablet: adapter traffic, connection/ECU state changes, scanner,
 * logger and recorder events, and crashes with stack traces.
 *
 * Written on its own thread to Android/data/com.dashwise/files/debug/debug_log.txt, flushed at
 * least once a second and immediately on a crash. When it passes 4 MB it becomes debug_log.1.txt,
 * .1 becomes .2 and so on; with [OLD_FILES] old ones at most ~16 MB is kept, about 4 hours of driving.
 */
object DebugLog {
    private const val MAX_BYTES = 4_000_000L
    private const val OLD_FILES = 3
    private const val TAG = "DebugLog"

    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "DebugLog").apply { isDaemon = true } }
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT) // only used on the executor thread

    @Volatile private var dir: File? = null
    private var writer: BufferedWriter? = null
    private var size = 0L
    private var flushScheduled = false // only touched on the executor thread
    private val elm = ElmLines()       // only touched on the executor thread

    fun init(context: Context) {
        dir = File(context.getExternalFilesDir(null), "debug").apply { mkdirs() }
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        log(
            "APP",
            "=== app start · DashWise $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
                "${Build.MANUFACTURER} ${Build.MODEL} ===",
        )
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            crash("Uncaught exception on thread '${thread.name}'", e)
            previous?.uncaughtException(thread, e)
        }
    }

    fun log(tag: String, message: String) {
        if (dir == null) return
        val now = System.currentTimeMillis()
        executor.execute { write(now, tag, message) }
    }

    fun error(tag: String, message: String, e: Throwable?) {
        log(tag, if (e == null) message else "$message\n${e.stackTraceToString().trimEnd()}")
    }

    /** Writes and flushes synchronously, because the process is about to die. */
    fun crash(message: String, e: Throwable) {
        if (dir == null) return
        val now = System.currentTimeMillis()
        runAndWait {
            write(now, "CRASH", "$message\n${e.stackTraceToString().trimEnd()}")
            writer?.flush()
        }
    }

    /** Flush without waiting (e.g. when the app goes to the background). */
    fun flushSoon() {
        if (dir == null) return
        executor.execute {
            try {
                writer?.flush()
            } catch (e: IOException) {
                Log.w(TAG, "flush", e)
            }
        }
    }

    /** Flushes and returns the log files, oldest first. Call off the main thread. */
    fun filesForSharing(): List<File> {
        runAndWait {
            elm.takeWaiting()?.let { writeLine(it) }
            writer?.flush()
        }
        return files().filter { it.exists() && it.length() > 0 }
    }

    /** Total size of the log files in bytes. */
    fun sizeBytes(): Long = files().filter { it.exists() }.sumOf { it.length() }

    fun clear() {
        runAndWait {
            writer?.close()
            writer = null
            elm.takeWaiting()
            files().forEach { it.delete() }
            size = 0
        }
        log("APP", "log cleared")
    }

    private fun runAndWait(block: () -> Unit) {
        try {
            executor.submit {
                try {
                    block()
                } catch (e: IOException) {
                    Log.w(TAG, "write", e)
                }
            }.get(2, TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "runAndWait", e)
        }
    }

    private fun current(): File? = dir?.let { File(it, "debug_log.txt") }
    private fun old(n: Int): File? = dir?.let { File(it, "debug_log.$n.txt") }
    /** Oldest first. */
    private fun files(): List<File> = (OLD_FILES downTo 1).mapNotNull { old(it) } + listOfNotNull(current())

    private fun write(time: Long, tag: String, message: String) = elm.add(time, tag, message).forEach { writeLine(it) }

    private fun writeLine(l: ElmLines.Line) {
        try {
            val w = writer ?: open() ?: return
            val line = "${timeFormat.format(Date(l.time))} ${l.tag.padEnd(7)} ${l.message}\n"
            w.write(line)
            size += line.length
            if (size > MAX_BYTES) {
                rotate()
            } else if (!flushScheduled) {
                // Write the burst to disk one second later, even if nothing else is logged after it.
                flushScheduled = true
                executor.schedule({
                    flushScheduled = false
                    try {
                        writer?.flush()
                    } catch (e: IOException) {
                        Log.w(TAG, "flush", e)
                    }
                }, 1, TimeUnit.SECONDS)
            }
        } catch (e: IOException) {
            Log.w(TAG, "write failed", e)
            writer = null
        }
    }

    private fun open(): BufferedWriter? {
        val file = current() ?: return null
        size = file.length()
        return BufferedWriter(FileWriter(file, true)).also { writer = it }
    }

    private fun rotate() {
        writer?.close()
        writer = null
        old(OLD_FILES)?.delete()
        for (n in OLD_FILES - 1 downTo 1) old(n)?.takeIf { it.exists() }?.renameTo(old(n + 1)!!)
        current()?.renameTo(old(1)!!)
        size = 0
    }
}
