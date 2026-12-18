package dev.clawd.companion

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class DecisionEntrySmoke {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun decisionTapNavigatesOnceAndDoesNotOpenAnyRequest() {
        compose.onNodeWithTag("tab-Me").performClick()
        fun dispatch(intent: Intent) = compose.runOnIdle {
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(compose.activity, intent)
        }
        dispatch(Intent())
        compose.onNodeWithText("开启系统桌宠").assertIsDisplayed()
        dispatch(Intent(OPEN_SHARED_REQUESTS, Uri.parse("https://untrusted.invalid")))
        compose.onNodeWithText("开启系统桌宠").assertIsDisplayed()
        dispatch(Intent(OPEN_SHARED_REQUESTS))
        compose.onNodeWithText("尚未配对电脑").assertIsDisplayed()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.onNodeWithTag("tab-Me").performClick()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("开启系统桌宠").assertIsDisplayed()
        dispatch(Intent(OPEN_SHARED_REQUESTS))
        compose.onNodeWithText("尚未配对电脑").assertIsDisplayed()
    }
}
