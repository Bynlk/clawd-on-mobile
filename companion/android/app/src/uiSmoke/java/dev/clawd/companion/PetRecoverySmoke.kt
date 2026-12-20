package dev.clawd.companion

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
class PetRecoverySmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    @Test fun missingSelectionRecoversOnlyOnRequestAndNeverRemovesAnotherPet() {
        val activity = compose.activity
        val prefs = activity.getSharedPreferences("pets", 0)
        val prior = prefs.getString("selected", null)
        val missing = "${UUID.randomUUID()}.png"
        val other = File(activity.noBackupFilesDir, "pets/${UUID.randomUUID()}.png")
        other.parentFile!!.mkdirs()
        other.writeText("damaged")
        prefs.edit().putString("selected", missing).apply()
        try {
            val pets = PetLibrary(activity.application, activity.lifecycleScope)
            compose.setContent {
                CompositionLocalProvider(LocalPetLibrary provides pets) {
                    MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { PetStudio() } }
                }
            }
            val restore = activity.getString(R.string.pet_restore_clawd)
            fun waitForRecovery() = compose.waitUntil(5000) {
                compose.onAllNodesWithText(restore).fetchSemanticsNodes().isNotEmpty()
            }
            waitForRecovery()
            assertEquals(missing, prefs.getString("selected", null))
            compose.onNodeWithText(restore).performScrollTo().performClick()
            compose.onNodeWithText(restore).assertDoesNotExist()
            assertEquals("Clawd", prefs.getString("selected", null))
            assertFalse(missing in pets.names)
            compose.runOnIdle {
                pets.move(-1)
                assertEquals(other.name, pets.selected)
                assertFalse(pets.remove(missing))
                pets.restoreClawd(missing)
                assertEquals(other.name, pets.selected)
            }
            waitForRecovery()
            compose.onNodeWithText(restore).performScrollTo().performClick()
            compose.waitForIdle()
            assertEquals("Clawd", PetLibrary(activity.application, activity.lifecycleScope).selected)
            assertEquals("damaged", other.readText())
        } finally {
            other.delete()
            prefs.edit().putString("selected", prior).apply()
        }
    }
}
