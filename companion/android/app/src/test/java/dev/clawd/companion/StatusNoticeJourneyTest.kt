package dev.clawd.companion

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class StatusNoticeJourneyTest {
    private val a = LanDevice("fixture-device-A", "Same Studio", "192.0.2.10", LanStatus.Online, true)
    private val b = a.copy(id = "fixture-device-B")
    private val session = LanSession("fixture-shared-session", "Codex", "fixture-project", "fixture-title", 1)

    private fun LanDevice.report(activity: String?, at: Long = 1) =
        copy(sessions = listOf(session.copy(activity = activity, updatedAtMillis = at)))

    @Test fun sameNamedDevicesTransitionIndependentlyAndTicketsCannotBeReplayed() {
        val journey = Journey()
        journey.step("initial", listOf(a.report("attention"), b.report("running")), 2, 1, 0)
        val bNotice = journey.step("second-source-transition", listOf(a.report("attention"), b.report("attention")),
            2, 2, 1).single()
        journey.take("consume", bNotice, StatusNotices.Kind.Attention)
        journey.take("repeat-consume", bNotice, null)
        journey.step("same-kind-new-timestamp", listOf(b.report("attention", 3), a.report("attention", 2)), 2, 2, 0)
        journey.step("first-source-normal", listOf(a.report("done"), b.report("attention")), 2, 1, 0)
        val aNotice = journey.step("first-source-interrupted", listOf(a.report("interrupted"), b.report("attention")),
            2, 2, 1).single()
        journey.take("consume-interrupted", aNotice, StatusNotices.Kind.Interrupted)
        val late = journey.step("another-transition", listOf(a.report("attention"), b.report("attention")),
            2, 2, 1).single()
        journey.step("snapshot-without-change", listOf(a.report("attention"), b.report("attention")), 2, 2, 0)
        journey.take("previous-round-rejected", late, null)
        journey.export("01")
    }

    @Test fun revokedAndReconnectedSourcesEstablishNewBaselines() {
        val journey = Journey()
        journey.step("initial", listOf(a.report("running"), b.report("running")), 2, 0, 0)
        val pending = journey.step("first-source-transition", listOf(a.report("attention"), b.report("running")),
            2, 1, 1).single()
        journey.step("revoke-first", listOf(a.report("attention").copy(allowed = false), b.report("running")), 1, 0, 0)
        journey.take("revoked-ticket-rejected", pending, null)
        journey.step("grant-again", listOf(a.report("attention"), b.report("running")), 2, 1, 0)
        journey.step("second-offline", listOf(a.report("attention"), b.report("interrupted").copy(status = LanStatus.Offline)),
            1, 1, 0)
        journey.step("second-reconnected", listOf(a.report("attention"), b.report("interrupted")), 2, 2, 0)
        journey.step("first-session-absent", listOf(a, b.report("interrupted")), 1, 1, 0)
        journey.step("first-session-reappears", listOf(a.report("attention"), b.report("interrupted")), 2, 2, 0)
        journey.step("both-normal", listOf(a.report("idle"), b.report("done")), 2, 0, 0)
        val afterReset = journey.step("accepted-transition", listOf(a.report("attention"), b.report("done")),
            2, 1, 1).single()
        journey.reset()
        journey.take("outstanding-on-background-rejected", afterReset, null)
        journey.step("foreground-baseline", listOf(a.report("attention"), b.report("interrupted")), 2, 2, 0)
        journey.export("02")
    }

    @Test fun ambiguousOrMissingActivityDoesNotLeaveAnOldBaseline() {
        val journey = Journey()
        journey.step("initial", listOf(a.report("running"), b.report("running")), 2, 0, 0)
        journey.step("missing-activity", listOf(a.report(null), b.report("running")), 2, 0, 0)
        journey.step("activity-reappears", listOf(a.report("attention"), b.report("running")), 2, 1, 0)
        journey.step("unknown-activity", listOf(a.report("attention"), b.report("future-state")), 2, 1, 0)
        journey.step("known-activity-reappears", listOf(a.report("attention"), b.report("interrupted")), 2, 2, 0)
        journey.step("first-source-normal", listOf(a.report("running"), b.report("interrupted")), 2, 1, 0)
        journey.step("duplicate-session-identity", listOf(
            a.copy(sessions = listOf(session.copy(activity = "attention"), session.copy(activity = "interrupted"))),
            b.report("interrupted")), 3, 3, 0)
        journey.step("unique-session-again", listOf(a.report("interrupted"), b.report("interrupted")), 2, 2, 0)
        val cross = journey.step("unique-source-kind-change", listOf(a.report("attention"), b.report("interrupted")),
            2, 2, 1).single()
        journey.take("consume", cross, StatusNotices.Kind.Attention)
        journey.export("03")
    }

    private class Journey {
        private val notices = StatusNotices()
        private val events = mutableListOf<String>()
        private val privateMarkers = listOf("fixture-device-", "fixture-shared-session", "Same Studio",
            "192.0.2.10", "fixture-project", "fixture-title")

        fun step(event: String, devices: List<LanDevice>, visible: Int, flagged: Int, candidates: Int):
            List<StatusNotices.Ticket> {
            val rows = visibleSessions(devices, now = 1)
            assertEquals(event, visible, rows.size)
            assertEquals(event, flagged, rows.count { it.needsAttention })
            val tickets = notices.update(devices)
            assertEquals(event, candidates, tickets.size)
            tickets.forEach { ticket ->
                assertTrue("Candidate description must omit source and content",
                    privateMarkers.none { ticket.toString().contains(it) })
            }
            events += "$event	${rows.size}	${rows.count { it.needsAttention }}	${tickets.size}	-"
            return tickets
        }

        fun take(event: String, ticket: StatusNotices.Ticket, expected: StatusNotices.Kind?) {
            val kind = notices.take(ticket)
            assertEquals(event, expected, kind)
            events += "$event	-	-	-	${kind?.name ?: "None"}"
        }

        fun reset() {
            notices.reset()
            events += "reset	-	-	-	-"
        }

        fun export(group: String) {
            val trace = "event	visible_rows	attention_rows	candidates	claimed_kind\n" +
                events.joinToString("\n", postfix = "\n")
            assertTrue(privateMarkers.none { it in trace })
            if (System.getenv("CLAWD_STATUS_NOTICE_TRACE") != "1") return
            val companion = generateSequence(File("").absoluteFile) { it.parentFile }
                .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
            val directory = File(companion, ".work/mumu-37")
            check(directory.mkdirs() || directory.isDirectory)
            File(directory, "$group.tsv").writeText(trace)
        }
    }
}
