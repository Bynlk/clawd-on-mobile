package dev.clawd.companion

import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class BrowserReturnSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val tab = mutableStateOf("Sessions")
    private val a = LanDevice("a", "Studio", "192.168.1.2", LanStatus.Online, true,
        (0..39).map { LanSession("s$it", "Codex", "Group $it", "Review $it", 100L - it) })
    private val b = a.copy(id = "b", sessions = listOf(a.sessions[24].copy(updatedAtMillis = 200)))
    private val devices = mutableStateOf(listOf(a, b))
    private val opened = mutableListOf<Pair<String, String>>()

    @After fun clearPreferences() {
        compose.activity.getSharedPreferences("appearance", 0).edit().clear().commit()
    }

    private fun show(mode: BrowseMode, steps: Boolean = false) {
        val prefs = Preferences(compose.activity).apply {
            chooseMode(mode)
            chooseSteps(steps)
            chooseGroupOrder(GroupOrder.ProjectDeviceAgent)
        }
        compose.setContent {
            MaterialTheme {
                val filters = remember { BrowserFilter() }
                val pages = rememberSaveableStateHolder()
                pages.SaveableStateProvider(tab.value) {
                    if (tab.value == "Sessions") {
                        SessionBrowser(SessionFeed(visibleSessions(devices.value)) {
                            opened.add(it.deviceId to it.id)
                        }, prefs, filters = filters) {}
                    }
                }
            }
        }
    }

    private fun leave(destination: String) {
        compose.runOnIdle { tab.value = destination }
        compose.onNodeWithTag("session-browser-list").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h844dp-port-mdpi")
    fun compactRowsKeepTextAndTheSameClickTarget() {
        val prefs = Preferences(compose.activity).apply { chooseMode(BrowseMode.Recent) }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                MaterialTheme {
                    SessionBrowser(SessionFeed(visibleSessions(listOf(a.copy(sessions = a.sessions.take(1))))) {
                        opened.add(it.deviceId to it.id)
                    }, prefs) {}
                }
            }
        }
        val row = compose.onNodeWithTag("recent-session-row")
        compose.onNodeWithTag("session-browser-list").performScrollToNode(hasTestTag("recent-session-row"))
        row.assertTextContains("Review 0").assertTextContains("Studio · Codex · Group 0").assertHasClickAction()
        val standard = row.getUnclippedBoundsInRoot().let { it.bottom - it.top }
        compose.runOnIdle { prefs.chooseSessionDensity(SessionDensity.Compact) }
        val compact = row.getUnclippedBoundsInRoot().let { it.bottom - it.top }
        assertTrue(compact < standard)
        assertTrue(compact >= 48.dp)
        row.assertTextContains("Review 0").assertTextContains("Studio · Codex · Group 0").performClick()
        compose.runOnIdle { assertEquals(listOf("a" to "s0"), opened) }
    }

    private fun returnToSessions() { compose.runOnIdle { tab.value = "Sessions" } }

    private fun goTo(label: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("session-browser-list").performScrollToNode(hasText(label))
        return compose.onNodeWithText(label).assertIsDisplayed()
    }

    private fun roundTrip(label: String) {
        val row = goTo(label)
        val position = row.getUnclippedBoundsInRoot()
        leave("Devices")
        returnToSessions()
        row.assertIsDisplayed()
        assertEquals(position, row.getUnclippedBoundsInRoot())
        leave("Me")
        returnToSessions()
        row.assertIsDisplayed()
        assertEquals(position, row.getUnclippedBoundsInRoot())
    }

    @Test fun recentKeepsItsLongListOffset() {
        show(BrowseMode.Recent)
        roundTrip("Review 28")
    }

    @Test fun firstVisibleFrameAfterReturnKeepsTheRecentAnchor() {
        show(BrowseMode.Recent)
        val row = goTo("Review 28")
        val before = row.getUnclippedBoundsInRoot()
        leave("Devices")
        val initialRow = compose.onNodeWithText("Review 0")
        val list = compose.onNodeWithTag("session-browser-list")
        val rows = compose.onAllNodesWithTag("recent-session-row", useUnmergedTree = true)
        compose.mainClock.autoAdvance = false
        try {
            returnToSessions()
            val mainLooper = shadowOf(Looper.getMainLooper())
            // Compose's test clock drives recomposition. Robolectric's main looper
            // runs the separately posted Android measure/layout work.
            mainLooper.idle()
            var observed = false
            repeat(20) {
                compose.mainClock.advanceTimeByFrame()
                mainLooper.idle()
                if (rows.fetchSemanticsNodes().isNotEmpty() || list.isDisplayed() && initialRow.isDisplayed()) {
                    assertTrue("The first frame with recent rows must contain the saved anchor", row.isDisplayed())
                    assertEquals(before, row.getUnclippedBoundsInRoot())
                    assertTrue("The list start must not flash into view", !initialRow.isDisplayed())
                    observed = true
                }
            }
            assertTrue("No rendered list was observed after returning", observed)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun callbacksFromEarlierMountsCannotOpenSessions() {
        show(BrowseMode.Recent)
        for (destination in listOf("Devices", "Me")) {
            val row = goTo("Review 28")
            val click = requireNotNull(row.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            leave(destination)
            compose.runOnIdle { click(); assertEquals(0, opened.size) }
            returnToSessions()
            row.assertIsDisplayed()
            compose.runOnIdle { click(); assertEquals(0, opened.size) }
        }
        goTo("Review 28").performClick()
        compose.runOnIdle { assertEquals(listOf("a" to "s28"), opened) }
    }

    @Test fun projectTreeKeepsItsExpandedLeafAndOffset() {
        show(BrowseMode.Projects)
        roundTrip("Review 24")
    }

    @Test fun combinedKeepsItsExpandedTreeAndOffset() {
        show(BrowseMode.Both)
        val projects = hasText("项目") and hasText("41") and hasClickAction()
        compose.onNodeWithTag("session-browser-list").performScrollToNode(projects)
        compose.onNode(projects).performClick()
        roundTrip("Group 28")
    }

    @Test fun recentRestoresTheSameSourceAfterAnOffscreenReorder() {
        show(BrowseMode.Recent)
        val source = deviceLabels(devices.value).getValue("a")
        val target = hasTestTag("recent-session-row") and hasText("Review 28") and
            hasText("$source · Codex · Group 28")
        compose.onNodeWithTag("session-browser-list").performScrollToNode(target)
        val row = compose.onNode(target).assertIsDisplayed()
        val position = row.getUnclippedBoundsInRoot()
        leave("Devices")
        compose.runOnIdle {
            devices.value = listOf(a.copy(sessions = a.sessions +
                a.sessions.last().copy(id = "insertion", title = "New arrival", updatedAtMillis = 300)), b)
        }
        returnToSessions()
        assertEquals(position, row.assertIsDisplayed().getUnclippedBoundsInRoot())
    }

    @Test fun stepPathSurvivesReturnAndFallsBackWhenItsSourceIsRevoked() {
        show(BrowseMode.Projects, steps = true)
        val sources = deviceLabels(devices.value)
        goTo("Group 24").performClick()
        goTo(sources.getValue("b")).performClick()
        goTo("Codex").performClick()
        compose.onNodeWithText("Review 24").assertIsDisplayed()
        leave("Devices")
        returnToSessions()
        compose.onNodeWithText("Review 24").assertIsDisplayed()
        leave("Me")
        compose.runOnIdle { devices.value = listOf(a, b.copy(allowed = false)) }
        returnToSessions()
        goTo(sources.getValue("a"))
        compose.onNodeWithText(sources.getValue("b")).assertDoesNotExist()
        compose.onNodeWithText("Review 24").assertDoesNotExist()
    }

    @Test fun returningSearchKeepsSelectionWithoutRestoringFocus() {
        show(BrowseMode.Recent)
        compose.onNodeWithContentDescription("搜索设备、Agent、项目或会话").performClick()
        val search = compose.onNode(hasSetTextAction())
        search.performTextInput("Revew")
        search.performSemanticsAction(SemanticsActions.SetSelection) { it(3, 3, false) }
        val selection = search.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        leave("Devices")
        returnToSessions()
        search.assertTextContains("Revew").assertIsNotFocused()
        assertEquals(selection, search.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        compose.onNodeWithContentDescription("清空搜索文字").performClick()
        search.assertExists()
        compose.onNodeWithContentDescription("清空搜索文字").assertDoesNotExist()
        search.performTextInput("Review 24")
        compose.onNodeWithTag("activity-filter").performClick()
        compose.onNodeWithTag("activity-filter-All").assertTextContains("2")
        compose.onNodeWithTag("activity-filter-Unavailable").performScrollTo().performClick()
        compose.onNodeWithTag("clear-active-filters").performClick()
        search.assertDoesNotExist()
    }
}
