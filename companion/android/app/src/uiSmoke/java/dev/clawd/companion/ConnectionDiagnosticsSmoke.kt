package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
class ConnectionDiagnosticsSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val peers = ('a'..'f').mapIndexed { index, pin ->
        LanCredentials("192.168.1.2", 3300 + index, pin.toString().repeat(64), "Synthetic Studio",
            (index + 1).toString().repeat(64))
    }

    @Test fun unreadableDevicesUpdateWhileOpenAndPauseClosesWithoutReopening() {
        val initial = peers.zip(listOf(LanStatus.Untrusted, LanStatus.Revoked, LanStatus.Online,
            LanStatus.Offline, LanStatus.Offline, LanStatus.Connecting)).mapIndexed { index, (peer, status) ->
            peer.device(status).copy(transportLost = index == 4)
        }
        withApp(peers, initial) { lan, response ->
            entry("diagnostics-entry").performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("tab-Me").assertIsSelected()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithText("Synthetic Studio", substring = true).assertDoesNotExist()
            compose.onNodeWithText("192.168.1.2", substring = true).assertDoesNotExist()
            capture("00", dialog = false)
            open()
            assertAnonymous()
            assertMixedFailure()
            capture("01")
            val scrollKey = SemanticsProperties.VerticalScrollAxisRange
            val details = compose.onNode(hasAnyAncestor(isDialog()) and SemanticsMatcher.keyIsDefined(scrollKey))
            val initialOffset = details.fetchSemanticsNode().config[scrollKey].value()
            entry("diagnostics-next").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(R.string.diagnostics_next_title)).assertIsDisplayed()
            entry("diagnostics-devices").assertIsDisplayed()
            val finalOffset = details.fetchSemanticsNode().config[scrollKey].value()
            if (finalOffset > initialOffset) capture("02")

            val recovered = initial.mapIndexed { index, device ->
                if (index == 1) device else device.copy(status = LanStatus.Online, allowed = true, transportLost = false)
            }
            response.set(recovered)
            compose.runOnIdle { lan.refresh() }
            awaitSnapshot(lan, recovered)
            assertUpdated()
            capture("03")
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithTag("tab-Me").assertIsSelected()
            open()
            assertUpdated()
            entry("diagnostics-devices").assertIsEnabled().performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithTag("tab-Devices").assertIsSelected()
            compose.onNodeWithTag("tab-Me").performClick().assertIsSelected()
            compose.onNode(isDialog()).assertDoesNotExist()
        }
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h680dp-port-mdpi")
    fun emptyEnglishSummaryUsesLargeFontAndCanBeClosed() = withApp(emptyList(), emptyList()) { _, _ ->
        open()
        assertEmpty()
        capture("04")
        entry("diagnostics-close").assertIsEnabled().performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithTag("tab-Me").assertIsSelected()
    }

    private fun withApp(
        paired: List<LanCredentials>,
        initial: List<LanDevice>,
        test: (LanController, AtomicReference<List<LanDevice>>) -> Unit,
    ) {
        val original = RuntimeEnvironment.getFontScale()
        try {
            compose.runOnUiThread { RuntimeEnvironment.setFontScale(2f) }
            shadowOf(Looper.getMainLooper()).idle()
            val activity = compose.activity
            val response = AtomicReference(initial)
            val lan = LanController(activity.application, activity.lifecycleScope,
                loadPeers = { paired }, receiptLedger = ReceiptLedger(TestReceipts()),
                syncPeer = { source -> response.get().single { it.id == source.pin } })
            try {
                awaitMain { lan.pairingLoad != PairingLoad.Loading }
                assertEquals(PairingLoad.Ready, lan.pairingLoad)
                val prefs = Preferences(activity)
                val pets = PetLibrary(activity.application, activity.lifecycleScope)
                compose.setContent {
                    CompositionLocalProvider(LocalPetLibrary provides pets,
                        LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                        MaterialTheme { BranchApp(prefs, lan) }
                    }
                }
                compose.runOnIdle { lan.start() }
                awaitSnapshot(lan, initial)
                compose.onNodeWithTag("tab-Me").performClick().assertIsSelected()
                compose.onNode(isDialog()).assertDoesNotExist()
                test(lan, response)
            } finally {
                compose.runOnIdle { lan.stop() }
            }
        } finally {
            compose.runOnUiThread { RuntimeEnvironment.setFontScale(original) }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun awaitSnapshot(lan: LanController, expected: List<LanDevice>) =
        awaitMain { lan.devices.map { it.copy(summaryReadAtMillis = null) } == expected }

    private fun entry(tag: String) = compose.onNodeWithTag(tag)

    private fun open() {
        entry("diagnostics-entry").performScrollTo().assertIsDisplayed().performClick()
        compose.onNode(isDialog()).assertIsDisplayed()
        val title = compose.onNode(hasAnyAncestor(isDialog()) and
            hasText(compose.activity.getString(R.string.diagnostics_title)), useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(2f, layouts.single().layoutInput.density.fontScale, 0.001f)
    }

    private fun assertAnonymous() {
        val dialog = hasAnyAncestor(isDialog())
        for (privateText in listOf("Synthetic Studio", "192.168.1.2") + peers.map { it.device().code }) {
            compose.onNode(dialog and hasText(privateText, substring = true)).assertDoesNotExist()
        }
    }

    private fun assertMixedFailure() {
        assertText("diagnostics-pairing", R.string.diagnostics_loaded)
        val counts = listOf(
            ConnectionState.Identity to R.string.diagnostics_identity,
            ConnectionState.Revoked to R.string.diagnostics_revoked,
            ConnectionState.Denied to R.string.diagnostics_unauthorized,
            ConnectionState.SyncFailed to R.string.diagnostics_sync,
            ConnectionState.Offline to R.string.diagnostics_offline,
            ConnectionState.Connecting to R.string.diagnostics_connecting,
        )
        counts.forEach { (state, resource) ->
            entry("diagnostics-count-${state.name}").assertTextEquals(compose.activity.getString(resource, 1))
        }
        entry("diagnostics-count-Ready").assertDoesNotExist()
        assertText("diagnostics-next", R.string.diagnostics_next_identity)
    }

    private fun assertUpdated() {
        entry("diagnostics-count-Ready").assertTextEquals(compose.activity.getString(R.string.diagnostics_ready, 5))
        entry("diagnostics-count-Revoked").assertTextEquals(compose.activity.getString(R.string.diagnostics_revoked, 1))
        listOf("Identity", "Denied", "SyncFailed", "Offline", "Connecting").forEach {
            entry("diagnostics-count-$it").assertDoesNotExist()
        }
        assertText("diagnostics-next", R.string.diagnostics_next_revoked)
    }

    private fun assertEmpty() {
        assertText("diagnostics-pairing", R.string.diagnostics_empty)
        ConnectionState.entries.forEach { entry("diagnostics-count-${it.name}").assertDoesNotExist() }
        assertText("diagnostics-next", R.string.diagnostics_next_empty)
    }

    private fun assertText(tag: String, resource: Int) =
        entry(tag).assertTextEquals(compose.activity.getString(resource))

    private fun awaitMain(condition: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (!condition() && System.nanoTime() < deadline) {
            main.idle()
            if (!condition()) Thread.sleep(5)
        }
        assertTrue("The isolated controller must accept the latest snapshot", condition())
    }

    private fun capture(name: String, dialog: Boolean = true) {
        if (System.getenv("CLAWD_DIAGNOSTICS_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-45/r2")
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = compose.runOnIdle {
            val activityView = compose.activity.window.decorView
            val view = if (dialog) WindowInspector.getGlobalWindowViews().last {
                it !== activityView && it.visibility == View.VISIBLE && it.width > 0 && it.height > 0
            } else activityView
            val flags = (view.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0
            check(flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
