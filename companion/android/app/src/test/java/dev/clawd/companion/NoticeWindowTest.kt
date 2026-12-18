package dev.clawd.companion

import org.junit.Assert.*
import org.junit.Test

class NoticeWindowTest {
    private var now = 100L
    private val window = NoticeWindow { now }
    private val idle = LanSession("same", "Codex", "private", "secret", 5, "idle")
    private val alert = idle.copy(activity = "attention")
    private val a = LanDevice("a", "Studio", "host", LanStatus.Online, true, listOf(idle))
    private val active = a.copy(sessions = listOf(alert))
    private val other = active.copy(id = "b")

    private fun accept(vararg rows: LanDevice) = window.accepted("a", rows.toList())

    @Test fun unrelatedAttentionCannotKeepRevokedSourceAlive() {
        window.accepted("b", listOf(a, other))
        accept(a, other)
        accept(active, other)
        val old = checkNotNull(window.current)
        accept(active.copy(allowed = false), other)
        assertNull(window.current)
        accept(active, other)
        assertNull(window.current)
        assertFalse(window.take(old))
    }

    @Test fun laterPollCannotExtendOriginalSourcesOrReuseTheirButtons() {
        val b = a.copy(id = "b")
        window.accepted("b", listOf(a, b))
        accept(a, b)
        accept(active, b)
        val old = checkNotNull(window.current)
        window.accepted("b", listOf(active, other))
        assertSame(old, window.current)
        accept(active.copy(allowed = false), other)
        assertNull(window.current)
        assertFalse(window.take(old))
        window.accepted("b", listOf(other))
        assertNull(window.current)
    }

    @Test fun overlappingSourcesShareOneDeadlineAndDoNotReplay() {
        val second = idle.copy(id = "second")
        val both = active.copy(sessions = listOf(alert, second.copy(activity = "interrupted")))
        accept(a.copy(sessions = listOf(idle, second)))
        accept(both)
        val first = checkNotNull(window.current)
        now += 7_999
        accept(active)
        assertSame(first, window.current)
        assertEquals(1L, window.remaining(first))
        now++
        assertFalse(window.take(first))
        accept(active)
        assertNull(window.current)
    }

    @Test fun staleExpiryAndOldButtonsCannotAffectReplacement() {
        accept(a)
        accept(active)
        val first = checkNotNull(window.current)
        now += 5_000
        accept(active.copy(sessions = listOf(alert.copy(activity = "interrupted"))))
        val next = checkNotNull(window.current)
        now += 3_000
        assertEquals(0L, window.remaining(first))
        assertFalse(window.take(first))
        assertEquals(5_000L, window.remaining(next))
        assertTrue(window.take(next))
        assertFalse(window.take(next))
    }

    @Test fun collisionsPauseAndReappearanceAreSilent() {
        accept(a)
        accept(active)
        assertNotNull(window.current)
        accept(active, a.copy(allowed = false))
        assertNull(window.current)
        accept(active)
        assertNull(window.current)
        accept(a)
        window.reset()
        accept(active)
        assertNull(window.current)
        assertFalse(ForegroundNotice::class.java.declaredFields.any {
            !java.lang.reflect.Modifier.isStatic(it.modifiers)
        })
    }
}
