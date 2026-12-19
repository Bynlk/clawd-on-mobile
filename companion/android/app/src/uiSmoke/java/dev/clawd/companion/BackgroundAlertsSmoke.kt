package dev.clawd.companion

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackgroundAlertsSmoke {
    @Test fun decisionAlertIsOptInAnonymousAndDoesNotOpenARequest() {
        val context = RuntimeEnvironment.getApplication()
        assertFalse(BackgroundAlertsRuntime.decisions.value)
        assertFalse(BackgroundAlertsRuntime.claudeAlerts.value)
        val note = backgroundAlertNotification(context, running = false, decision = true)
        assertEquals(BACKGROUND_ALERT_CHANNEL, note.channelId)
        assertEquals(Notification.VISIBILITY_SECRET, note.visibility)
        assertEquals(context.getString(R.string.background_decision_event), note.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(context.getString(R.string.background_decision_event_body), note.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertNull(note.actions)
        assertNull(shadowOf(note.contentIntent).savedIntent.extras)
        assertTrue(note.contentIntent.isImmutable)
        val target = shadowOf(note.contentIntent).savedIntent
        assertEquals(OPEN_SHARED_REQUESTS, target.action)
        assertEquals(MainActivity::class.java.name, target.component?.className)
        assertNull(target.data)
        assertTrue(target.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        val normal = backgroundAlertNotification(context, running = false)
        val ongoing = backgroundAlertNotification(context, running = true)
        assertEquals("clawd.shared.requests", note.group)
        assertNotEquals(note.group, normal.group)
        assertNotEquals(note.group, ongoing.group)
        assertNotEquals(note.contentIntent, normal.contentIntent)
        assertNotEquals(note.contentIntent, ongoing.contentIntent)
        assertNull(shadowOf(normal.contentIntent).savedIntent.action)
        assertNull(shadowOf(ongoing.contentIntent).savedIntent.action)
    }
    @Test fun notificationHasSeparateChannelNoSensitivePayloadAndOnlyOpensTheApp() {
        val context = RuntimeEnvironment.getApplication()
        val note = backgroundAlertNotification(context, running = false)
        assertEquals(BACKGROUND_ALERT_CHANNEL, note.channelId)
        assertEquals(Notification.VISIBILITY_SECRET, note.visibility)
        assertEquals(context.getString(R.string.background_alert_event), note.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(context.getString(R.string.background_alert_event_body), note.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertNull(note.actions)
        assertTrue(note.contentIntent.isImmutable)
        val target = shadowOf(note.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, target.component?.className)
        assertNull(target.extras)
    }

    @Test fun explicitStartCreatesPrivateChannelsAndTimeoutStopsTheService() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals(BackgroundAlertRun.Off, BackgroundAlertsRuntime.run.value)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val token = Any()
        BackgroundAlertsRuntime.visible(token, true)
        val controller = Robolectric.buildService(BackgroundAlertsService::class.java).create()
        try {
            val service = controller.get()
            assertEquals(android.app.Service.START_NOT_STICKY,
                service.onStartCommand(Intent(app, BackgroundAlertsService::class.java), 0, 1))
            assertEquals(BackgroundAlertRun.On, BackgroundAlertsRuntime.run.value)
            val manager = app.getSystemService(NotificationManager::class.java)!!
            assertNotNull(manager.getNotificationChannel(BACKGROUND_ALERT_CHANNEL))
            val persistent = shadowOf(service).lastForegroundNotification
            assertEquals(Notification.VISIBILITY_SECRET, persistent.visibility)
            assertEquals(BACKGROUND_STATUS_CHANNEL, persistent.channelId)
            assertTrue(persistent.actions.single().actionIntent.isImmutable)
            service.onTimeout(1, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            assertTrue(shadowOf(service).isStoppedBySelf)
        } finally {
            controller.destroy()
            BackgroundAlertsRuntime.visible(token, false)
        }
        assertEquals(BackgroundAlertRun.Off, BackgroundAlertsRuntime.run.value)
        assertFalse(app.getSystemService(NotificationManager::class.java)!!.activeNotifications.any {
            it.id == BACKGROUND_ALERT_ID || it.id == BACKGROUND_STATUS_ID || it.id == BACKGROUND_DECISION_ID
        })
    }

    @Test fun permissionDenialDoesNotAttemptToStartOrCreateChannels() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val token = Any()
        BackgroundAlertsRuntime.visible(token, true)
        try {
            startBackgroundAlerts(app)
            assertEquals(BackgroundAlertRun.Off, BackgroundAlertsRuntime.run.value)
            assertNull(shadowOf(app).nextStartedService)
            assertNull(app.getSystemService(NotificationManager::class.java)!!.getNotificationChannel(BACKGROUND_ALERT_CHANNEL))
        } finally {
            BackgroundAlertsRuntime.visible(token, false)
        }
    }
}
