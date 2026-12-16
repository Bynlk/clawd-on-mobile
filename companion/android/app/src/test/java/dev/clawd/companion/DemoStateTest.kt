package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoStateTest {
    private val state = DemoState.start()

    @Test fun eightSessionsAreVisibleOnceInEachViewWithTwoRequestsFirst() {
        assertNull(state.selected)
        assertEquals(8, state.sessions.size)
        assertEquals(8, state.sessions.map { it.target }.distinct().size)
        assertEquals(2, state.sessions.map { it.target.computer }.distinct().size)
        assertEquals(2, state.pendingCount)
        assertTrue(state.aggregate.take(2).all { it.status == DemoStatus.Pending })
        assertEquals(DemoStatus.Unknown, state.aggregate[2].status)
        assertEquals(DemoStatus.Offline, state.aggregate.last().status)
        assertEquals(state.sessions.toSet(), state.aggregate.toSet())
        assertEquals(state.sessions, state.groups.flatten())
        assertTrue(state.groups.all { group ->
            group.map { listOf(it.computer, it.environment, it.agent, it.path) }.distinct().size == 1
        })
    }

    @Test fun equalSessionNamesOnDifferentComputersNeverShareAnAction() {
        val request = state.sessions.single { it.dangerous }
        val other = state.sessions.single { it.status == DemoStatus.Unknown }
        assertEquals(request.target.session, other.target.session)
        assertTrue(request.path.endsWith("clawd-app") && other.path.endsWith("clawd-app"))
        val switched = state.open(request.target).open(other.target)
        assertEquals(other, switched.selected)
        assertSame(switched, switched.decide(request.target, approve = true, confirmed = true))
        assertSame(switched, switched.open(request.target.copy(generation = 2)))
        assertEquals(2, switched.pendingCount)
    }

    @Test fun onlyAConfirmedDecisionOnTheCurrentRequestCanChangeItOnce() {
        for (request in state.sessions.filter { it.status == DemoStatus.Pending }) {
            for (approve in listOf(true, false)) {
                val target = request.target
                val detail = state.open(target)
                assertSame(state, state.decide(target, approve, confirmed = true))
                assertSame(detail, detail.decide(target, approve))
                val decided = detail.decide(target, approve, confirmed = true)
                assertEquals(if (approve) DemoStatus.Approved else DemoStatus.Denied, decided.selected?.status)
                assertEquals(1, decided.pendingCount)
                assertSame(decided, decided.decide(target, !approve, confirmed = true))
                assertNull(decided.back().selected)
                assertEquals(decided.selected, decided.back().open(target).selected)
                assertEquals(2, state.pendingCount)
                assertEquals(2, DemoState.start().pendingCount)
            }
        }
    }

    @Test fun checkingUnknownNeverResendsOrInventsAResultAndFreshDemoClearsIt() {
        val unknown = state.sessions.single { it.status == DemoStatus.Unknown }
        val target = unknown.target
        assertSame(state, state.check(target))
        val checked = state.open(target).check(target)
        assertTrue(checked.checked(target))
        assertSame(checked, checked.check(target))
        assertEquals(unknown, checked.selected)
        assertEquals(state.sessions, checked.sessions)
        assertTrue(checked.back().open(target).checked(target))
        assertFalse(DemoState.start().checked(target))
    }

    @Test fun inactiveAndAlreadyHandledEntriesCannotBecomeActionable() {
        for (session in state.sessions) {
            val target = session.target
            val detail = state.open(target)
            if (session.status != DemoStatus.Unknown) assertSame(detail, detail.check(target))
            if (session.status != DemoStatus.Pending) {
                assertSame(detail, detail.decide(target, approve = true, confirmed = true))
                assertSame(detail, detail.decide(target, approve = false, confirmed = true))
            }
        }
    }
}
