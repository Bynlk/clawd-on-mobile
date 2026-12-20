package dev.clawd.companion

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationProbeSmoke {
    private class ProbeContext(val accepts: String? = null) :
        ContextWrapper(RuntimeEnvironment.getApplication()) {
        val attempts = mutableListOf<Intent>()
        var permission = PackageManager.PERMISSION_DENIED
        var checks = 0
        var fail = false

        override fun checkSelfPermission(name: String): Int {
            assertEquals(Manifest.permission.POST_NOTIFICATIONS, name)
            checks++
            if (fail) throw SecurityException()
            return permission
        }

        override fun startActivity(intent: Intent) {
            attempts += intent
            if (intent.action != accepts) throw ActivityNotFoundException()
        }
    }

    @Test fun deniedPermissionAndUnavailableServicesNeverReportReady() {
        val context = ProbeContext()
        assertEquals(NotificationAccess.PermissionNeeded, notificationAccess(context))
        context.fail = true
        assertEquals(NotificationAccess.Unknown, notificationAccess(context))
        assertEquals(2, context.checks)
        assertTrue(context.attempts.isEmpty())
    }

    @Test fun inspectingTheAppDoesNotCreateChannelsOrNotifications() {
        val context = ProbeContext().apply { permission = PackageManager.PERMISSION_GRANTED }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadow = shadowOf(manager)
        shadow.setNotificationsEnabled(false)
        assertEquals(NotificationAccess.AppBlocked, notificationAccess(context))
        assertEquals(NotificationAccess.ChannelMissing, petChannelAccess(context))
        shadow.setNotificationsEnabled(true)
        assertEquals(NotificationAccess.ChannelMissing, notificationAccess(context))
        assertNull(manager.getNotificationChannel(PET_NOTIFICATION_CHANNEL))
        assertTrue(manager.activeNotifications.isEmpty())
        assertTrue(context.attempts.isEmpty())
    }

    @Test @Config(sdk = [23])
    fun preChannelDeviceSkipsRuntimePermissionAndUsesAppDetails() {
        val context = ProbeContext(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        assertNotEquals(NotificationAccess.PermissionNeeded, notificationAccess(context))
        assertNull(petChannelAccess(context))
        assertEquals(0, context.checks)
        assertTrue(openNotificationSettings(context, true))
        assertEquals("package:" + context.packageName, context.attempts.single().dataString)
    }

    @Test fun importanceMapsToActualChannelStateWithoutCreatingAChannel() {
        assertEquals(NotificationAccess.ChannelMissing, channelAccessFor(null))
        assertEquals(NotificationAccess.ChannelBlocked, channelAccessFor(NotificationManager.IMPORTANCE_NONE))
        assertEquals(NotificationAccess.Allowed, channelAccessFor(NotificationManager.IMPORTANCE_LOW))
        assertEquals(NotificationAccess.Unknown, channelAccessFor(NotificationManager.IMPORTANCE_UNSPECIFIED))
    }

    @Test fun channelSettingsOnlyTargetTheExistingPetIdentifier() {
        val context = ProbeContext(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        assertTrue(openNotificationSettings(context, true))
        val intent = context.attempts.single()
        assertEquals(context.packageName, intent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals("floating_pet", intent.getStringExtra(Settings.EXTRA_CHANNEL_ID))
        assertEquals(setOf(Settings.EXTRA_APP_PACKAGE, Settings.EXTRA_CHANNEL_ID), intent.extras!!.keySet())
    }

    @Test fun backgroundChannelsAreInspectedIndependentlyAndOpenTheirOwnSettings() {
        val context = ProbeContext(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertEquals(AlertChannelAccess.Ready, alertChannelAccess(context))
        assertNull(manager.getNotificationChannel(BACKGROUND_STATUS_CHANNEL))
        for (state in listOf(AlertChannelAccess.AlertsBlocked, AlertChannelAccess.StatusBlocked)) {
            val id = requireNotNull(state.blockedId)
            manager.createNotificationChannel(android.app.NotificationChannel(id, id, NotificationManager.IMPORTANCE_NONE))
            val observed = alertChannelAccess(context)
            assertEquals(state, observed)
            assertTrue(openNotificationCategory(context, observed.blockedId))
            assertEquals(id, context.attempts.last().getStringExtra(Settings.EXTRA_CHANNEL_ID))
        }
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test fun missingDestinationsFallBackInOrderAndReportFailure() {
        val context = ProbeContext(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        assertTrue(openNotificationSettings(context, true))
        assertEquals(listOf(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, Settings.ACTION_APP_NOTIFICATION_SETTINGS),
            context.attempts.map { it.action })
        val unavailable = ProbeContext()
        assertFalse(openNotificationSettings(unavailable, false))
        assertEquals(listOf(Settings.ACTION_APP_NOTIFICATION_SETTINGS, Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
            unavailable.attempts.map { it.action })
    }
}
