package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class ActivityFilterSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val a = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Studio", "c".repeat(64))
    private val b = LanCredentials("192.168.1.2", 3334, "b".repeat(64), "Studio", "d".repeat(64))
    private val nameA = "#1 · Studio · 192.168.1.2"
    private val nameB = "#2 · Studio · 192.168.1.2"

    private fun snapshot(peer: LanCredentials, state: String?) = peer.device(LanStatus.Online).copy(
        allowed = true, sessions = listOf(LanSession("same", "Codex", "Atlas", "Review", 20, state)),
    )

    @Test fun allSixOrdersOpenOnlyTheMatchingSourceAndHandleAStatusChange() {
        val devices = mutableStateOf(listOf(snapshot(a, "done"), snapshot(b, "running")))
        val opened = mutableListOf<Pair<String, String>>()
        val prefs = Preferences(compose.activity).apply {
            chooseMode(BrowseMode.Projects)
            chooseSteps(true)
            chooseGroupOrder(GroupOrder.DeviceAgentProject)
        }
        compose.setContent {
            MaterialTheme {
                val current = devices.value
                SessionBrowser(SessionFeed(visibleSessions(current), emptySessionHint(current)) {
                    opened.add(it.deviceId to it.id)
                }, prefs) {}
            }
        }
        choose(ActivityFilter.Running)
        val priorLeafClicks = mutableListOf<() -> Boolean>()
        for (order in GroupOrder.entries) {
            clickInList(hasTestTag("group-order-picker"))
            compose.onNodeWithTag("group-order-${order.name}").performScrollTo().performClick()
            val path = when (order) {
                GroupOrder.DeviceAgentProject -> listOf(nameB, "Codex", "Atlas")
                GroupOrder.DeviceProjectAgent -> listOf(nameB, "Atlas", "Codex")
                GroupOrder.AgentDeviceProject -> listOf("Codex", nameB, "Atlas")
                GroupOrder.AgentProjectDevice -> listOf("Codex", "Atlas", nameB)
                GroupOrder.ProjectDeviceAgent -> listOf("Atlas", nameB, "Codex")
                GroupOrder.ProjectAgentDevice -> listOf("Atlas", "Codex", nameB)
            }
            path.forEach { label -> clickInList(group(label)) }
            assertRow("grouped-session-row", nameB)
            compose.onAllNodes(hasTestTag("grouped-session-row")).assertCountEquals(1)
            val leaf = compose.onNode(row("grouped-session-row", nameB))
            priorLeafClicks += checkNotNull(leaf.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            leaf.performClick()
            compose.runOnIdle { assertEquals(b.pin to "same", opened.last()) }
        }
        capture("01")
        compose.runOnIdle { devices.value = listOf(snapshot(a, "running"), snapshot(b, "done")) }
        compose.onNode(row("grouped-session-row", nameB)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(6, opened.size)
            priorLeafClicks.forEach { click ->
                click()
                assertEquals("A stale leaf click must not open either device", 6, opened.size)
            }
        }
        clickInList(group(nameA))
        clickInList(row("grouped-session-row", nameA))
        compose.runOnIdle { assertEquals(a.pin to "same", opened.last()) }
        capture("02")
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
    fun filterIntersectionPreservesNavigationBadgeAndClearsAtDoubleFontScale() {
        val original = RuntimeEnvironment.getFontScale()
        try {
            compose.runOnUiThread { RuntimeEnvironment.setFontScale(2f) }
            shadowOf(Looper.getMainLooper()).idle()
            checkFilterIntersection()
        } finally {
            compose.runOnUiThread { RuntimeEnvironment.setFontScale(original) }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun checkFilterIntersection() {
        val activity = compose.activity
        val lan = LanController(
            activity.application, activity.lifecycleScope,
            loadPeers = { listOf(a, b) }, receiptLedger = ReceiptLedger(TestReceipts()),
            syncPeer = { peer -> snapshot(peer, if (peer.pin == a.pin) "attention" else "running") },
        )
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
            awaitMain { visibleSessions(lan.devices).size == 2 }

            val picker = hasTestTag("activity-filter")
            scrollTo(picker).performClick()
            val titleLayouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(activity.getString(R.string.activity_filter_title), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(titleLayouts) }
            assertEquals(2f, titleLayouts.single().layoutInput.density.fontScale, 0.001f)
            capture("03", dialog = true)
            compose.onNodeWithTag("activity-filter-Unavailable").performScrollTo().assertIsDisplayed().assertIsEnabled()
            capture("03a", dialog = true)
            compose.onNodeWithTag("activity-filter-Running").performScrollTo().performClick()
            assertRow("recent-session-row", nameB)
            assertBadge()
            capture("04")
            assertFilteredScope(matches = 1)
            capture("04a")

            val both = hasText(activity.getString(BrowseMode.Both.label)) and hasClickAction()
            scrollTo(both).performClick().assertIsSelected()
            val attention = hasText(activity.getString(R.string.browser_attention_count, 0)) and
                hasText(activity.getString(R.string.activity_filter_scope), substring = true) and hasClickAction()
            clickInList(attention)
            assertFilteredScope(matches = 0)
            capture("05c")
            scrollTo(attention).assertIsSelected()
            assertBadge()
            capture("05b")
            val empty = hasText(activity.getString(R.string.activity_filter_attention_hidden))
            scrollTo(empty).assertIsDisplayed()
            val clear = hasText(activity.getString(R.string.browser_clear)) and hasClickAction()
            val clearButton = scrollTo(clear).assertIsDisplayed()
            val anchorBefore = clearButton.getUnclippedBoundsInRoot()
            assertBadge()
            capture("05")

            compose.onNodeWithTag("tab-Devices").performClick().assertIsSelected()
            assertBadge()
            compose.onNodeWithTag("tab-Sessions").performClick().assertIsSelected()
            clearButton.assertIsDisplayed()
            assertEquals("The empty-state anchor must be restored before any scrolling",
                anchorBefore, clearButton.getUnclippedBoundsInRoot())
            capture("05a")
            scrollTo(picker).assertTextContains(activity.getString(R.string.activity_filter_running), substring = true)
            scrollTo(attention).assertIsSelected()
            clickInList(clear)
            scrollTo(both).assertIsSelected()
            val allCount = hasText(activity.getString(R.string.browser_count, 2)) and
                hasText(activity.getString(R.string.browser_all)) and hasClickAction()
            scrollTo(allCount).assertIsDisplayed()
            scrollTo(picker).assertTextContains(activity.getString(R.string.activity_filter_all), substring = true)
            assertBadge()
            capture("06a")
            assertRow("recent-session-row", nameA)
            capture("06b")
            assertRow("recent-session-row", nameB)
            assertBadge()
            capture("06")
        } finally {
            compose.runOnIdle { lan.stop() }
        }
    }

    private fun group(label: String) = hasText(label) and hasText("1") and hasClickAction()

    private fun row(tag: String, device: String) = hasTestTag(tag) and hasText("Review") and
        hasText("$device · Codex · Atlas")

    private fun assertRow(tag: String, device: String) {
        scrollTo(row(tag, device)).assertIsDisplayed()
    }

    private fun choose(filter: ActivityFilter) {
        clickInList(hasTestTag("activity-filter"))
        compose.onNodeWithTag("activity-filter-${filter.name}").performScrollTo().performClick()
    }

    private fun scrollTo(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag("session-browser-list").performScrollToNode(matcher)
        return compose.onNode(matcher)
    }

    private fun clickInList(matcher: SemanticsMatcher) = scrollTo(matcher).performClick()

    private fun assertFilteredScope(matches: Int) {
        val activity = compose.activity
        val scope = hasText(activity.getString(R.string.activity_filter_scope), substring = true)
        val count = hasText(activity.getString(R.string.browser_count, matches), substring = true)
        scrollTo(scope and count and hasClickAction()).assertIsDisplayed()
        assertBadge()
    }

    private fun assertBadge() {
        val description = compose.activity.getString(R.string.navigation_attention_state, 1)
        compose.onNodeWithTag("tab-Sessions")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, description))
        compose.onNodeWithTag("navigation-attention-badge", useUnmergedTree = true).assertIsDisplayed()
    }

    private fun awaitMain(complete: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (!complete() && System.nanoTime() < deadline) {
            main.idle()
            if (!complete()) Thread.sleep(5)
        }
        assertTrue("Synthetic snapshots did not become ready", complete())
    }

    private fun capture(name: String, dialog: Boolean = false) {
        if (System.getenv("CLAWD_ACTIVITY_FILTER_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-42/r3")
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
