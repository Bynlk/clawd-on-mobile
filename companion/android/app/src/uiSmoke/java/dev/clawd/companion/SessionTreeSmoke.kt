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

    @Test fun attentionFilterAndShortcutFollowLatestDevice() {
        val prefs = Preferences(compose.activity)
        prefs.chooseMode(BrowseMode.Recent)
        val first = SessionRow("1", "a", "Desk", "Agent", "project", "first", 2, "running")
        val second = first.copy(deviceId = "b", title = "second", activity = "attention", updatedAtMillis = 1)
        val rows = androidx.compose.runtime.mutableStateOf(listOf(first, second))
        var opened: SessionRow? = null
        val pets = PetLibrary(compose.activity.application, compose.activity.lifecycleScope)
        compose.setContent {
            CompositionLocalProvider(LocalPetLibrary provides pets) {
                MaterialTheme { SessionBrowser(SessionFeed(rows.value) { opened = it }, prefs) {} }
            }
        }
        compose.onNodeWithText("定位 · second").performClick()
        assertEquals(second, opened)
        compose.onNodeWithText("需关注 · 1").performClick()
        compose.onNodeWithText("最近有提示").assertExists()
        compose.onNodeWithText("first").assertDoesNotExist()
        compose.onNodeWithText("项目").performClick()
        val stopped = first.copy(activity = "interrupted")
        compose.runOnIdle { rows.value = listOf(stopped, second.copy(activity = "done")) }
        compose.onNodeWithText("first").assertExists()
        compose.onNodeWithText("最近").performClick()
        compose.onNodeWithText("定位 · first").performClick()
        assertEquals(stopped, opened)
        compose.onNodeWithText("已中断").assertExists()
        compose.runOnIdle { rows.value = listOf(first) }
        compose.onNodeWithText("暂无需关注的会话。").assertExists()
        compose.onNodeWithText("清除筛选").performClick()
        compose.onNodeWithText("工作中").assertExists()
        compose.runOnIdle { rows.value = emptyList() }
        compose.onNodeWithText("工作中").assertDoesNotExist()
        prefs.chooseMode(BrowseMode.Projects)
    }

    @Test fun temporaryBodyOnlyAppearsInDetailsAndClearsOnWithdrawal() {
        val prefs = Preferences(compose.activity)
        prefs.chooseMode(BrowseMode.Projects)
        val now = System.currentTimeMillis()
        val reply = LanReply("one", "temporary reply body", true, now, now + 240000)
        val session = LanSession("one", "Agent", "project", "title", now, reply = reply)
        val pc = LanDevice("a", "Desk", "192.168.1.2", LanStatus.Online, true, listOf(session))
        val devices = androidx.compose.runtime.mutableStateOf(listOf(pc))
        val opened = androidx.compose.runtime.mutableStateOf(false)
        val pets = PetLibrary(compose.activity.application, compose.activity.lifecycleScope)
        compose.setContent {
            CompositionLocalProvider(LocalPetLibrary provides pets) {
                MaterialTheme {
                    val rows = visibleSessions(devices.value)
                    SessionBrowser(SessionFeed(rows) { opened.value = true }, prefs) {}
                    if (opened.value) {
                        val row = rows.single()
                        SessionInfo(row, sharedReplyFor(row, devices.value)) { opened.value = false }
                    }
                }
            }
        }
        compose.onNodeWithText(reply.text).assertDoesNotExist()
        compose.onNodeWithText("已分享 1 条回复").performClick()
        compose.onNodeWithText(reply.text).assertExists()
        compose.onNodeWithText("内容已截断", substring = true).assertExists()
        compose.onNodeWithText("仅此一条", substring = true).assertExists()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.runOnIdle { devices.value = listOf(pc.copy(sessions = listOf(session.copy(reply = null)))) }
        compose.onNodeWithText(reply.text).assertDoesNotExist()
        compose.onNodeWithText("已分享 1 条回复").assertDoesNotExist()
    }
}
