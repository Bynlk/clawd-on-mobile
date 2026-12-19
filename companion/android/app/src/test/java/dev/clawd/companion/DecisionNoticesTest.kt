package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class DecisionNoticesTest {
    @Test fun independentClaudeAndCodexGrantsDoNotClearOtherRequests() {
        val notices = DecisionNotices { 0L }
        assertEquals(BackgroundAlertChange.Show, notices.updateSources("a", null, "first"))
        assertEquals(BackgroundAlertChange.None, notices.updateSources("a", null, "first"))
        assertEquals(BackgroundAlertChange.Show, notices.updateSources("a", "first", "first"))
        assertEquals(BackgroundAlertChange.None, notices.updateSources("a", "first", null))
        assertEquals(BackgroundAlertChange.Show, notices.updateSources("b", null, "second"))
        assertEquals(BackgroundAlertChange.None, notices.updateSources("a", null, null))
        assertEquals(BackgroundAlertChange.Clear, notices.updateSources("b", null, null))
    }
    @Test fun deviceAndRequestAreIndependentAndClearingOneLeavesTheOther() {
        val notices = DecisionNotices { 0L }
        assertEquals(BackgroundAlertChange.None, notices.update("a", null))
        assertEquals(BackgroundAlertChange.Show, notices.update("a", "same"))
        assertEquals(BackgroundAlertChange.None, notices.update("a", "same"))
        assertEquals(BackgroundAlertChange.Show, notices.update("b", "same"))
        assertEquals(BackgroundAlertChange.None, notices.update("a", null))
        assertEquals(BackgroundAlertChange.Clear, notices.update("b", null))
        assertEquals(BackgroundAlertChange.None, notices.update("b", "same"))
    }

    @Test fun foregroundHidesNotificationWithoutReplayingTheSameShare() {
        var time = 0L
        val notices = DecisionNotices { time }
        assertEquals(BackgroundAlertChange.Show, notices.update("desktop", "first"))
        notices.hide()
        time = 30000
        assertEquals(BackgroundAlertChange.None, notices.update("desktop", "first"))
        assertEquals(BackgroundAlertChange.Show, notices.update("desktop", "fresh"))
        assertEquals(BackgroundAlertChange.Clear, notices.update("desktop", null))
    }
}
