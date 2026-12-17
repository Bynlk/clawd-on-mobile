package dev.clawd.companion

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionMarksStorageSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()
    private val context get() = compose.activity
    private val store get() = context.getSharedPreferences("session_marks", 0)
    private val a = SessionRow("shared-id", "desktop-A", "Studio", "Codex", "Private", "Review", 0)
    private val b = a.copy(deviceId = "desktop-B")

    // Give observable preference changes a composition lifecycle in the shared test VM.
    @Before fun mount() { compose.setContent {} }

    @After fun reset() {
        compose.waitForIdle()
        store.edit().clear().commit()
    }

    @Test fun reopenAndRevokePreserveOnlyOtherSourcesAndNoRawIdentity() {
        SessionMarks(context).apply {
            chooseSort(SessionSort.Status)
            toggleFavorite(a)
            togglePinned(a)
            toggleFavorite(b)
            togglePinned(b)
        }
        val values = store.all.toString()
        for (text in listOf(a.id, a.deviceId, b.deviceId, a.device, a.agent, a.project, a.title)) {
            assertFalse(values.contains(text))
        }
        val restored = SessionMarks(context)
        assertEquals(SessionSort.Status, restored.sort)
        assertTrue(restored.favorite(a) && restored.pinned(a))
        restored.clearDevice(a.deviceId)
        val again = SessionMarks(context)
        assertFalse(again.favorite(a))
        assertFalse(again.pinned(a))
        assertTrue(again.favorite(b) && again.pinned(b))
        assertEquals(listOf(b), again.ordered(listOf(a, b), true))
    }

    @Test fun revalidateAtMutationAndRejectMalformedPreferences() {
        store.edit().putInt("pins", 2).putString("sort", "Legacy").commit()
        var authorized = false
        val marks = SessionMarks(context) { authorized && it.deviceId == b.deviceId }
        assertEquals(SessionSort.Activity, marks.sort)
        marks.togglePinned(b)
        marks.toggleFavorite(b)
        assertFalse(marks.pinned(b))
        assertFalse(marks.favorite(b))
        authorized = true
        marks.togglePinned(b)
        marks.toggleFavorite(a)
        assertTrue(marks.pinned(b))
        assertFalse(marks.favorite(a))
    }
}
