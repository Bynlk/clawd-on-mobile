package dev.clawd.companion

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class SystemPetSettingsSmoke {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun settingsResultUsesActualGrantAndNeverStartsOnItsOwn() {
        ShadowSettings.setCanDrawOverlays(false)
        val activity = compose.activity
        val host = shadowOf(activity)
        val app = shadowOf(activity.application)
        compose.onNodeWithTag("tab-Me").performClick()
        val start = compose.onNodeWithText("开启系统桌宠")
        start.assertIsDisplayed()
        assertNull(app.peekNextStartedService())
        start.performClick()
        compose.runOnIdle {
            val settings = requireNotNull(host.nextStartedActivityForResult).intent
            assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, settings.action)
            assertEquals("package:" + activity.packageName, settings.dataString)
            host.receiveResult(settings, Activity.RESULT_OK, Intent())
        }
        start.assertIsDisplayed()
        assertFalse(SystemPet.running.value)
        assertNull(app.peekNextStartedService())
        start.performClick()
        compose.runOnIdle {
            val settings = requireNotNull(host.nextStartedActivityForResult).intent
            ShadowSettings.setCanDrawOverlays(true)
            host.receiveResult(settings, Activity.RESULT_CANCELED, Intent())
        }
        compose.waitForIdle()
        assertNotNull(app.nextStartedService)
        assertNull(app.nextStartedService)
    }
}
