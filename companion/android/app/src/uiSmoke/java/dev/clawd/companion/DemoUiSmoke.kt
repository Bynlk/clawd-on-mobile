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
class DemoUiSmoke {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun text(label: String) = compose.onNodeWithText(label, substring = true)
    private fun enter() {
        text("未连接任何电脑").assertDoesNotExist()
        text("体验本地演示").performScrollTo().performClick()
        text("未连接任何电脑").assertIsDisplayed()
        text("2 项待审批").assertIsDisplayed()
    }

    @Test fun searchAndCheckWithoutSending() {
        enter()
        text("按状态").performClick()
        compose.onNodeWithContentDescription("搜索会话").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("依赖冲突")
        compose.onNodeWithContentDescription("排查构建依赖冲突", substring = true).performClick()
        text("核对最新状态").performScrollTo().performClick()
        text("核对后仍未找到回执").assertExists()
        text("核对最新状态").assertDoesNotExist()
        compose.onNodeWithText("重新发送").assertDoesNotExist()
        text("返回会话列表").performClick()
        compose.onNodeWithContentDescription("排查构建依赖冲突", substring = true).assertExists()
    }

    @Test fun phone() {
        enter()
        compose.onNodeWithContentDescription("修复权限心跳超时", substring = true).performClick()
        text("npm test").assertIsDisplayed()
        compose.onNodeWithText("批准").performScrollTo().performClick()
        compose.onNode(hasText("确认批准") and hasClickAction()).performClick()
        text("本次演示已记录批准").assertExists()
        text("退出演示").performClick()
        enter()
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w960dp-h740dp-land-night-mdpi")
    fun tablet() {
        enter()
        text("选择一条会话").assertIsDisplayed()
        compose.onNodeWithContentDescription("清理构建缓存脚本", substring = true).performClick()
        compose.onNodeWithContentDescription("有删除风险", substring = true).assertExists()
        text("涉及删除操作").assertExists()
        compose.onNodeWithText("批准").performScrollTo().performClick()
        compose.onNode(hasText("模拟批准删除") and hasClickAction()).assertExists()
        text("取消").performClick()
        text("2 项待审批").assertIsDisplayed()
        compose.onNodeWithText("批准").performScrollTo().performClick()
        compose.onNode(hasText("模拟批准删除") and hasClickAction()).performClick()
        text("1 项待审批").assertIsDisplayed()
        text("本次演示已记录批准").assertExists()
        text("退出演示").performClick()
        text("体验本地演示").assertExists()
    }
}
