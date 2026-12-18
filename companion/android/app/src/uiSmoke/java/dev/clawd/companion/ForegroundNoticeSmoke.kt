package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.WindowManager.LayoutParams.FLAG_SECURE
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class ForegroundNoticeSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val a = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Studio", "c".repeat(64))
    private val b = LanCredentials("192.168.1.2", 3334, "b".repeat(64), "Studio", "d".repeat(64))
    private val card = "foreground-notice-card"
    private val preference = "foreground-notice-preference"

    private data class Round(
        val stamp: Int,
        val activityA: String,
        val activityB: String = "attention",
        val allowedA: Boolean = true,
        val offlineA: Boolean = false,
    )

    private class Fixture(val lan: LanController, val round: AtomicReference<Round>, val clock: AtomicLong)

    @Test fun disabledByDefaultThenAnonymousNoticeClearsWhenItsOnlyTriggerLosesAccess() = withApp { f ->
        tab("Me")
        toggle().assertIsOff()
        publish(f, Round(2, "attention"))
        noNotice()
        toggle().performClick()
        acceptUnchangedBaseline(f)
        publish(f, Round(4, "running"))
        publish(f, Round(5, "interrupted"))
        assertAnonymous()
        capture("01")
        publish(f, Round(6, "interrupted", allowedA = false))
        noNotice()
        assertEquals(1, visibleSessions(f.lan.devices).count { it.needsAttention })
        publish(f, Round(7, "interrupted"))
        noNotice()
        publish(f, Round(8, "interrupted", offlineA = true))
        noNotice()
        publish(f, Round(9, "interrupted"))
        noNotice()
        publish(f, Round(10, "running"))
        publish(f, Round(11, "attention", activityB = "interrupted"))
        assertAnonymous()
        val oldOpen = callback("foreground-notice-open")
        val oldDismiss = callback("foreground-notice-dismiss")
        toggle().performClick()
        noNotice()
        toggle().performClick()
        acceptUnchangedBaseline(f)
        publish(f, Round(13, "running", activityB = "running"))
        publish(f, Round(14, "attention", activityB = "interrupted"))
        assertAnonymous()
        compose.runOnIdle { oldOpen(); oldDismiss() }
        compose.onNodeWithTag("tab-Me").assertIsSelected()
        assertAnonymous()
        compose.onNodeWithTag("foreground-notice-dismiss").performClick()
        noNotice()
        compose.onNodeWithTag("tab-Me").assertIsSelected()
        toggle().assertIsOn()
        capture("04")
    }

    @Test fun openingTheNoticePreservesExistingFiltersAndDoesNotOpenSessionDetail() = withApp { f ->
        tab("Me")
        toggle().performClick()
        acceptUnchangedBaseline(f)
        tab("Sessions")
        compose.runOnIdle {
            val rowA = visibleSessions(f.lan.devices).single { it.deviceId == a.pin }
            f.lan.marks.toggleFavorite(rowA)
            f.lan.marks.chooseSort(SessionSort.Status)
        }
        browser(hasContentDescription(text(R.string.browser_search))).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Atlas")
        browser(hasTestTag("session-mark-favorites-only")).performClick()
        browser(hasTestTag("activity-filter")).performClick()
        compose.onNodeWithTag("activity-filter-Running").performScrollTo().performClick()
        tab("Me")
        acceptUnchangedBaseline(f)
        publish(f, Round(4, "attention"))
        assertAnonymous()
        capture("02")
        compose.onNodeWithTag("foreground-notice-open").performClick()
        compose.onNodeWithTag("tab-Sessions").assertIsSelected()
        noNotice()
        browser(hasSetTextAction()).assertTextContains("Atlas")
        browser(hasTestTag("session-mark-favorites-only")).assertIsSelected()
        browser(hasTestTag("activity-filter")).assertTextContains(text(R.string.activity_filter_running), substring = true)
        browser(attentionFilter(0)).assertIsSelected()
        browser(hasText(text(R.string.activity_filter_attention_hidden))).assertIsDisplayed()
        assertEquals(SessionSort.Status, f.lan.marks.sort)
        compose.onNode(isDialog()).assertDoesNotExist()
        noNotice()
        capture("03")
        browser(hasText(text(R.string.browser_clear)) and hasClickAction()).assertIsDisplayed()
        noNotice()
        capture("03a")
    }

    @Test fun expiredClickDoesNotNavigateAndAnOldTimerCannotClearANewerNotice() = withApp { f ->
        tab("Me")
        toggle().performClick()
        acceptUnchangedBaseline(f)
        publish(f, Round(3, "attention"))
        assertAnonymous()
        val expiredClick = callback("foreground-notice-open")
        f.clock.addAndGet(7999)
        assertAnonymous()
        f.clock.incrementAndGet()
        compose.runOnIdle { expiredClick() }
        compose.onNodeWithTag("tab-Me").assertIsSelected()
        shadowOf(Looper.getMainLooper()).idleFor(8000, TimeUnit.MILLISECONDS)
        noNotice()
        tab("Sessions")
        browser(attentionFilter(2)).assertIsNotSelected()

        publish(f, Round(4, "interrupted"))
        assertAnonymous()
        advance(f, 4000)
        publish(f, Round(5, "attention"))
        assertAnonymous()
        advance(f, 4000)
        assertAnonymous()
        advance(f, 4000)
        noNotice()
    }

    @Test fun protectedDetailSuppressesANewNoticeWithoutReplayingItOnClose() = withApp { f ->
        tab("Me")
        toggle().performClick()
        acceptUnchangedBaseline(f)
        tab("Sessions")
        browser(hasTestTag("recent-session-row") and hasText("#2 · Studio · 192.168.1.2 · Codex · Atlas"))
            .performClick()
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.runOnIdle {
            val window = checkNotNull(ShadowDialog.getLatestDialog()?.window)
            assertTrue(window.attributes.flags and FLAG_SECURE != 0)
        }
        publish(f, Round(3, "attention"))
        noNotice()
        compose.onNodeWithText(text(android.R.string.ok)).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        noNotice()
        acceptUnchangedBaseline(f)
        publish(f, Round(5, "interrupted"))
        assertAnonymous()
    }

    @Test fun ordinaryModalAndPauseDiscardOldNoticeActionsAndDoNotReplay() = withApp { f ->
        tab("Me")
        toggle().performClick()
        acceptUnchangedBaseline(f)
        publish(f, Round(3, "attention"))
        assertAnonymous()
        val modalOpen = callback("foreground-notice-open")
        val modalDismiss = callback("foreground-notice-dismiss")
        compose.onNodeWithTag("group-order-picker").performScrollTo().performClick()
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.runOnIdle { modalOpen(); modalDismiss() }
        compose.onNodeWithTag("tab-Me").assertIsSelected()
        compose.onNode(isDialog()).assertIsDisplayed()
        publish(f, Round(4, "interrupted"))
        noNotice()
        compose.onNodeWithText(text(android.R.string.cancel)).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        noNotice()

        acceptUnchangedBaseline(f)
        publish(f, Round(6, "attention"))
        assertAnonymous()
        val pausedOpen = callback("foreground-notice-open")
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        noNotice()
        compose.runOnIdle { pausedOpen() }
        compose.onNodeWithTag("tab-Me").assertIsSelected()
        acceptUnchangedBaseline(f)
        publish(f, Round(8, "interrupted"))
        assertAnonymous()
    }

    @Test fun losingWindowFocusWhileResumedClearsAndDoesNotReplayTheNotice() = withApp { f ->
        tab("Me")
        toggle().performClick()
        acceptUnchangedBaseline(f)
        publish(f, Round(3, "attention"))
        assertAnonymous()
        val oldOpen = callback("foreground-notice-open")
        windowFocus(false)
        noNotice()
        compose.runOnIdle { oldOpen() }
        compose.onNodeWithTag("tab-Me").assertIsSelected()
        publish(f, Round(4, "interrupted"))
        noNotice()
        windowFocus(true)
        noNotice()
        acceptUnchangedBaseline(f)
        publish(f, Round(6, "attention"))
        assertAnonymous()
    }

    private fun windowFocus(focused: Boolean) {
        compose.runOnIdle {
            val activity = compose.activity
            assertEquals(Lifecycle.State.RESUMED, activity.lifecycle.currentState)
            ReflectionHelpers.callInstanceMethod<Unit>(
                activity.window.decorView.viewTreeObserver, "dispatchOnWindowFocusChange",
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType!!, focused),
            )
            assertEquals(Lifecycle.State.RESUMED, activity.lifecycle.currentState)
        }
    }

    private fun advance(f: Fixture, millis: Long) {
        f.clock.addAndGet(millis)
        shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)
    }

    private fun withApp(check: (Fixture) -> Unit) {
        val activity = compose.activity
        val round = AtomicReference(Round(1, "running"))
        val clock = AtomicLong(1000)
        val lan = LanController(activity.application, activity.lifecycleScope,
            loadPeers = { listOf(a, b) }, receiptLedger = ReceiptLedger(TestReceipts()),
            noticeClock = clock::get,
            syncPeer = { peer ->
                val current = round.get()
                val first = peer.pin == a.pin
                val offline = first && current.offlineA
                val allowed = !offline && (!first || current.allowedA)
                peer.device(if (offline) LanStatus.Offline else LanStatus.Online).copy(
                    allowed = allowed, transportLost = offline,
                    code = current.stamp.toString(16).padStart(12, '0'),
                    sessions = if (allowed) listOf(LanSession("same", "Codex", "Atlas", "Review", 40,
                        if (first) current.activityA else current.activityB)) else emptyList(),
                )
            })
        try {
            awaitMain { lan.pairingLoad != PairingLoad.Loading }
            assertEquals(PairingLoad.Ready, lan.pairingLoad)
            val prefs = Preferences(activity).apply { chooseMode(BrowseMode.Recent) }
            val pets = PetLibrary(activity.application, activity.lifecycleScope)
            compose.setContent {
                CompositionLocalProvider(LocalPetLibrary provides pets) {
                    MaterialTheme { BranchApp(prefs, lan) }
                }
            }
            compose.runOnIdle { lan.start() }
            val f = Fixture(lan, round, clock)
            awaitRound(f, round.get())
            check(f)
        } finally {
            compose.runOnIdle { lan.stop() }
        }
    }

    private fun publish(f: Fixture, round: Round) {
        f.round.set(round)
        compose.runOnIdle { f.lan.refresh() }
        awaitRound(f, round)
    }

    private fun acceptUnchangedBaseline(f: Fixture) {
        val current = f.round.get()
        publish(f, current.copy(stamp = current.stamp + 1))
        noNotice()
    }

    private fun awaitRound(f: Fixture, round: Round) {
        val marker = round.stamp.toString(16).padStart(12, '0')
        awaitMain { f.lan.devices.size == 2 && f.lan.devices.all { it.code == marker } }
    }

    private fun awaitMain(complete: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (!complete() && System.nanoTime() < deadline) {
            main.idle()
            if (!complete()) Thread.sleep(5)
        }
        assertTrue("The isolated controller must publish the current snapshot", complete())
    }

    private fun tab(name: String) = compose.onNodeWithTag("tab-$name").performClick().assertIsSelected()
    private fun toggle() = compose.onNodeWithTag(preference).performScrollTo().assertIsDisplayed()
    private fun text(id: Int) = compose.activity.getString(id)
    private fun attentionFilter(count: Int) =
        hasText(compose.activity.getString(R.string.browser_attention_count, count)) and hasClickAction()
    private fun noNotice() = compose.onNodeWithTag(card).assertDoesNotExist()
    private fun callback(tag: String) =
        checkNotNull(compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.OnClick].action)

    private fun browser(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag("session-browser-list").performScrollToNode(matcher)
        return compose.onNode(matcher)
    }

    private fun assertAnonymous() {
        compose.onAllNodesWithTag(card).assertCountEquals(1)
        compose.onNodeWithTag(card).assertIsDisplayed()
        val inside = hasAnyAncestor(hasTestTag(card))
        for (value in listOf("Studio", "Codex", "Atlas", "Review", "192.168.1.2")) {
            compose.onNode(inside and hasText(value, substring = true), useUnmergedTree = true).assertDoesNotExist()
        }
    }

    private fun capture(name: String) {
        if (System.getenv("CLAWD_FOREGROUND_BANNER_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-57/r2")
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
