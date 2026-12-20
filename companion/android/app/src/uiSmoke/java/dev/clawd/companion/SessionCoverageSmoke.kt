package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.lifecycle.lifecycleScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
class SessionCoverageSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val peers = listOf('a', 'b', 'c').mapIndexed { index, pin ->
        LanCredentials("192.168.1.2", 3333 + index, pin.toString().repeat(64), "Studio", "f".repeat(64))
    }
    private val list = "session-browser-list"
    private val hint = hasTestTag("session-coverage")
    private val coverageDevices = hasTestTag("session-coverage-devices")

    @Test fun delayedSummaryShowsOnSessionsAndClearsAfterRefresh() {
        val activity = compose.activity
        val peer = peers.first()
        val originalTime = System.currentTimeMillis()
        android.os.SystemClock.setCurrentTimeMillis(100_000L)
        val staleAt = System.currentTimeMillis() - 61_000L
        assertTrue("The fixture needs a positive stale timestamp", staleAt > 0L)
        val readTime = java.util.concurrent.atomic.AtomicLong(staleAt)
        val lan = LanController(activity.application, activity.lifecycleScope,
            loadPeers = { listOf(peer) }, receiptLedger = ReceiptLedger(TestReceipts()),
            syncPeer = { it.device(LanStatus.Online).copy(allowed = true) },
            summaryClock = readTime::get)
        try {
            awaitMain { lan.pairingLoad == PairingLoad.Ready }
            val prefs = Preferences(activity)
            val pets = PetLibrary(activity.application, activity.lifecycleScope)
            compose.setContent {
                CompositionLocalProvider(LocalPetLibrary provides pets) {
                    MaterialTheme { BranchApp(prefs, lan) }
                }
            }
            compose.runOnIdle { lan.start() }
            awaitMain { lan.devices.singleOrNull()?.summaryReadAtMillis == staleAt }
            compose.runOnIdle {
                assertEquals(SessionCoverage(0, 0, 1), sessionCoverage(lan.devices, System.currentTimeMillis()))
            }
            scroll(hint).assertIsDisplayed()
            val refreshedAt = System.currentTimeMillis()
            readTime.set(refreshedAt)
            compose.runOnIdle { lan.refresh() }
            awaitMain { lan.devices.singleOrNull()?.summaryReadAtMillis == refreshedAt }
            compose.onNode(hint).assertDoesNotExist()
        } finally {
            compose.runOnIdle { lan.stop() }
            android.os.SystemClock.setCurrentTimeMillis(originalTime)
        }
    }

    @Test fun emptyAuthorizationPartialRecoveryAndFilteredAnchorStayIndependent() {
        val (a, b, c) = peers.map { it.pin }
        val roster = List(32) { index ->
            LanSession("session-$index", "Codex", "Atlas", "Review $index", 100L - index, "running")
        }
        val initial = listOf(
            peers[0].device(LanStatus.Online).copy(allowed = true),
            peers[1].device(LanStatus.Connecting),
            peers[2].device(LanStatus.Offline).copy(transportLost = true),
        )
        val response = AtomicReference(initial)
        val activity = compose.activity
        val lan = LanController(
            activity.application, activity.lifecycleScope,
            loadPeers = { peers }, receiptLedger = ReceiptLedger(TestReceipts()),
            syncPeer = { source -> response.get().single { it.id == source.pin } },
        )
        fun await(expected: List<LanDevice>) = awaitMain {
            lan.devices.map { it.copy(summaryReadAtMillis = null) } == expected
        }
        fun publish(next: List<LanDevice>) {
            response.set(next)
            compose.runOnIdle { lan.refresh() }
            await(next)
        }
        try {
            awaitMain { lan.pairingLoad != PairingLoad.Loading }
            assertEquals(PairingLoad.Ready, lan.pairingLoad)
            val prefs = Preferences(activity).apply { chooseMode(BrowseMode.Recent) }
            val pets = PetLibrary(activity.application, activity.lifecycleScope)
            compose.setContent {
                CompositionLocalProvider(
                    LocalPetLibrary provides pets,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                ) { MaterialTheme { BranchApp(prefs, lan) } }
            }
            compose.runOnIdle { lan.start() }
            await(initial)
            assertTrue(visibleSessions(lan.devices).isEmpty())
            compose.onNodeWithText(activity.getString(R.string.session_coverage_empty)).assertIsDisplayed()
            capture("00")
            assertCoverage(connecting = 1, offline = 1)
            capture("01")
            scroll(coverageDevices).assertIsEnabled().performClick()
            compose.onNodeWithTag("tab-Devices").assertIsSelected()
            for (index in 1..3) {
                scrollDevice("#$index · Studio · 192.168.1.2")
            }
            capture("02")
            compose.onNodeWithTag("tab-Sessions").performClick().assertIsSelected()
            assertCoverage(connecting = 1, offline = 1)

            val populated = initial.map { if (it.id == a) it.copy(sessions = roster) else it }
            publish(populated)
            val search = hasContentDescription(activity.getString(R.string.browser_search))
            scroll(search).performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Atlas")
            val anchor = scroll(hasTestTag("recent-session-row") and hasText("Review 21")).assertIsDisplayed()
            val before = anchor.getUnclippedBoundsInRoot()
            capture("03")

            val recovered = populated.map { if (it.id == b) it.copy(status = LanStatus.Online, allowed = true) else it }
            publish(recovered)
            assertEquals(before, anchor.assertIsDisplayed().getUnclippedBoundsInRoot())
            compose.onNodeWithTag("tab-Devices").performClick()
            compose.onNodeWithTag("tab-Sessions").performClick()
            assertEquals(before, anchor.assertIsDisplayed().getUnclippedBoundsInRoot())
            capture("04")
            scroll(hasSetTextAction()).assertTextContains("Atlas")
            assertCoverage(connecting = 0, offline = 1)
            capture("05")
            val oldClick = checkNotNull(
                scroll(coverageDevices).fetchSemanticsNode().config[SemanticsActions.OnClick].action
            )

            val allOnline = recovered.map {
                if (it.id == c) it.copy(status = LanStatus.Online, allowed = true, transportLost = false) else it
            }
            publish(allOnline)
            compose.onNode(hint).assertDoesNotExist()
            compose.runOnIdle { oldClick() }
            compose.onNodeWithTag("tab-Sessions").assertIsSelected()

            publish(recovered)
            assertCoverage(connecting = 0, offline = 1)
            scroll(coverageDevices).assertIsEnabled()
            compose.runOnIdle { oldClick() }
            compose.onNodeWithTag("tab-Sessions").assertIsSelected()
            compose.onNode(coverageDevices).assertIsDisplayed().performClick()
            compose.onNodeWithTag("tab-Devices").assertIsSelected()
            compose.onNodeWithTag("tab-Sessions").performClick().assertIsSelected()

            val withdrawn = allOnline.map {
                if (it.id == c) it.copy(status = LanStatus.Offline, allowed = false, transportLost = true)
                else it.copy(allowed = false, sessions = emptyList())
            }
            publish(withdrawn)
            compose.onNode(hint).assertDoesNotExist()
            scroll(hasText(activity.getString(R.string.browser_no_permission))).assertIsDisplayed()
            capture("06")
        } finally {
            compose.runOnIdle { lan.stop() }
        }
    }

    private fun assertCoverage(connecting: Int, offline: Int) {
        scroll(hint).assertIsDisplayed()
        val activity = compose.activity
        val withinHint = hasAnyAncestor(hint)
        val connectingText = activity.resources.getQuantityString(R.plurals.session_coverage_connecting,
            maxOf(connecting, 1), connecting)
        if (connecting > 0) compose.onNode(withinHint and hasText(connectingText)).assertIsDisplayed()
        else compose.onNode(withinHint and hasText(activity.resources.getQuantityString(
            R.plurals.session_coverage_connecting, 1, 1))).assertDoesNotExist()
        val offlineText = activity.resources.getQuantityString(R.plurals.session_coverage_offline, offline, offline)
        compose.onNode(withinHint and hasText(offlineText)).assertIsDisplayed()
    }

    private fun scroll(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag(list).performScrollToNode(matcher)
        return compose.onNode(matcher)
    }

    private fun scrollDevice(label: String) {
        compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
    }

    private fun awaitMain(complete: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (!complete() && System.nanoTime() < deadline) {
            main.idle()
            if (!complete()) Thread.sleep(5)
        }
        assertTrue("Synthetic snapshots must be accepted", complete())
    }

    private fun capture(name: String) {
        if (System.getenv("CLAWD_SESSION_COVERAGE_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-43/r3")
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
