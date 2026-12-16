package com.dashwise.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.util.Log
import android.os.SystemClock
import com.dashwise.DebugLog
import com.dashwise.elm.LinkLostException
import com.dashwise.i18n.t
import com.dashwise.safety.CommandGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bluetooth link to an ELM327 adapter: Bluetooth LE (GATT) or classic Bluetooth (serial / SPP).
 *
 * - BLE (tested with the Vgate iCar Pro BLE): connects, raises MTU, discovers services, finds a
 *   write + notify characteristic (preferred service e7810a71-…, then FFF0/FFE0, then any other
 *   service) and enables notifications.
 * - Classic Bluetooth (most cheap ELM327 adapters): an RFCOMM serial socket to a paired adapter.
 * - Keeps reconnecting with backoff (2 s … 15 s, later once a minute) until [disconnect] is
 *   called, or until it has failed for [GIVE_UP_AFTER_MS]; then it stops to save battery
 *   ([stoppedAfterRetries], [onGaveUp]). Opening the app or Android Auto connects again.
 * - [writeCommand] is the only path to the radio for both kinds; it re-checks the command whitelist.
 */
@SuppressLint("MissingPermission") // permissions are requested in the Connect screen before connect()
class BleTransport(private val context: Context, private val scope: CoroutineScope) {

    sealed interface LinkState {
        data object Idle : LinkState
        data class Connecting(val address: String, val step: String) : LinkState
        data class Ready(val address: String, val name: String?, val mtu: Int) : LinkState
        data class Waiting(val address: String, val attempt: Int, val reason: String, val retryInMs: Long) : LinkState
    }

    interface Listener {
        fun onData(bytes: ByteArray)
        fun onLinkLost()
    }

    private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    @Volatile private var listener: Listener? = null
    @Volatile private var active: Link? = null
    private var loopJob: Job? = null
    private val writeMutex = Mutex()

    private val manager: BluetoothManager? = context.getSystemService(BluetoothManager::class.java)

    fun setListener(l: Listener) {
        listener = l
    }

    /** True after the reconnect loop gave up (see [GIVE_UP_AFTER_MS]); cleared by [connect]/[disconnect]. */
    @Volatile var stoppedAfterRetries: Boolean = false
        private set

    /** Called once when the reconnect loop gives up (the app stops its foreground service). */
    @Volatile var onGaveUp: (() -> Unit)? = null

    /** Start (or restart) connecting to [address]; keeps retrying until [disconnect]. */
    /** Local test builds only (not published builds): the "Simulator" adapter answers like a real car, without Bluetooth. */
    val simulatorAllowed: Boolean = com.dashwise.BuildConfig.TEST_TOOLS &&
        (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun connect(address: String) {
        stoppedAfterRetries = false
        val previous = loopJob
        val sim = address == com.dashwise.sim.Simulator.ADDRESS && simulatorAllowed
        loopJob = scope.launch {
            previous?.cancelAndJoin()
            if (sim) runSimulator() else runLoop(address)
        }
    }

    private suspend fun runSimulator() {
        try {
            _state.value = LinkState.Connecting(com.dashwise.sim.Simulator.ADDRESS, t("Starting simulator"))
            delay(400)
            com.dashwise.sim.Simulator.reset()
            com.dashwise.sim.Simulator.active = true
            DebugLog.log("BLE", "connected to the SIMULATOR (demo car, debug build) – nothing is uploaded")
            _state.value = LinkState.Ready(com.dashwise.sim.Simulator.ADDRESS, com.dashwise.sim.Simulator.NAME, 247)
            kotlinx.coroutines.awaitCancellation()
        } finally {
            com.dashwise.sim.Simulator.active = false
        }
    }

    fun disconnect() {
        stoppedAfterRetries = false
        loopJob?.cancel()
        loopJob = null
        active?.close()
        active = null
        com.dashwise.sim.Simulator.active = false
        _state.value = LinkState.Idle
        listener?.onLinkLost()
    }

    /** Writes one command plus CR. Throws [LinkLostException] if the link is not usable. */
    suspend fun writeCommand(command: String) {
        val safe = CommandGuard.requireAllowed(command) // second, independent check
        if (com.dashwise.sim.Simulator.active) {
            val reply = com.dashwise.sim.Simulator.reply(safe)
            val extra = com.dashwise.sim.Simulator.takeExtraDelay()
            scope.launch {
                delay((if (safe == "ATZ") 600 else 35L + (safe.hashCode() and 0x1F)) + extra) // feel like the real adapter
                listener?.onData(reply.toByteArray(Charsets.US_ASCII))
            }
            return
        }
        val link = active ?: throw LinkLostException("Not connected")
        writeMutex.withLock { link.write((safe + "\r").toByteArray(Charsets.US_ASCII)) }
    }

    private suspend fun runLoop(address: String) {
        var attempt = 0
        var failingSince = SystemClock.elapsedRealtime()
        while (true) {
            var link: Link? = null
            val reason = try {
                link = openLink(address)
                val upAt = SystemClock.elapsedRealtime()
                _state.value = LinkState.Ready(address, link.name, if (link.payloadSize > 0) link.payloadSize + 3 else 0)
                link.disconnected.await()
                // A link that drops again within seconds (an adapter that rejects every command)
                // still counts as failing; only one that stayed up a while resets the backoff.
                if (SystemClock.elapsedRealtime() - upAt >= STABLE_LINK_MS) {
                    attempt = 0
                    failingSince = SystemClock.elapsedRealtime()
                }
                "Link lost"
            } catch (e: CancellationException) {
                link?.close()
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "connect failed", e)
                DebugLog.log("BLE", "connect failed: ${e.javaClass.simpleName}: ${e.message}")
                e.message ?: e.javaClass.simpleName
            }
            if (active === link) active = null
            link?.close()
            listener?.onLinkLost()
            attempt++
            val failingMs = SystemClock.elapsedRealtime() - failingSince
            if (failingMs >= GIVE_UP_AFTER_MS) {
                DebugLog.log("BLE", "stopped reconnecting after ${failingMs / 60_000} min and $attempt tries (saves battery); opening the app or Android Auto tries again")
                stoppedAfterRetries = true
                _state.value = LinkState.Idle
                onGaveUp?.invoke()
                return
            }
            val wait = retryDelayMs(attempt)
            _state.value = LinkState.Waiting(address, attempt, reason, wait)
            delay(wait)
        }
    }

    /** A connected adapter, BLE or classic: write bytes, learn when it drops, close it. */
    private interface Link {
        val name: String?
        /** Largest write per packet (BLE MTU − 3); 0 for classic Bluetooth (a stream). */
        val payloadSize: Int
        val disconnected: CompletableDeferred<Unit>
        suspend fun write(bytes: ByteArray)
        fun close()
    }

    private suspend fun openLink(address: String): Link {
        val adapter = manager?.adapter ?: throw IOException("No Bluetooth adapter")
        if (!adapter.isEnabled) throw IOException("Bluetooth is off")
        val device = adapter.getRemoteDevice(address)
        return if (isClassic(device)) openSpp(device, address) else openGatt(device, address)
    }

    /** Classic-only adapters (and paired adapters Android knows only as classic) use the serial port profile. */
    private fun isClassic(device: BluetoothDevice): Boolean = device.type == BluetoothDevice.DEVICE_TYPE_CLASSIC

    // ---- classic Bluetooth (SPP) ----

    private suspend fun openSpp(device: BluetoothDevice, address: String): Link {
        step(address, t("Connecting (classic Bluetooth)"))
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            throw IOException("Pair the adapter in Android's Bluetooth settings first (PIN usually 1234 or 0000)")
        }
        manager?.adapter?.cancelDiscovery() // discovery slows RFCOMM connects down a lot
        val socket = device.createRfcommSocketToServiceRecord(SPP)
        val link = SppLink(device.name, socket)
        try {
            // socket.connect() blocks and ignores coroutine cancellation: a watchdog closes the
            // socket after 15 s, which makes connect() fail at once.
            val timedOut = AtomicBoolean(false)
            val watchdog = scope.launch {
                delay(15_000)
                timedOut.set(true)
                runCatching { socket.close() }
            }
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { socket.connect() }
            } catch (e: IOException) {
                if (timedOut.get()) throw IOException("Connect timeout")
                throw e
            } finally {
                watchdog.cancel()
            }
            link.startReading()
            DebugLog.log("BLE", "Using classic Bluetooth (SPP) to ${device.name ?: address}")
            active = link
            return link
        } catch (t: Throwable) {
            link.close()
            throw if (t is IOException && t.message?.contains("timeout") != true) IOException("Classic Bluetooth connect failed: ${t.message}") else t
        }
    }

    private inner class SppLink(override val name: String?, private val socket: android.bluetooth.BluetoothSocket) : Link {
        override val payloadSize = 0
        private val raw = RawLog()
        override val disconnected = CompletableDeferred<Unit>()
        private val closed = AtomicBoolean(false)

        fun startReading() {
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val buf = ByteArray(512)
                try {
                    val input = socket.inputStream
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) {
                            val bytes = buf.copyOf(n)
                            raw.log(bytes)
                            listener?.onData(bytes)
                        }
                    }
                } catch (e: IOException) {
                    // socket closed or adapter gone
                } finally {
                    disconnected.complete(Unit)
                }
            }
        }

        override suspend fun write(bytes: ByteArray) {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    socket.outputStream.write(bytes)
                    socket.outputStream.flush()
                }
            } catch (e: IOException) {
                throw LinkLostException(e.message ?: "Link lost")
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            try {
                socket.close()
            } catch (e: IOException) {
                Log.w(TAG, "close", e)
            }
            disconnected.complete(Unit)
        }
    }

    // ---- Bluetooth LE (GATT) ----

    @Suppress("DEPRECATION") // connectGatt(…, TRANSPORT_LE) is deprecated in API 37 but is the call for Android 8–16
    private suspend fun openGatt(device: BluetoothDevice, address: String): Link {
        val link = GattLink(device.name)
        try {
            step(address, t("Connecting"))
            link.gatt = device.connectGatt(context, false, link, BluetoothDevice.TRANSPORT_LE)
                ?: throw IOException("connectGatt returned null")
            withTimeoutOrNull(15_000) { link.connected.await() } ?: throw IOException("Connect timeout")
            val gatt = link.gatt!!
            delay(300) // some adapters drop the first request when it comes straight after connect

            step(address, t("Requesting MTU"))
            if (gatt.requestMtu(247)) withTimeoutOrNull(3_000) { link.mtu.await() }

            step(address, t("Discovering services"))
            if (!gatt.discoverServices()) throw IOException("discoverServices refused")
            withTimeoutOrNull(10_000) { link.services.await() } ?: throw IOException("Service discovery timeout")

            val picked = pickCharacteristics(gatt.services)
            if (picked == null) {
                DebugLog.log("BLE", "No write + notify characteristic. Services found:\n" + describe(gatt.services))
                throw IOException("No write + notify characteristic found")
            }
            val (writeChar, notifyChar) = picked
            link.writeChar = writeChar
            val chosen = "service ${notifyChar.service.uuid} write=${writeChar.uuid} notify=${notifyChar.uuid} mtu=${link.payloadSize + 3}"
            Log.i(TAG, "Using $chosen")
            DebugLog.log("BLE", "Using $chosen")

            step(address, t("Enabling notifications"))
            if (!gatt.setCharacteristicNotification(notifyChar, true)) throw IOException("setCharacteristicNotification failed")
            val cccd = notifyChar.getDescriptor(CCCD)
            if (cccd != null) {
                val value = if (notifyChar.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                if (!writeDescriptorCompat(gatt, cccd, value)) throw IOException("CCCD write refused")
                withTimeoutOrNull(5_000) { link.descriptorWritten.await() } ?: throw IOException("CCCD write timeout")
            }
            active = link
            return link
        } catch (t: Throwable) {
            link.close()
            throw t
        }
    }

    private fun step(address: String, text: String) {
        _state.value = LinkState.Connecting(address, text)
    }

    private fun pickCharacteristics(
        services: List<BluetoothGattService>,
    ): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
        val ordered = services
            .filter { it.uuid !in GENERIC_SERVICES }
            .sortedBy {
                when (it.uuid) {
                    VLINK_SERVICE -> 0
                    FFF0, FFE0 -> 1
                    else -> 2
                }
            }
        for (service in ordered) {
            val chars = service.characteristics
            val canNotify = { c: BluetoothGattCharacteristic ->
                c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
            }
            val canWrite = { c: BluetoothGattCharacteristic ->
                c.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            }
            chars.firstOrNull { canNotify(it) && canWrite(it) }?.let { return it to it }
            val n = chars.firstOrNull(canNotify)
            val w = chars.firstOrNull(canWrite)
            if (n != null && w != null) return w to n
        }
        return null
    }

    private fun describe(services: List<BluetoothGattService>): String = services.joinToString("\n") { s ->
        "  ${s.uuid}\n" + s.characteristics.joinToString("\n") { c ->
            val p = c.properties
            val flags = listOfNotNull(
                "read".takeIf { p and BluetoothGattCharacteristic.PROPERTY_READ != 0 },
                "write".takeIf { p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 },
                "writeNoResp".takeIf { p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 },
                "notify".takeIf { p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 },
                "indicate".takeIf { p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 },
            )
            "    ${c.uuid} [${flags.joinToString(",")}]"
        }
    }

    @Suppress("DEPRECATION")
    private fun writeDescriptorCompat(gatt: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            gatt.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
        } else {
            d.value = value
            gatt.writeDescriptor(d)
        }

    /** One GATT connection attempt. A fresh instance per attempt keeps stale callbacks harmless. */
    private inner class GattLink(override val name: String?) : BluetoothGattCallback(), Link {
        var gatt: BluetoothGatt? = null
        var writeChar: BluetoothGattCharacteristic? = null
        @Volatile override var payloadSize = 20

        val connected = CompletableDeferred<Unit>()
        override val disconnected = CompletableDeferred<Unit>()
        val mtu = CompletableDeferred<Int>()
        val services = CompletableDeferred<Unit>()
        val descriptorWritten = CompletableDeferred<Unit>()
        @Volatile private var writeAck: CompletableDeferred<Int>? = null
        private val closed = AtomicBoolean(false)
        private val raw = RawLog()

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            failAll(IOException("Closed"))
            try {
                gatt?.disconnect()
                gatt?.close()
            } catch (e: Exception) {
                Log.w(TAG, "close", e)
            }
        }

        private fun failAll(e: Exception) {
            connected.completeExceptionally(e)
            mtu.completeExceptionally(e)
            services.completeExceptionally(e)
            descriptorWritten.completeExceptionally(e)
            writeAck?.completeExceptionally(e)
            disconnected.complete(Unit)
        }

        @Suppress("DEPRECATION")
        override suspend fun write(bytes: ByteArray) {
            val g = gatt ?: throw LinkLostException()
            val c = writeChar ?: throw LinkLostException()
            val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            var offset = 0
            while (offset < bytes.size) {
                val end = minOf(offset + payloadSize, bytes.size)
                val chunk = bytes.copyOfRange(offset, end)
                val ack = CompletableDeferred<Int>()
                writeAck = ack
                val accepted = if (Build.VERSION.SDK_INT >= 33) {
                    g.writeCharacteristic(c, chunk, type) == BluetoothStatusCodes.SUCCESS
                } else {
                    c.writeType = type
                    c.value = chunk
                    g.writeCharacteristic(c)
                }
                if (!accepted) throw LinkLostException("GATT write refused")
                val status = try {
                    withTimeoutOrNull(2_000) { ack.await() }
                } catch (e: IOException) {
                    throw LinkLostException(e.message ?: "Link lost")
                } ?: throw LinkLostException("GATT write timeout")
                if (status != BluetoothGatt.GATT_SUCCESS) throw LinkLostException("GATT write status $status")
                offset = end
            }
        }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                failAll(IOException("Disconnected (GATT status $status)"))
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) payloadSize = (mtu - 3).coerceIn(20, 244)
            this.mtu.complete(mtu)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) services.complete(Unit)
            else services.completeExceptionally(IOException("Service discovery failed ($status)"))
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) descriptorWritten.complete(Unit)
            else descriptorWritten.completeExceptionally(IOException("CCCD write failed ($status)"))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            writeAck?.complete(status)
        }

        // Android 13+
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            raw.log(value)
            listener?.onData(value)
        }

        // Android 8–12
        @Deprecated("Replaced by the overload with a value parameter on API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            c.value?.let {
                val bytes = it.copyOf()
                raw.log(bytes)
                listener?.onData(bytes)
            }
        }
    }

    /**
     * Logs the first few chunks an adapter sends after connecting as hex + text, so a log shows
     * exactly what an odd adapter answers (e.g. a "?" to every command). Only the start of each
     * connection: the reset banner and the first setup replies, before any car data.
     */
    private class RawLog {
        private val count = java.util.concurrent.atomic.AtomicInteger(0)

        fun log(bytes: ByteArray) {
            if (count.getAndIncrement() >= RAW_LOG_CHUNKS) return
            val shown = bytes.copyOf(minOf(bytes.size, 48))
            val hex = shown.joinToString(" ") { String.format(java.util.Locale.ROOT, "%02X", it.toInt() and 0xFF) }
            val text = shown.map { b -> val c = b.toInt() and 0xFF; if (c in 0x20..0x7E) c.toChar() else '.' }.joinToString("")
            DebugLog.log("RAW", "< ${bytes.size} B: $hex |$text|" + if (bytes.size > shown.size) " …" else "")
        }
    }

    companion object {
        private const val TAG = "BleTransport"
        /** Stop reconnecting after this long without a working link (a dead adapter drained batteries). */
        const val GIVE_UP_AFTER_MS = 30 * 60_000L
        /** A link that stays up this long counts as working. */
        private const val STABLE_LINK_MS = 2 * 60_000L
        private const val RAW_LOG_CHUNKS = 6

        /** 2 s, 4 s, 8 s, 15 s; then every 15 s for about two minutes; then once a minute. */
        fun retryDelayMs(attempt: Int): Long = when {
            attempt <= 4 -> minOf(1000L shl attempt, 15_000L)
            attempt <= 12 -> 15_000L
            else -> 60_000L
        }
        val VLINK_SERVICE: UUID = UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2")
        /** Serial Port Profile – what classic-Bluetooth ELM327 adapters speak. */
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        val FFF0: UUID = uuid16(0xFFF0)
        val FFE0: UUID = uuid16(0xFFE0)
        private val CCCD: UUID = uuid16(0x2902)
        private val GENERIC_SERVICES = setOf(uuid16(0x1800), uuid16(0x1801), uuid16(0x180A), uuid16(0x180F))

        fun uuid16(short: Int): UUID =
            UUID.fromString(String.format(java.util.Locale.ROOT, "0000%04x-0000-1000-8000-00805f9b34fb", short))
    }
}
