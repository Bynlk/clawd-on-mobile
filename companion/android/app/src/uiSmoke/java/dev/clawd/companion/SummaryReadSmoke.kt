package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.text.format.DateFormat
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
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
import java.util.Date
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
class SummaryReadSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val a = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Studio", "c".repeat(64))
    private val b = LanCredentials("192.168.1.2", 3334, "b".repeat(64), "Studio", "d".repeat(64))
    private val nameA = "#1 · Studio · 192.168.1.2"
    private val nameB = "#2 · Studio · 192.168.1.2"
    private val readTimeTag = "summary-read-time"

    private enum class Reply {
        Offline, Granted, Denied;

        val status get() = if (this == Offline) LanStatus.Offline else LanStatus.Online

        fun matches(device: LanDevice, time: Long?) =
            device.status == status && device.allowed == (this == Granted) &&
                device.transportLost == (this == Offline) && device.summaryReadAtMillis == time
    }

    private data class Round(val number: Int, val a: Reply, val b: Reply) {
        val time get() = 1797523200000L + TimeUnit.MINUTES.toMillis(number.toLong() * 10)
    }

    @Test fun readingTimeFollowsAcceptedDeviceSummaryOnly() {
        val initial = Round(1, Reply.Offline, Reply.Denied)
        val round = AtomicReference(initial)
        val latestFirstSync = AtomicInteger()
        val latestSecondSync = AtomicInteger()
        val stableCodes = listOf(a.device().code, b.device().code)
        val activity = compose.activity
        val lan = LanController(
            activity.application, activity.lifecycleScope,
            loadPeers = { listOf(a, b) },
            receiptLedger = ReceiptLedger(TestReceipts()),
            summaryClock = { round.get().time },
            removal = object : DeviceRemoval {
                override fun saveWithout(id: String) { require(id == b.pin) }
                override fun forget(id: String) { require(id == b.pin) }
            },
            syncPeer = { peer ->
                val current = round.get()
                val (reply, latestSync) = when (peer.pin) {
                    a.pin -> current.a to latestFirstSync
                    b.pin -> current.b to latestSecondSync
                    else -> error("Unexpected synthetic device")
                }
                peer.device(reply.status).copy(
                    allowed = reply == Reply.Granted,
                    transportLost = reply == Reply.Offline,
                ).also { latestSync.set(current.number) }
            },
        )
        fun await(current: Round, first: Long?, second: Long?) {
            awaitMain("round ${current.number}") {
                val devices = lan.devices
                latestFirstSync.get() == current.number && latestSecondSync.get() == current.number &&
                    devices.size == 2 && current.a.matches(devices[0], first) &&
                    current.b.matches(devices[1], second)
            }
            compose.runOnIdle {
                assertEquals(listOf(a.pin, b.pin), lan.devices.map { it.id })
                assertEquals(stableCodes, lan.devices.map { it.code })
                assertEquals(listOf(first, second), lan.devices.map { it.summaryReadAtMillis })
                assertTrue(lan.devices.all { it.sessions.isEmpty() })
            }
        }
        fun advance(next: Round, first: Long?, second: Long?) {
            round.set(next)
            compose.runOnIdle { lan.refresh() }
            await(next, first, second)
        }

        try {
            awaitMain("pairings loaded") { lan.pairingLoad != PairingLoad.Loading }
            assertEquals(PairingLoad.Ready, lan.pairingLoad)
            val prefs = Preferences(activity)
            val pets = PetLibrary(activity.application, activity.lifecycleScope)
            println("summary-read: initial pairings ready, mounting BranchApp")
            compose.setContent {
                CompositionLocalProvider(
                    LocalPetLibrary provides pets,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                ) {
                    MaterialTheme { BranchApp(prefs, lan) }
                }
            }
            println("summary-read: BranchApp mounted, starting synthetic polling")
            compose.runOnIdle { lan.start() }
            await(initial, null, null)
            compose.onNodeWithTag("tab-Devices").performClick().assertIsSelected()
            assertNoLabel(nameA)
            assertNoLabel(nameB)
            capture("01")

            val first = Round(2, Reply.Granted, Reply.Denied)
            advance(first, first.time, null)
            captureHeader("02-header", nameA, stableCodes[0])
            assertLabel(nameA, first.time)
            assertNoLabel(nameB)
            capture("02")

            val second = Round(3, Reply.Offline, Reply.Granted)
            advance(second, first.time, second.time)
            captureHeader("03a-header", nameA, stableCodes[0])
            assertLabel(nameA, first.time)
            capture("03a")
            captureHeader("03-header", nameB, stableCodes[1])
            assertLabel(nameB, second.time)
            capture("03")

            val recovered = Round(4, Reply.Granted, Reply.Offline)
            advance(recovered, recovered.time, second.time)
            captureHeader("04a-header", nameA, stableCodes[0])
            assertLabel(nameA, recovered.time)
            capture("04a")
            captureHeader("04-header", nameB, stableCodes[1])
            assertLabel(nameB, second.time)
            capture("04")

            val withdrawn = Round(5, Reply.Denied, Reply.Offline)
            advance(withdrawn, null, second.time)
            assertNoLabel(nameA)
            assertLabel(nameB, second.time)
            capture("05")

            compose.runOnIdle { lan.stop() }
            compose.runOnIdle { assertTrue(lan.devices.all { it.summaryReadAtMillis == null }) }
            assertNoLabel(nameA)
            assertNoLabel(nameB)
            capture("06")

            val resumed = Round(6, Reply.Granted, Reply.Granted)
            round.set(resumed)
            compose.runOnIdle { lan.start() }
            await(resumed, resumed.time, resumed.time)
            val beforeRemoval = Round(7, Reply.Offline, Reply.Granted)
            advance(beforeRemoval, resumed.time, beforeRemoval.time)
            assertLabel(nameB, beforeRemoval.time)
            captureHeader("07-header", nameA, stableCodes[0])
            assertLabel(nameA, resumed.time)
            capture("07")
            compose.onNode(hasTestTag("device-remove") and onCard(nameB))
                .performScrollTo().performClick()
            val afterRemoval = Round(8, Reply.Offline, Reply.Granted)
            round.set(afterRemoval)
            compose.onNodeWithTag("device-remove-confirm").performClick()
            awaitMain("selected device removed and remaining device synced again") {
                !lan.busy && latestFirstSync.get() == afterRemoval.number &&
                    lan.devices.singleOrNull()?.let { it.id == a.pin && afterRemoval.a.matches(it, resumed.time) } == true
            }
            compose.runOnIdle {
                val remaining = lan.devices.single()
                assertEquals(LanStatus.Offline, remaining.status)
                assertEquals(stableCodes.first(), remaining.code)
                assertEquals(resumed.time, remaining.summaryReadAtMillis)
            }
            compose.onNodeWithText(nameB).assertDoesNotExist()
            compose.onAllNodesWithTag(readTimeTag, useUnmergedTree = true).assertCountEquals(1)
            captureHeader("08-header", "Studio", stableCodes[0])
            assertLabel("Studio", resumed.time)
            capture("08")
        } finally {
            compose.runOnIdle { lan.stop() }
        }
    }

    private fun awaitMain(stage: String, complete: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (!complete() && System.nanoTime() < deadline) {
            main.idle()
            if (!complete()) Thread.sleep(5)
        }
        assertTrue(stage, complete())
    }

    private fun onCard(device: String) = hasAnyAncestor(hasTestTag("device-card") and hasAnyDescendant(hasText(device)))

    private fun label(device: String) = compose.onNode(
        hasTestTag(readTimeTag) and onCard(device),
        useUnmergedTree = true,
    )

    private fun assertNoLabel(device: String) {
        compose.onNodeWithText(device).assertExists()
        label(device).assertDoesNotExist()
    }

    private fun assertLabel(device: String, millis: Long) {
        val label = label(device).performScrollTo().assertIsDisplayed()
        val navigation = compose.onNodeWithTag("tab-Devices").getUnclippedBoundsInRoot()
        assertTrue("Summary read time must stay above navigation",
            label.getUnclippedBoundsInRoot().bottom <= navigation.top)
        val context = compose.activity
        val date = Date(millis)
        val expected = context.getString(
            R.string.summary_read_time,
            DateFormat.getDateFormat(context).format(date),
            DateFormat.getTimeFormat(context).format(date),
        )
        assertEquals(expected, label.fetchSemanticsNode().config[SemanticsProperties.Text].single().text)
    }

    private fun captureHeader(name: String, device: String, code: String) {
        val title = compose.onNodeWithText(device).performScrollTo()
        val codeLabel = compose.activity.getString(R.string.link_code, code)
        compose.onNode(hasText(codeLabel) and onCard(device)).performScrollTo().assertIsDisplayed()
        title.assertIsDisplayed()
        capture(name)
    }

    private fun capture(name: String) {
        if (System.getenv("CLAWD_SUMMARY_READ_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-41/r2")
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
