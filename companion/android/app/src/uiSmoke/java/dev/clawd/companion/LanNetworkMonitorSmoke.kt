package dev.clawd.companion

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.*
import android.net.NetworkInfo
import android.os.Build
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [23, 34])
class LanNetworkMonitorSmoke {
    @Test fun suppressesInitialAndDuplicateCallbacksAndCoalescesNetworkChanges() {
        val fixture = Fixture()
        try {
            val callback = fixture.start()
            fixture.monitor.start()
            assertEquals(setOf(callback), fixture.shadow.networkCallbacks)
            assertTrue("An existing synthetic network is needed for the initial callback check",
                fixture.initial.isNotEmpty())
            fixture.initial.forEach { fixture.available(callback, it, "initial-available") }
            fixture.advance(350)
            assertEquals(listOf<Long>(), fixture.wakes)

            val a = ShadowNetwork.newInstance(1001)
            val b = ShadowNetwork.newInstance(1002)
            fixture.available(callback, a, "a-available")
            fixture.advance(100)
            fixture.available(callback, a, "a-duplicate")
            fixture.available(callback, b, "b-available")
            fixture.lost(callback, a, "a-lost")
            fixture.advance(349)
            assertEquals(listOf<Long>(), fixture.wakes)
            fixture.advance(1)
            assertEquals(listOf(800L), fixture.wakes)
            fixture.available(callback, b, "b-duplicate")
            fixture.advance(350)
            assertEquals(listOf(800L), fixture.wakes)
            fixture.export("01")
        } finally {
            fixture.monitor.stop()
        }
    }

    @Test fun stopCancelsQueuedWakeAndIgnoresOldCallbacksAfterRestart() {
        val fixture = Fixture()
        try {
            val first = fixture.start()
            fixture.available(first, ShadowNetwork.newInstance(1001), "a-available")
            fixture.advance(135)
            fixture.monitor.stop()
            fixture.record("stop")
            fixture.monitor.stop()
            assertEquals(emptySet<ConnectivityManager.NetworkCallback>(), fixture.shadow.networkCallbacks)
            fixture.available(first, ShadowNetwork.newInstance(1002), "old-callback-background")
            fixture.advance(500)
            assertEquals(listOf<Long>(), fixture.wakes)

            val second = fixture.start()
            assertNotSame(first, second)
            fixture.available(first, ShadowNetwork.newInstance(1003), "old-callback-after-restart")
            fixture.advance(350)
            assertEquals(listOf<Long>(), fixture.wakes)
            fixture.available(second, ShadowNetwork.newInstance(1004), "new-callback-available")
            fixture.advance(349)
            assertEquals(listOf<Long>(), fixture.wakes)
            fixture.advance(1)
            assertEquals(listOf(1335L), fixture.wakes)
            fixture.monitor.stop()
            fixture.record("stop")
            assertEquals(emptySet<ConnectivityManager.NetworkCallback>(), fixture.shadow.networkCallbacks)
            fixture.export("02")
        } finally {
            fixture.monitor.stop()
        }
    }

    @Test
    @Config(sdk = [23])
    fun localAndVpnNetworksDoNotNeedInternetOrValidationToBeEligible() {
        val fixture = Fixture()
        try {
            val local = localCapabilities()
            assertFalse(local.hasCapability(NET_CAPABILITY_INTERNET))
            assertFalse(local.hasCapability(NET_CAPABILITY_VALIDATED))
            assertTrue(isApi23LanNetworkEligible(local))
            val vpn = localCapabilities().also {
                Shadow.extract<ShadowNetworkCapabilities>(it).addTransportType(TRANSPORT_VPN)
            }
            assertTrue(isApi23LanNetworkEligible(vpn))
            val restricted = localCapabilities().also {
                Shadow.extract<ShadowNetworkCapabilities>(it).removeCapability(NET_CAPABILITY_NOT_RESTRICTED)
            }
            val untrusted = localCapabilities().also {
                Shadow.extract<ShadowNetworkCapabilities>(it).removeCapability(NET_CAPABILITY_TRUSTED)
            }
            assertFalse(isApi23LanNetworkEligible(restricted))
            assertFalse(isApi23LanNetworkEligible(untrusted))
            assertFalse(isApi23LanNetworkEligible(null))
            fixture.record("eligible-local-and-vpn-without-internet")
            fixture.record("restricted-untrusted-and-unknown-excluded")

            assertTrue(fixture.initial.isNotEmpty())
            fixture.shadow.setNetworkCapabilities(fixture.initial.first(), vpn)
            val becomingEligible = ShadowNetwork.newInstance(1005)
            fixture.seedNetwork(becomingEligible, restricted)
            fixture.record("existing-c-restricted-at-start")
            val callback = fixture.start()
            fixture.initial.forEach { fixture.available(callback, it, "initial-eligible-duplicate") }
            fixture.advance(350)
            assertEquals(listOf<Long>(), fixture.wakes)
            fixture.shadow.setNetworkCapabilities(becomingEligible, local)
            fixture.record("existing-c-now-eligible")
            fixture.available(callback, becomingEligible, "c-first-eligible-callback")
            fixture.advance(349)
            assertEquals(listOf<Long>(), fixture.wakes)
            fixture.advance(1)
            assertEquals(listOf(700L), fixture.wakes)
            fixture.available(callback, becomingEligible, "c-eligible-duplicate")
            fixture.advance(350)
            assertEquals(listOf(700L), fixture.wakes)
            fixture.export("03")
        } finally {
            fixture.monitor.stop()
        }
    }

    private class Fixture {
        private val app = RuntimeEnvironment.getApplication()
        private val manager = requireNotNull(app.getSystemService(ConnectivityManager::class.java))
        val shadow = shadowOf(manager)
        private val looper = shadowOf(Looper.getMainLooper())
        @Suppress("DEPRECATION")
        val initial = if (Build.VERSION.SDK_INT >= 24) listOfNotNull(manager.activeNetwork)
            else manager.allNetworks.toList()
        init {
            if (Build.VERSION.SDK_INT == 23) {
                initial.forEach { shadow.setNetworkCapabilities(it, localCapabilities()) }
            }
        }
        private var elapsed = 0L
        private val events = mutableListOf<String>()
        val wakes = mutableListOf<Long>()
        val monitor = LanNetworkMonitor(app) {
            wakes += elapsed
            record("wake")
        }

        @Suppress("DEPRECATION")
        fun seedNetwork(network: Network, capabilities: NetworkCapabilities) {
            val info = ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, true
            )
            shadow.addNetwork(network, info)
            shadow.setNetworkCapabilities(network, capabilities)
        }

        fun start(): ConnectivityManager.NetworkCallback {
            monitor.start()
            record("start")
            return shadow.networkCallbacks.single()
        }

        fun available(callback: ConnectivityManager.NetworkCallback, network: Network, event: String) {
            record(event)
            callback.onAvailable(network)
            looper.idle()
        }

        fun lost(callback: ConnectivityManager.NetworkCallback, network: Network, event: String) {
            record(event)
            callback.onLost(network)
            looper.idle()
        }

        fun advance(millis: Long) {
            elapsed += millis
            looper.idleFor(millis, TimeUnit.MILLISECONDS)
            record("clock")
        }

        fun record(event: String) {
            events += "$elapsed	$event	${shadow.networkCallbacks.size}	${wakes.size}"
        }

        fun export(group: String) {
            println("lan-network-$group-api${Build.VERSION.SDK_INT}")
            println("virtual_ms | event | registered_callbacks | wake_count")
            events.forEach { println(it) }
            if (System.getenv("CLAWD_LAN_NETWORK_TRACE") != "1") return
            val companion = generateSequence(File("").absoluteFile) { it.parentFile }
                .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
            val directory = File(companion, ".work/mumu-33")
            check(directory.mkdirs() || directory.isDirectory)
            File(directory, "$group-api${Build.VERSION.SDK_INT}.tsv").writeText(
                "virtual_ms	event	registered_callbacks	wake_count\n" + events.joinToString("\n", postfix = "\n")
            )
        }
    }

    private companion object {
        fun localCapabilities(): NetworkCapabilities = ShadowNetworkCapabilities.newInstance().also {
            Shadow.extract<ShadowNetworkCapabilities>(it).apply {
                addCapability(NET_CAPABILITY_NOT_RESTRICTED)
                addCapability(NET_CAPABILITY_TRUSTED)
                removeCapability(NET_CAPABILITY_NOT_VPN)
                removeCapability(NET_CAPABILITY_INTERNET)
                removeCapability(NET_CAPABILITY_VALIDATED)
            }
        }
    }
}
