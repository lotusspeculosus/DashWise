package com.dashwise.deepscan

import com.dashwise.garage.Vin

/**
 * What "Help add your car" asks, and of whom. Read-only service 22 only (the command guard enforces
 * that as well), and only on the control units that answered the standard OBD request 01 00 –
 * engine and gearbox. Airbag, ABS and body units never answer 01 00, and IDs outside 7E0–7E7 are
 * never asked, so they are never scanned.
 */
object DeepScanPlan {

    /**
     * Phase A: the DID areas where makers usually put live engine data and identification
     * (~5,000 per control unit, a few minutes). Phase B: everything else in 0000–FFFF.
     */
    val PHASE_A: List<IntRange> = listOf(
        0x0000..0x01FF,
        0x1000..0x13FF,
        0x2000..0x23FF,
        0x3000..0x30FF,
        0x4000..0x40FF,
        0x5000..0x50FF,
        0x6000..0x60FF,
        0xD000..0xD1FF,
        0xDD00..0xDDFF,
        0xE000..0xE0FF,
        0xF180..0xF19F,
        0xF400..0xF4FF,
    )

    /**
     * Never asked: the VIN (F190), the ECU serial number (F18C) and the other identification DIDs
     * that can hold the VIN or a serial (vehicle manufacturer ECU/system serials).
     */
    val SKIP: Set<Int> = setOf(0xF18C, 0xF190, 0xF1A0, 0xF1A1, 0xF1A2)

    private val phaseA: IntArray = PHASE_A.flatMap { it.toList() }.filter { it !in SKIP }.toIntArray()
    private val phaseASet = phaseA.toHashSet()
    private val phaseB: IntArray = (0x0000..0xFFFF).filter { it !in phaseASet && it !in SKIP }.toIntArray()

    fun size(phase: Phase) = if (phase == Phase.A) phaseA.size else phaseB.size
    fun didAt(phase: Phase, index: Int): Int = if (phase == Phase.A) phaseA[index] else phaseB[index]

    enum class Phase { A, B }

    /**
     * Request IDs to scan, from the response IDs that answered 01 00: 7E8 → 7E0 (engine) and
     * 7E9 → 7E1 (gearbox) first, then any other 7EA–7EF. Everything else is left out.
     */
    fun targets(ecus: List<String>): List<String> {
        val rx = ecus.map { it.uppercase() }.filter { it.length == 3 && it.startsWith("7E") && it[2] in "89ABCDEF" }.distinct()
        val req = rx.map { "7E" + "01234567"["89ABCDEF".indexOf(it[2])] }
        return req.sortedBy { it[2] }
    }

    /**
     * True if a reply may be kept: no VIN in it (the real one, or anything that looks like one), no
     * longer than [MAX_BYTES]. Anything else is dropped on the phone and never uploaded.
     */
    fun keep(data: IntArray, vin: String?): Boolean {
        if (data.size > MAX_BYTES) return false
        val text = String(CharArray(data.size) { i -> data[i].takeIf { it in 0x20..0x7E }?.toChar() ?: '\u0000' })
        if (vin != null && vin.length >= 8 && text.contains(vin.takeLast(8), ignoreCase = true)) return false
        // Any 17 printable characters in a row that look like a VIN.
        Regex("[A-HJ-NPR-Z0-9]{17}").findAll(text.uppercase()).forEach { if (Vin.plausible(it.value)) return false }
        return true
    }

    const val MAX_BYTES = 128
}
