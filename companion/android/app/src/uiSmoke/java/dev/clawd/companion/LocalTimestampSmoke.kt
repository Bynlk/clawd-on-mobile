package dev.clawd.companion

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import android.text.format.DateFormat
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w320dp-h680dp-port-mdpi")
class LocalTimestampSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()
    private val millis = 1_768_349_045_000L
    private val localZone = TimeZone.getTimeZone("America/Los_Angeles")

    @Test fun observedTimelineStaysInSecureDetailAndClearsOnClose() {
        val row = SessionRow("synthetic", "isolated", "Desk", "Codex", "Atlas", "Synthetic session",
            millis, activity = "running")
        val selected = mutableStateOf<SessionRow?>(row)
        compose.setContent {
            MaterialTheme { selected.value?.let { SessionInfo(it) { selected.value = null } } }
        }
        val heading = compose.activity.getString(R.string.session_timeline_title)
        val running = compose.activity.getString(R.string.browser_event_running)
        compose.onNodeWithText(heading).assertExists()
        compose.runOnIdle {
            val window = checkNotNull(ShadowDialog.getLatestDialog()?.window)
            assertTrue(window.attributes.flags and FLAG_SECURE != 0)
            selected.value = row.copy(activity = "done")
        }
        compose.onNodeWithText(running, substring = true).assertExists()
        compose.runOnIdle { selected.value = null }
        compose.onNodeWithText(heading).assertDoesNotExist()
        compose.runOnIdle { selected.value = row.copy(activity = "done") }
        compose.onNodeWithText(heading).assertExists()
        compose.onNodeWithText(running, substring = true).assertDoesNotExist()
    }

    @Test fun chineseOverrideOnEnglishSystemKeepsTwentyFourHourTime() =
        exercise(Locale.US, Locale.SIMPLIFIED_CHINESE, "24", "01", "02")

    @Test @Config(qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
    fun englishOverrideOnChineseSystemKeepsTwelveHourTime() =
        exercise(Locale.SIMPLIFIED_CHINESE, Locale.US, "12", "03", "04")

    private enum class ProtectedSurface { Detail, Pane, Chat }

    @Test fun narrowSecureDetailUsesTheApplicationTimestampLocale() =
        assertProtectedTimestamp(ProtectedSurface.Detail)

    @Test @Config(qualifiers = "en-rUS-w960dp-h740dp-land-mdpi")
    fun wideSecurePaneUsesTheApplicationTimestampLocale() =
        assertProtectedTimestamp(ProtectedSurface.Pane)

    @Test fun secureChatUsesTheApplicationTimestampLocaleForMessagesAndSync() =
        assertProtectedTimestamp(ProtectedSurface.Chat)

    private fun assertProtectedTimestamp(surface: ProtectedSurface) {
        val activity = compose.activity
        val resolver = activity.contentResolver
        val setting = Settings.System.TIME_12_24
        val originalCycle = Settings.System.getString(resolver, setting)
        val originalZone = TimeZone.getDefault()
        val appLocale = Locale.SIMPLIFIED_CHINESE
        val system = activity.resources.configuration.locales[0]
        assertEquals(Locale.US, system)
        val row = SessionRow("synthetic", "isolated", "Desk", "Codex", "Atlas", "Synthetic session",
            millis, chat = "read")
        val wire = object : ChatTransport {
            override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?) =
                LanHistory(listOf(LanMessage("message", "assistant", "Synthetic message", millis, false)), null)
            override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String =
                error("This fixture only reads synthetic history")
            override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String): String =
                error("This fixture only reads synthetic history")
        }
        val peer = LanCredentials("192.168.1.2", 3333, row.deviceId, "Desk", "fixture")
        val chat = LanChat(wire, ReceiptLedger(TestReceipts())) { _, _ -> peer }
        try {
            TimeZone.setDefault(localZone)
            Settings.System.putString(resolver, setting, "24")
            compose.setContent {
                // Keep the host/system configuration English, as an independent window may do.
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides activity,
                    LocalTimestampLocale provides appLocale,
                ) {
                    MaterialTheme {
                        when (surface) {
                            ProtectedSurface.Detail -> SessionInfo(row) {}
                            ProtectedSurface.Pane -> Box(Modifier.fillMaxSize().padding(start = 440.dp)) {
                                SecureSessionPane { SessionInfo(row, embedded = true) {} }
                            }
                            ProtectedSurface.Chat -> ChatDialog(row, chat, nowMillis = { millis }) {}
                        }
                    }
                }
            }
            val seconds = surface != ProtectedSurface.Chat
            val expected = formattedTimestamp(appLocale, "24", seconds)
            val systemText = formattedTimestamp(system, "24", seconds)
            assertNotEquals(systemText.text, expected.text)
            if (surface == ProtectedSurface.Chat) {
                val messageHeader = "Codex · ${expected.text}"
                compose.waitUntil(6000) { compose.onAllNodesWithText(messageHeader).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(messageHeader).assertIsDisplayed()
                compose.onNodeWithText("Codex · ${systemText.text}").assertDoesNotExist()
                val syncLabel = compose.onNodeWithTag("chat-sync-last-success", useUnmergedTree = true).assertIsDisplayed()
                assertSyncLabel(syncLabel, activity.getString(R.string.chat_sync_last_success, expected.date, expected.time),
                    expected.time)
            } else {
                compose.onNodeWithText(expected.text, substring = true).assertIsDisplayed()
                compose.onNodeWithText(systemText.text, substring = true).assertDoesNotExist()
            }
            compose.runOnIdle {
                val window = checkNotNull(ShadowDialog.getLatestDialog()?.window)
                assertTrue("Timestamp semantics must come from a protected window", window.attributes.flags and FLAG_SECURE != 0)
            }
        } finally {
            Settings.System.putString(resolver, setting, originalCycle)
            TimeZone.setDefault(originalZone)
        }
    }

    private fun formattedTimestamp(locale: Locale, hourCycle: String, seconds: Boolean): LocalTimestamp {
        val value = Date(millis)
        val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT, locale)
            .apply { timeZone = localZone }.format(value)
        val skeleton = (if (hourCycle == "24") "Hm" else "hm") + if (seconds) "s" else ""
        val time = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
            .apply { timeZone = localZone }.format(value)
        return LocalTimestamp(date, time)
    }

    private fun exercise(system: Locale, appLocale: Locale, hourCycle: String, first: String, rebuilt: String) {
        val context = compose.activity.applicationContext
        val setting = Settings.System.TIME_12_24
        val oldHourCycle = Settings.System.getString(context.contentResolver, setting)
        val oldZone = TimeZone.getDefault()
        val chosen = mutableStateOf<Locale?>(appLocale)
        fun mount() = compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val locale = chosen.value
                val appContext = remember(locale, activity) {
                    if (locale == null) activity else activity.createConfigurationContext(
                        Configuration(activity.resources.configuration).apply { setLocale(locale) }
                    )
                }
                CompositionLocalProvider(
                    LocalContext provides appContext,
                    LocalConfiguration provides appContext.resources.configuration,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                ) {
                    MaterialTheme {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            SummaryReadLabel(millis)
                            ChatSyncLabel(ChatSync(lastSuccess = millis))
                            val detail = localTimestamp(millis, seconds = true)
                            Column {
                                Text(detail.date, modifier = Modifier.testTag("timestamp-seconds-date"))
                                Text(detail.time, modifier = Modifier.testTag("timestamp-seconds-time"))
                            }
                        }
                    }
                }
            }
        }
        try {
            assertEquals(system, context.resources.configuration.locales[0])
            TimeZone.setDefault(localZone)
            Settings.System.putString(context.contentResolver, setting, hourCycle)
            mount()
            assertTimes(appLocale, hourCycle)
            capture(first)
            compose.runOnIdle { chosen.value = null }
            assertTimes(system, hourCycle)
            compose.activityRule.scenario.recreate()
            mount()
            assertTimes(system, hourCycle)
            capture(rebuilt)
            compose.runOnIdle { chosen.value = appLocale }
            assertTimes(appLocale, hourCycle)
        } finally {
            Settings.System.putString(context.contentResolver, setting, oldHourCycle)
            TimeZone.setDefault(oldZone)
        }
    }

    private fun assertTimes(locale: Locale, hourCycle: String) {
        val context = compose.activity.createConfigurationContext(
            Configuration(compose.activity.resources.configuration).apply { setLocale(locale) })
        val value = Date(millis)
        val localDay = Calendar.getInstance(localZone, Locale.ROOT).apply { timeInMillis = millis }
        val utcDay = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT).apply { timeInMillis = millis }
        val month = localDay.get(Calendar.MONTH) + 1
        val day = localDay.get(Calendar.DAY_OF_MONTH)
        assertEquals("Fixture month in Los Angeles", 1, month)
        assertEquals("Fixture day in Los Angeles", 13, day)
        assertNotEquals("Month and day must be visually distinguishable", month, day)
        assertEquals("Fixture day in UTC", 14, utcDay.get(Calendar.DAY_OF_MONTH))
        val dateFormat = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT, locale)
        dateFormat.timeZone = TimeZone.getTimeZone("UTC")
        val utcDate = dateFormat.format(value)
        dateFormat.timeZone = localZone
        val date = dateFormat.format(value)
        assertNotEquals("Fixture must cross the date boundary relative to UTC", utcDate, date)
        val pattern = if (hourCycle == "24") "Hm" else "hm"
        fun time(skeleton: String) = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
            .apply { timeZone = localZone }.format(value)
        val minute = time(pattern)
        assertSyncLabel(visibleLabel("summary-read-time"), context.getString(R.string.summary_read_time, date, minute), minute)
        assertSyncLabel(visibleLabel("chat-sync-last-success"),
            context.getString(R.string.chat_sync_last_success, date, minute), minute)
        visibleLabel("timestamp-seconds-date").assertTextEquals(date)
        visibleLabel("timestamp-seconds-time").assertTextEquals(time(pattern + "s"))
    }

    private fun visibleLabel(tag: String) =
        compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().assertIsDisplayed()

    private fun assertSyncLabel(node: SemanticsNodeInteraction, expected: String, time: String) {
        val results = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        val actual = layout.layoutInput.text.text
        assertEquals(expected, actual)
        val start = actual.lastIndexOf(time)
        assertTrue("Formatted time must exist as a single text span: $actual", start >= 0)
        val end = start + time.lastIndex
        val line = layout.getLineForOffset(start)
        val diagnostics = "text=$actual size=${layout.size} start=$start end=$end lines=${layout.lineCount}"
        assertEquals("The complete time must stay on one line: $diagnostics", line, layout.getLineForOffset(end))
        assertTrue("The final time character must be visible: $diagnostics",
            !layout.isLineEllipsized(line) && layout.getLineEnd(line, visibleEnd = true) > end)
    }

    private fun capture(name: String) {
        if (System.getenv("CLAWD_LOCAL_TIMESTAMP_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-46/r3")
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
