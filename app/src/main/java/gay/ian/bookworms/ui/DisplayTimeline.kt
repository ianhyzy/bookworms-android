package gay.ian.bookworms.ui

/** Uses monotonic elapsed time so pauses and delayed frames cannot extend a bounded session. */
internal object DisplayTimeline {
    data class Frame(val contentIndex: Int, val viewIndex: Int, val expired: Boolean)

    fun frame(elapsedMillis: Long, viewMinutes: Int, sessionMinutes: Int, viewCount: Int): Frame {
        val minutes = elapsedMillis.coerceAtLeast(0) / 60_000
        return Frame(
            contentIndex = minutes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            viewIndex = ((minutes / viewMinutes.coerceAtLeast(1)) % viewCount.coerceAtLeast(1)).toInt(),
            expired = sessionMinutes > 0 && minutes >= sessionMinutes,
        )
    }
}
