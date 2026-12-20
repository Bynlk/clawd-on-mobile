package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SessionTimelineTest {
    @Test fun recordsKnownTransitionsUsingObservationTime() {
        val start = SessionObservations()
        assertSame(start, start.observe("unknown", 1))
        val running = start.observe("running", 5)
        assertSame(running, running.observe("running", 6))
        val missing = running.observe(null, 7)
        assertEquals(running.events, missing.events)
        assertEquals(listOf(8L, 5L), missing.observe("running", 8).events.map { it.atMillis })
    }

    @Test fun retainsTheNewestTenEventsInObservationOrder() {
        var observations = SessionObservations()
        for (i in 0L..12L) {
            observations = observations.observe(if (i % 2 == 0L) "running" else "done", i)
        }
        assertEquals((12L downTo 3L).toList(), observations.events.map { it.atMillis })
    }
}
