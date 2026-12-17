package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Synthetic rows and transport. Protected production hosts are not used for screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "zh-rCN-w960dp-h740dp-land-mdpi")
class AttentionCopySmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val report = LanSession("same", "Codex", "Atlas", "Review", 1, activity = "attention")
    private val first = LanDevice("a", "Studio", "192.168.1.2", LanStatus.Online, true,
        listOf(report.copy(activity = "interrupted", updatedAtMillis = 2)))
    private val second = first.copy(id = "b", sessions = listOf(report))
    private val sources = deviceLabels(listOf(first, second))

    @Test fun sameNamedSourcesRemainDistinctWhenOneNoticeDisappears() {
        val devices = mutableStateOf(listOf(first, second))
        val chosen = mutableStateOf<Pair<String, String>?>(null)
        val prefs = Preferences(compose.activity).apply { chooseMode(BrowseMode.Recent) }
        compose.setContent {
            MaterialTheme {
                val rows = visibleSessions(devices.value)
                val current = rows.singleOrNull { (it.deviceId to it.id) == chosen.value }
                SessionPanes(
                    browser = { SessionBrowser(SessionFeed(rows) { chosen.value = it.deviceId to it.id }, prefs) {} },
                    detail = if (current == null) null else ({ SessionInfo(current, embedded = true) {} }),
                )
            }
        }
        fun row(id: String, status: Int) = compose.onNode(hasTestTag("recent-session-row") and
            hasText("Review") and hasText("${sources.getValue(id)} · Codex · Atlas") and hasText(text(status)))
        val attention = R.string.browser_event_attention
        val interrupted = R.string.browser_event_interrupted
        capture("01")
        row("b", attention).performClick()
        compose.runOnIdle { assertEquals("b" to "same", chosen.value) }
        compose.onNodeWithText("${sources.getValue("b")} · Codex").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.browser_event_note)).assertIsDisplayed()
        capture("02")
        compose.onNodeWithText(compose.activity.getString(R.string.browser_attention_count, 2),
            substring = true).performClick()
        compose.runOnIdle { devices.value = listOf(first, second.copy(sessions = listOf(report.copy(activity = "idle")))) }
        row("b", attention).assertDoesNotExist()
        row("a", interrupted).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.browser_attention_count, 1),
            substring = true).assertExists()
        row("a", interrupted).performClick()
        compose.runOnIdle { assertEquals("a" to "same", chosen.value) }
        compose.onNodeWithText("${sources.getValue("a")} · Codex").assertIsDisplayed()
        capture("03")
    }

    @Test fun onlyCurrentWriteConditionsAllowSendingAndBusyReplyStaysGeneric() {
        val selected = mutableStateOf(visibleSessions(listOf(first, second)).last().copy(chat = "write"))
        val peer = LanCredentials("localhost", 3333, "b", "Studio", "key")
        val attempts = AtomicInteger()
        val wire = object : ChatTransport {
            override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?) =
                LanHistory(listOf(LanMessage("sample", "assistant", "合成回复", 1, false)), null)
            override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String {
                check(peer.pin == "b" && sessionId == "same" && text == "合成回复示例")
                attempts.incrementAndGet()
                throw LanFailure("busy")
            }
            override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String) =
                error("Unexpected result query")
        }
        val chat = LanChat(wire, ReceiptLedger(TestReceipts())) { row, write ->
            peer.takeIf { row.deviceId == it.pin && (!write || selected.value.chat == "write" &&
                selected.value.activity != "attention") }
        }
        runBlocking { chat.restore(setOf(peer.pin)) }
        compose.setContent {
            MaterialTheme {
                SessionPanes(browser = { Text(sources.getValue("b")) }, detail = {
                    ChatDialog(selected.value, chat, embedded = true) {}
                })
            }
        }
        await(R.string.live_chat_attention)
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(0, attempts.get())
        capture("04")

        // A change in activity alone must let an already authorized writer resume.
        compose.runOnIdle { selected.value = selected.value.copy(activity = "idle") }
        awaitInput()
        compose.onNode(hasSetTextAction()).assertIsEnabled()
        compose.onNodeWithText(text(R.string.live_chat_attention)).assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.live_chat_send)).assertIsNotEnabled()
        assertEquals(0, attempts.get())
        capture("06")

        // The same activity must never make a read-only grant look like a blocked writer.
        compose.runOnIdle { selected.value = selected.value.copy(chat = "read", activity = "attention") }
        await(R.string.live_chat_read)
        compose.onNodeWithText(text(R.string.live_chat_read)).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.live_chat_send)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.live_chat_attention)).assertDoesNotExist()
        capture("07")
        compose.runOnIdle { selected.value = selected.value.copy(chat = "read", activity = "idle") }
        await(R.string.live_chat_read)
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.runOnIdle { selected.value = selected.value.copy(chat = "write", activity = "interrupted") }
        await(R.string.live_chat_interrupted)
        awaitInput()
        val input = compose.onNode(hasSetTextAction())
        val send = compose.onNodeWithContentDescription(text(R.string.live_chat_send))
        val draft = "合成回复示例"
        input.performTextInput(draft)
        send.performClick()
        await(R.string.live_chat_send_busy)
        compose.onNodeWithText(text(R.string.live_chat_send_busy)).assertIsDisplayed()
        input.assertTextContains(draft).assertIsEnabled()
        send.assertIsEnabled()
        compose.onNodeWithText(text(R.string.live_chat_attention)).assertDoesNotExist()
        assertEquals(1, attempts.get())
        capture("05")
    }

    private fun text(id: Int) = compose.activity.getString(id)

    private fun awaitInput() = compose.waitUntil(6000) {
        compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun await(id: Int) {
        val label = text(id)
        compose.waitUntil(6000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture(name: String) {
        if (System.getenv("CLAWD_ATTENTION_COPY_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-36/r2")
        check(directory.mkdirs() || directory.isDirectory)
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            val colors = mutableSetOf<Int>()
            for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) colors += bitmap.getPixel(x, y)
            check(colors.size > 32)
            File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
