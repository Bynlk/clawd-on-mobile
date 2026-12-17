package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ChatReadingTest {
    private fun page(vararg ids: Int, before: String? = "cursor") = LanHistory(
        ids.map { LanMessage(it.toString(), "assistant", "answer $it", it.toLong(), false) }, before
    )

    private fun ChatReading.ids() = history!!.messages.map { it.id.toInt() }

    @Test fun firstLoadAndBottomFollowUseCurrentPage() {
        val first = ChatReading().receive(page(1, 2), older = false, follow = false)
        val update = first.receive(page(2, 3), older = false, follow = true)
        assertEquals(listOf(1, 2, 3), update.ids())
        assertNull(update.pending)
        assertSame(update, update.latest())
    }

    @Test fun repeatIncludingChangedCursorDoesNotNotify() {
        val reading = ChatReading(page(1, 2, 3))
        assertSame(reading, reading.receive(page(2, 3, before = "another"), false, false))
        val pending = reading.receive(page(3, 4), false, false)
        assertNull(pending.receive(page(2, 3), false, false).pending)
    }

    @Test fun changedBodyWithinSameIdsIsDeferredWhileScrolling() {
        val initial = page(1, 2)
        val edit = LanHistory(listOf(LanMessage("1", "assistant", "edited", 1, true), initial.messages.last()), null)
        val reading = ChatReading(initial).receive(edit, false, false)
        assertSame(initial, reading.history)
        assertSame(edit, reading.pending)
        assertEquals("edited", reading.latest().history!!.messages.first().text)
        assertNull(reading.latest().pending)
    }

    @Test fun loadingPreviousPageKeepsDeferredUpdateAndDeduplicates() {
        val update = page(4, 5)
        val reading = ChatReading(page(3, 4)).receive(update, false, false)
            .receive(page(1, 2, 3, before = null), older = true, follow = true)
        assertEquals(listOf(1, 2, 3, 4), reading.ids())
        assertSame(update, reading.pending)
        assertEquals(listOf(1, 2, 3, 4, 5), reading.latest().ids())
        assertNull(reading.latest().history!!.before)
    }

    @Test fun burstReplacesDeferredPageWithoutBridgingGap() {
        val initial = page(1, 2)
        val newest = page(80, 81, before = "fresh")
        val reading = ChatReading(initial).receive(page(2, 3), false, false).receive(newest, false, false)
        assertSame(initial, reading.history)
        assertSame(newest, reading.pending)
        assertEquals(listOf(80, 81), reading.latest().ids())
        assertEquals("fresh", reading.latest().history!!.before)
    }

    @Test fun successfulEmptyPageWaitsForReaderAndSupersedesDeferredContent() {
        val reading = ChatReading(page(1)).receive(page(2), false, false)
        val empty = page(before = null)
        val deferred = reading.receive(empty, false, false)
        assertSame(reading.history, deferred.history)
        assertSame(empty, deferred.pending)
        val cleared = deferred.latest()
        assertNull(cleared.pending)
        assertEquals(emptyList<Int>(), cleared.latest().ids())
        assertSame(empty, reading.receive(empty, false, true).history)
    }

    @Test fun obsoleteOlderResponseCannotRestoreClearedContent() {
        assertNull(ChatReading().receive(page(1), true, false).latest().history)
    }
}
