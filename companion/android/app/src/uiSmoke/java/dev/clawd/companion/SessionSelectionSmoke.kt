package dev.clawd.companion

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h780dp-port-mdpi")
class SessionSelectionSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    @Test fun openDialogDoesNotFollowReplacementGrantsOrReappearOnRestoration() {
        val info = LanSession("id", "agent", "project", "First", 1)
        val read = info.copy(chat = "read", chatEpoch = "a".repeat(32))
        val device = LanDevice("desktop", "Desk", "192.168.1.2", LanStatus.Online, true)
        val devices = mutableStateOf(listOf(device.copy(sessions = listOf(info))))
        val selection = SessionSelection()
        compose.setContent {
            MaterialTheme {
                val rows = visibleSessions(devices.value)
                // Render the real details dialog for every permission level. No live transport.
                selection.current(rows)?.let { SessionInfo(it, close = selection::close) }
            }
        }
        for ((start, next) in listOf(info to read, read to read.copy(chat = "write"),
            read to read.copy(chatEpoch = "b".repeat(32)), read to null)) {
            val original = listOf(device.copy(sessions = listOf(start)))
            compose.runOnIdle {
                devices.value = original
                selection.open(visibleSessions(original).single(), original)
            }
            compose.onNodeWithText("First").assertExists()
            compose.runOnIdle {
                devices.value = listOf(device.copy(sessions = listOf(start.copy(title = "Updated", updatedAtMillis = 2))))
            }
            compose.onNodeWithText("Updated").assertExists()
            compose.runOnIdle {
                devices.value = listOf(device.copy(allowed = next != null, sessions = listOfNotNull(next)))
            }
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.runOnIdle { devices.value = original }
            compose.onNode(isDialog()).assertDoesNotExist()
        }
    }
}
