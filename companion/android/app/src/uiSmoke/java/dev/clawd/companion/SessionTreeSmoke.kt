package dev.clawd.companion

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class BrowserFixtureActivity : ComponentActivity()

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class SessionTreeSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    @Test fun pressKeepsRowAlignedAndSearchOpensCorrectDevice() {
        val prefs = Preferences(compose.activity)
        val rows = listOf(
            SessionRow("1", "a", "Alpha", "Agent", "project", "first", 2),
            SessionRow("1", "b", "Beta", "Agent", "project", "second", 1),
        )
        var opened: SessionRow? = null
        val feed = SessionFeed(rows) { opened = it }
        val pets = PetLibrary(compose.activity.application, compose.activity.lifecycleScope)
        compose.setContent {
            CompositionLocalProvider(LocalPetLibrary provides pets) {
                MaterialTheme { SessionBrowser(feed, prefs) {} }
            }
        }
        val group = compose.onNodeWithText("Alpha")
        val leaf = compose.onNodeWithText("first")
        val before = leaf.getUnclippedBoundsInRoot()
        group.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(600)
        assertEquals(before, leaf.getUnclippedBoundsInRoot())
        group.performTouchInput { up() }
        leaf.assertDoesNotExist()
        compose.onNodeWithContentDescription("搜索设备、Agent、项目或会话").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Beta")
        compose.onNodeWithText("second").performClick()
        assertEquals(rows.last(), opened)
    }
}
