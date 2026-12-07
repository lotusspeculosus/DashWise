package com.dashwise.elm

import com.dashwise.ble.BleTransport
import com.dashwise.safety.CommandGuard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Serial command queue on top of the BLE link.
 *
 * - One command in flight: callers queue on a fair [Mutex] (FIFO).
 * - A reply is complete when the ELM327 prints its '>' prompt.
 * - After a timeout or a cancelled caller the adapter may still be busy. The next command waits
 *   (up to 1.5 s) for that late prompt first, because a byte sent to a busy ELM327 aborts the
 *   running request and is then dropped, so the new command would be lost.
 */
class ElmLink(private val transport: BleTransport) {

    private val mutex = Mutex()
    private val lock = Any()
    private val buffer = StringBuilder()
    private var pending: CompletableDeferred<String>? = null
    private val busy = MutableStateFlow(false)

    /** Receives "> cmd" / "< reply" lines for the on-screen traffic log. */
    @Volatile var traffic: ((String) -> Unit)? = null

    init {
        transport.setListener(object : BleTransport.Listener {
            override fun onData(bytes: ByteArray) = onBytes(bytes)
            override fun onLinkLost() = failPending()
        })
    }

    private fun onBytes(bytes: ByteArray) {
        synchronized(lock) {
            for (b in bytes) {
                val ch = (b.toInt() and 0xFF).toChar()
                when (ch) {
                    '\u0000' -> Unit
                    '>' -> {
                        val reply = buffer.toString()
                        buffer.setLength(0)
                        busy.value = false
                        pending?.complete(reply)
                        pending = null
                    }
                    else -> buffer.append(ch)
                }
            }
        }
    }

    private fun failPending() {
        synchronized(lock) {
            pending?.completeExceptionally(LinkLostException())
            pending = null
            buffer.setLength(0)
            busy.value = false
        }
    }

    /** Sends one whitelisted command and returns the raw text before the '>' prompt. */
    suspend fun send(command: String, timeoutMs: Long = 2_000): String = mutex.withLock {
        val cmd = try {
            CommandGuard.requireAllowed(command)
        } catch (e: SecurityException) {
            traffic?.invoke("BLOCKED $command (${e.message})")
            throw e
        }

        if (busy.value) {
            withTimeoutOrNull(1_500) { busy.first { !it } }
        }

        val reply = CompletableDeferred<String>()
        synchronized(lock) {
            buffer.setLength(0) // drop stray bytes
            pending = reply
            busy.value = true
        }
        traffic?.invoke("> $cmd")
        try {
            transport.writeCommand(cmd)
        } catch (e: Exception) {
            synchronized(lock) {
                if (pending === reply) pending = null
                busy.value = false
            }
            throw e
        }

        val text = withTimeoutOrNull(timeoutMs) { reply.await() }
        if (text == null) {
            synchronized(lock) { if (pending === reply) pending = null }
            traffic?.invoke("< (timeout)")
            throw ElmTimeoutException(cmd)
        }
        // The VIN reply (09 02) is never written to the traffic / debug log: only that it arrived.
        traffic?.invoke("< " + if (cmd.startsWith("0902")) "(VIN reply, ${text.length} characters, not logged)" else ElmParser.oneLine(text))
        text
    }
}
