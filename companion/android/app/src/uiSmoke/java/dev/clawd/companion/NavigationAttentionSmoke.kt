package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class NavigationAttentionSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val a = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Studio", "c".repeat(64))
    private val b = LanCredentials("192.168.1.2", 3334, "b".repeat(64), "Studio", "d".repeat(64))
    private val sessions = hasTestTag("tab-Sessions")
    private val badge = "navigation-attention-badge"

    private data class Phase(
        val round: Int,
        val activityA: String,
        val activityB: String,
        val allowA: Boolean = true,
        val countPerDevice: Int = 1,
    ) {
        val marker get() = round.toString(16).padStart(12, '0')
    }

    private class Fixture(val lan: LanController, val syncCalls: AtomicInteger) {
        fun counts(phase: Phase): String {
            val devices = lan.devices
            val rows = visibleSessions(devices)
            return "pairing=${lan.pairingLoad} paired=${devices.size} " +
                "online=${devices.count { it.status == LanStatus.Online }} " +
                "authorized=${devices.count { it.allowed }} " +
                "accepted=${devices.count { it.code == phase.marker }} " +
                "visible=${rows.size} attention=${rows.count { it.needsAttention }} syncCalls=${syncCalls.get()}"
        }
    }

    private fun awaitMain(stage: String, counts: () -> String, complete: () -> Boolean) {
        println("navigation-attention $stage begin ${counts()}")
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (!complete() && System.nanoTime() < deadline) {
            main.idle()
            if (!complete()) Thread.sleep(5)
        }
        check(complete()) { "navigation-attention $stage timed out ${counts()}" }
        println("navigation-attention $stage ready ${counts()}")
    }

    private fun mount(phase: AtomicReference<Phase>, fontScale: Float? = null): Fixture {
        val syncCalls = AtomicInteger()
        val lan = LanController(
            compose.activity.application, compose.activity.lifecycleScope,
            loadPeers = { listOf(a, b) }, receiptLedger = ReceiptLedger(TestReceipts()),
            syncPeer = { peer ->
                syncCalls.incrementAndGet()
                val next = phase.get()
                check(peer.pin == a.pin || peer.pin == b.pin)
                val first = peer.pin == a.pin
                val allowed = !first || next.allowA
                peer.device(LanStatus.Online).copy(
                    allowed = allowed,
                    code = next.marker,
                    sessions = if (allowed) List(next.countPerDevice) { index ->
                        LanSession("session-$index", "Codex", "Atlas", "Review $index",
                            next.round.toLong(), if (first) next.activityA else next.activityB)
                    } else emptyList(),
                )
            },
        )
        val fixture = Fixture(lan, syncCalls)
        awaitMain("bootstrap", { fixture.counts(phase.get()) }) {
            lan.pairingLoad != PairingLoad.Loading
        }
        assertEquals(PairingLoad.Ready, lan.pairingLoad)
        val activity = compose.activity
        val prefs = Preferences(activity).apply { chooseMode(BrowseMode.Recent) }
        val pets = PetLibrary(activity.application, activity.lifecycleScope)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalPetLibrary provides pets,
                LocalDensity provides (fontScale?.let { Density(density.density, it) } ?: density),
            ) {
                MaterialTheme { BranchApp(prefs, lan) }
            }
        }
        compose.runOnIdle { lan.start() }
        return fixture
    }

    private fun awaitPhase(fixture: Fixture, phase: Phase, expectedCount: Int) {
        val lan = fixture.lan
        awaitMain("round-${phase.round}", { fixture.counts(phase) }) {
            lan.devices.size == 2 && lan.devices.all { it.status == LanStatus.Online && it.code == phase.marker }
        }
        compose.runOnIdle {
            assertEquals(expectedCount, visibleSessions(lan.devices).count { it.needsAttention })
        }
        assertBadge(expectedCount)
    }

    private fun assertBadge(expectedCount: Int) {
        val tab = compose.onNode(sessions).assertIsDisplayed().assert(hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        val indicator = compose.onNodeWithTag(badge, useUnmergedTree = true)
        if (expectedCount == 0) {
            indicator.assertDoesNotExist()
            tab.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        } else {
            indicator.assertIsDisplayed().assert(hasClickAction().not())
            val label = compose.activity.getString(R.string.navigation_attention_state, expectedCount)
            tab.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label))
            // Badge glyphs must not add a second spoken text or description.
            indicator.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
            indicator.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        }
    }

    @Test fun navigationCountFollowsAcceptedSnapshotsAcrossTabsWithoutResettingSearch() {
        val phase = AtomicReference(Phase(1, "attention", "interrupted"))
        val fixture = mount(phase)
        val lan = fixture.lan
        fun refresh(next: Phase, count: Int) {
            phase.set(next)
            compose.runOnIdle { lan.refresh() }
            awaitPhase(fixture, next, count)
        }
        try {
            awaitPhase(fixture, phase.get(), 2)
            compose.onNode(sessions).assertIsSelected()
            capture("01")
            compose.onNodeWithText(compose.activity.getString(R.string.browser_attention_count, 2),
                substring = true).performClick()
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.browser_search)).performClick()
            compose.onNode(hasSetTextAction()).performTextInput("not-matching")
            assertBadge(2)
            compose.onNodeWithTag("tab-Devices").performClick()
            compose.onNodeWithTag("tab-Devices").assertIsSelected()
            refresh(Phase(2, "attention", "interrupted", allowA = false), 1)
            capture("02")
            compose.onNodeWithTag("tab-Me").performClick()
            compose.onNodeWithTag("tab-Me").assertIsSelected()
            refresh(Phase(3, "attention", "interrupted"), 2)
            capture("03")
            compose.onNode(sessions).performClick().assertIsSelected()
            compose.onNode(hasSetTextAction()).assertTextContains("not-matching")
            compose.onNodeWithText(compose.activity.getString(R.string.browser_attention_count, 0),
                substring = true).assertIsSelected()
            compose.onNode(isDialog()).assertDoesNotExist()
            assertBadge(2)
            refresh(Phase(4, "done", "running"), 0)
            capture("04")
            refresh(Phase(5, "attention", "interrupted"), 2)
            compose.runOnIdle { lan.stop() }
            assertBadge(0)
            phase.set(Phase(6, "attention", "interrupted"))
            compose.runOnIdle { lan.start() }
            awaitPhase(fixture, phase.get(), 2)
            compose.onNode(isDialog()).assertDoesNotExist()
        } finally {
            compose.runOnIdle { lan.stop() }
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
    fun narrowNavigationRemainsUsableWithMoreThanNinetyNineItems() {
        checkNarrowNavigation("05")
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h680dp-port-mdpi")
    fun englishNarrowNavigationShowsOverflowOnTheDevicesTab() {
        checkNarrowNavigation("06")
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h680dp-port-mdpi")
    fun englishNarrowNavigationKeepsBadgeTouchableAtDoubleFontScale() {
        checkNarrowNavigation("07", fontScale = 2f)
    }

    private fun checkNarrowNavigation(captureName: String, fontScale: Float? = null) {
        val phase = AtomicReference(Phase(1, "attention", "interrupted", countPerDevice = 64))
        val fixture = mount(phase, fontScale)
        try {
            awaitPhase(fixture, phase.get(), 128)
            compose.onNodeWithTag("tab-Devices").performClick().assertIsSelected()
            capture(captureName)
            assertBadge(128)
            val tab = compose.onNode(sessions).assertIsNotSelected()
            val indicator = compose.onNodeWithTag(badge, useUnmergedTree = true)
            val tabBounds = tab.getUnclippedBoundsInRoot()
            val badgeBounds = indicator.getUnclippedBoundsInRoot()
            assertTrue("Badge $badgeBounds must fit within its tab $tabBounds",
                badgeBounds.left >= tabBounds.left && badgeBounds.right <= tabBounds.right &&
                    badgeBounds.top >= tabBounds.top && badgeBounds.bottom <= tabBounds.bottom)
            if (fontScale == 2f) assertEnglishNavigationTextFits()
            if (fontScale == 2f) assertLastDeviceActionReachable(tab)
            indicator.performTouchInput { click(center) }
            tab.assertIsSelected()
            compose.onNode(isDialog()).assertDoesNotExist()
        } finally {
            compose.runOnIdle { fixture.lan.stop() }
        }
    }

    private fun assertLastDeviceActionReachable(tab: SemanticsNodeInteraction) {
        val actionMatcher = hasText(compose.activity.getString(R.string.link_image)) and hasClickAction()
        val scrollKey = SemanticsProperties.VerticalScrollAxisRange
        val scroll = compose.onNode(SemanticsMatcher.keyIsDefined(scrollKey) and hasAnyDescendant(actionMatcher))
        val initialOffset = scroll.fetchSemanticsNode().config[scrollKey].value()
        val action = compose.onNode(actionMatcher).performScrollTo().assertIsDisplayed().assertIsEnabled()
        val finalOffset = scroll.fetchSemanticsNode().config[scrollKey].value()
        assertTrue("Devices must scroll to reach the last action: $initialOffset to $finalOffset",
            finalOffset > initialOffset)
        val button = action.getUnclippedBoundsInRoot()
        val navigation = tab.getUnclippedBoundsInRoot()
        assertTrue("The last action $button must sit above the navigation $navigation",
            button.top >= 0.dp && button.bottom <= navigation.top)
    }

    private fun assertEnglishNavigationTextFits() {
        val tabLabel = compose.onNode(hasText("Sessions") and hasAnyAncestor(sessions), useUnmergedTree = true)
        val badgeLabel = compose.onNodeWithTag("navigation-attention-badge-text", useUnmergedTree = true)
        val badgeCount = compose.onNodeWithTag("navigation-attention-badge-count", useUnmergedTree = true)
        listOf(badgeLabel, badgeCount).forEach {
            it.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
            it.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        }
        assertWordsFit(tabLabel, "Sessions")
        assertWordsFit(badgeLabel, "Attention")
        assertWordsFit(badgeCount, "99+")
    }

    private fun assertWordsFit(node: SemanticsNodeInteraction, expected: String) {
        val results = mutableListOf<TextLayoutResult>()
        node.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        val actual = layout.layoutInput.text.text
        assertEquals(expected, actual)
        val lastIndex = actual.lastIndex
        val lastLine = layout.getLineForOffset(lastIndex)
        val lastBounds = layout.getBoundingBox(lastIndex)
        val visibleEnd = layout.getLineEnd(lastLine, visibleEnd = true)
        val lineLeft = layout.getLineLeft(0)
        val lineRight = layout.getLineRight(0)
        val paragraphWidth = layout.multiParagraph.width
        val diagnostics = "text=$actual, size=${layout.size}, constraints=${layout.layoutInput.constraints}, " +
            "widthOverflow=${layout.didOverflowWidth}, heightOverflow=${layout.didOverflowHeight}, " +
            "paragraphWidth=$paragraphWidth, paragraphWidthMinusLayout=${paragraphWidth - layout.size.width}, " +
            "lineLeft=$lineLeft, lineRight=$lineRight, lineRightMinusLayout=${lineRight - layout.size.width}, " +
            "lines=${layout.lineCount}, lastIndex=$lastIndex, lastLine=$lastLine, " +
            "lastBounds=$lastBounds, visibleEnd=$visibleEnd"
        if (layout.didOverflowWidth) println("navigation-attention text measurement $diagnostics")
        assertEquals("Text must stay on one line: $diagnostics", 1, layout.lineCount)
        assertTrue("Text must be fully visible: $diagnostics",
            !layout.didOverflowHeight && !layout.isLineEllipsized(0) && visibleEnd == actual.length)
        val pixelTolerance = 1f
        val maxRight = layout.size.width + pixelTolerance
        val maxBottom = layout.size.height + pixelTolerance
        assertTrue("Line must fit its layout: $diagnostics",
            lineLeft >= -pixelTolerance && lineRight > lineLeft && lineRight <= maxRight)
        actual.indices.forEach { index ->
            val bounds = layout.getBoundingBox(index)
            assertTrue("Glyph ${actual[index]} at $index must fit its layout: $bounds, $diagnostics",
                bounds.width > 0f && bounds.height > 0f &&
                    bounds.left >= -pixelTolerance && bounds.right <= maxRight &&
                    bounds.top >= -pixelTolerance && bounds.bottom <= maxBottom)
        }
    }

    private fun capture(name: String) {
        if (System.getenv("CLAWD_NAVIGATION_ATTENTION_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-39/r4")
        check(directory.mkdirs() || directory.isDirectory)
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            val colors = mutableSetOf<Int>()
            for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) colors += bitmap.getPixel(x, y)
            check(colors.size > 32)
            File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
