package dev.clawd.companion

import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class PetSourceSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    @Test fun sameNamedSourcesAreSelectedExplicitlyAndOldActionsCannotChangeTheChoice() {
        val a = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Studio", "c".repeat(64))
        val b = LanCredentials("192.168.1.2", 3334, "b".repeat(64), "Studio", "d".repeat(64))
        val activity = compose.activity
        val saved = AtomicReference<String?>(null)
        val store = PetSourceStore(activity.lifecycleScope, read = { saved.get() }, write = { saved.set(it) })
        val lan = LanController(
            activity.application, activity.lifecycleScope, loadPeers = { listOf(a, b) },
            receiptLedger = ReceiptLedger(TestReceipts()), sourceStore = store,
            syncPeer = { it.device(LanStatus.Online).copy(allowed = true) },
        )
        try {
            awaitMain { lan.pairingLoad == PairingLoad.Ready && !lan.petSources().busy }
            val preferences = Preferences(activity)
            val pets = PetLibrary(activity.application, activity.lifecycleScope)
            compose.setContent {
                CompositionLocalProvider(LocalPetLibrary provides pets) {
                    MaterialTheme { BranchApp(preferences, lan) }
                }
            }
            compose.runOnIdle { lan.start() }
            compose.onNodeWithTag("tab-Me").performClick().assertIsSelected()
            assertNull(lan.petSources().selected)
            open()
            compose.onNodeWithTag("pet-source-all").assertIsSelected()
            val (first, second) = lan.petSources().options
            assertNotEquals(first.token, second.token)
            assertEquals(a.device().code, first.code)
            assertEquals(b.device().code, second.code)
            val oldSecond = option(second).performScrollTo().assertIsDisplayed()
            val stale = checkNotNull(oldSecond.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            option(first).performScrollTo().assertIsDisplayed().performClick()
            awaitMain { !lan.petSources().busy && lan.petSources().selected == first.token }
            assertEquals(first.token, saved.get())

            open()
            option(first).performScrollTo().assertIsSelected()
            compose.runOnIdle { stale() }
            compose.onNodeWithTag("pet-source-dialog").assertIsDisplayed()
            assertEquals(first.token, lan.petSources().selected)
            option(second).performScrollTo().performClick()
            awaitMain { !lan.petSources().busy && lan.petSources().selected == second.token }

            open()
            option(second).performScrollTo().assertIsSelected()
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.onNodeWithTag("pet-source-dialog").assertDoesNotExist()
            assertEquals(second.token, saved.get())
            open()
            compose.onNodeWithTag("pet-source-all").performScrollTo().performClick()
            awaitMain { !lan.petSources().busy && lan.petSources().selected == null }
            assertNull(saved.get())
        } finally {
            compose.runOnIdle { lan.stop() }
        }
    }

    private fun open() {
        compose.onNodeWithTag("pet-source-entry").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("pet-source-dialog").assertIsDisplayed()
    }

    private fun option(source: PetSourceOption) = compose.onNode(
        hasTestTag("pet-source-option") and hasText(source.label, substring = true) and
            hasText(source.code, substring = true)
    )

    private fun awaitMain(complete: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (!complete() && System.nanoTime() < deadline) {
            main.idle()
            if (!complete()) Thread.sleep(5)
        }
        assertTrue("The isolated source selection did not settle", complete())
    }
}
