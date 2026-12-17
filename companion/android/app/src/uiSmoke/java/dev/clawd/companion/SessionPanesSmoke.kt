package dev.clawd.companion

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w960dp-h740dp-land-mdpi")
class SessionPanesSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val width = mutableIntStateOf(960)
    private val mounted = mutableStateOf(true)
    private val review = LanSession("same", "Codex", "Atlas", "Review", 2)
    private val a = LanDevice("a", "Studio", "192.168.1.2", LanStatus.Online, true, listOf(review))
    private val b = a.copy(id = "b", sessions = listOf(review.copy(updatedAtMillis = 1)))
    private val devices = mutableStateOf(listOf(a, b))

    private fun show(initialWidth: Int = 960) {
        width.intValue = initialWidth
        val prefs = Preferences(compose.activity).apply { chooseMode(BrowseMode.Recent) }
        val receipts = object : ReceiptStore {
            override fun load() = emptyMap<Pair<String, String>, String>()
            override fun save(entries: Map<Pair<String, String>, String>) = Unit
        }
        val chat = LanChat(LanClient(), ReceiptLedger(receipts)) { _, _ -> null }
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(width.intValue.dp).fillMaxHeight()) {
                    if (mounted.value) SessionWorkspace(prefs, { devices.value }, chat, active = { mounted.value })
                }
            }
        }
    }

    private fun label(id: String) = deviceLabels(listOf(a, b)).getValue(id)
    private fun row(id: String) = compose.onNode(hasTestTag("recent-session-row") and hasText("Review") and
        hasText("${label(id)} · Codex · Atlas"))
    private fun detail(id: String) = compose.onNodeWithText("${label(id)} · Codex")
    private fun empty() = compose.onNodeWithTag("session-pane-empty")

    @Test fun crosses839And840WithoutKeepingTheOldSelection() {
        show(839)
        compose.onNodeWithTag("session-panes").assertDoesNotExist()
        row("a").performClick()
        compose.onNode(isDialog()).assertExists()
        detail("a").assertExists()
        compose.runOnIdle { width.intValue = 840 }
        compose.onNodeWithTag("session-panes").assertIsDisplayed()
        empty().assertIsDisplayed()
        detail("a").assertDoesNotExist()
        row("b").performClick()
        detail("b").assertExists()
        compose.runOnIdle { width.intValue = 839 }
        compose.onNodeWithTag("session-panes").assertDoesNotExist()
        detail("b").assertDoesNotExist()
        row("b").performClick()
        compose.onNode(isDialog()).assertExists()
        detail("b").assertExists()
    }

    @Test fun wideDetailFollowsOnlyExplicitClicksOnTheCorrectSource() {
        show()
        compose.onNodeWithTag("session-pane-browser").assertIsDisplayed()
        empty().assertIsDisplayed()
        row("a").performClick()
        detail("a").assertExists()
        row("b").performClick()
        detail("a").assertDoesNotExist()
        detail("b").assertExists()
        compose.onNodeWithText(compose.activity.getString(android.R.string.ok)).performClick()
        empty().assertIsDisplayed()
        row("a").performClick()
        detail("a").assertExists()
        compose.runOnIdle { mounted.value = false }
        detail("a").assertDoesNotExist()
        compose.runOnIdle { mounted.value = true }
        empty().assertIsDisplayed()
    }

    @Test fun pauseAndRevocationClearSelectionAndNeverReopenIt() {
        show()
        row("b").performClick()
        detail("b").assertExists()
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        empty().assertIsDisplayed()
        detail("b").assertDoesNotExist()
        row("b").performClick()
        detail("b").assertExists()
        compose.runOnIdle { devices.value = listOf(a, b.copy(allowed = false)) }
        empty().assertIsDisplayed()
        row("b").assertDoesNotExist()
        compose.runOnIdle { devices.value = listOf(a, b) }
        empty().assertIsDisplayed()
        detail("b").assertDoesNotExist()
        row("a").performClick()
        detail("a").assertExists()
    }
}
