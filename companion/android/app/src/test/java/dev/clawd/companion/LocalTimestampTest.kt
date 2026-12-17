package dev.clawd.companion

import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LocalTimestampTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val west = TimeZone.getTimeZone("GMT-08:00")

    @Test fun localMidnightChangesBothDateAndTimeWithoutChangingDefaults() {
        val locale = Locale.getDefault()
        val zone = TimeZone.getDefault()
        val early = formatLocalTimestamp(12_000, Locale.US, utc, "HH:mm:ss")
        val late = formatLocalTimestamp(12_000, Locale.US, west, "HH:mm:ss")
        assertEquals("1/1/70 00:00:12", early.text)
        assertEquals("12/31/69 16:00:12", late.text)
        assertEquals(zone, TimeZone.getDefault())
        assertEquals(locale, Locale.getDefault())
    }

    @Test fun localeAndPrecisionAreExplicitForTheSameInstant() {
        val english = formatLocalTimestamp(12_000, Locale.US, west, "h:mm a")
        val chinese = formatLocalTimestamp(12_000, Locale.SIMPLIFIED_CHINESE, west, "ah:mm")
        assertEquals("4:00 PM", english.time)
        assertEquals("下午4:00", chinese.time)
        assertNotEquals(english.date, chinese.date)
        assertEquals("16:00", formatLocalTimestamp(12_000, Locale.US, west, "HH:mm").time)
    }
}
