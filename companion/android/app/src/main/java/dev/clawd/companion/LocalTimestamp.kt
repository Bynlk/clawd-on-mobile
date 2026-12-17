package dev.clawd.companion

import android.content.res.Configuration
import android.os.Build
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal data class LocalTimestamp(val date: String, val time: String) {
    val text: String get() = "$date $time"
}

// Dialogs and the secure pane install their own LocalConfiguration.
internal val LocalTimestampLocale = compositionLocalOf<Locale?> { null }

internal fun Configuration.timestampLocale(): Locale {
    if (Build.VERSION.SDK_INT >= 24) return locales[0]
    @Suppress("DEPRECATION")
    return locale
}

@Composable
internal fun localTimestamp(millis: Long, seconds: Boolean = false): LocalTimestamp {
    val locale = LocalTimestampLocale.current ?: LocalConfiguration.current.timestampLocale()
    // A language override must not change the phone's default hour cycle.
    val context = LocalContext.current
    val use24 = DateFormat.is24HourFormat(context.applicationContext)
    val zone = TimeZone.getDefault()
    return remember(millis, seconds, locale, use24, zone) {
        val skeleton = (if (use24) "Hm" else "hm") + if (seconds) "s" else ""
        formatLocalTimestamp(millis, locale, zone, DateFormat.getBestDateTimePattern(locale, skeleton))
    }
}

internal fun formatLocalTimestamp(
    millis: Long,
    locale: Locale,
    zone: TimeZone,
    timePattern: String,
): LocalTimestamp {
    val value = Date(millis)
    val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT, locale)
    val time = SimpleDateFormat(timePattern, locale)
    date.timeZone = zone
    time.timeZone = zone
    return LocalTimestamp(date.format(value), time.format(value))
}
