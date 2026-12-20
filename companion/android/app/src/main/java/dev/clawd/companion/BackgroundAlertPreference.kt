package dev.clawd.companion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun BackgroundAlertPreference(prefs: Preferences, hasPeers: Boolean) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val run by BackgroundAlertsRuntime.run.collectAsState()
    val decisions by BackgroundAlertsRuntime.decisions.collectAsState()
    val claude by BackgroundAlertsRuntime.claudeAlerts.collectAsState()
    var permission by remember(context) { mutableStateOf(backgroundAlertPermission(context)) }
    var channel by remember(context) { mutableStateOf(alertChannelAccess(context)) }
    var askable by remember(context) { mutableStateOf(permissionMissing(context)) }
    var requesting by remember { mutableStateOf(false) }
    var actionFailed by remember { mutableStateOf(false) }
    fun refresh() {
        permission = backgroundAlertPermission(context)
        channel = alertChannelAccess(context)
        askable = permissionMissing(context)
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        requesting = false
        refresh()
    }
    DisposableEffect(context, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val active = run == BackgroundAlertRun.On || run == BackgroundAlertRun.Starting
    val heading = if (active) R.string.background_alert_running else R.string.background_alert_title
    val status = when {
        actionFailed -> R.string.alert_settings_failed
        !permission -> R.string.background_alert_blocked
        channel == AlertChannelAccess.StatusBlocked -> R.string.alert_status_blocked
        channel == AlertChannelAccess.AlertsBlocked -> R.string.alert_events_blocked
        channel == AlertChannelAccess.Unknown -> R.string.alert_channels_unknown
        run == BackgroundAlertRun.Failed -> R.string.background_alert_failed
        !hasPeers -> R.string.background_alert_pair_first
        else -> null
    }
    Surface(shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth().testTag("background-alerts")) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(heading), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.background_alert_explanation), style = MaterialTheme.typography.bodySmall)
            val decisionLabel = stringResource(R.string.background_decision_preference)
            Text(decisionLabel, style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.background_decision_explanation), style = MaterialTheme.typography.bodySmall)
            Switch(checked = decisions, onCheckedChange = { enabled ->
                if (lifecycle.currentState == Lifecycle.State.RESUMED) BackgroundAlertsRuntime.setDecisions(enabled)
            }, modifier = Modifier.testTag("background-decision-toggle").semantics { contentDescription = decisionLabel })
            val claudeLabel = stringResource(R.string.background_claude_preference)
            Text(claudeLabel, style = MaterialTheme.typography.titleSmall)
            Switch(checked = claude, onCheckedChange = { enabled ->
                if (lifecycle.currentState == Lifecycle.State.RESUMED) BackgroundAlertsRuntime.setClaudeAlerts(enabled)
            }, modifier = Modifier.testTag("background-claude-toggle").semantics { contentDescription = claudeLabel })
            val privacyLabel = stringResource(R.string.alert_hide_kind)
            Text(privacyLabel, style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.alert_hide_explanation), style = MaterialTheme.typography.bodySmall)
            Switch(checked = prefs.hideAlertKind, onCheckedChange = { enabled ->
                if (lifecycle.currentState == Lifecycle.State.RESUMED) prefs.chooseHideAlertKind(enabled)
            }, modifier = Modifier.testTag("alert-hide-kind").semantics { contentDescription = privacyLabel })
            if (status != null) Text(stringResource(status), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                onClick = {
                    if (lifecycle.currentState != Lifecycle.State.RESUMED) return@OutlinedButton
                    actionFailed = false
                    refresh()
                    when {
                        active -> stopBackgroundAlerts(context)
                        askable && !requesting -> {
                            requesting = true
                            try { request.launch(Manifest.permission.POST_NOTIFICATIONS) }
                            catch (_: RuntimeException) { requesting = false; actionFailed = true }
                        }
                        !permission || channel != AlertChannelAccess.Ready ->
                            actionFailed = !openNotificationCategory(context, if (permission) channel.blockedId else null)
                        hasPeers -> startBackgroundAlerts(context)
                    }
                },
                enabled = !requesting && (active || hasPeers),
                modifier = Modifier.fillMaxWidth().testTag("background-alert-action"),
            ) {
                val label = when {
                    active -> R.string.background_alert_stop
                    askable -> R.string.background_alert_grant
                    !permission || channel != AlertChannelAccess.Ready -> R.string.background_alert_settings
                    else -> R.string.background_alert_start
                }
                Text(stringResource(label))
            }
            if (askable && !active && hasPeers) TextButton(onClick = {
                if (lifecycle.currentState == Lifecycle.State.RESUMED) {
                    actionFailed = !openNotificationSettings(context, channel = false)
                }
            }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.background_alert_settings))
            }
        }
    }
}

private fun permissionMissing(context: Context): Boolean = Build.VERSION.SDK_INT >= 33 &&
    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
