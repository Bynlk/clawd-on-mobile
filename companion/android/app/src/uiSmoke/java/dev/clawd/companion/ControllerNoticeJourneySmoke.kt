package dev.clawd.companion

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ControllerNoticeJourneySmoke {
    @After fun drainStateWrites() = Snapshot.sendApplyNotifications()

    private data class Phase(val stamp: Int, val a: String, val b: String, val aAllowed: Boolean = true) {
        // Test-only marker used to wait until both results have been accepted.
        val marker get() = stamp.toString(16).padStart(12, '0')
    }

    @Test fun sameNamedDevicesKeepIndependentContinuityAcrossAuthorizationAndForeground() = runBlocking {
        val a = LanCredentials("192.168.1.2", 3333, "a".repeat(64), "Studio", "c".repeat(64))
        val b = LanCredentials("192.168.1.2", 3334, "b".repeat(64), "Studio", "d".repeat(64))
        val response = AtomicReference(Phase(1, "running", "attention"))
        val delivered = mutableListOf<StatusNotices.Kind>()
        val trace = mutableListOf<String>()
        val lan = LanController(
            RuntimeEnvironment.getApplication(), this,
            loadPeers = { listOf(a, b) },
            receiptLedger = ReceiptLedger(TestReceipts()),
            syncPeer = { peer ->
                val phase = response.get()
                check(peer.pin == a.pin || peer.pin == b.pin)
                val first = peer.pin == a.pin
                val allowed = !first || phase.aAllowed
                val activity = if (first) phase.a else phase.b
                peer.device(LanStatus.Online).copy(
                    allowed = allowed,
                    code = phase.marker,
                    sessions = if (allowed) listOf(
                        LanSession("same-session", "Codex", "Atlas", "Review", phase.stamp.toLong(), activity)
                    ) else emptyList(),
                )
            },
            onStatusNotices = { kinds ->
                assertTrue("Every callback must contain at least one anonymous kind", kinds.isNotEmpty())
                delivered.addAll(kinds)
            },
        )

        suspend fun checkPhase(event: String, phase: Phase, vararg expected: StatusNotices.Kind) {
            withTimeout(5000) {
                while (lan.devices.size != 2 || lan.devices.any { it.code != phase.marker }) delay(5)
            }
            val rows = visibleSessions(lan.devices, now = 0L)
            assertEquals(event, if (phase.aAllowed) setOf(a.pin, b.pin) else setOf(b.pin),
                rows.map { it.deviceId }.toSet())
            assertEquals(event, if (phase.aAllowed) 2 else 1, rows.size)
            assertTrue(rows.all { it.id == "same-session" })
            val attention = rows.count { it.needsAttention }
            val expectedAttention = listOfNotNull(phase.a.takeIf { phase.aAllowed }, phase.b)
                .count { it == "attention" || it == "interrupted" }
            assertEquals(event, expectedAttention, attention)
            assertEquals(event, expected.toList(), delivered.toList())
            trace += "$event	${rows.size}	$attention	${delivered.joinToString(",") { it.name }.ifEmpty { "-" }}"
            delivered.clear()
        }

        suspend fun refresh(event: String, phase: Phase, vararg expected: StatusNotices.Kind) {
            response.set(phase)
            lan.refresh()
            checkPhase(event, phase, *expected)
        }

        try {
            lan.start()
            checkPhase("foreground baseline", response.get())
            refresh("ordinary refresh and new attention", Phase(2, "attention", "attention"),
                StatusNotices.Kind.Attention)
            refresh("same kind on both", Phase(3, "attention", "attention"))
            refresh("one summary revoked and other interrupted", Phase(4, "attention", "interrupted", false),
                StatusNotices.Kind.Interrupted)
            refresh("summary regranted while attention remains", Phase(5, "attention", "interrupted"))
            refresh("first recovers", Phase(6, "done", "interrupted"))
            refresh("first newly interrupted", Phase(7, "interrupted", "interrupted"),
                StatusNotices.Kind.Interrupted)

            lan.stop()
            assertTrue(visibleSessions(lan.devices).isEmpty())
            assertTrue(delivered.isEmpty())
            trace += "background	0	0	-"
            response.set(Phase(8, "attention", "attention"))
            lan.start()
            checkPhase("foreground reentry establishes baseline", response.get())
            refresh("second recovers", Phase(9, "attention", "running"))
            refresh("second newly interrupted", Phase(10, "attention", "interrupted"),
                StatusNotices.Kind.Interrupted)
            export(trace)
        } finally {
            lan.stop()
        }
    }

    private fun export(events: List<String>) {
        val report = "event\tvisible_rows\tattention_rows\tobserved_kinds\n" +
            events.joinToString("\n", postfix = "\n")
        println(report)
        if (System.getenv("CLAWD_FOREGROUND_NOTICE_TRACE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-38")
        check(directory.mkdirs() || directory.isDirectory)
        File(directory, "01.tsv").writeText(report)
    }
}
