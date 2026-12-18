package dev.clawd.companion

import android.net.Uri
import android.os.Looper
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class RelayRouteSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    @Test fun reviewNamesTheEncryptedLinkAndSeparateSendingPermission() {
        for ((locale, expected) in listOf(
            "en" to listOf("end-to-end", "history", "sending"),
            "zh" to listOf("端到端", "历史", "发送")
        )) {
            val config = android.content.res.Configuration(compose.activity.resources.configuration)
            config.setLocale(java.util.Locale.forLanguageTag(locale))
            val explanation = compose.activity.createConfigurationContext(config).getString(R.string.device_relay_explanation)
            expected.forEach { assertTrue("Missing $it", explanation.contains(it, ignoreCase = true)) }
        }
    }

    private class Registry(override val lifecycle: Lifecycle) : ActivityResultRegistry(), ActivityResultRegistryOwner, LifecycleOwner {
        override val activityResultRegistry get() = this
        var launched: Int? = null
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
            input: I, options: ActivityOptionsCompat?) {
            assertTrue(input is Array<*> && input.contains("application/json"))
            launched = requestCode
        }
    }

    @Test fun fileResultNeedsFreshConfirmationAndOnlyTheSelectedComputerChangesRoute() {
        val activity = compose.activity
        val a = LanCredentials("192.168.11.2", 3001, "a".repeat(64), "Isolated", "1".repeat(64))
        val b = LanCredentials("192.168.11.2", 3002, "b".repeat(64), "Isolated", "2".repeat(64))
        val directA = AtomicInteger(0)
        val relayRuns = AtomicInteger(0)
        val network = AtomicBoolean(true)
        val historyEnabled = AtomicBoolean(false)
        val decisionEpoch = AtomicReference<String?>(null)
        val writable = AtomicBoolean(true)
        val persisted = AtomicReference(listOf(a, b))
        fun controller() = LanController(activity.application, activity.lifecycleScope, loadPeers = persisted::get,
            receiptLedger = ReceiptLedger(TestReceipts()),
            saveRemembered = { peer, endpoint, _ ->
                if (!writable.get()) throw IOException("simulated write failure")
                persisted.get().rememberRelay(peer, endpoint).also(persisted::set)
            },
            syncPeer = { peer ->
                if (peer.pin == a.pin) directA.incrementAndGet()
                peer.device(LanStatus.Online).copy(allowed = true, sessions = listOf(
                    LanSession("one", "Codex", "Project", "Direct", 100, chat = "read", chatEpoch = "a".repeat(32))))
            },
            syncRelay = { peer, _ ->
                assertEquals(a.pin, peer.pin)
                relayRuns.incrementAndGet()
                if (!network.get()) throw IOException("simulated relay disconnected")
                peer.device(LanStatus.Online).copy(allowed = true, decisionEpoch = decisionEpoch.get(), sessions = listOf(
                    LanSession("one", "Codex", "Project", "Routed", 100,
                        chat = if (historyEnabled.get()) "read" else "write", chatEpoch = "b".repeat(32))))
            })
        val lan = controller()
        val registry = Registry(activity.lifecycle)
        val preferences = Preferences(activity)
        val pets = PetLibrary(activity.application, activity.lifecycleScope)
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry, LocalPetLibrary provides pets) {
                MaterialTheme { BranchApp(preferences, lan) }
            }
        }
        val uri = Uri.parse("content://isolated.relay/file")
        val file = """{"version":1,"host":"relay.example","port":443,"fingerprint":"${"c".repeat(64)}",
            "route":"${"d".repeat(32)}","dialSecret":"${"e".repeat(64)}","desktopPin":"${a.pin}"}"""
        fun openAndRead() {
            compose.onAllNodesWithTag("device-relay-import")[0].performScrollTo().performClick()
            compose.runOnIdle {
                shadowOf(activity.contentResolver).registerInputStream(uri, file.byteInputStream())
                registry.dispatchResult(checkNotNull(registry.launched), uri)
            }
            compose.waitUntil(5000) { compose.onAllNodesWithTag("device-relay-review").fetchSemanticsNodes().isNotEmpty() }
        }
        try {
            compose.runOnIdle { lan.start() }
            awaitSnapshot { lan.devices.size == 2 && lan.devices.all { it.allowed } }
            compose.onNodeWithTag("tab-Devices").performClick()

            compose.onAllNodesWithTag("device-relay-import")[0].performScrollTo().performClick()
            val oldLaunch = checkNotNull(registry.launched)
            compose.onNodeWithTag("tab-Me").performClick()
            compose.runOnIdle { registry.dispatchResult(oldLaunch, uri) }
            compose.onNodeWithTag("tab-Devices").performClick()
            compose.onNodeWithTag("device-relay-review").assertDoesNotExist()
            assertEquals(0, relayRuns.get())

            openAndRead()
            compose.runOnIdle {
                assertEquals(0, relayRuns.get())
                assertTrue(WindowInspector.getGlobalWindowViews().any {
                    val layout = it.layoutParams as? WindowManager.LayoutParams
                    layout != null && layout.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
                })
            }
            compose.onNodeWithText(activity.getString(R.string.device_relay_cancel)).performScrollTo().performClick()
            compose.onNodeWithTag("device-relay-review").assertDoesNotExist()
            openAndRead()
            compose.onNodeWithTag("device-relay-confirm").performScrollTo().performClick()
            awaitSnapshot { lan.devices.firstOrNull()?.sessions?.singleOrNull()?.title == "Routed" }
            assertNull(persisted.get().first().rememberedRelay)
            compose.runOnIdle {
                val (first, second) = lan.devices
                assertTrue(lan.usesRelay(a.pin))
                assertFalse(lan.usesRelay(b.pin))
                assertEquals(null, first.sessions.single().chat)
                assertEquals("Direct", second.sessions.single().title)
                assertNull(lan.questionAccess(a.pin))
                assertNotNull(lan.questionAccess(b.pin))
            }
            decisionEpoch.set("e".repeat(32))
            compose.runOnIdle { lan.refresh() }
            awaitSnapshot { lan.questionAccess(a.pin)?.route?.epoch == decisionEpoch.get() }
            val access = lan.questionAccess(a.pin)
            compose.onAllNodesWithText(activity.getString(R.string.mobile_questions_open)).assertCountEquals(2)
            compose.onAllNodesWithText(activity.getString(R.string.mobile_command_approval_open)).assertCountEquals(2)
            compose.onAllNodesWithText(activity.getString(R.string.mobile_approvals_open)).assertCountEquals(1)
            decisionEpoch.set("f".repeat(32))
            compose.runOnIdle { lan.refresh() }
            awaitSnapshot { lan.questionAccess(a.pin)?.route?.epoch == decisionEpoch.get() }
            assertNotEquals(access, lan.questionAccess(a.pin))
            decisionEpoch.set(null)
            historyEnabled.set(true)
            compose.runOnIdle { lan.refresh() }
            awaitSnapshot { lan.devices.firstOrNull()?.sessions?.singleOrNull()?.chat == "read" }
            assertEquals("b".repeat(32), lan.devices.first().sessions.single().chatEpoch)
            assertNull(lan.questionAccess(a.pin))

            val count = directA.get()
            network.set(false)
            compose.runOnIdle { lan.refresh() }
            awaitSnapshot { lan.devices.firstOrNull()?.status == LanStatus.Offline }
            assertEquals(count, directA.get())
            compose.onNodeWithText(activity.getString(R.string.device_relay_offline)).performScrollTo().assertIsDisplayed()
            compose.onAllNodesWithTag("device-remove")[0].performScrollTo().performClick()
            compose.onNodeWithText(activity.getString(R.string.device_relay_forget)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("device-remove-cancel").performClick()
            assertTrue(lan.usesRelay(a.pin))
            compose.onNodeWithTag("device-relay-stop").performScrollTo().performClick()
            awaitSnapshot { lan.devices.firstOrNull()?.sessions?.singleOrNull()?.title == "Direct" }
            assertFalse(lan.usesRelay(a.pin))
            assertTrue(directA.get() > count)

            network.set(true)
            openAndRead()
            compose.onNodeWithTag("device-relay-remember").performScrollTo().assertIsOff().performClick().assertIsOn()
            compose.onNodeWithTag("device-relay-confirm").performScrollTo().performClick()
            awaitSnapshot { persisted.get().first().rememberedRelay != null &&
                lan.devices.firstOrNull()?.sessions?.singleOrNull()?.title == "Routed" }
            assertNull(persisted.get().last().rememberedRelay)
            writable.set(false)
            compose.onNodeWithTag("device-relay-stop").performScrollTo().performClick()
            awaitSnapshot { lan.error == "storage" && !lan.busy }
            assertTrue(lan.usesRelay(a.pin))
            assertNotNull(persisted.get().first().rememberedRelay)
            compose.runOnIdle { lan.clearError(); lan.stop() }

            val restored = controller()
            try {
                compose.runOnIdle { restored.start() }
                awaitSnapshot { restored.devices.firstOrNull()?.sessions?.singleOrNull()?.title == "Routed" }
                assertTrue(restored.usesRelay(a.pin))
                assertFalse(restored.usesRelay(b.pin))
                writable.set(true)
                compose.runOnIdle { assertTrue(restored.disableRelay(a.pin, checkNotNull(restored.relayTarget(a.pin)))) }
                awaitSnapshot { restored.devices.firstOrNull()?.sessions?.singleOrNull()?.title == "Direct" }
                assertFalse(restored.usesRelay(a.pin))
                assertNull(persisted.get().first().rememberedRelay)
            } finally {
                compose.runOnIdle { restored.stop() }
            }
        } finally {
            compose.runOnIdle { lan.stop() }
        }
    }

    private fun awaitSnapshot(ready: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!ready() && System.nanoTime() < deadline) {
            main.idle()
            if (!ready()) Thread.sleep(5)
        }
        assertTrue("Synthetic devices should settle", ready())
    }
}
