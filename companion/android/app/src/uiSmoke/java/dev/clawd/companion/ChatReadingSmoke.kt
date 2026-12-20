package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class ChatReadingSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val row = SessionRow("synthetic", "isolated", "Desk", "Codex", "Atlas", "Reading", 1, chat = "read")
    private val peer = LanCredentials("localhost", 1234, row.deviceId, "Desk", "key")
    @Volatile private var allowed = true
    @Volatile private var latest = LanHistory((16..40).map(::message), "older")
    @Volatile private var olderPage: ((String) -> LanHistory)? = null
    @Volatile private var beforeLatest: (() -> Unit)? = null

    private fun message(i: Int) = LanMessage(i.toString(), if (i % 2 == 0) "assistant" else "user",
        "Sample message $i", i.toLong(), false)

    private fun show(embedded: Boolean) {
        val wire = object : ChatTransport {
            override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?): LanHistory {
                if (before != null) return olderPage?.invoke(before) ?: LanHistory((1..19).map(::message), null)
                beforeLatest?.invoke()
                return latest
            }
            override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String =
                error("read-only fixture")
            override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String): String =
                error("read-only fixture")
        }
        val chat = LanChat(wire, ReceiptLedger(TestReceipts())) { _, _ -> peer.takeIf { allowed } }
        compose.setContent {
            MaterialTheme {
                if (embedded) SessionPanes(browser = { Text("Synthetic browser") }, detail = {
                    ChatDialog(row, chat, embedded = true) {}
                })
                else ChatDialog(row, chat) {}
            }
        }
    }

    private fun waitFor(text: String) = compose.waitUntil(6000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun label(id: Int) = compose.activity.getString(id)
    private fun list() = compose.onNodeWithTag("chat-message-list")

    private fun captureSyntheticPane(name: String) {
        if (System.getenv("CLAWD_CHAT_READING_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-30/r2")
        check(directory.mkdirs() || directory.isDirectory)
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            check(view.width > 0 && view.height > 0)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                view.draw(Canvas(it))
            }
        }
        try {
            val colors = mutableSetOf<Int>()
            for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) {
                colors += bitmap.getPixel(x, y)
            }
            check(colors.size > 32) { "Refusing blank or incomplete Android frame" }
            File(directory, "$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun searchLoadedMessagesMovesBothWaysAndClearsOnAccessLoss() {
        show(embedded = false)
        waitFor("Sample message 40")
        compose.onNodeWithTag("chat-find").performClick()
        val query = compose.onNodeWithTag("chat-find-query")
        query.performTextInput("MESSAGE 3")
        compose.onNodeWithTag("chat-find-count").assertTextEquals("1 / 10")
        compose.onNodeWithText("Sample message 39").assertIsDisplayed()
        compose.onNodeWithTag("chat-find-older").performClick()
        compose.onNodeWithTag("chat-find-count").assertTextEquals("2 / 10")
        compose.onNodeWithText("Sample message 38").assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.find_newer)).performClick()
        compose.onNodeWithTag("chat-find-count").assertTextEquals("1 / 10")
        query.performTextReplacement("absent")
        compose.onNodeWithTag("chat-find-count").assertTextEquals("0 / 0")
        compose.onNodeWithTag("chat-find-older").assertIsNotEnabled()
        allowed = false
        compose.mainClock.advanceTimeBy(2000)
        compose.waitUntil(6000) { compose.onAllNodesWithTag("chat-find-query").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun olderPagePreservesAnAnchorAndLatestWaitsUntilRequested() {
        show(embedded = false)
        waitFor("Sample message 40")
        val older = label(R.string.live_chat_older)
        list().performScrollToNode(hasText(older))
        val anchor = compose.onNodeWithText("Sample message 16").assertIsDisplayed()
        val before = anchor.getUnclippedBoundsInRoot()
        compose.onNodeWithText(older).performClick()
        compose.waitUntil(6000) { compose.onAllNodesWithTag("chat-load-older").fetchSemanticsNodes().isEmpty() }
        assertEquals(before, anchor.getUnclippedBoundsInRoot())
        compose.onAllNodesWithText("Sample message 16").assertCountEquals(1)
        list().performScrollToNode(hasText("Sample message 1"))
        val old = compose.onNodeWithText("Sample message 1").assertIsDisplayed()
        val position = old.getUnclippedBoundsInRoot()
        latest = LanHistory((17..41).map(::message), "older")
        waitFor(label(R.string.chat_latest_updates))
        val pending = compose.onNodeWithTag("chat-latest-button")
        assertEquals(position, old.getUnclippedBoundsInRoot())
        compose.onNodeWithText("Sample message 41").assertDoesNotExist()
        pending.performClick()
        waitFor("Sample message 41")
        compose.onNodeWithText("Sample message 41").assertIsDisplayed()
    }

    private fun replaceWhileLoadingOlder(failure: IOException?) {
        val requestedOld = CountDownLatch(1)
        val releaseOld = CountDownLatch(1)
        val requestedNext = CountDownLatch(1)
        val releaseNext = CountDownLatch(1)
        olderPage = { cursor ->
            check(cursor == "older")
            requestedOld.countDown()
            check(releaseOld.await(20, TimeUnit.SECONDS))
            if (failure != null) throw failure
            LanHistory((1..19).map(::message), "obsolete")
        }
        try {
            show(embedded = false)
            waitFor("Sample message 40")
            val load = hasTestTag("chat-load-older")
            list().performScrollToNode(load)
            latest = LanHistory((61..85).map(::message), "new-page")
            waitFor(label(R.string.chat_latest_updates))
            compose.onNode(load).performClick()
            compose.waitUntil(6000) { requestedOld.count == 0L }
            compose.onNodeWithTag("chat-latest-button").performClick()
            waitFor("Sample message 85")
            beforeLatest = {
                requestedNext.countDown()
                check(releaseNext.await(20, TimeUnit.SECONDS))
            }
            releaseOld.countDown()
            // Park the next poll so only the response to the obsolete request
            // can account for any change to the rendered history.
            compose.waitUntil(6000) { requestedNext.count == 0L }
            if (failure != null) {
                val statusTag = if (failure is LanFailure) "chat-unavailable" else "chat-sync-offline"
                compose.waitUntil(6000) {
                    compose.onAllNodesWithTag(statusTag).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Sample message 85").assertDoesNotExist()
                compose.onNodeWithTag("chat-latest-button").assertDoesNotExist()
                compose.onNodeWithTag("chat-message-list").assertDoesNotExist()
            } else {
                list().performScrollToNode(load)
                compose.onNodeWithText("Sample message 61").assertIsDisplayed()
                compose.onNodeWithText("Sample message 19").assertDoesNotExist()
            }
        } finally {
            releaseOld.countDown()
            releaseNext.countDown()
        }
    }

    @Test fun staleOlderSuccessCannotJoinAReplacementPage() = replaceWhileLoadingOlder(null)

    @Test fun staleOlderDenialClearsTheReplacement() = replaceWhileLoadingOlder(LanFailure("denied"))

    @Test fun staleOlderIoFailureClearsTheReplacement() = replaceWhileLoadingOlder(IOException("synthetic lost reply"))

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "zh-rCN-w960dp-h740dp-land-mdpi")
    fun embeddedReaderKeepsBrowserAndClearsContentWhenAuthorizationExpires() {
        val longReply = "合成回复：两个测试来源均可读取。\n" +
            "请依次确认项目名称、会话编号和对应电脑。浏览较早内容时，新消息会暂时保留，" +
            "方便读完正在阅读的这一段。回到最新后可以继续查看后续消息。"
        latest = LanHistory((16..40).map { index ->
            if (index == 16) LanMessage("16", "assistant", longReply, 16L, false)
            else message(index)
        }, "older")
        show(embedded = true)
        waitFor("Sample message 40")
        compose.onNodeWithText("Synthetic browser").assertIsDisplayed()
        captureSyntheticPane("01")
        val older = label(R.string.live_chat_older)
        list().performScrollToNode(hasText(older))
        compose.onNodeWithText(longReply).assertIsDisplayed()
        captureSyntheticPane("02")
        latest = LanHistory((17..41).map(::message), "older")
        waitFor(label(R.string.chat_latest_updates))
        val latestButton = compose.onNodeWithTag("chat-latest-button").assertIsDisplayed()
        val messages = list().assertIsDisplayed().getUnclippedBoundsInRoot()
        val button = latestButton.getUnclippedBoundsInRoot()
        assertTrue("The latest control must sit below the message viewport",
            messages.bottom <= button.top)
        compose.onNodeWithText(longReply).assertIsDisplayed()
        captureSyntheticPane("03")
        latestButton.performClick()
        waitFor("Sample message 41")
        captureSyntheticPane("04")
        allowed = false
        waitFor(label(R.string.live_chat_unavailable))
        compose.onNodeWithText("Synthetic browser").assertIsDisplayed()
        compose.onNodeWithText("Sample message 41").assertDoesNotExist()
        compose.onNodeWithTag("chat-latest-button").assertDoesNotExist()
        captureSyntheticPane("05")
    }
}
