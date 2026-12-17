package dev.clawd.companion

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class SessionMarksSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val review = LanSession("review", "Codex", "Atlas", "Review", 10, "running")
    private val a = LanDevice("a", "Studio", "192.168.1.2", LanStatus.Online, true, listOf(review,
        review.copy(id = "attention", title = "Needs attention", activity = "attention", updatedAtMillis = 1)))
    private val b = a.copy(id = "b", sessions = listOf(review.copy(activity = "done", updatedAtMillis = 30)))
    private val devices = mutableStateOf(listOf(a, b))
    private val opened = mutableListOf<Pair<String, String>>()

    @After fun clearPreferences() {
        for (name in listOf("session_marks", "appearance")) {
            compose.activity.getSharedPreferences(name, 0).edit().clear().commit()
        }
    }

    private fun show(): SessionMarks {
        val prefs = Preferences(compose.activity).apply { chooseMode(BrowseMode.Recent) }
        val marks = SessionMarks(compose.activity)
        compose.setContent {
            MaterialTheme {
                SessionBrowser(SessionFeed(visibleSessions(devices.value)) {
                    opened.add(it.deviceId to it.id)
                }, prefs, marks = marks) {}
            }
        }
        return marks
    }

    private fun row(source: SessionRow) = hasTestTag("recent-session-row") and hasText(source.title) and
        hasText("${source.device} · ${source.agent} · ${source.project}")

    private fun control(tag: String): SemanticsNodeInteraction {
        val matcher = hasTestTag("session-mark-$tag")
        compose.onNodeWithTag("session-browser-list").performScrollToNode(matcher)
        return compose.onNode(matcher).assertIsDisplayed()
    }

    private fun showOnlyB() {
        compose.onNodeWithContentDescription("搜索设备、Agent、项目或会话").performClick()
        val label = deviceLabels(devices.value).getValue("b")
        compose.onNode(hasSetTextAction()).performTextInput(label)
    }

    @Test fun favoriteAndPinActionsOnlyChangeTheSelectedSource() {
        val marks = show()
        val (first, _, second) = visibleSessions(devices.value)
        showOnlyB()
        control("favorite").performClick()
        control("pin").performClick()
        compose.runOnIdle {
            assertTrue(marks.favorite(second))
            assertTrue(marks.pinned(second))
            assertFalse(marks.favorite(first))
            assertFalse(marks.pinned(first))
            assertTrue(opened.isEmpty())
        }
        control("favorites-only").performClick()
        compose.onNode(row(second)).assertExists()
        control("pin").performClick()
        control("favorite").performClick()
        compose.onNode(row(second)).assertDoesNotExist()
        control("favorites-only").performClick()
        compose.onNode(row(second)).assertExists()
        compose.runOnIdle {
            assertFalse(marks.favorite(second))
            assertFalse(marks.pinned(second))
        }
    }

    @Test fun revokedSourceCannotBeMarkedByAnEarlierClick() {
        val marks = show()
        val (first, _, second) = visibleSessions(devices.value)
        showOnlyB()
        val button = control("favorite")
        val stale = checkNotNull(button.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.runOnIdle { devices.value = listOf(a, b.copy(allowed = false)) }
        compose.onNode(row(second)).assertDoesNotExist()
        button.assertDoesNotExist()
        compose.runOnIdle {
            stale()
            assertFalse(marks.favorite(second))
            assertFalse(marks.favorite(first))
            assertTrue(opened.isEmpty())
        }
    }

    // Keep all three rows mounted so the bounds share one layout and scroll offset.
    @Test @Config(qualifiers = "zh-rCN-w390dp-h1200dp-port-mdpi")
    fun attentionPrecedesPinsAndSortChangesTheOrderOfSameNamedRows() {
        val marks = show()
        val (first, alert, second) = visibleSessions(devices.value)
        val rows = listOf(first, alert, second)
        compose.runOnIdle {
            assertEquals(listOf(alert, second, first), marks.ordered(rows, false))
            marks.togglePinned(first)
            assertEquals(listOf(alert, first, second), marks.ordered(rows, false))
            marks.togglePinned(first)
        }
        control("sort").performClick()
        compose.onNodeWithTag("session-mark-sort-Status").performClick()
        compose.runOnIdle {
            assertEquals(SessionSort.Status, marks.sort)
            assertEquals(listOf(alert, first, second), marks.ordered(rows, false))
        }
        val alertTop = compose.onNode(row(alert)).getUnclippedBoundsInRoot().top
        val firstTop = compose.onNode(row(first)).getUnclippedBoundsInRoot().top
        val secondTop = compose.onNode(row(second)).getUnclippedBoundsInRoot().top
        check(alertTop < firstTop && firstTop < secondTop)
    }
}
