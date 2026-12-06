package com.dashwise.obd

import com.dashwise.elm.hex4

/**
 * The Suzuki engine data block (service 21 00 on the engine ECU 7E0, ~208 data bytes) as seen by
 * the Decode tool. It appears there as one entry with the pseudo "header" [HEADER] and DID
 * [BLOCK_DID]; a single byte of it is the pseudo DID ([HEADER], byte index). [HEADER] is never sent
 * to the car: it is only a name inside the app (the command guard would refuse it as a CAN ID).
 */
object EngineBlock {
    const val HEADER = "21@7E0"
    const val BLOCK_DID = 0x2100

    fun isBlock(header: String) = header == HEADER

    /** The whole block entry (as opposed to one byte of it). */
    fun isWholeBlock(header: String, did: Int) = header == HEADER && did == BLOCK_DID

    /**
     * Two bytes starting at [index] (the second is 0 past the end), so per-byte formulas can use
     * A (this byte) and B (the next one, for 16-bit values). Null when [index] is outside the block.
     */
    fun slice(block: IntArray, index: Int): IntArray? =
        if (index in block.indices) intArrayOf(block[index], block.getOrElse(index + 1) { 0 }) else null

    /** How a DID is shown in the Decode/Scanner screens. */
    fun title(header: String, did: Int): String = when {
        !isBlock(header) -> "$header · 22 ${hex4(did)}"
        did == BLOCK_DID -> "Engine data block 21 00"
        else -> "21 00 · byte $did"
    }

    /** Short name used in suggestions ("Temperature byte 8" instead of "Temperature 0008"). */
    fun shortName(header: String, did: Int): String = if (isBlock(header)) "byte $did" else hex4(did)
}
