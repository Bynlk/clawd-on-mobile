package dev.clawd.companion

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import org.junit.Assert.*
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
class PairingEntrySmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private class Registry : ActivityResultRegistry() {
        val launches = mutableListOf<Pair<Int, String>>()
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
            input: I, options: ActivityOptionsCompat?) {
            launches += requestCode to requireNotNull(input as? String)
        }
    }

    @Test fun recoveryFromTheSessionsGuidanceUsesExplicitActionsAndDiscardsOldCallbacks() {
        withApp(1f) { lan, registry ->
            val guide = hasText(text(R.string.browser_devices)) and hasClickAction()
            compose.onNodeWithTag("session-browser-list").performScrollToNode(guide)
            compose.onNode(guide).performClick()
            compose.onNodeWithTag("tab-Devices").assertIsSelected()
            scanExpired(lan)
            assertRecovery()
            capture("01")
            assertTrue(registry.launches.isEmpty())
            val oldScan = callback(scanTag)
            val oldImage = callback(imageTag)
            action(cancelTag).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            assertStale(registry, 0, oldScan, oldImage)

            invalid(lan)
            assertRecovery()
            assertStale(registry, 0, oldScan, oldImage)
            assertRecovery()
            action(scanTag).performClick()
            val permission = registry.launches.single()
            assertEquals(Manifest.permission.CAMERA, permission.second)
            compose.onNodeWithTag("tab-Sessions").performClick()
            compose.runOnIdle { registry.dispatchResult(permission.first, true) }
            compose.onNodeWithTag("tab-Devices").performClick()
            compose.onNode(isDialog()).assertDoesNotExist()

            invalid(lan)
            val leavingScan = callback(scanTag)
            val leavingImage = callback(imageTag)
            compose.onNodeWithTag("tab-Sessions").performClick()
            assertStale(registry, 1, leavingScan, leavingImage)
            compose.onNodeWithTag("tab-Devices").performClick()
            compose.onNode(isDialog()).assertDoesNotExist()

            invalid(lan)
            action(imageTag).performClick()
            val image = registry.launches.last()
            assertEquals(listOf(Manifest.permission.CAMERA, "image/*"), registry.launches.map { it.second })
            compose.onNodeWithTag("tab-Sessions").performClick()
            compose.runOnIdle { registry.dispatchResult(image.first, Uri.parse("content://fixture.invalid/no-image")) }
            compose.onNodeWithTag("tab-Devices").performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithText(text(R.string.link_invalid)).assertDoesNotExist()
            assertNull(lan.pending)
            assertTrue(lan.devices.isEmpty())
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
    fun chineseRecoveryAtDoubleFontScale() = checkLargeDialog("02")

    @Test @Config(qualifiers = "en-rUS-w320dp-h680dp-port-mdpi")
    fun englishRecoveryAtDoubleFontScale() = checkLargeDialog("03")

    @Test fun permissionResultAfterActivityRecreationStillBelongsToTheSameDevicesPage() {
        val originalRegistry = Registry()
        var lan = mountForRecreation(originalRegistry)
        try {
            compose.onNodeWithTag("tab-Devices").performClick().assertIsSelected()
            scanExpired(lan)
            action(scanTag).performClick()
            val request = originalRegistry.launches.single()
            assertEquals(Manifest.permission.CAMERA, request.second)
            compose.onNodeWithTag("pairing-input-scan").assertIsNotEnabled()
            val savedRegistry = Bundle()
            compose.runOnIdle { originalRegistry.onSaveInstanceState(savedRegistry) }
            compose.activityRule.scenario.recreate()

            val recreatedRegistry = Registry()
            compose.runOnUiThread { recreatedRegistry.onRestoreInstanceState(savedRegistry) }
            lan = mountForRecreation(recreatedRegistry)
            compose.onNodeWithTag("tab-Devices").assertIsSelected()
            compose.onNodeWithTag("pairing-input-scan").assertIsNotEnabled()
            compose.runOnIdle {
                assertTrue(recreatedRegistry.launches.isEmpty())
                assertTrue(recreatedRegistry.dispatchResult(request.first, false))
            }
            compose.onNodeWithText(text(R.string.link_camera)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("pairing-input-scan").assertIsEnabled()
            compose.onNodeWithTag("pairing-input-camera").assertDoesNotExist()
            compose.onNode(isDialog()).assertDoesNotExist()
            assertNull(lan.pending)
        } finally {
            compose.runOnIdle { lan.stop() }
        }
    }

    private fun mountForRecreation(registry: Registry): LanController {
        val host = compose.activity
        val lan = LanController(host.application, host.lifecycleScope,
            loadPeers = { emptyList() }, receiptLedger = ReceiptLedger(TestReceipts()))
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (lan.pairingLoad == PairingLoad.Loading && System.nanoTime() < deadline) {
            main.idle()
            if (lan.pairingLoad == PairingLoad.Loading) Thread.sleep(5)
        }
        assertEquals(PairingLoad.Ready, lan.pairingLoad)
        val prefs = Preferences(host)
        val pets = PetLibrary(host.application, host.lifecycleScope)
        val owner = object : ActivityResultRegistryOwner, LifecycleOwner {
            override val activityResultRegistry = registry
            override val lifecycle get() = host.lifecycle
        }
        compose.activityRule.scenario.onActivity {
            it.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner, LocalPetLibrary provides pets) {
                    MaterialTheme { BranchApp(prefs, lan) }
                }
            }
        }
        return lan
    }

    @Test fun identityMismatchKeepsTheOriginalDeviceAndDoesNotOpenCodeRecovery() {
        val peer = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Synthetic", "c".repeat(64))
        withApp(1f, listOf(peer)) { lan, registry ->
            compose.onNodeWithTag("tab-Devices").performClick().assertIsSelected()
            val main = shadowOf(Looper.getMainLooper())
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
            while (lan.devices.single().status != LanStatus.Untrusted && System.nanoTime() < deadline) {
                main.idle()
                Thread.sleep(5)
            }
            assertEquals(LanStatus.Untrusted, lan.devices.single().status)
            compose.onNodeWithText(text(R.string.link_untrusted)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag(scanTag).assertDoesNotExist()
            compose.onNodeWithTag(imageTag).assertDoesNotExist()
            assertTrue(registry.launches.isEmpty())
            invalid(lan)
            assertRecovery()
            action(cancelTag).performClick()
            assertEquals(peer.pin, lan.devices.single().id)
            assertEquals(peer.device().code, lan.devices.single().code)
        }
    }

    private fun checkLargeDialog(name: String) = withApp(2f) { lan, registry ->
        compose.onNodeWithTag("tab-Devices").performClick().assertIsSelected()
        invalid(lan)
        assertRecovery()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasAnyAncestor(isDialog()) and hasText(text(R.string.pairing_retry_hint)),
            useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(2f, layouts.single().layoutInput.density.fontScale, .001f)
        val staleScan = callback(scanTag)
        val staleImage = callback(imageTag)
        capture(name)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNode(isDialog()).assertDoesNotExist()
        assertStale(registry, 0, staleScan, staleImage)
        assertNull(lan.pending)
    }

    private fun withApp(
        scale: Float,
        peers: List<LanCredentials> = emptyList(),
        check: (LanController, Registry) -> Unit,
    ) {
        val original = RuntimeEnvironment.getFontScale()
        try {
            compose.runOnUiThread { if (original != scale) RuntimeEnvironment.setFontScale(scale) }
            shadowOf(Looper.getMainLooper()).idle()
            val activity = compose.activity
            val lan = LanController(activity.application, activity.lifecycleScope,
                loadPeers = { peers }, receiptLedger = ReceiptLedger(TestReceipts()),
                syncPeer = { it.device(LanStatus.Untrusted) })
            val registry = Registry()
            val owner = object : ActivityResultRegistryOwner, LifecycleOwner {
                override val activityResultRegistry = registry
                override val lifecycle get() = activity.lifecycle
            }
            try {
                val main = shadowOf(Looper.getMainLooper())
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
                while (lan.pairingLoad == PairingLoad.Loading && System.nanoTime() < deadline) {
                    main.idle()
                    if (lan.pairingLoad == PairingLoad.Loading) Thread.sleep(5)
                }
                assertEquals(PairingLoad.Ready, lan.pairingLoad)
                val prefs = Preferences(activity)
                val pets = PetLibrary(activity.application, activity.lifecycleScope)
                compose.setContent {
                    CompositionLocalProvider(
                        LocalActivityResultRegistryOwner provides owner,
                        LocalPetLibrary provides pets,
                        LocalDensity provides Density(LocalDensity.current.density, scale),
                    ) { MaterialTheme { BranchApp(prefs, lan) } }
                }
                compose.runOnIdle { lan.start() }
                check(lan, registry)
            } finally {
                compose.runOnIdle { lan.stop() }
            }
        } finally {
            compose.runOnUiThread { if (original != scale) RuntimeEnvironment.setFontScale(original) }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private val scanTag = "pairing-retry-scan"
    private val imageTag = "pairing-retry-image"
    private val cancelTag = "pairing-retry-close"

    private fun action(tag: String) = compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
    private fun callback(tag: String) = checkNotNull(action(tag).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
    private fun text(id: Int) = compose.activity.getString(id)

    private fun assertRecovery() {
        compose.onNodeWithTag("pairing-retry-dialog").assertIsDisplayed()
        action(scanTag)
        action(imageTag)
        action(cancelTag)
    }

    private fun assertStale(registry: Registry, count: Int, vararg callbacks: () -> Boolean) {
        compose.runOnIdle {
            callbacks.forEach { it() }
            assertEquals(count, registry.launches.size)
        }
    }

    private fun invalid(lan: LanController) = compose.runOnIdle { lan.scan("not-a-qr-fixture") }

    private fun scanExpired(lan: LanController) = compose.runOnIdle {
        val expired = """{"v":1,"name":"Synthetic","host":"192.168.1.2","port":3333,"pin":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","token":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","expires":1}"""
        lan.scan(expired)
        assertEquals("expired", lan.error)
    }

    private fun capture(name: String) {
        if (System.getenv("CLAWD_PAIRING_ENTRY_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-56")
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = compose.runOnIdle {
            val activityView = compose.activity.window.decorView
            val view = WindowInspector.getGlobalWindowViews().last {
                it !== activityView && it.visibility == View.VISIBLE && it.width > 0 && it.height > 0
            }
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
