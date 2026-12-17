package dev.clawd.companion

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun NotificationAccessCard(
    access: NotificationAccess,
    onRequest: () -> Unit,
    onSettings: () -> Unit,
    channel: NotificationAccess? = null,
) {
    val message = when (access) {
        NotificationAccess.PermissionNeeded -> R.string.notification_access_permission
        NotificationAccess.AppBlocked -> R.string.notification_access_app_blocked
        NotificationAccess.ChannelMissing -> R.string.notification_access_channel_missing
        NotificationAccess.ChannelBlocked -> R.string.notification_access_channel_blocked
        NotificationAccess.Allowed -> if (Build.VERSION.SDK_INT >= 26) {
            R.string.notification_access_allowed
        } else {
            R.string.notification_access_allowed_legacy
        }
        NotificationAccess.Unknown -> R.string.notification_access_unknown
    }
    val request = access == NotificationAccess.PermissionNeeded
    val settings = access == NotificationAccess.AppBlocked ||
        access == NotificationAccess.ChannelBlocked || access == NotificationAccess.Unknown
    val channelMessage = if (request || access == NotificationAccess.AppBlocked ||
        access == NotificationAccess.Unknown) {
        when (channel) {
            NotificationAccess.Allowed -> R.string.notification_access_channel_only_allowed
            NotificationAccess.ChannelMissing -> R.string.notification_access_channel_only_missing
            NotificationAccess.ChannelBlocked -> R.string.notification_access_channel_only_blocked
            NotificationAccess.Unknown -> R.string.notification_access_channel_only_unknown
            else -> null
        }
    } else null
    Surface(Modifier.fillMaxWidth().testTag("notification-access-card"), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.notification_access_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(message),
                modifier = Modifier.testTag("notification-access-status")
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium)
            if (channelMessage != null) {
                Text(stringResource(channelMessage),
                    modifier = Modifier.testTag("notification-access-channel-status"),
                    style = MaterialTheme.typography.bodyMedium)
            }
            if (request || settings) {
                if (request) {
                    FilledTonalButton(onClick = onRequest,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("notification-access-request")) {
                        Text(stringResource(R.string.notification_access_request))
                    }
                }
                TextButton(onClick = onSettings,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("notification-access-settings")) {
                    Text(stringResource(R.string.notification_access_settings))
                }
                Text(stringResource(R.string.notification_access_manual),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
