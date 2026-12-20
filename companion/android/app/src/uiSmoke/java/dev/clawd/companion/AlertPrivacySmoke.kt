package dev.clawd.companion

import android.app.Notification
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
class AlertPrivacySmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    @Test fun privateTextSurvivesReopenWithoutChangingDestinationsOrStartingMonitoring() {
        val context = compose.activity
        val prefs = Preferences(context)
        val initial = BackgroundAlertsRuntime.run.value
        compose.setContent {
            MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
                BackgroundAlertPreference(prefs, hasPeers = false)
            } }
        }
        val toggle = compose.onNodeWithTag("alert-hide-kind")
        toggle.performScrollTo().assertIsOff().performClick().assertIsOn()
        assertTrue(Preferences(context).hideAlertKind)
        val alert = backgroundAlertNotification(context, running = false)
        val decision = backgroundAlertNotification(context, running = false, decision = true)
        for (note in listOf(alert, decision)) {
            assertEquals(context.getString(R.string.alert_private_title), note.extras.getCharSequence(Notification.EXTRA_TITLE))
            assertEquals(context.getString(R.string.alert_private_body), note.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertEquals(Notification.VISIBILITY_SECRET, note.visibility)
            assertTrue(note.contentIntent.isImmutable)
            assertNull(shadowOf(note.contentIntent).savedIntent.extras)
            assertNull(note.actions)
        }
        assertNull(shadowOf(alert.contentIntent).savedIntent.action)
        assertEquals(OPEN_SHARED_REQUESTS, shadowOf(decision.contentIntent).savedIntent.action)
        val ongoing = backgroundAlertNotification(context, running = true)
        assertEquals(context.getString(R.string.background_alert_running), ongoing.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(1, ongoing.actions.size)
        toggle.performClick().assertIsOff()
        assertFalse(Preferences(context).hideAlertKind)
        val restored = backgroundAlertNotification(context, running = false, decision = true)
        assertEquals(context.getString(R.string.background_decision_event), restored.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(initial, BackgroundAlertsRuntime.run.value)
    }
}
