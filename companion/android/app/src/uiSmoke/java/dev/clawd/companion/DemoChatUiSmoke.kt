package dev.clawd.companion

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class DemoChatUiSmoke {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val desktop = "修复权限心跳超时"
    private val laptop = "同步平板端导航"
    private fun tag(id: String) = compose.onNodeWithTag("chat-$id")
    private fun press(id: String) = tag(id).performScrollTo().performClick()
    private fun open(title: String) =
        compose.onNodeWithContentDescription(title, substring = true).performScrollTo().performClick()

    private fun start() {
        tag("input").assertDoesNotExist()
        compose.onNodeWithText("体验本地演示").performScrollTo().performClick()
        tag("filter").performClick()
    }

    private fun approveDesktop() {
        open(desktop)
        tag("input").assertDoesNotExist()
        compose.onNodeWithText("批准").performScrollTo().performClick()
        compose.onNode(hasText("确认批准") and hasClickAction()).performClick()
        tag("send").assertIsNotEnabled()
    }

    private fun edit(text: String) {
        tag("input").performScrollTo().performTextInput(text)
        tag("input").assert(hasText(text))
        tag("send").assertIsEnabled()
    }

    private fun recreate() {
        compose.waitForIdle()
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        compose.onNodeWithText("未连接任何电脑", substring = true).assertIsDisplayed()
    }

    @Test fun queueAndResponseSurviveActivityRecreationWithoutDuplicateEvents() {
        start()
        approveDesktop()
        edit("检查心跳")
        press("send")
        tag("send").assertDoesNotExist()
        tag("recover").assertDoesNotExist()
        tag("complete").assertExists()
        tag("reply").assertDoesNotExist()
        recreate()
        tag("message").assert(hasText("检查心跳", substring = true))
        press("complete")
        tag("complete").assertDoesNotExist()
        tag("reply").assert(hasText("hello from pc-a", substring = true))
        tag("send").assertIsNotEnabled()
        recreate()
        compose.onAllNodesWithTag("chat-message").assertCountEquals(1)
        compose.onAllNodesWithTag("chat-reply").assertCountEquals(1)
    }

    @Test fun lostReceiptOffersOnlyRecoveryAndExitDiscardsTheRun() {
        start()
        open(laptop)
        edit("查看导航")
        press("lose")
        recreate()
        for (id in listOf("input", "send", "lose", "complete", "reply")) tag(id).assertDoesNotExist()
        press("recover")
        tag("recover").assertDoesNotExist()
        tag("send").assertIsNotEnabled()
        tag("message").assert(hasText("查看导航", substring = true))
        tag("reply").assert(hasText("hello from pc-b", substring = true))
        compose.onNodeWithText("退出演示").performClick()
        start()
        open(laptop)
        tag("message").assertDoesNotExist()
        tag("reply").assertDoesNotExist()
        tag("send").assertIsNotEnabled()
    }

    @Test
    fun historyPagesKeepMessagesPairedAndOlderPagesReadOnly() {
        start()
        open(laptop)
        for (index in 1..6) {
            edit("消息 $index")
            press("send")
            press("complete")
        }
        compose.onAllNodesWithTag("chat-message").assertCountEquals(5)
        compose.onAllNodesWithTag("chat-reply").assertCountEquals(5)
        compose.onNodeWithText("消息 1").assertDoesNotExist()
        compose.onNodeWithText("更早消息").performScrollTo().performClick()
        tag("input").assertDoesNotExist()
        tag("message").assert(hasText("消息 1"))
        tag("reply").assert(hasText("hello from pc-b", substring = true))
        compose.onNodeWithText("较新消息").performScrollTo().performClick()
        compose.onNodeWithText("消息 6").assertExists()
        tag("input").assertExists()
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w960dp-h740dp-land-night-mdpi")
    fun sameProjectDraftsStaySeparateAndRevocationAffectsOnlyOneComputer() {
        start()
        approveDesktop()
        edit("台式机草稿")
        open(laptop)
        tag("send").assertIsNotEnabled()
        edit("轻薄本草稿")
        recreate()
        tag("input").assert(hasText("轻薄本草稿"))
        open(desktop)
        tag("input").assert(hasText("台式机草稿"))
        press("revoke")
        tag("revoked").assertExists()
        for (id in listOf("input", "send", "lose")) tag(id).assertDoesNotExist()
        open(laptop)
        tag("input").assert(hasText("轻薄本草稿"))
        open(desktop)
        tag("revoked").assertExists()
        compose.onNodeWithText("台式机草稿").assertDoesNotExist()
    }
}
