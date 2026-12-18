package dev.clawd.companion

import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.lifecycleScope
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class PairingUiSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    @Test fun requireIdentityConfirmationBeforeConnecting() {
        // This test covers the scanner and confirmation, so start with an isolated
        // empty store. Drain the asynchronous bootstrap before mounting Compose.
        val lan = LanController(compose.activity.application, compose.activity.lifecycleScope,
            loadPeers = { emptyList() })
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (lan.pairingLoad == PairingLoad.Loading && System.nanoTime() < deadline) {
            main.idle()
            if (lan.pairingLoad == PairingLoad.Loading) Thread.sleep(5)
        }
        check(lan.pairingLoad == PairingLoad.Ready) { "Scanner fixture did not finish loading: ${lan.pairingLoad}" }
        compose.setContent { MaterialTheme { DevicesPage(lan) {} } }
        compose.onNodeWithText("扫码配对").assertExists()
        compose.onNodeWithText("选择二维码图片").assertExists()
        val pin = "b".repeat(64)
        val token = "a".repeat(64)
        val expires = System.currentTimeMillis() + 60000
        compose.runOnIdle {
            lan.scan("""{"name":"Desktop","v":1,"pin":"$pin","token":"$token","host":"192.168.1.2","port":3333,"expires":$expires}""")
        }
        compose.onNodeWithText("Desktop").assertExists()
        compose.onNodeWithText(pin).assertExists()
        compose.onNodeWithText(token).assertDoesNotExist()
        compose.onNodeWithText("一致，确认配对").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(android.R.string.cancel)).performClick()
        compose.runOnIdle {
            check(lan.pending == null && lan.devices.isEmpty())
            lan.scan("invalid")
        }
        val activity = compose.activity
        compose.onNodeWithTag("pairing-retry-dialog").assertIsDisplayed()
        compose.onNodeWithText(activity.getString(R.string.pairing_retry_invalid)).assertIsDisplayed()
        compose.onNodeWithText(activity.getString(R.string.pairing_retry_hint)).assertIsDisplayed()
        compose.onNodeWithTag("pairing-retry-scan").assertIsEnabled()
        compose.onNodeWithTag("pairing-retry-image").assertIsEnabled()
        compose.onNodeWithTag("pairing-retry-close").performClick()
        compose.onNodeWithTag("pairing-retry-dialog").assertDoesNotExist()
        compose.runOnIdle { check(lan.pending == null && lan.devices.isEmpty()) }
    }

    @Test fun pairingNumberAndAddressRecoveryStayVisible() {
        val device = LanDevice("desktop", "PC", "192.168.1.2", LanStatus.Online, code = "012345abcdef")
        val status = androidx.compose.runtime.mutableStateOf(device)
        compose.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column { DeviceStatus(status.value) }
            }
        }
        compose.onNodeWithText(device.code, substring = true).assertIsDisplayed()
        compose.onNodeWithText("在电脑上核对配对编号", substring = true).assertIsDisplayed()
        compose.runOnIdle { status.value = device.copy(status = LanStatus.Offline) }
        compose.onNodeWithText("重新扫码恢复连接", substring = true).assertIsDisplayed()
    }

    @Test fun detailsHaveNoInput() {
        compose.setContent {
            MaterialTheme {
                SessionInfo(SessionRow("id", "device", "Desktop", "Agent", "project", "title", 1L)) {}
            }
        }
        compose.onNodeWithText("只读会话").assertExists()
        compose.onNodeWithText("Desktop · Agent").assertExists()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }
}
