package dev.clawd.companion

import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
import android.view.WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h740dp-mdpi")
class SecureSessionPaneSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()
    private val window get() = compose.activity.window
    private fun secure() = window.attributes.flags and FLAG_SECURE != 0

    @Test fun paneUsesHostWindowCoordinatesAndHandlesBack() {
        var closed = false
        compose.setContent {
            Box(Modifier.offset(160.dp, 80.dp).size(240.dp, 320.dp)) {
                SecureSessionPane(onClose = { closed = true }) { Text("offset") }
            }
        }
        compose.onNodeWithText("offset").assertExists()
        compose.runOnIdle {
            val pane = ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
            val attrs = pane.window!!.attributes
            assertEquals(TYPE_APPLICATION_PANEL, attrs.type)
            assertEquals(window.decorView.windowToken, attrs.token)
            assertEquals(0, attrs.flags and FLAG_LAYOUT_IN_SCREEN)
            assertEquals(240, attrs.width)
            assertEquals(320, attrs.height)
            assertTrue(attrs.x >= 160 && attrs.y >= 80)
            pane.onBackPressedDispatcher.onBackPressed()
            assertTrue(closed)
        }
    }

    @Test fun replacementAndDismissalNeverUnprotectDetailBuffers() {
        val selection = mutableStateOf("one")
        compose.runOnIdle { assertFalse(secure()) }
        compose.setContent {
            if (selection.value.isNotEmpty()) key(selection.value) {
                SecureSessionPane {
                    check(ShadowDialog.getLatestDialog().window!!.attributes.flags and FLAG_SECURE != 0)
                    Text(selection.value)
                }
            }
        }
        compose.onNodeWithText("one").assertExists()
        val first = ShadowDialog.getLatestDialog()
        assertTrue(first.window!!.attributes.flags and FLAG_NOT_TOUCH_MODAL != 0)
        compose.runOnIdle { selection.value = "two" }
        compose.onNodeWithText("two").assertExists()
        val second = ShadowDialog.getLatestDialog()
        compose.runOnIdle {
            assertFalse(first.isShowing)
            assertTrue(first.window!!.attributes.flags and FLAG_SECURE != 0)
            assertTrue(second.isShowing)
            assertFalse(secure())
            selection.value = ""
        }
        compose.onNodeWithText("two").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(second.isShowing)
            assertTrue(second.window!!.attributes.flags and FLAG_SECURE != 0)
            assertFalse(secure())
        }
    }

    @Test fun preexistingProtectionBelongsToTheHost() {
        val showing = mutableStateOf(true)
        compose.runOnIdle { window.addFlags(FLAG_SECURE) }
        compose.setContent { if (showing.value) SecureSessionPane { Text("protected") } }
        compose.onNodeWithText("protected").assertExists()
        compose.runOnIdle { showing.value = false }
        compose.onNodeWithText("protected").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(100)
        compose.runOnIdle { assertTrue(secure()) }
    }

    @Test fun nonActivityOwnerCannotComposeDetails() {
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides
                object : androidx.activity.result.ActivityResultRegistryOwner {
                    override val activityResultRegistry get() = compose.activity.activityResultRegistry
                }
            ) {
                SecureSessionPane { error("No trusted activity for this pane") }
            }
        }
        compose.runOnIdle { assertFalse(secure()) }
    }
}
