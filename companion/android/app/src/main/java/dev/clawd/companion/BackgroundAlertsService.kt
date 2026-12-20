package dev.clawd.companion

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal const val BACKGROUND_STATUS_CHANNEL = "session-background-service"
internal const val BACKGROUND_ALERT_CHANNEL = "session-background-alerts"
internal const val BACKGROUND_STATUS_ID = 6401
internal const val BACKGROUND_ALERT_ID = 6402
internal const val BACKGROUND_DECISION_ID = 6403
private const val STOP_BACKGROUND_ALERTS = "dev.clawd.companion.STOP_BACKGROUND_ALERTS"

internal enum class BackgroundAlertRun { Off, Starting, On, Failed }

/** Owned on the app main thread. The epoch makes rapid leave/return distinguishable. */
internal object BackgroundAlertsRuntime {
    data class Visibility(val open: Boolean, val epoch: Long)
    private val activities = mutableSetOf<Any>()
    private val mutableVisibility = MutableStateFlow(Visibility(false, 0))
    val visibility: StateFlow<Visibility> = mutableVisibility
    private val mutableRun = MutableStateFlow(BackgroundAlertRun.Off)
    val run: StateFlow<BackgroundAlertRun> = mutableRun
    private val mutableDecisions = MutableStateFlow(false)
    val decisions: StateFlow<Boolean> = mutableDecisions
    private val mutableClaude = MutableStateFlow(false)
    val claudeAlerts: StateFlow<Boolean> = mutableClaude
    fun setClaudeAlerts(value: Boolean) { mutableClaude.value = value }
    val relayRoutes = RelayRoutes()

    fun visible(token: Any, open: Boolean) {
        if (open) activities.add(token) else activities.remove(token)
        val current = visibility.value
        if (current.open != activities.isNotEmpty()) {
            mutableVisibility.value = Visibility(activities.isNotEmpty(), current.epoch + 1)
        }
    }

    fun setRun(value: BackgroundAlertRun) { mutableRun.value = value }
    fun setDecisions(value: Boolean) { mutableDecisions.value = value }
}

internal fun backgroundAlertPermission(context: Context): Boolean = runCatching {
    (Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        NotificationManagerCompat.from(context).areNotificationsEnabled()
}.getOrDefault(false)

internal enum class AlertChannelAccess(val blockedId: String? = null) {
    Ready, StatusBlocked(BACKGROUND_STATUS_CHANNEL), AlertsBlocked(BACKGROUND_ALERT_CHANNEL), Unknown
}

internal fun alertChannelAccess(context: Context): AlertChannelAccess {
    if (Build.VERSION.SDK_INT < 26) return AlertChannelAccess.Ready
    return try {
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        fun blocked(id: String) = manager.getNotificationChannel(id)?.importance == NotificationManager.IMPORTANCE_NONE
        when {
            blocked(BACKGROUND_STATUS_CHANNEL) -> AlertChannelAccess.StatusBlocked
            blocked(BACKGROUND_ALERT_CHANNEL) -> AlertChannelAccess.AlertsBlocked
            else -> AlertChannelAccess.Ready
        }
    } catch (_: RuntimeException) {
        AlertChannelAccess.Unknown
    }
}

private fun backgroundAlertChannels(context: Context) = alertChannelAccess(context) == AlertChannelAccess.Ready

internal fun startBackgroundAlerts(context: Context) {
    if (!BackgroundAlertsRuntime.visibility.value.open || BackgroundAlertsRuntime.run.value in
        setOf(BackgroundAlertRun.Starting, BackgroundAlertRun.On) || !backgroundAlertPermission(context) ||
        !backgroundAlertChannels(context)) return
    BackgroundAlertsRuntime.setRun(BackgroundAlertRun.Starting)
    try { ContextCompat.startForegroundService(context, Intent(context, BackgroundAlertsService::class.java)) }
    catch (_: RuntimeException) { BackgroundAlertsRuntime.setRun(BackgroundAlertRun.Failed) }
}

internal fun stopBackgroundAlerts(context: Context) {
    NotificationManagerCompat.from(context).cancel(BACKGROUND_ALERT_ID)
    NotificationManagerCompat.from(context).cancel(BACKGROUND_DECISION_ID)
    if (!context.stopService(Intent(context, BackgroundAlertsService::class.java))) {
        BackgroundAlertsRuntime.setRun(BackgroundAlertRun.Off)
    }
}

private fun noticeTextContext(context: Context, prefs: Preferences = Preferences(context)): Context {
    val locale = when (prefs.language) {
        Language.System -> return context
        Language.Chinese -> Locale.SIMPLIFIED_CHINESE
        Language.English -> Locale.ENGLISH
    }
    return context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) })
}

internal const val OPEN_SHARED_REQUESTS = "dev.clawd.companion.OPEN_SHARED_REQUESTS"

internal fun backgroundAlertNotification(context: Context, running: Boolean, decision: Boolean = false): Notification {
    val prefs = Preferences(context)
    val words = noticeTextContext(context, prefs)
    val hideKind = !running && prefs.hideAlertKind
    val requests = decision && !running
    val open = PendingIntent.getActivity(context, if (requests) 2 else 0, Intent(context, MainActivity::class.java)
        .apply { if (requests) action = OPEN_SHARED_REQUESTS }
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val builder = NotificationCompat.Builder(context, if (running) BACKGROUND_STATUS_CHANNEL else BACKGROUND_ALERT_CHANNEL)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle(words.getString(when {
            running -> R.string.background_alert_running
            hideKind -> R.string.alert_private_title
            decision -> R.string.background_decision_event
            else -> R.string.background_alert_event
        }))
        .setContentText(words.getString(when {
            running -> R.string.background_alert_running_body
            hideKind -> R.string.alert_private_body
            decision -> R.string.background_decision_event_body
            else -> R.string.background_alert_event_body
        }))
        .setContentIntent(open)
        .setVisibility(NotificationCompat.VISIBILITY_SECRET)
        .setOnlyAlertOnce(true)
        .setOngoing(running)
        .setAutoCancel(!running)
    // Android's automatic group summary launches MAIN and loses the devices destination.
    if (requests) builder.setGroup("clawd.shared.requests")
    if (running) {
        val stop = PendingIntent.getService(context, 1, Intent(context, BackgroundAlertsService::class.java)
            .setAction(STOP_BACKGROUND_ALERTS), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        builder.addAction(0, words.getString(R.string.background_alert_stop), stop)
    }
    return builder.build()
}

class BackgroundAlertsService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client = LanClient()
    private var monitor: Job? = null
    private var keepFailure = false
    private val notices by lazy { NotificationManagerCompat.from(this) }
    private val decisionNotices = DecisionNotices()

    private data class PollAccess(val revision: Long, val visibility: BackgroundAlertsRuntime.Visibility,
        val routes: Map<String, RelayPath>, val decisions: Boolean, val claude: Boolean)

    private fun cancelAlerts() {
        notices.cancel(BACKGROUND_ALERT_ID)
        notices.cancel(BACKGROUND_DECISION_ID)
        decisionNotices.hide()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP_BACKGROUND_ALERTS) {
            stopMonitoring()
            return START_NOT_STICKY
        }
        if (monitor != null) return START_NOT_STICKY
        try {
            prepareChannels()
            val notification = backgroundAlertNotification(this, running = true)
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(BACKGROUND_STATUS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else startForeground(BACKGROUND_STATUS_ID, notification)
            cancelAlerts()
            if (!canNotify()) stopSelf()
            else {
                BackgroundAlertsRuntime.setRun(BackgroundAlertRun.On)
                monitor = scope.launch {
                    try { observe() }
                    catch (e: CancellationException) { throw e }
                    catch (_: RuntimeException) { reportFailure() }
                }
            }
        } catch (_: RuntimeException) {
            reportFailure()
        }
        return START_NOT_STICKY
    }

    private fun prepareChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val words = noticeTextContext(this)
        val manager = checkNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(NotificationChannel(BACKGROUND_STATUS_CHANNEL,
            words.getString(R.string.background_alert_status_channel), NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(BACKGROUND_ALERT_CHANNEL,
            words.getString(R.string.background_alert_title), NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun canNotify() = backgroundAlertPermission(this) && backgroundAlertChannels(this)

    private fun stopMonitoring() {
        scope.cancel()
        cancelAlerts()
        stopSelf()
    }

    private fun reportFailure() {
        keepFailure = true
        BackgroundAlertsRuntime.setRun(BackgroundAlertRun.Failed)
        stopMonitoring()
    }

    @SuppressLint("MissingPermission")
    private suspend fun observe() {
        val slots = Semaphore(4)
        val vault = LanVault(application)
        val relayRoutes = BackgroundAlertsRuntime.relayRoutes
        combine(LanVault.revisions, BackgroundAlertsRuntime.visibility, relayRoutes.changes, BackgroundAlertsRuntime.decisions,
            BackgroundAlertsRuntime.claudeAlerts, ::PollAccess)
            .onEach { cancelAlerts() }
            .collectLatest { (revision, visibility, routes, decisions, claude) ->
                if (visibility.open) return@collectLatest
                fun current() = LanVault.revisions.value == revision && BackgroundAlertsRuntime.visibility.value == visibility &&
                    relayRoutes.current === routes && BackgroundAlertsRuntime.decisions.value == decisions &&
                    BackgroundAlertsRuntime.claudeAlerts.value == claude
                fun allowed(): Boolean {
                    if (canNotify()) return true
                    stopMonitoring()
                    return false
                }
                val tracker = BackgroundAlertTracker()
                var peers: List<LanCredentials>? = null
                while (peers == null && current() && allowed()) {
                    peers = withContext(Dispatchers.IO) { runCatching(vault::load).getOrNull() }
                    if (peers == null) delay(30_000)
                }
                val targets = peers ?: return@collectLatest
                if (targets.isEmpty()) {
                    stopMonitoring()
                    return@collectLatest
                }
                coroutineScope {
                    for (peer in targets) launch {
                        val relay = backgroundRelay(peer, routes)
                        var retry = 30_000L
                        while (isActive && current() && allowed()) {
                            val result = slots.withPermit {
                                if (!current() || !allowed()) return@launch
                                withContext(Dispatchers.IO) { runCatching { client.noticeState(peer, relay) } }
                            }
                            val decision = if (decisions) slots.withPermit {
                                if (!current() || !allowed()) return@launch
                                withContext(Dispatchers.IO) { runCatching { client.decisionNoticeState(peer, relay) }.getOrNull() }
                            } else null
                            val directClaude = if (claude && relay == null) slots.withPermit {
                                if (!current() || !allowed()) return@launch
                                withContext(Dispatchers.IO) { runCatching { client.claudeNoticeState(peer) }.getOrNull() }
                            } else null
                            LanVault.withStableRevision {
                                if (isActive && current() && allowed()) {
                                    when (tracker.update(peer.pin, result.getOrNull())) {
                                        BackgroundAlertChange.Show -> notices.notify(BACKGROUND_ALERT_ID,
                                            backgroundAlertNotification(this@BackgroundAlertsService, running = false))
                                        BackgroundAlertChange.Clear -> notices.cancel(BACKGROUND_ALERT_ID)
                                        BackgroundAlertChange.None -> Unit
                                    }
                                    when (decisionNotices.updateSources(peer.pin, decision, directClaude)) {
                                        BackgroundAlertChange.Show -> notices.notify(BACKGROUND_DECISION_ID,
                                            backgroundAlertNotification(this@BackgroundAlertsService, running = false, decision = true))
                                        BackgroundAlertChange.Clear -> notices.cancel(BACKGROUND_DECISION_ID)
                                        BackgroundAlertChange.None -> Unit
                                    }
                                }
                            }
                            retry = if (result.isSuccess) 30_000L else (retry * 2).coerceAtMost(120_000L)
                            delay(retry)
                        }
                    }
                }
            }
    }

    override fun onTimeout(startId: Int, fgsType: Int) { stopMonitoring() }

    override fun onDestroy() {
        scope.cancel()
        cancelAlerts()
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
        if (!keepFailure) BackgroundAlertsRuntime.setRun(BackgroundAlertRun.Off)
        super.onDestroy()
    }
}
