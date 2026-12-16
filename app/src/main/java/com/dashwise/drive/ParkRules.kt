package com.dashwise.drive

/**
 * When to let go of the adapter after the car is switched off ("parked"), so the adapter can
 * sleep instead of being kept awake by DashWise (which drains the car battery) and the phone stops
 * retrying. Pure logic, ticked about once a second by [ParkWatcher]:
 *
 * - The engine ECU silent (ignition off) for the user's delay (default 2 min) → park.
 * - Android Auto closed while (or shortly before) the engine went silent → park after 30 s.
 * - The link lost while the engine was already silent (walked away) → park at once, no reconnects.
 * - While Android Auto is on screen someone is in the car (radio on): never park.
 * - Ignition on with the engine off: the ECU still answers, so that is not "silent".
 */
class ParkRules {
    enum class Engine { ALIVE, SILENT, UNKNOWN }

    /** Since when the engine ECU has been silent (null = answering, or not known yet). */
    var silentSince: Long? = null
        private set
    private var aaEndedAt: Long? = null
    private var wasProjecting = false

    /**
     * One tick. [linkLost] = the adapter link dropped and the transport is retrying. Returns the
     * reason to park now, or null.
     */
    fun tick(now: Long, linkReady: Boolean, linkLost: Boolean, engine: Engine, projecting: Boolean, delayMs: Long): String? {
        if (wasProjecting && !projecting) aaEndedAt = now
        wasProjecting = projecting
        when (engine) {
            Engine.ALIVE -> silentSince = null
            Engine.SILENT -> if (silentSince == null) silentSince = now
            Engine.UNKNOWN -> Unit
        }
        if (delayMs <= 0 || projecting) return null
        val since = silentSince ?: return null
        if (linkLost) {
            return if (now - since >= LINK_LOST_MIN_SILENT_MS) "the adapter was lost with the engine off" else null
        }
        if (!linkReady) return null
        val aaEnd = aaEndedAt?.takeIf { it >= since - AA_WINDOW_MS }
        val due = if (aaEnd != null) maxOf(since, aaEnd) + minOf(delayMs, AA_GRACE_MS) else since + delayMs
        if (now < due) return null
        return if (aaEnd != null) "Android Auto closed with the engine off" else "engine off for ${(now - since) / 1000} s"
    }

    fun reset() {
        silentSince = null
        aaEndedAt = null
    }

    companion object {
        /** Android Auto closing counts when it happened at most this long before the silence was noticed. */
        const val AA_WINDOW_MS = 60_000L
        /** Wait after Android Auto closed (the head unit can restart briefly). */
        const val AA_GRACE_MS = 30_000L
        /** A link that drops within this long of the engine going quiet is retried normally (a BLE hiccup). */
        const val LINK_LOST_MIN_SILENT_MS = 15_000L
        /** Live values older than this = the ECU stopped answering. */
        const val SILENT_AFTER_MS = 15_000L
    }
}
