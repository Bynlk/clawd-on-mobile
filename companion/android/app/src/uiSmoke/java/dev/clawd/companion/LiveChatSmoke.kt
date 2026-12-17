package dev.clawd.companion

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class LiveChatSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    @Test fun readThenGrantSendAndQueryUnknown() {
        val row = mutableStateOf(SessionRow("id", "one", "PC", "Codex", "project", "title", 1, chat = "read"))
        val peer = LanCredentials("localhost", 1234, "one", "PC", "key")
        var sends = 0
        val wire = object : ChatTransport {
            override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?) =
                LanHistory(listOf(LanMessage("message", "assistant", "hello", 1, false)), null)
            override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String {
                check(text == "ping")
                sends++
                return "unknown"
            }
            override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String) = "queued"
        }
        val chat = LanChat(wire, ReceiptLedger(TestReceipts())) { _, _ -> peer }
        kotlinx.coroutines.runBlocking { chat.restore(setOf(peer.pin)) }
        val pets = PetLibrary(compose.activity.application, compose.activity.lifecycleScope)
        compose.setContent {
            CompositionLocalProvider(LocalPetLibrary provides pets) {
                MaterialTheme { ChatDialog(row.value, chat) {} }
            }
        }
        fun awaitText(text: String) {
            compose.waitUntil(5000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }
        awaitText("hello")
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.runOnIdle { row.value = row.value.copy(chat = "write", activity = "attention") }
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.runOnIdle { row.value = row.value.copy(activity = "idle") }
        compose.onNode(hasSetTextAction()).performTextInput("ping")
        compose.onNodeWithContentDescription("发送").performClick()
        awaitText("查询发送结果")
        compose.onNodeWithText("查询发送结果").performClick()
        awaitText("已排队，尚未确认执行")
        compose.runOnIdle { check(sends == 1) }
    }
}
