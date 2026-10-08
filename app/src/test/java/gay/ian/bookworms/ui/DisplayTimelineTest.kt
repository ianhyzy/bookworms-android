package gay.ian.bookworms.ui

import org.junit.Assert.*
import org.junit.Test

class DisplayTimelineTest {
    @Test fun contentChangesAtEachMinuteAndViewsAtTheChosenBoundary() {
        assertEquals(DisplayTimeline.Frame(0, 0, false, 0), DisplayTimeline.frame(59_999, 5, 30, 4))
        assertEquals(DisplayTimeline.Frame(1, 0, false, 1), DisplayTimeline.frame(60_000, 5, 30, 4))
        for (viewMinutes in listOf(5, 10, 15)) {
            assertEquals(0, DisplayTimeline.frame(viewMinutes * 60_000L - 1, viewMinutes, 0, 4).viewIndex)
            assertEquals(1, DisplayTimeline.frame(viewMinutes * 60_000L, viewMinutes, 0, 4).viewIndex)
            assertEquals(0, DisplayTimeline.frame(viewMinutes * 60_000L * 4, viewMinutes, 0, 4).viewIndex)
        }
    }
    @Test fun eachVisitCountsFromZeroEvenWhenOneViewRepeats() {
        assertEquals(listOf(0, 4, 0, 1), listOf(0, 4, 5, 6).map { DisplayTimeline.frame(it * 60_000L, 5, 0, 2).visitIndex })
        assertEquals(1, DisplayTimeline.frame(5 * 60_000L, 5, 0, 2).viewIndex)
        assertEquals(listOf(0, 9, 0), listOf(10, 19, 20).map { DisplayTimeline.frame(it * 60_000L, 10, 0, 1).visitIndex })
    }
    @Test fun everyBoundedSessionExpiresAtItsDeadlineEvenWhenTicksAreDelayed() {
        for (duration in listOf(30, 60, 120)) {
            assertFalse(DisplayTimeline.frame(duration * 60_000L - 1, 10, duration, 3).expired)
            assertTrue(DisplayTimeline.frame(duration * 60_000L, 10, duration, 3).expired)
            assertTrue(DisplayTimeline.frame((duration + 18) * 60_000L, 10, duration, 3).expired)
        }
    }
    @Test fun unlimitedSessionsAndEmptyViewListsAreSafe() {
        assertFalse(DisplayTimeline.frame(Long.MAX_VALUE, 10, 0, 0).expired)
        assertEquals(0, DisplayTimeline.frame(999_999, 10, 0, 0).viewIndex)
        assertEquals(0, DisplayTimeline.frame(-1, 10, 30, 2).contentIndex)
    }
}
