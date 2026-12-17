package dev.clawd.companion

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val PET_NOTIFICATION_CHANNEL = "floating_pet"
private const val NOTIFICATION_ID = 921
private const val STOP = "dev.clawd.companion.STOP_PET"
private val visible = MutableStateFlow(false)

internal object SystemPet {
    val running: StateFlow<Boolean> = visible

    fun start(context: Context) {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return
        try {
            val intent = Intent(app, PetOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
        } catch (_: RuntimeException) {
            Toast.makeText(app, R.string.overlay_failure, Toast.LENGTH_LONG).show()
        }
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, PetOverlayService::class.java))
    }
}

class PetOverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("pets", MODE_PRIVATE) }
    private val ops by lazy { getSystemService(APP_OPS_SERVICE) as AppOpsManager }
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "selected" || key == "size" || key == null) loadPet()
    }
    private val permission = AppOpsManager.OnOpChangedListener { _, _ -> main.post { checkAccess() } }
    private var load: Job? = null
    private val playback = Mutex()
    private val subscription = Mutex()
    private var feed: Job? = null
    private var screenOn = true
    private var state = "idle"
    private val power by lazy { getSystemService(POWER_SERVICE) as PowerManager }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    stopFeed()
                    load?.cancel()
                    // Do not expose the pre-sleep status on the first frame after wake.
                    window?.close()
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    loadPet()
                }
            }
        }
    }
    private var window: PetOverlayWindow? = null
    private var legacy = Build.VERSION.SDK_INT < 33
    private var closing = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP || closing || !Settings.canDrawOverlays(this)) {
            shutdown()
            return START_NOT_STICKY
        }
        if (window != null) return START_NOT_STICKY
        try {
            val note = notification()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, note)
            }
            window = PetOverlayWindow(this, useTiles = {
                legacy = true
                loadPet()
            }) { shutdown(failed = true) }
            prefs.registerOnSharedPreferenceChangeListener(changes)
            registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_ON).apply {
                addAction(Intent.ACTION_SCREEN_OFF)
            })
            runCatching { ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, packageName, permission) }
            scope.launch {
                // Some OEMs omit the app-op callback.
                while (true) {
                    delay(if (power.isInteractive) 1500L else 10000L)
                    checkAccess()
                }
            }
            loadPet()
        } catch (_: RuntimeException) {
            shutdown(failed = true)
        }
        return START_NOT_STICKY
    }

    private fun checkAccess(): Boolean {
        if (closing) return false
        if (Settings.canDrawOverlays(this)) return true
        shutdown()
        return false
    }

    private fun stopFeed() {
        feed?.cancel()
        feed = null
        state = "idle"
    }

    private fun syncFeed(active: Boolean) {
        if (!active) {
            stopFeed()
            return
        }
        if (feed?.isActive == true) return
        // Cancellation can outlive a blocking LAN read. Hold the lock through teardown,
        // and never dispatch a callback outside the owning subscription.
        feed = scope.launch(start = CoroutineStart.LAZY) {
            subscription.withLock {
                try {
                    PetStateFeed(this@PetOverlayService).collect { value ->
                        if (isActive && !closing && screenOn && power.isInteractive) changeState(value)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (isActive) changeState("idle")
                }
            }
        }
        feed?.start()
    }

    private fun changeState(value: String) {
        val next = petState(value)
        if (state == next || closing) return
        state = next
        if (petTheme(prefs.getString("selected", "Clawd")) != null) loadPet()
    }

    private fun loadPet() {
        if (!checkAccess()) return
        load?.cancel()
        val awake = screenOn && power.isInteractive
        syncFeed(awake && petTheme(prefs.getString("selected", "Clawd")) != null)
        if (!awake) return
        load = scope.launch {
            try {
                // Switching rapidly must not decode many different sheets at the same time.
                playback.withLock {
                    val name = prefs.getString("selected", "Clawd")
                    val dp = prefs.getInt("size", 56).coerceIn(32, 128)
                    val available = window?.canvasLimit() ?: return@withLock
                    playPet(this@PetOverlayService, name, state, dp, legacy, available) { frame ->
                        if (!closing && screenOn && power.isInteractive) window?.show(frame)
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                shutdown(failed = true)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        window?.configurationChanged()
        if (window != null) loadPet()
    }

    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel(PET_NOTIFICATION_CHANNEL, getString(R.string.overlay_channel), NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(this, PET_NOTIFICATION_CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            immutable)
        val close = PendingIntent.getService(this, 1, Intent(this, PetOverlayService::class.java).setAction(STOP), immutable)
        return builder.setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.overlay_notification))
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null, getString(R.string.overlay_stop), close).build())
            .build()
    }

    private fun shutdown(failed: Boolean = false) {
        if (closing) return
        closing = true
        release()
        if (failed) Toast.makeText(this, R.string.overlay_failure, Toast.LENGTH_LONG).show()
        stopSelf()
    }

    private fun release() {
        visible.value = false
        stopFeed()
        scope.cancel()
        prefs.unregisterOnSharedPreferenceChangeListener(changes)
        runCatching { unregisterReceiver(screen) }
        runCatching { ops.stopWatchingMode(permission) }
        main.removeCallbacksAndMessages(null)
        window?.close()
        window = null
        @Suppress("DEPRECATION")
        stopForeground(true)
    }

    override fun onDestroy() {
        if (!closing) {
            closing = true
            release()
        }
        super.onDestroy()
    }

    internal fun onPetVisible() {
        if (!closing) visible.value = true
    }
}
