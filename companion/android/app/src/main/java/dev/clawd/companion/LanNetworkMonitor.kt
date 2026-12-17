package dev.clawd.companion

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper

// API 23 starts with these requirements plus NOT_VPN, which the listener removes.
internal fun isApi23LanNetworkEligible(capabilities: NetworkCapabilities?): Boolean =
    capabilities != null &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)

/** start/stop and all state transitions run on the main thread. */
internal class LanNetworkMonitor(context: Context, private val onAvailable: () -> Unit) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var listener: Listener? = null

    fun start() {
        if (listener != null) return
        try {
            val manager = app.getSystemService(ConnectivityManager::class.java) ?: return
            // The foreground refresh already covers networks present at registration.
            val initial = if (Build.VERSION.SDK_INT >= 24) {
                listOfNotNull(manager.activeNetwork)
            } else {
                @Suppress("DEPRECATION")
                manager.allNetworks.filter { network ->
                    isApi23LanNetworkEligible(manager.getNetworkCapabilities(network))
                }
            }
            val current = Listener(manager, initial)
            listener = current
            if (Build.VERSION.SDK_INT >= 24) {
                manager.registerDefaultNetworkCallback(current)
            } else {
                val request = NetworkRequest.Builder()
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                manager.registerNetworkCallback(request, current)
            }
        } catch (_: RuntimeException) {
            // Registration is optional. The controller continues scheduled polling.
            stop()
        }
    }

    fun stop() {
        val previous = listener ?: return
        listener = null
        main.removeCallbacks(previous.wake)
        try {
            previous.manager.unregisterNetworkCallback(previous)
        } catch (_: RuntimeException) {
            // Already invalidated, including events queued before unregister.
        }
    }

    private inner class Listener(
        val manager: ConnectivityManager,
        initial: List<Network>,
    ) : ConnectivityManager.NetworkCallback() {
        private val available = initial.toMutableSet()
        val wake = Runnable {
            if (listener === this && available.isNotEmpty()) this@LanNetworkMonitor.onAvailable()
        }

        override fun onAvailable(network: Network) {
            main.post {
                if (listener !== this || network in available) return@post
                // A new default may be announced before the previous default is lost.
                if (Build.VERSION.SDK_INT >= 24) available.clear()
                available.add(network)
                main.removeCallbacks(wake)
                main.postDelayed(wake, 350L)
            }
        }

        override fun onLost(network: Network) {
            main.post {
                if (listener !== this) return@post
                available.remove(network)
                if (available.isEmpty()) main.removeCallbacks(wake)
            }
        }
    }
}
