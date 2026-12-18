package dev.clawd.companion

import android.Manifest
import android.content.Context
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class VoiceDraftSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private class TestSpeech(private val supported: Boolean) : VoiceRecognizer {
        val calls = mutableListOf<(VoiceResult) -> Unit>()
        var closed = 0
        override fun available(context: Context) = supported
        override fun start(context: Context, language: String, result: (VoiceResult) -> Unit): AutoCloseable {
            assertTrue(language.startsWith("zh"))
            calls.add(result)
            return AutoCloseable { closed++ }
        }
    }

    private class PermissionRegistry : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        var request: Int? = null
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
            options: ActivityOptionsCompat?) {
            assertEquals(Manifest.permission.RECORD_AUDIO, input)
            request = requestCode
        }
    }

    private val row = SessionRow("session", "isolated", "Studio", "Codex", "Atlas", "Review", 1,
        chat = "write", chatEpoch = "a".repeat(32))
    private val selected = mutableStateOf<SessionRow?>(row)
    private val peer = LanCredentials("127.0.0.1", 1234, row.deviceId, row.device, "unused")
    private val permissions = PermissionRegistry()
    private var sends = 0
    private val wire = object : ChatTransport {
        override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?) =
            LanHistory(listOf(LanMessage("fixture", "assistant", "示例", 1, false)), null)
        override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String {
            sends++
            return "queued"
        }
        override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String): String =
            error("did not request a receipt")
    }
    private val chat = LanChat(wire, ReceiptLedger(TestReceipts())) { target, _ -> peer.takeIf { selected.value == target } }

    private fun show(speech: TestSpeech) {
        runBlocking { chat.restore(setOf(row.deviceId)) }
        compose.setContent {
            CompositionLocalProvider(LocalVoiceRecognizer provides speech, LocalActivityResultRegistryOwner provides permissions) {
                MaterialTheme { selected.value?.let { ChatDialog(it, chat) { selected.value = null } } }
            }
        }
        compose.waitUntil(6000) { compose.onNodeWithTag("chat-path-open").isDisplayed() }
        compose.runOnIdle {
            val window = checkNotNull(ShadowDialog.getLatestDialog()?.window)
            assertTrue(window.attributes.flags and FLAG_SECURE != 0)
            val root = ReflectionHelpers.callInstanceMethod<Any>(window.decorView, "getViewRootImpl")
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
            chat.drafts[row] = "原草稿"
        }
    }

    @Test fun permissionResultNeverStartsCaptureAndTranscriptRequiresManualInsert() {
        val speech = TestSpeech(supported = true)
        show(speech)
        val open = compose.onNodeWithTag("chat-voice-open")
        open.performClick()
        compose.runOnIdle {
            assertTrue(speech.calls.isEmpty())
            shadowOf(compose.activity.application).grantPermissions(Manifest.permission.RECORD_AUDIO)
            assertTrue(permissions.dispatchResult(checkNotNull(permissions.request), true))
            assertTrue(speech.calls.isEmpty())
        }
        open.performClick()
        compose.runOnIdle { speech.calls.single().invoke(VoiceResult.Transcript("隔离识别文字")) }
        compose.onNodeWithTag("chat-voice-preview").assertIsDisplayed()
        compose.runOnIdle { assertEquals("原草稿", chat.drafts[row]); assertEquals(1, speech.closed) }
        compose.onNodeWithTag("chat-voice-insert").performClick()
        compose.runOnIdle { assertEquals("原草稿\n\n隔离识别文字", chat.drafts[row]); assertEquals(0, sends) }
        open.performClick()
        compose.runOnIdle { selected.value = null }
        compose.runOnIdle {
            assertEquals(2, speech.closed)
            speech.calls.last().invoke(VoiceResult.Transcript("迟到文字"))
            assertEquals("原草稿\n\n隔离识别文字", chat.drafts[row])
            assertEquals(0, sends)
        }
        compose.onNodeWithTag("chat-voice-preview").assertDoesNotExist()
    }

    @Test fun keyboardDraftStaysUsableWhenOnDeviceSpeechIsUnavailable() {
        val speech = TestSpeech(supported = false)
        show(speech)
        compose.onNodeWithTag("chat-voice-open").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertTextContains("原草稿")
        assertTrue(speech.calls.isEmpty())
        assertNull(permissions.request)
    }
}
