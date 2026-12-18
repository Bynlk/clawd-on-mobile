package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundAlertTrackerTest {
    private val idle = NoticeActivity.Idle
    private val attention = NoticeActivity.Attention
    private val interrupted = NoticeActivity.Interrupted
    private val none = BackgroundAlertChange.None
    private val show = BackgroundAlertChange.Show
    private val clear = BackgroundAlertChange.Clear

    private fun state(activity: NoticeActivity, epoch: String = "same", id: String = "same-id") =
        BackgroundNoticeState(epoch, mapOf(id to activity))

    @Test fun onlyContinuousTransitionsNotifyAndFailureResetsTheBaseline() {
        val tracker = BackgroundAlertTracker()
        assertEquals(none, tracker.update("A", state(attention)))
        assertEquals(none, tracker.update("A", state(idle)))
        assertEquals(show, tracker.update("A", state(attention)))
        assertEquals(none, tracker.update("A", state(attention)))
        assertEquals(show, tracker.update("A", state(interrupted)))
        assertEquals(clear, tracker.update("A", null))
        assertEquals(none, tracker.update("A", state(attention)))
    }

    @Test fun identicalIdsAcrossComputersKeepSeparateBaselinesAndRevocation() {
        val tracker = BackgroundAlertTracker()
        assertEquals(none, tracker.update("A", state(idle)))
        assertEquals(none, tracker.update("B", state(attention)))
        assertEquals(show, tracker.update("A", state(attention)))
        assertEquals(none, tracker.update("B", null))
        assertEquals(clear, tracker.update("A", state(attention, epoch = "regranted")))
        assertEquals(none, tracker.update("A", state(attention, epoch = "regranted")))
    }

    @Test fun aNewUnseenRowDoesNotInheritAnotherRowsBaselineOrVisibleAlert() {
        val tracker = BackgroundAlertTracker()
        assertEquals(none, tracker.update("A", state(idle)))
        assertEquals(show, tracker.update("A", state(attention)))
        assertEquals(clear, tracker.update("A", state(attention, id = "different")))
        assertEquals(none, tracker.update("A", state(attention)))
    }

    @Test fun rapidReturnAndLeaveChangesTheBackgroundGeneration() {
        val token = Any()
        val start = BackgroundAlertsRuntime.visibility.value
        try {
            BackgroundAlertsRuntime.visible(token, true)
            assertTrue(BackgroundAlertsRuntime.visibility.value.open)
            BackgroundAlertsRuntime.visible(token, false)
            assertFalse(BackgroundAlertsRuntime.visibility.value.open)
            assertTrue(BackgroundAlertsRuntime.visibility.value.epoch > start.epoch)
        } finally {
            BackgroundAlertsRuntime.visible(token, false)
        }
    }
}
