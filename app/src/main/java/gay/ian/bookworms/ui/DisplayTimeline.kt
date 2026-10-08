package gay.ian.bookworms.ui

/** Uses monotonic elapsed time so pauses and delayed frames cannot extend a bounded session. */
internal object DisplayTimeline {
    /** `visitIndex` counts minutes since the current view appeared; it restarts at every view boundary, even when one view repeats. */
    data class Frame(val contentIndex: Int, val viewIndex: Int, val expired: Boolean, val visitIndex: Int)

    fun frame(elapsedMillis: Long, viewMinutes: Int, sessionMinutes: Int, viewCount: Int): Frame {
        val minutes = elapsedMillis.coerceAtLeast(0) / 60_000
        return Frame(
            contentIndex = minutes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            viewIndex = ((minutes / viewMinutes.coerceAtLeast(1)) % viewCount.coerceAtLeast(1)).toInt(),
            expired = sessionMinutes > 0 && minutes >= sessionMinutes,
            visitIndex = (minutes % viewMinutes.coerceAtLeast(1)).toInt(),
        )
    }
}
