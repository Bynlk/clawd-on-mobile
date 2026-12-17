package dev.clawd.companion

import org.junit.Assert.*
import org.junit.Test

class StatusNoticesTest {
    private val model = StatusNotices()
    private val idle = LanSession("bc", "Codex", "private project", "private title", 5, "idle")
    private val alert = idle.copy(activity = "attention")
    private val a = LanDevice("a", "private desktop", "private host", LanStatus.Online, true, listOf(idle))
    private fun step(vararg peers: LanDevice) = model.update(peers.toList())
    private fun row(session: LanSession) = a.copy(sessions = listOf(session))

    @Test fun detectsOnlyTransitionsAndIgnoresChatAndReplyChanges() {
        assertTrue(step(row(alert)).isEmpty())
        val reply = LanReply(alert.id, "secret", false, 2, 4)
        assertTrue(step(row(alert.copy(updatedAtMillis = 9, chat = "write", reply = reply))).isEmpty())
        val stopped = row(alert.copy(activity = "interrupted"))
        val ticket = step(stopped).single()
        assertEquals(StatusNotices.Kind.Interrupted, model.take(ticket))
        assertNull(model.take(ticket))
        assertTrue(step(stopped).isEmpty())
        assertTrue(step(row(idle.copy(activity = "done"))).isEmpty())
        assertEquals(StatusNotices.Kind.Attention, model.take(step(row(alert)).single()))
    }

    @Test fun duplicateOrMissingIdentityAndLossOfAccessBreakContinuity() {
        val changed = row(alert)
        val invalid = listOf(
            emptyList(), listOf(a.copy(sessions = emptyList())), listOf(a.copy(allowed = false)),
            listOf(row(idle.copy(activity = null))), listOf(row(idle.copy(activity = "approval"))),
            listOf(a.copy(sessions = listOf(idle, idle.copy(activity = null)))),
            listOf(a, a.copy(status = LanStatus.Revoked)), listOf(a.copy(id = "")),
            listOf(row(idle.copy(id = "")))
        ) + LanStatus.values().filter { it != LanStatus.Online }.map { listOf(a.copy(status = it)) }
        for (snapshot in invalid) {
            step(a)
            val ticket = step(changed).single()
            assertTrue(model.update(snapshot).isEmpty())
            assertNull(model.take(ticket))
            assertTrue(step(changed).isEmpty())
        }
    }

    @Test fun ticketsExpireEvenOnIdenticalRefreshAndCannotCrossInstances() {
        step(a)
        val ticket = step(row(alert)).single()
        // Compose emits a static stability constant. No instance or payload field is allowed.
        assertTrue(StatusNotices.Ticket::class.java.declaredFields.all {
            it.name == "\$stable" && it.type == Int::class.javaPrimitiveType &&
                java.lang.reflect.Modifier.isStatic(it.modifiers) && java.lang.reflect.Modifier.isFinal(it.modifiers)
        })
        assertNull(StatusNotices().take(ticket))
        assertNull(model.take(StatusNotices.Ticket()))
        assertTrue(step(row(alert)).isEmpty())
        assertNull(model.take(ticket))
        step(a)
        val beforePause = step(row(alert)).single()
        model.reset()
        assertNull(model.take(beforePause))
        assertTrue(step(row(alert)).isEmpty())
    }

    @Test fun siblingSessionsCanChangeIndependentlyAcrossRowReorders() {
        val other = idle.copy(id = "sibling")
        fun both(vararg rows: LanSession) = step(a.copy(sessions = rows.toList()))
        assertTrue(both(alert, other).isEmpty())
        val changed = other.copy(activity = "interrupted")
        assertEquals(StatusNotices.Kind.Interrupted, model.take(both(changed, alert).single()))
        assertTrue(both(idle, changed).isEmpty())
        assertEquals(StatusNotices.Kind.Attention, model.take(both(changed, alert).single()))
        assertTrue(both(changed).isEmpty())
        assertTrue(both(alert, changed).isEmpty())
    }

    @Test fun deviceSessionPairsCannotCollideOrSharePermission() {
        // a + bc and ab + c would collide if the two fields were concatenated.
        val b = a.copy(id = "ab", sessions = listOf(idle.copy(id = "c")))
        val c = a.copy(id = "c")
        step(a, b, c)
        val bStopped = b.copy(sessions = listOf(idle.copy(id = "c", activity = "interrupted")))
        val both = step(bStopped, row(alert), c)
        assertEquals(listOf(StatusNotices.Kind.Interrupted, StatusNotices.Kind.Attention), both.map(model::take))
        val onlyC = step(bStopped, a.copy(allowed = false), c.copy(sessions = listOf(alert))).single()
        assertEquals(StatusNotices.Kind.Attention, model.take(onlyC))
        assertTrue(step(row(alert), bStopped, c).isEmpty())
    }
}
