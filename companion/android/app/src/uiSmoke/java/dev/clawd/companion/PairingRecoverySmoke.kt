package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.lifecycleScope
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class PairingRecoverySmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val peer = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Studio", "b".repeat(64))
    private val retryTag = "pairing-load-retry"

    private fun controller(read: () -> List<LanCredentials>) =
        LanController(compose.activity.application, compose.activity.lifecycleScope, loadPeers = read)

    private fun show(lan: LanController) {
        compose.setContent { MaterialTheme { DevicesPage(lan) {} } }
    }

    private fun awaitTag(tag: String) = compose.waitUntil(6000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitText(text: String) = compose.waitUntil(6000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun assertNoPairingActions() {
        compose.onNodeWithText("扫码配对").assertDoesNotExist()
        compose.onNodeWithText("选择二维码图片").assertDoesNotExist()
        compose.onNodeWithText("移除电脑").assertDoesNotExist()
    }

    @Test fun failedReadBlocksDeviceActionsAndRapidRetryLoadsOnce() {
        val first = CountDownLatch(1)
        val retry = CountDownLatch(1)
        val reads = AtomicInteger()
        val lan = controller {
            when (reads.incrementAndGet()) {
                1 -> {
                    check(first.await(15, TimeUnit.SECONDS))
                    throw IOException("synthetic storage failure")
                }
                2 -> {
                    check(retry.await(15, TimeUnit.SECONDS))
                    emptyList()
                }
                else -> error("duplicate read")
            }
        }
        try {
            show(lan)
            compose.runOnIdle { lan.start() }
            awaitTag("pairing-load-status")
            assertNoPairingActions()
            capture("01")
            first.countDown()
            awaitTag(retryTag)
            assertNoPairingActions()
            capture("02")
            val click = checkNotNull(compose.onNodeWithTag(retryTag).fetchSemanticsNode()
                .config[SemanticsActions.OnClick].action)
            compose.runOnIdle { click(); click(); click() }
            compose.waitUntil(6000) { reads.get() == 2 }
            compose.onNodeWithTag(retryTag).assertDoesNotExist()
            assertNoPairingActions()
            compose.runOnIdle {
                lan.scan("""{"name":"Studio","v":1,"pin":"${peer.pin}","token":"${"c".repeat(64)}","host":"192.168.1.2","port":3333,"expires":${System.currentTimeMillis() + 60_000}}""")
                lan.forget(peer.pin)
                check(lan.pending == null && lan.devices.isEmpty())
                lan.stop()
            }
            capture("03")
            retry.countDown()
            awaitText("扫码配对")
            compose.onNodeWithTag("pairing-load-card").assertDoesNotExist()
            assertEquals(2, reads.get())
            capture("04")
        } finally {
            first.countDown()
            retry.countDown()
            compose.runOnIdle { lan.stop() }
        }
    }

    @Test fun freshControllerRecoversSavedPairingWhileStoppedWithoutRestoringSessions() {
        val release = CountDownLatch(1)
        val reads = AtomicInteger()
        val original = controller { listOf(peer) }
        val visibleController = mutableStateOf(original)
        compose.setContent { MaterialTheme { DevicesPage(visibleController.value) {} } }
        awaitText("Studio")
        compose.runOnIdle { original.stop() }
        val rebuilt = controller {
            when (reads.incrementAndGet()) {
                1 -> throw IOException("synthetic storage failure after recreation")
                2 -> {
                    check(release.await(15, TimeUnit.SECONDS))
                    listOf(peer)
                }
                else -> error("unexpected read")
            }
        }
        try {
            compose.runOnIdle { visibleController.value = rebuilt }
            awaitTag(retryTag)
            compose.onNodeWithText("Studio").assertDoesNotExist()
            compose.onNodeWithTag(retryTag).performClick()
            assertNoPairingActions()
            release.countDown()
            awaitText("Studio")
            compose.runOnIdle {
                assertEquals(PairingLoad.Ready, rebuilt.pairingLoad)
                assertEquals(listOf(peer.pin), rebuilt.devices.map { it.id })
                check(visibleSessions(rebuilt.devices).isEmpty() && rebuilt.pending == null)
            }
            assertEquals(2, reads.get())
            capture("05")
        } finally {
            release.countDown()
            compose.runOnIdle { rebuilt.stop() }
        }
    }

    @Test fun foregroundRetryCanFailAgainAndOnlyANewForegroundEntryRetries() {
        val releaseSecond = CountDownLatch(1)
        val reads = AtomicInteger()
        val lan = controller {
            when (reads.incrementAndGet()) {
                1 -> throw IOException("synthetic initial read failure")
                2 -> {
                    check(releaseSecond.await(15, TimeUnit.SECONDS))
                    throw IOException("synthetic persistent read failure")
                }
                3 -> emptyList()
                else -> error("unexpected read")
            }
        }
        try {
            show(lan)
            awaitTag(retryTag)
            assertEquals(1, reads.get())
            compose.runOnIdle { lan.start() }
            compose.waitUntil(6000) { reads.get() == 2 }
            assertEquals(PairingLoad.Loading, lan.pairingLoad)
            assertNoPairingActions()
            capture("06")
            releaseSecond.countDown()
            awaitTag(retryTag)
            assertNoPairingActions()
            compose.runOnIdle {
                repeat(3) { lan.start() }
                assertEquals(PairingLoad.Failed, lan.pairingLoad)
            }
            assertEquals(2, reads.get())
            capture("07")
            compose.runOnIdle {
                lan.stop()
                lan.start()
            }
            awaitText("扫码配对")
            compose.onNodeWithTag("pairing-load-card").assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(PairingLoad.Ready, lan.pairingLoad)
                check(lan.devices.isEmpty() && lan.pending == null)
            }
            assertEquals(3, reads.get())
            capture("08")
        } finally {
            releaseSecond.countDown()
            compose.runOnIdle { lan.stop() }
        }
    }

    @Test fun defaultSessionTabDoesNotShowUnpairedBeforeStorageIsReady() {
        val first = CountDownLatch(1)
        val second = CountDownLatch(1)
        val reads = AtomicInteger()
        val lan = controller {
            when (reads.incrementAndGet()) {
                1 -> {
                    check(first.await(15, TimeUnit.SECONDS))
                    throw IOException("synthetic initial read failure")
                }
                2 -> {
                    check(second.await(15, TimeUnit.SECONDS))
                    emptyList()
                }
                else -> error("unexpected read")
            }
        }
        val prefs = Preferences(compose.activity).apply { chooseMode(BrowseMode.Projects) }
        val unpaired = compose.activity.getString(R.string.browser_unpaired)
        try {
            compose.setContent { MaterialTheme { BranchApp(prefs, lan) } }
            compose.onNodeWithTag("tab-Sessions").assertIsSelected()
            compose.onNodeWithTag("pairing-load-status").assertIsDisplayed()
            compose.onNodeWithText(unpaired).assertDoesNotExist()
            assertNoPairingActions()
            capture("09")
            first.countDown()
            awaitTag(retryTag)
            compose.onNodeWithText(unpaired).assertDoesNotExist()
            capture("10")
            compose.onNodeWithTag("tab-Devices").performClick()
            compose.onNodeWithTag("tab-Devices").assertIsSelected()
            compose.onNodeWithTag(retryTag).performClick()
            compose.onNodeWithTag("pairing-load-status").assertIsDisplayed()
            assertNoPairingActions()
            capture("11")
            second.countDown()
            awaitText("扫码配对")
            compose.onNodeWithTag("tab-Sessions").performClick()
            compose.onNodeWithText(unpaired).assertIsDisplayed()
            assertEquals(2, reads.get())
            capture("12")
        } finally {
            first.countDown()
            second.countDown()
            compose.runOnIdle { lan.stop() }
            compose.activity.getSharedPreferences("appearance", 0).edit().clear().commit()
        }
    }

    private fun capture(name: String) {
        if (System.getenv("CLAWD_PAIRING_RECOVERY_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-34")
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
