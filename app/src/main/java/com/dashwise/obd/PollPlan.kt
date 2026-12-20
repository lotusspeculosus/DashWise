package com.dashwise.obd

/**
 * What is read between the other values of a poll cycle, kept free of Android so it can be tested.
 *
 * Measured in the car (2026-12-20): one request takes ~60 ms. With boost read about 5× a second, rpm
 * and speed only came once per cycle (~1.1 s). They now have their own rhythm, and values that are
 * only on the phone's own screen are read less often while that screen is not visible.
 */
internal class PollPlan {
    private val lastRead = HashMap<String, Long>()

    fun read(id: String, at: Long) { lastRead[id] = at }

    fun due(id: String, now: Long, everyMs: Long): Boolean = lastRead[id]?.let { now - it >= everyMs } ?: true

    /**
     * The gauge value that has waited longest, if one is due. Never more than about twice per cycle
     * ([cycleMs]), so on a slow adapter the other values still get their turn.
     */
    fun gaugeDue(ids: List<String>, now: Long, cycleMs: Long): String? {
        val every = maxOf(GAUGE_MS, cycleMs / 2)
        return ids.filter { due(it, now, every) }.minByOrNull { lastRead[it] ?: Long.MIN_VALUE }
    }

    companion object {
        /** Boost first: MAP again after this long (two other values at ~60 ms each). */
        const val PRIORITY_MS = 110L
        /** Rpm and speed again after this long. */
        const val GAUGE_MS = 350L
        /** Values nobody can see now are read once in this many cycles. */
        const val BACKGROUND_EVERY = 3

        /** Wanted only by the phone's own screen ([SCREEN]) while that is not visible. */
        fun background(wanted: Map<String, Set<String>>, always: Set<String>, screenVisible: Boolean): Set<String> {
            if (screenVisible) return emptySet()
            val others = wanted.filterKeys { it != SCREEN }.values.flatten().toSet()
            return wanted[SCREEN].orEmpty() - others - always
        }

        /** The tag of the layout on the phone in [LiveEngine.setWanted]. */
        const val SCREEN = "layout"
    }
}
