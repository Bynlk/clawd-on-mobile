package dev.clawd.companion

import org.junit.Assert.*
import org.junit.Test

class DemoViewModelTest {
    private val model = DemoViewModel().apply { enter() }
    private val run = checkNotNull(model.current)
    private val laptop = run.state.value.sessions.single { it.chatAvailable }.target
    private val desktop = run.state.value.sessions.single { it.chatCapable && !it.chatAvailable }.target

    @Test fun pendingApprovalAndUnrelatedRowsCannotBeUsedForChat() {
        for (row in run.state.value.sessions.filterNot { it.chatAvailable }) {
            run.state.value = run.state.value.open(row.target)
            run.edit(row.target, "blocked")
            run.send(row.target, "blocked", false)
            assertNull(run.snapshot(row.target))
        }
        run.state.value = run.state.value.open(desktop).decide(desktop, approve = false, confirmed = true)
        val ready = checkNotNull(run.snapshot(desktop))
        assertTrue(ready.enabled)
        assertEquals("", ready.draft)
        assertTrue(ready.messages.isEmpty())
    }

    @Test fun staleCallbacksAndRevocationAffectOnlyTheSelectedTarget() {
        run.state.value = run.state.value.open(laptop)
        run.edit(laptop, "first")
        run.state.value = run.state.value.open(desktop).decide(desktop, approve = true, confirmed = true)
        run.edit(desktop, "second")
        run.send(laptop, "first", false)
        run.revoke(laptop)
        assertEquals("first", run.snapshot(laptop)?.draft)
        run.send(desktop, "outdated draft", false)
        assertEquals("second", run.snapshot(desktop)?.draft)
        run.send(desktop, "second", true)
        val lost = checkNotNull(run.snapshot(desktop)).messages.single()
        run.state.value = run.state.value.open(laptop)
        run.resolve(desktop, lost)
        assertEquals(lost, run.snapshot(desktop)?.messages?.single())
        run.revoke(laptop)
        run.edit(laptop, "blocked")
        assertEquals(ChatSnapshot(), run.snapshot(laptop))
        run.state.value = run.state.value.open(desktop)
        run.resolve(desktop, lost)
        run.resolve(desktop, lost)
        assertEquals(ChatStatus.Completed, run.snapshot(desktop)?.messages?.single()?.status)
    }

    @Test fun aNewProcessOrDemoCannotResumeOldActions() {
        run.state.value = run.state.value.open(laptop)
        run.edit(laptop, "temporary")
        model.enter()
        assertSame(run, model.current)
        assertNull(DemoViewModel().current)
        model.exit(run)
        assertNull(model.current)
        assertNull(run.snapshot(laptop))
        model.enter()
        val fresh = checkNotNull(model.current)
        model.exit(run)
        assertSame(fresh, model.current)
        assertNull(fresh.state.value.selected)
        assertEquals("", fresh.snapshot(laptop)?.draft)
        assertEquals(2, fresh.state.value.pendingCount)
    }
}
