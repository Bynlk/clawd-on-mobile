package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.Manifest
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class NotificationAccessSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    @Test fun sixStatesExposeOnlyTheAppropriateActions() {
        val shown = mutableStateOf(NotificationAccess.PermissionNeeded)
        val channel = mutableStateOf<NotificationAccess?>(NotificationAccess.Allowed)
        val actions = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                NotificationAccessCard(shown.value, { actions.add("request") }, { actions.add("settings") },
                    channel = channel.value)
            }
        }
        val states = listOf(
            NotificationAccess.PermissionNeeded to R.string.notification_access_permission,
            NotificationAccess.AppBlocked to R.string.notification_access_app_blocked,
            NotificationAccess.ChannelMissing to R.string.notification_access_channel_missing,
            NotificationAccess.ChannelBlocked to R.string.notification_access_channel_blocked,
            NotificationAccess.Allowed to R.string.notification_access_allowed,
            NotificationAccess.Unknown to R.string.notification_access_unknown,
        )
        states.forEachIndexed { index, (state, label) ->
            val secondary = when (state) {
                NotificationAccess.PermissionNeeded -> R.string.notification_access_channel_only_allowed
                NotificationAccess.AppBlocked -> R.string.notification_access_channel_only_missing
                NotificationAccess.Unknown -> R.string.notification_access_channel_only_unknown
                else -> null
            }
            compose.runOnIdle {
                shown.value = state
                channel.value = when (state) {
                    NotificationAccess.PermissionNeeded -> NotificationAccess.Allowed
                    NotificationAccess.AppBlocked -> NotificationAccess.ChannelMissing
                    else -> state
                }
            }
            compose.onNodeWithTag("notification-access-status").assertIsDisplayed()
                .assertTextContains(compose.activity.getString(label))
            val request = compose.onNodeWithTag("notification-access-request")
            if (state == NotificationAccess.PermissionNeeded) request.assertIsDisplayed()
            else request.assertDoesNotExist()
            val settings = compose.onNodeWithTag("notification-access-settings")
            if (state == NotificationAccess.Allowed || state == NotificationAccess.ChannelMissing) {
                settings.assertDoesNotExist()
            } else {
                settings.assertIsDisplayed()
            }
            val channelStatus = compose.onNodeWithTag("notification-access-channel-status")
            if (secondary == null) channelStatus.assertDoesNotExist()
            else channelStatus.assertIsDisplayed().assertTextContains(compose.activity.getString(secondary))
            val createHint = "如需使用系统桌宠，请开启后再检查。"
            if (state == NotificationAccess.ChannelMissing || state == NotificationAccess.AppBlocked) {
                compose.onNodeWithText(createHint, substring = true).assertIsDisplayed()
            } else {
                compose.onNodeWithText(createHint, substring = true).assertDoesNotExist()
            }
            capture("0${index + 1}")
        }
        compose.runOnIdle {
            assertEquals(emptyList<String>(), actions)
            shown.value = NotificationAccess.PermissionNeeded
        }
        compose.onNodeWithTag("notification-access-request").performClick()
        compose.runOnIdle { assertEquals(listOf("request"), actions) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    @Config(sdk = [23])
    fun olderAndroidAllowedIsDifferentFromAChannelThatHasNotBeenCreated() {
        compose.setContent {
            MaterialTheme { NotificationAccessCard(NotificationAccess.Allowed, {}, {}) }
        }
        compose.onNodeWithTag("notification-access-status")
            .assertTextContains(compose.activity.getString(R.string.notification_access_allowed_legacy))
        compose.onNodeWithText(compose.activity.getString(R.string.notification_access_channel_missing))
            .assertDoesNotExist()
        compose.onNodeWithTag("notification-access-request").assertDoesNotExist()
    }

    @Test fun permissionDenialAndReturnFromSettingsRecheckTheInjectedState() {
        var current = NotificationAccess.PermissionNeeded
        var currentChannel = NotificationAccess.Allowed
        val requests = mutableListOf<Pair<Int, String>>()
        val destinations = mutableListOf<Boolean>()
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                requests += requestCode to checkNotNull(input as? String)
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                MaterialTheme {
                    NotificationPreferences(
                        readAccess = { current },
                        openSettings = { _, channel -> destinations.add(channel); true },
                        readChannel = { currentChannel },
                    )
                }
            }
        }
        val request = compose.onNodeWithTag("notification-access-request").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, requests.size) }
        request.performClick()
        compose.runOnIdle {
            assertEquals(Manifest.permission.POST_NOTIFICATIONS, requests.single().second)
            registry.dispatchResult(requests.single().first, false)
        }
        request.assertIsDisplayed()
        compose.onNodeWithTag("notification-access-channel-status").assertTextContains(
            compose.activity.getString(R.string.notification_access_channel_only_allowed))
        capture("08")
        compose.onNodeWithTag("notification-access-settings").performClick()
        compose.runOnIdle { assertEquals(listOf(false), destinations) }
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.runOnIdle {
            current = NotificationAccess.AppBlocked
            currentChannel = NotificationAccess.ChannelBlocked
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithTag("notification-access-status").assertTextContains(
            compose.activity.getString(R.string.notification_access_app_blocked))
        compose.onNodeWithTag("notification-access-channel-status").assertTextContains(
            compose.activity.getString(R.string.notification_access_channel_only_blocked))
        capture("09")
        compose.onNodeWithTag("notification-access-settings").performClick()
        compose.runOnIdle { assertEquals(listOf(false, false), destinations) }
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.runOnIdle { current = NotificationAccess.ChannelBlocked }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithTag("notification-access-status").assertTextContains(
            compose.activity.getString(R.string.notification_access_channel_blocked))
        request.assertDoesNotExist()
        compose.onNodeWithTag("notification-access-settings").performClick()
        compose.runOnIdle { assertEquals(listOf(false, false, true), destinations) }
        capture("10")
    }

    @Test fun settingsOpenFailureKeepsAReadableManualPath() {
        compose.setContent {
            MaterialTheme {
                NotificationPreferences(readAccess = { NotificationAccess.AppBlocked },
                    openSettings = { _, _ -> false }, readChannel = { NotificationAccess.ChannelMissing })
            }
        }
        compose.onNodeWithTag("notification-access-settings").performClick()
        compose.onNodeWithTag("notification-access-action-failed").assertIsDisplayed()
            .assert(hasAnyDescendant(hasText(compose.activity.getString(R.string.notification_access_manual))))
        compose.onNodeWithText(compose.activity.getString(android.R.string.ok)).performClick()
        compose.onNodeWithTag("notification-access-action-failed").assertDoesNotExist()
        compose.onNodeWithTag("notification-access-settings").assertIsDisplayed()
    }

    private fun capture(name: String) {
        if (System.getenv("CLAWD_NOTIFICATION_ACCESS_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-35/r2")
        check(directory.mkdirs() || directory.isDirectory)
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            val colors = mutableSetOf<Int>()
            for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) {
                colors += bitmap.getPixel(x, y)
            }
            check(colors.size > 32)
            File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
