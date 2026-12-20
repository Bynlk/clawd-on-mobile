package dev.clawd.companion

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

internal enum class NotificationAccess {
    PermissionNeeded, AppBlocked, ChannelMissing, ChannelBlocked, Allowed, Unknown
}

/** Observe only. The overlay service remains the sole creator of its channel. */
internal fun notificationAccess(context: Context): NotificationAccess = try {
    when {
        Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
            NotificationAccess.PermissionNeeded
        !NotificationManagerCompat.from(context).areNotificationsEnabled() -> NotificationAccess.AppBlocked
        else -> petChannelAccess(context) ?: NotificationAccess.Allowed
    }
} catch (_: RuntimeException) {
    NotificationAccess.Unknown
}

/** null means the OS predates channels. A lookup error is a distinct state. */
internal fun petChannelAccess(context: Context): NotificationAccess? {
    if (Build.VERSION.SDK_INT < 26) return null
    return try {
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        channelAccessFor(manager.getNotificationChannel(PET_NOTIFICATION_CHANNEL)?.importance)
    } catch (_: RuntimeException) {
        NotificationAccess.Unknown
    }
}

internal fun channelAccessFor(importance: Int?) = when (importance) {
    null -> NotificationAccess.ChannelMissing
    NotificationManager.IMPORTANCE_NONE -> NotificationAccess.ChannelBlocked
    in 1..5 -> NotificationAccess.Allowed
    else -> NotificationAccess.Unknown
}

internal fun openNotificationSettings(context: Context, channel: Boolean): Boolean =
    openNotificationCategory(context, if (channel) PET_NOTIFICATION_CHANNEL else null)

internal fun openNotificationCategory(context: Context, channelId: String?): Boolean {
    val app = context.packageName
    fun launch(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: RuntimeException) {
        false
    }

    if (Build.VERSION.SDK_INT >= 26) {
        if (channelId != null && launch(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, app)
                .putExtra(Settings.EXTRA_CHANNEL_ID, channelId))) return true
        if (launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, app))) return true
    }
    return launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app, null)))
}
