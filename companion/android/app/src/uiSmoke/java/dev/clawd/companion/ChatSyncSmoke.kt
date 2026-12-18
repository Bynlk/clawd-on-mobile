package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Synthetic transport only. The isolated fixture never reads device or user histories. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "zh-rCN-w960dp-h740dp-land-mdpi")
class ChatSyncSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val row = SessionRow("synthetic", "isolated", "Studio", "Codex", "Atlas", "同步示例", 1, chat = "read")
    private val peer = LanCredentials("localhost", 1234, row.deviceId, "Studio", "unused")
    @Volatile private var phase = 0
    @Volatile private var servedOlder = 0
    @Volatile private var clockMillis = 1_800_000_000_000L

    private fun lastSuccessText(millis: Long): String {
        val activity = compose.activity
        val date = Date(millis)
        return activity.getString(
            R.string.chat_sync_last_success,
            DateFormat.getDateFormat(activity).format(date),
            DateFormat.getTimeFormat(activity).format(date),
        )
    }

    private fun chat(history: (String?) -> LanHistory): LanChat {
        val wire = object : ChatTransport {
            override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?) =
                history(before)
            override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String =
                error("read-only fixture")
            override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String): String =
                error("read-only fixture")
        }
        return LanChat(wire, ReceiptLedger(TestReceipts())) { _, _ -> peer }
    }

    private fun show(history: (String?) -> LanHistory) {
        val chat = chat(history)
        compose.setContent {
            MaterialTheme {
                SessionPanes(browser = { Text("合成会话列表") }, detail = {
                    ChatDialog(row, chat, embedded = true, nowMillis = { clockMillis }) {}
                })
            }
        }
    }

    private fun message(i: Int) = LanMessage(i.toString(), "assistant", "合成消息 $i", i.toLong(), false)

    private fun awaitText(text: String) = compose.waitUntil(6000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitTag(tag: String) = compose.waitUntil(6000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun toolActivityStartsFoldedAndClearsWhenAccessIsDenied() {
        show {
            if (phase != 0) throw LanFailure("denied")
            LanHistory(listOf(message(1)), null, listOf(ChatToolEvent("opaque", ChatToolKind.Read, clockMillis)))
        }
        awaitTag("chat-tool-toggle")
        val toggle = compose.onNodeWithTag("chat-tool-toggle")
        val content = compose.onNodeWithTag("chat-tool-content")
        content.assertDoesNotExist()
        toggle.performClick()
        content.assertIsDisplayed()
        compose.onNodeWithText("请求读取", substring = true).assertIsDisplayed()
        compose.onNodeWithText("opaque", substring = true).assertDoesNotExist()
        toggle.performClick()
        content.assertDoesNotExist()
        toggle.performClick()
        phase = 1
        awaitTag("chat-unavailable")
        toggle.assertDoesNotExist()
        content.assertDoesNotExist()
    }

    @Test fun offlineKeepsTheLastSuccessRecoveryRefreshesAndDenialClearsIt() {
        show {
            when (phase) {
                0 -> throw LanFailure("offline")
                1 -> LanHistory(listOf(message(1)), null)
                2 -> throw LanFailure("offline")
                3 -> LanHistory(listOf(message(2)), null)
                else -> throw LanFailure("denied")
            }
        }
        val time = compose.onNodeWithTag("chat-sync-last-success")
        awaitTag("chat-sync-offline")
        time.assertDoesNotExist()
        capture("01")
        val success = clockMillis + 60_000
        clockMillis = success
        phase = 1
        awaitText("合成消息 1")
        awaitTag("chat-sync-last-success")
        time.assertTextContains(lastSuccessText(success))
        capture("02")
        phase = 2
        clockMillis = success + 60_000
        awaitTag("chat-sync-offline")
        time.assertTextContains(lastSuccessText(success))
        compose.onNodeWithText("合成消息 1").assertDoesNotExist()
        compose.onNodeWithTag("chat-message-list").assertDoesNotExist()
        capture("03")
        val recovery = clockMillis + 60_000
        clockMillis = recovery
        phase = 3
        awaitText("合成消息 2")
        compose.onNodeWithTag("chat-sync-offline").assertDoesNotExist()
        time.assertTextContains(lastSuccessText(recovery))
        capture("04")
        phase = 4
        awaitTag("chat-unavailable")
        time.assertDoesNotExist()
        compose.onNodeWithTag("chat-message-list").assertDoesNotExist()
        compose.onNodeWithTag("chat-latest-button").assertDoesNotExist()
        capture("05")
    }

    @Test fun olderPagesStopAt500WithoutDroppingRecentMessages() {
        show { before ->
            val end = before?.toInt()?.minus(1) ?: 600
            val first = end - 49
            LanHistory((first..end).map(::message), first.toString()).also {
                if (before != null) servedOlder++
            }
        }
        awaitText("合成消息 600")
        val load = hasTestTag("chat-load-older")
        val list = compose.onNodeWithTag("chat-message-list")
        val loading = compose.activity.getString(R.string.live_chat_loading)
        for (i in 1..9) {
            list.performScrollToNode(load)
            if (i == 1) capture("08")
            compose.onNode(load).performClick()
            compose.waitUntil(6000) {
                servedOlder == i && compose.onAllNodesWithText(loading).fetchSemanticsNodes().isEmpty()
            }
        }
        val limit = hasTestTag("chat-history-limit")
        list.performScrollToNode(limit)
        compose.onNode(limit).assertIsDisplayed()
        compose.onNodeWithText("合成消息 101").assertIsDisplayed()
        compose.onNodeWithText("合成消息 100").assertDoesNotExist()
        compose.onNode(load).assertDoesNotExist()
        capture("06")
        compose.onNodeWithTag("chat-latest-button").performClick()
        awaitText("合成消息 600")
        compose.onNodeWithText("合成消息 600").assertIsDisplayed()
        assertEquals(9, servedOlder)
        capture("07")
    }

    @Test fun loadingAnOlderPageDoesNotUpdateTheLatestSuccessTime() {
        val latestMinute = clockMillis
        val releaseNext = CountDownLatch(1)
        val reachedNext = CountDownLatch(1)
        show { before ->
            if (before == null) {
                if (servedOlder != 0) {
                    reachedNext.countDown()
                    check(releaseNext.await(20, TimeUnit.SECONDS))
                }
                LanHistory((31..60).map(::message), "earlier")
            } else {
                clockMillis = latestMinute + 60_000
                servedOlder++
                LanHistory((1..30).map(::message), null)
            }
        }
        try {
            awaitText("合成消息 60")
            val time = compose.onNodeWithTag("chat-sync-last-success")
            time.assertTextContains(lastSuccessText(latestMinute))
            val load = hasTestTag("chat-load-older")
            val list = compose.onNodeWithTag("chat-message-list")
            list.performScrollToNode(load)
            compose.onNode(load).performClick()
            compose.waitUntil(6000) { reachedNext.count == 0L }
            time.assertTextContains(lastSuccessText(latestMinute))
            list.performScrollToNode(hasText("合成消息 1"))
            compose.onNodeWithText("合成消息 1").assertIsDisplayed()
        } finally {
            releaseNext.countDown()
        }
    }

    @Test fun detachedStatusExplainsThatRecoveryRequiresReopening() {
        val lastSuccess = clockMillis
        val reopen = compose.activity.getString(R.string.chat_sync_offline_detached)
        val close = compose.activity.getString(android.R.string.ok)
        compose.setContent {
            MaterialTheme {
                SessionPanes(browser = { Text("合成会话列表") }, detail = {
                    Column(
                        Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ChatSyncLabel(ChatSync(lastSuccess, offline = true), detached = true)
                        TextButton(onClick = {}) { Text(close) }
                    }
                })
            }
        }
        compose.onNodeWithTag("chat-sync-offline").assertIsDisplayed().assertTextContains(reopen)
        compose.onNodeWithTag("chat-sync-last-success").assertTextContains(lastSuccessText(lastSuccess))
        compose.onNodeWithTag("chat-message-list").assertDoesNotExist()
        capture("09")
    }

    @Test @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun phoneHandlesDeviceFirstThenChatFirstDisconnects() = workspaceDisconnects()

    @Test fun wideHandlesDeviceFirstThenChatFirstDisconnects() = workspaceDisconnects()

    private fun workspaceDisconnects() {
        val session = LanSession(row.id, row.agent, row.project, row.title, 1, chat = "read")
        val online = LanDevice(row.deviceId, "Studio", "192.168.1.2", LanStatus.Online, true, listOf(session))
        val transportOffline = online.copy(status = LanStatus.Offline, allowed = false,
            sessions = emptyList(), transportLost = true)
        val devices = mutableStateOf(listOf(online))
        val prefs = Preferences(compose.activity).apply { chooseMode(BrowseMode.Recent) }
        val chat = chat {
            if (phase == 1) throw LanFailure("offline")
            LanHistory(listOf(message(10)), null)
        }
        compose.setContent {
            MaterialTheme { SessionWorkspace(prefs, { devices.value }, chat) }
        }
        val sessionRow = compose.onNode(hasTestTag("recent-session-row") and hasText(row.title))
        val offline = compose.onNodeWithTag("chat-sync-offline")
        val placeholder = compose.onNodeWithTag("session-offline-placeholder")
        val time = compose.onNodeWithTag("chat-sync-last-success")
        fun switchDevice(device: LanDevice) {
            compose.runOnIdle { devices.value = listOf(device) }
        }
        fun open() {
            sessionRow.performClick()
            awaitText("合成消息 10")
            time.assertExists()
        }
        fun assertOffline(detached: Boolean) {
            awaitTag("chat-sync-offline")
            if (detached) placeholder.assertExists() else placeholder.assertDoesNotExist()
            time.assertExists()
            compose.onNodeWithText("合成消息 10").assertDoesNotExist()
            compose.onNodeWithTag("chat-message-list").assertDoesNotExist()
        }
        fun assertClosed() {
            offline.assertDoesNotExist()
            placeholder.assertDoesNotExist()
            time.assertDoesNotExist()
            compose.onNodeWithText("合成消息 10").assertDoesNotExist()
        }
        try {
            open()
            // No history failure occurs before the device snapshot goes offline.
            switchDevice(transportOffline)
            assertOffline(detached = true)
            switchDevice(online)
            sessionRow.assertExists()
            assertClosed()

            open()
            // History loses transport while the device snapshot still says Online.
            phase = 1
            assertOffline(detached = false)
            switchDevice(transportOffline)
            assertOffline(detached = true)
            switchDevice(online.copy(status = LanStatus.Revoked, allowed = false, sessions = emptyList()))
            assertClosed()
            phase = 0
            switchDevice(online)
            sessionRow.assertExists()
            assertClosed()

            open()
            switchDevice(transportOffline)
            assertOffline(detached = true)
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            assertClosed()
            switchDevice(online)
            assertClosed()

            open()
            switchDevice(transportOffline.copy(transportLost = false))
            assertClosed()
            switchDevice(online)
            sessionRow.assertExists()
            assertClosed()
        } finally {
            compose.activity.getSharedPreferences("appearance", 0).edit().clear().commit()
        }
    }

    private fun capture(name: String) {
        if (System.getenv("CLAWD_CHAT_SYNC_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-32/r2")
        check(directory.mkdirs() || directory.isDirectory)
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            check(view.width > 0 && view.height > 0)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            val colors = mutableSetOf<Int>()
            for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) {
                colors += bitmap.getPixel(x, y)
            }
            check(colors.size > 32)
            File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
