package dev.clawd.companion

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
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
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-rUS-w390dp-h844dp-port-mdpi")
class DeviceActionsSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val online = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Studio", "c".repeat(64))
    private val offline = LanCredentials("192.168.1.2", 3334, "b".repeat(64), "Studio", "d".repeat(64))
    private val onlineLabel = "#1 · Studio · 192.168.1.2"
    private val offlineLabel = "#2 · Studio · 192.168.1.2"

    private class Removal : DeviceRemoval {
        val calls = ConcurrentLinkedQueue<Pair<String, String>>()
        val releaseSave = CountDownLatch(1)

        override fun saveWithout(id: String) {
            calls.add("save" to id)
            check(releaseSave.await(15, TimeUnit.SECONDS)) { "The test did not release the fake save" }
        }

        override fun forget(id: String) {
            calls.add("forget" to id)
        }
    }

    private class Fixture(
        val lan: LanController,
        val removal: Removal,
        val onlineSyncs: AtomicInteger,
        val offlineSyncs: AtomicInteger,
    )

    private fun awaitMain(stage: String, complete: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (!complete() && System.nanoTime() < deadline) {
            main.idle()
            if (!complete()) Thread.sleep(5)
        }
        assertTrue(stage, complete())
    }

    private fun withDevices(fontScale: Float, body: (Fixture) -> Unit) {
        val originalFontScale = RuntimeEnvironment.getFontScale()
        val originalActivityFontScale = compose.activity.resources.configuration.fontScale
        try {
            setFixtureFontScale(fontScale, fontScale)
            runDevices(body)
        } finally {
            setFixtureFontScale(originalFontScale, originalActivityFontScale)
        }
    }

    private fun setFixtureFontScale(systemScale: Float, activityScale: Float) {
        compose.runOnUiThread {
            if (RuntimeEnvironment.getFontScale() != systemScale) RuntimeEnvironment.setFontScale(systemScale)
        }
        val main = shadowOf(Looper.getMainLooper())
        main.idle()
        val activity = compose.activity
        compose.runOnUiThread { setActivityFontScale(activity.resources, activityScale) }
        main.idle()
    }

    private fun runDevices(body: (Fixture) -> Unit) {
        val activity = compose.activity
        val removal = Removal()
        val onlineSyncs = AtomicInteger()
        val offlineSyncs = AtomicInteger()
        val lan = LanController(
            activity.application, activity.lifecycleScope,
            loadPeers = { listOf(online, offline) },
            receiptLedger = ReceiptLedger(TestReceipts()),
            syncPeer = { peer ->
                when (peer.pin) {
                    online.pin -> {
                        onlineSyncs.incrementAndGet()
                        peer.device(LanStatus.Online).copy(allowed = true)
                    }
                    offline.pin -> {
                        offlineSyncs.incrementAndGet()
                        peer.device(LanStatus.Offline).copy(transportLost = true)
                    }
                    else -> error("Unexpected synthetic source")
                }
            },
            removal = removal,
        )
        try {
            awaitMain("Paired fixture loaded") { lan.pairingLoad != PairingLoad.Loading }
            assertEquals(PairingLoad.Ready, lan.pairingLoad)
            val preferences = Preferences(activity)
            val pets = PetLibrary(activity.application, activity.lifecycleScope)
            compose.setContent {
                CompositionLocalProvider(LocalPetLibrary provides pets) {
                    MaterialTheme { BranchApp(preferences, lan) }
                }
            }
            compose.runOnIdle { lan.start() }
            awaitMain("Both synthetic statuses received") {
                lan.devices.map { it.status } == listOf(LanStatus.Online, LanStatus.Offline)
            }
            compose.onNodeWithTag("tab-Devices").performClick().assertIsSelected()
            compose.onNodeWithText(onlineLabel).assertExists()
            compose.onNodeWithText(offlineLabel).assertExists()
            body(Fixture(lan, removal, onlineSyncs, offlineSyncs))
        } finally {
            removal.releaseSave.countDown()
            compose.runOnIdle { lan.stop() }
        }
    }

    @Suppress("DEPRECATION")
    private fun setActivityFontScale(resources: Resources, scale: Float) {
        if (resources.configuration.fontScale != scale) {
            val configuration = Configuration(resources.configuration).apply { fontScale = scale }
            resources.updateConfiguration(configuration, resources.displayMetrics)
        }
    }

    @Test fun ordinarySizeKeepsBothDevicesAndActionsReadable() = withDevices(1f) {
        assertCardActions(online, R.string.link_refresh)
        capture("01")
        assertCardActions(offline, R.string.link_retry)
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
    fun chineseNarrowAtDoubleFontScale() = withDevices(2f) {
        assertCardActions(online, R.string.link_refresh)
        capture("02")
        assertCardActions(offline, R.string.link_retry)
        action(offline, R.string.link_retry).performScrollTo()
        compose.onNodeWithText(offlineLabel).assertIsDisplayed()
        capture("10")
        assertLastActionReachable()
        capture("03")
        action(offline, R.string.link_remove).performScrollTo().performClick()
        assertConfirmation(offlineLabel, onlineLabel)
        assertLargeDialog()
        capture("11", dialog = true)
        assertDialogClosingParagraphReachable()
        capture("12", dialog = true)
        dialogAction(android.R.string.cancel).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h680dp-port-mdpi")
    fun englishNarrowAtDoubleFontScaleWithRemovalAndRetry() = withDevices(2f) { fixture ->
        assertCardActions(online, R.string.link_refresh)
        capture("04")
        val onlineBefore = fixture.onlineSyncs.get()
        action(online, R.string.link_refresh).performScrollTo().assertIsEnabled().performClick()
        awaitMain("Refresh called the online synthetic source") { fixture.onlineSyncs.get() > onlineBefore }

        assertCardActions(offline, R.string.link_retry)
        val offlineBefore = fixture.offlineSyncs.get()
        action(offline, R.string.link_retry).performScrollTo().assertIsEnabled().performClick()
        awaitMain("Reconnect called the offline synthetic source") { fixture.offlineSyncs.get() > offlineBefore }
        capture("05")
        assertLastActionReachable()
        capture("06")

        val removeOffline = action(offline, R.string.link_remove)
        removeOffline.performScrollTo().performClick()
        assertConfirmation(offlineLabel, onlineLabel)
        assertLargeDialog()
        val oldConfirm = dialogCallback(R.string.link_remove)
        val oldCancel = dialogCallback(android.R.string.cancel)
        capture("07", dialog = true)
        assertEnglishDialogWordsFit()
        assertDialogClosingParagraphReachable()
        capture("13", dialog = true)
        dialogAction(android.R.string.cancel).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        assertTrue("Cancelling must not call either removal operation", fixture.removal.calls.isEmpty())
        assertEquals(listOf(online.pin, offline.pin), fixture.lan.devices.map { it.id })
        compose.runOnIdle { oldConfirm() }
        assertRemovalDidNotStart(fixture)

        action(online, R.string.link_remove).performScrollTo().performClick()
        compose.runOnIdle {
            oldConfirm()
            oldCancel()
        }
        assertRemovalDidNotStart(fixture)
        assertConfirmation(onlineLabel, offlineLabel)
        dialogAction(android.R.string.cancel).performClick()

        removeOffline.performScrollTo().performClick()
        compose.runOnIdle { oldConfirm() }
        assertRemovalDidNotStart(fixture)
        assertConfirmation(offlineLabel, onlineLabel)
        dialogAction(R.string.link_remove).performClick()
        awaitMain("Confirmed removal waiting inside the fake save") { fixture.removal.calls.isNotEmpty() }
        assertEquals(listOf("save" to offline.pin), fixture.removal.calls.toList())
        assertTrue(fixture.lan.busy)
        action(offline, R.string.link_retry).assertIsNotEnabled()
        removeOffline.assertIsNotEnabled()
        action(online, R.string.link_refresh).assertIsNotEnabled()
        action(online, R.string.link_remove).assertIsNotEnabled()
        pairingImage().assertIsNotEnabled()
        capture("08")

        val beforeAutomaticRefresh = fixture.onlineSyncs.get()
        val removedSyncs = fixture.offlineSyncs.get()
        fixture.removal.releaseSave.countDown()
        awaitMain("Confirmed removal settled and remaining source refreshed") {
            !fixture.lan.busy && fixture.onlineSyncs.get() > beforeAutomaticRefresh
        }
        assertEquals(listOf("save" to offline.pin, "forget" to offline.pin), fixture.removal.calls.toList())
        assertEquals(listOf(online.pin), fixture.lan.devices.map { it.id })
        compose.onNodeWithText(offlineLabel).assertDoesNotExist()
        val remainingLabel = compose.onNodeWithText("Studio").performScrollTo()
        val refresh = compose.onNodeWithTag("device-refresh").performScrollTo().assertIsDisplayed().assertIsEnabled()
        val beforeManualRefresh = fixture.onlineSyncs.get()
        refresh.performClick()
        awaitMain("The remaining device refresh button requests another sync") {
            fixture.onlineSyncs.get() > beforeManualRefresh
        }
        assertEquals(removedSyncs, fixture.offlineSyncs.get())
        remainingLabel.assertIsDisplayed()
        refresh.assertIsDisplayed()
        capture("09")
    }

    private fun assertRemovalDidNotStart(fixture: Fixture) {
        assertTrue("A stale confirmation must not start removal", !fixture.lan.busy)
        assertTrue("A stale confirmation must not call either removal operation", fixture.removal.calls.isEmpty())
        assertEquals(listOf(online.pin, offline.pin), fixture.lan.devices.map { it.id })
    }

    private fun text(id: Int) = compose.activity.getString(id)

    private fun inCard(peer: LanCredentials) = hasAnyAncestor(
        hasTestTag("device-card") and hasAnyDescendant(hasText(if (peer == online) onlineLabel else offlineLabel))
    )

    private fun action(peer: LanCredentials, id: Int): SemanticsNodeInteraction {
        val tag = when (id) {
            R.string.link_refresh -> "device-refresh"
            R.string.link_retry -> "device-retry"
            R.string.link_remove -> "device-remove"
            else -> error("Unexpected device action")
        }
        return compose.onNode(inCard(peer) and hasTestTag(tag))
    }

    private fun dialogAction(id: Int) =
        compose.onNode(hasAnyAncestor(isDialog()) and hasText(text(id)) and hasClickAction())

    private fun dialogCallback(id: Int) =
        checkNotNull(dialogAction(id).fetchSemanticsNode().config[SemanticsActions.OnClick].action)

    private fun pairingImage() = compose.onNodeWithText(text(R.string.link_image))

    private fun assertConfirmation(target: String, other: String) {
        compose.onNode(isDialog()).assertIsDisplayed()
        val dialog = hasAnyAncestor(isDialog())
        compose.onNode(dialog and hasText(target, substring = true)).assertIsDisplayed()
        compose.onNode(dialog and hasText(other, substring = true)).assertDoesNotExist()
        compose.onNode(dialog and hasText(text(R.string.link_forget), substring = true)).assertExists()
        dialogAction(R.string.link_remove).assertIsEnabled()
        dialogAction(android.R.string.cancel).assertIsEnabled()
    }

    private fun assertLargeDialog() {
        val labels = dialogLabels() + dialogLabel("device-remove-details", R.string.link_forget)
        labels.forEach { label ->
            val layout = label.textLayout()
            assertEquals("Dialog font scale for ${layout.layoutInput.text.text}",
                2f, layout.layoutInput.density.fontScale, 0.001f)
            assertTrue("Dialog label must remain readable: ${layout.layoutInput.text.text}",
                !layout.didOverflowHeight && (0 until layout.lineCount).none { layout.isLineEllipsized(it) })
        }
        val confirm = dialogAction(R.string.link_remove).assertIsDisplayed().assertIsEnabled().getUnclippedBoundsInRoot()
        val cancel = dialogAction(android.R.string.cancel).assertIsDisplayed().assertIsEnabled().getUnclippedBoundsInRoot()
        assertTrue("Dialog buttons must not overlap: confirm=$confirm cancel=$cancel",
            confirm.right <= cancel.left || cancel.right <= confirm.left ||
                confirm.bottom <= cancel.top || cancel.bottom <= confirm.top)
    }

    private fun dialogLabels() = listOf(
        dialogLabel("device-remove-details", R.string.link_remove),
        dialogLabel("device-remove-confirm", R.string.link_remove),
        dialogLabel("device-remove-cancel", android.R.string.cancel),
    )

    private fun dialogLabel(parent: String, id: Int) = compose.onNode(
        hasAnyAncestor(hasTestTag(parent)) and hasText(text(id)), useUnmergedTree = true
    )

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    private fun assertEnglishDialogWordsFit() {
        dialogLabels().forEach { assertWholeWords(it.assertIsDisplayed().textLayout()) }
    }

    private fun assertDialogClosingParagraphReachable() {
        val details = compose.onNodeWithTag("device-remove-details")
        val scrollKey = SemanticsProperties.VerticalScrollAxisRange
        val scroll = details.fetchSemanticsNode().config[scrollKey]
        val remaining = scroll.maxValue() - scroll.value()
        if (remaining > 0f) {
            details.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, remaining) }
        }
        val end = details.fetchSemanticsNode().config[scrollKey]
        assertEquals("Removal details scrolled to the end", end.maxValue(), end.value(), 1f)

        val copy = dialogLabel("device-remove-details", R.string.link_forget).assertIsDisplayed()
        val layout = copy.textLayout()
        val message = layout.layoutInput.text.text
        val paragraphStart = message.lastIndexOf("\n\n") + 2
        assertTrue("Removal explanation must include a closing paragraph", paragraphStart >= 2)
        val firstLine = layout.getLineForOffset(paragraphStart)
        val lastLine = layout.getLineForOffset(message.lastIndex)
        val density = layout.layoutInput.density.density
        val textTop = copy.getUnclippedBoundsInRoot().top
        val paragraphTop = textTop + (layout.getLineTop(firstLine) / density).dp
        val paragraphBottom = textTop + (layout.getLineBottom(lastLine) / density).dp
        val viewport = details.getUnclippedBoundsInRoot()
        assertTrue("The closing paragraph must fit the visible details: $paragraphTop..$paragraphBottom in $viewport",
            paragraphTop >= viewport.top - (1f / density).dp && paragraphBottom <= viewport.bottom + (1f / density).dp)
        assertEquals("The final line must include the end of the warning", message.length,
            layout.getLineEnd(lastLine, visibleEnd = true))
        dialogAction(R.string.link_remove).assertIsDisplayed().assertIsEnabled()
        dialogAction(android.R.string.cancel).assertIsDisplayed().assertIsEnabled()
    }

    private fun assertCardActions(peer: LanCredentials, primaryId: Int) {
        assertActionText(peer, primaryId)
        assertActionText(peer, R.string.link_remove)
        val primary = action(peer, primaryId).getUnclippedBoundsInRoot()
        val remove = action(peer, R.string.link_remove).getUnclippedBoundsInRoot()
        assertTrue("Device buttons must not overlap: primary=$primary remove=$remove",
            primary.right <= remove.left || remove.right <= primary.left ||
                primary.bottom <= remove.top || remove.bottom <= primary.top)
    }

    private fun assertActionText(peer: LanCredentials, id: Int) {
        action(peer, id).performScrollTo().assertIsDisplayed().assertIsEnabled()
        val label = compose.onNode(inCard(peer) and hasText(text(id)), useUnmergedTree = true)
        val layout = label.assertIsDisplayed().textLayout()
        assertEquals(text(id), layout.layoutInput.text.text)
        assertWholeWords(layout)
    }

    private fun assertWholeWords(layout: TextLayoutResult) {
        val source = layout.layoutInput.text.text
        val diagnostics = "text=$source size=${layout.size} lines=${layout.lineCount}"
        assertTrue("Action text must fit: $diagnostics", !layout.didOverflowHeight)
        Regex("\\S+").findAll(source).forEach { word ->
            val line = layout.getLineForOffset(word.range.first)
            val head = layout.getBoundingBox(word.range.first)
            val tail = layout.getBoundingBox(word.range.last)
            assertEquals("Words must stay intact: $diagnostics", line, layout.getLineForOffset(word.range.last))
            assertTrue("Action text must be visible: $diagnostics",
                !layout.isLineEllipsized(line) &&
                    layout.getLineEnd(line, visibleEnd = true) > word.range.last &&
                    head.left >= -1f && tail.right <= layout.size.width + 1f)
        }
    }

    private fun assertLastActionReachable() {
        val scrollKey = SemanticsProperties.VerticalScrollAxisRange
        val scroll = compose.onNode(SemanticsMatcher.keyIsDefined(scrollKey) and
            hasAnyDescendant(hasText(text(R.string.link_image))))
        val initialOffset = scroll.fetchSemanticsNode().config[scrollKey].value()
        val image = pairingImage().performScrollTo().assertIsDisplayed().assertIsEnabled()
        val finalOffset = scroll.fetchSemanticsNode().config[scrollKey].value()
        assertTrue("Devices must scroll to reach the last action: $initialOffset to $finalOffset", finalOffset > initialOffset)
        val button = image.getUnclippedBoundsInRoot()
        val navigation = compose.onNodeWithTag("tab-Devices").getUnclippedBoundsInRoot()
        assertTrue("Pairing action must stay above navigation: button=$button navigation=$navigation",
            button.top >= 0.dp && button.bottom <= navigation.top)
    }

    private fun capture(name: String, dialog: Boolean = false) {
        if (System.getenv("CLAWD_DEVICE_ACTIONS_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-40/r2")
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
            val colors = mutableSetOf<Int>()
            for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) colors += bitmap.getPixel(x, y)
            check(colors.size > 32)
            File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
