package com.dashwise.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

data class FoundDevice(
    val address: String,
    val name: String?,
    val rssi: Int,
    val likelyObd: Boolean,
)

@SuppressLint("MissingPermission")
class BleScanner(private val context: Context) {

    private val manager: BluetoothManager? = context.getSystemService(BluetoothManager::class.java)

    val isBluetoothOn: Boolean get() = manager?.adapter?.isEnabled == true

    /**
     * Classic-Bluetooth devices already paired with the phone (classic ELM327 adapters don't show
     * up in a BLE scan; they have to be paired once in Android's Bluetooth settings).
     */
    fun pairedClassic(): List<FoundDevice> = try {
        manager?.adapter?.bondedDevices.orEmpty()
            .filter { it.type == android.bluetooth.BluetoothDevice.DEVICE_TYPE_CLASSIC }
            .map { d -> FoundDevice(d.address, d.name, 0, looksLikeObd(d.name)) }
            .sortedWith(compareByDescending<FoundDevice> { it.likelyObd }.thenBy { AdapterNames.knownNotObd(it.name) }.thenBy { it.name ?: "" })
    } catch (e: SecurityException) {
        emptyList()
    }

    /** Unfiltered low-latency scan; the iCar Pro does not always advertise its service UUID. */
    fun scan(): Flow<FoundDevice> = callbackFlow {
        val scanner = manager?.adapter?.bluetoothLeScanner
        if (scanner == null || !manager.adapter.isEnabled) {
            close(IllegalStateException("Bluetooth is off"))
            return@callbackFlow
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                trySend(result.toFound())
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { trySend(it.toFound()) }
            }

            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("BLE scan failed (code $errorCode)"))
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, callback)
        awaitClose {
            try {
                scanner.stopScan(callback)
            } catch (_: Exception) {
            }
        }
    }

    private fun ScanResult.toFound(): FoundDevice {
        val name = scanRecord?.deviceName ?: device.name
        val uuids = scanRecord?.serviceUuids?.map { it.uuid }.orEmpty()
        val likely = looksLikeObd(name) ||
            uuids.any { it == BleTransport.VLINK_SERVICE || it == BleTransport.FFF0 || it == BleTransport.FFE0 }
        return FoundDevice(device.address, name, rssi, likely)
    }

    private fun looksLikeObd(name: String?): Boolean {
        val compact = name?.uppercase().orEmpty().replace("-", "").replace(" ", "").replace("_", "")
        return listOf("VLINK", "OBD", "ELM", "VGATE", "ICAR", "KONNWEI", "VEEPEAK", "CARISTA", "SCAN").any { compact.contains(it) }
    }
}
