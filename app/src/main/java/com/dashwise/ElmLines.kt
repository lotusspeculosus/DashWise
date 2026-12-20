package com.dashwise

/**
 * Joins a command and its answer into one debug log line, so the log holds about 1.5× as much driving:
 *
 *     14:10:08.680 ELM     > 010B < 7E803410BD7 60ms
 *
 * Nothing is left out: the time is that of the command, and the end shows how long the answer took.
 * A command without an answer keeps a line of its own.
 */
internal class ElmLines {
    class Line(val time: Long, val tag: String, val message: String)

    private var command: Line? = null

    fun add(time: Long, tag: String, message: String): List<Line> {
        val waiting = command
        command = null
        if (waiting != null && tag == TAG && message.startsWith("< ") && time >= waiting.time) {
            return listOf(Line(waiting.time, TAG, "${waiting.message} $message ${time - waiting.time}ms"))
        }
        val line = Line(time, tag, message)
        if (tag == TAG && message.startsWith("> ")) {
            command = line
            return listOfNotNull(waiting)
        }
        return listOfNotNull(waiting, line)
    }

    /** The command still waiting for its answer (before sharing the log or a crash). */
    fun takeWaiting(): Line? = command.also { command = null }

    private companion object { const val TAG = "ELM" }
}
