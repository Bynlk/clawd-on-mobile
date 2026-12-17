package dev.clawd.companion

import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in only. The isolated Electron runner owns the directory and desktop actions. */
class DesktopLanJourney {
    private fun awaitCondition(seconds: Int, condition: () -> Boolean) {
        repeat(seconds * 2) {
            if (condition()) return
            Thread.sleep(500)
        }
        check(condition()) { "Desktop step timed out" }
    }

    @Test(timeout = 125000) fun pairReadAndRevoke() {
        val path = System.getenv("CLAWD_LAN_JOURNEY")
        assumeTrue(!path.isNullOrBlank())
        val directory = File(requireNotNull(path))
        require(directory.isAbsolute)
        val gif = File(directory, "qr.gif")
        awaitCondition(60) { gif.isFile && gif.length() > 0 }
        val client = LanClient()
        val invite = client.parse(decodeLanGif(gif.readBytes()))
        val peer = invite.credentials()
        client.pair(peer, invite, "Android JVM")
        awaitCondition(20) {
            try {
                client.sync(peer).sessions.any { it.agent == "codex" && it.project == "Workspace" && it.activity == null }
            } catch (_: java.io.IOException) {
                false // Utility process is deliberately restarted after pairing.
            }
        }
        check(client.sync(peer).sessions.single().chatEpoch == null)
        check(File(directory, "synced").createNewFile())
        for ((expected, marker) in listOf("running" to "running", "done" to "finished")) {
            awaitCondition(15) {
                val row = client.sync(peer).sessions.singleOrNull()
                row != null && row.activity == expected && row.reply == null
            }
            check(File(directory, marker).createNewFile())
        }
        val sessionId = client.sync(peer).sessions.single().id
        fun checkSend(activity: String?, operation: String, status: String, marker: String) {
            awaitCondition(15) {
                val row = client.sync(peer).sessions.single()
                row.id == sessionId && row.chat == "write" && row.activity == activity && row.reply == null
            }
            // Bypass the UI guard to verify desktop enforcement even with a stale client.
            check(client.send(peer, sessionId, requireNotNull(client.sync(peer).sessions.single().chatEpoch), operation.repeat(32), "isolated") == status)
            check(File(directory, marker).createNewFile())
        }
        checkSend("attention", "c", "failed", "blocked")
        checkSend("done", "d", "queued", "resumed")
        checkSend(null, "e", "failed", "hidden")
        awaitCondition(15) { client.sync(peer).sessions.single().reply?.text == "Isolated reply" }
        check(File(directory, "shown").createNewFile())
        awaitCondition(15) { client.sync(peer).sessions.single().reply == null }
        check(File(directory, "cleared").createNewFile())
        fun session() = client.sync(peer).sessions.single()
        fun mode() = session().chat
        fun stableEpoch(): String {
            val epoch = requireNotNull(session().chatEpoch)
            check(messageId.matches(epoch) && session().chatEpoch == epoch)
            return epoch
        }
        val op = "a".repeat(32)
        awaitCondition(15) { mode() == "read" }
        val readEpoch = stableEpoch()
        Thread.sleep(1000)
        val latest = client.history(peer, sessionId, readEpoch)
        check(latest.messages.last().text == "Reply 54")
        check(client.history(peer, sessionId, readEpoch, requireNotNull(latest.before)).messages.isNotEmpty())
        check(runCatching { client.send(peer, sessionId, readEpoch, op, "isolated") }.exceptionOrNull() is LanFailure)
        check(File(directory, "history").createNewFile())
        awaitCondition(15) { client.history(peer, sessionId, readEpoch).messages.last().text == "New reply" }
        check(File(directory, "updated").createNewFile())
        awaitCondition(15) { mode() == "write" }
        val writeEpoch = stableEpoch()
        check(writeEpoch != readEpoch)
        Thread.sleep(1000)
        // A delayed request from the previous grant must not inherit the new write capability.
        fun expectDenied(request: () -> Unit) {
            val error = runCatching { request() }.exceptionOrNull()
            check(error is LanFailure && error.reason == "denied")
        }
        expectDenied { client.history(peer, sessionId, readEpoch) }
        expectDenied { client.send(peer, sessionId, readEpoch, "f".repeat(32), "isolated") }
        repeat(2) { check(client.send(peer, sessionId, writeEpoch, op, "isolated") == "queued") }
        expectDenied { client.result(peer, sessionId, readEpoch, op) }
        check(client.result(peer, sessionId, writeEpoch, op) == "queued")
        check(File(directory, "sent").createNewFile())
        awaitCondition(15) { mode() == null }
        check(session().chatEpoch == null)
        check(File(directory, "ended").createNewFile())
        val claude = File(directory, "claude").exists()
        if (claude || File(directory, "codex").exists()) {
            val agent = if (claude) "claude-code" else "codex"
            awaitCondition(20) {
                client.sync(peer).sessions.singleOrNull()?.let { it.agent == agent && it.chat == "write" } == true
            }
            val live = session()
            val liveId = live.id
            val liveEpoch = requireNotNull(live.chatEpoch)
            check(liveId != sessionId)
            val original = client.history(peer, liveId, liveEpoch).messages
            check(original.any { it.text.startsWith(if (claude) "isolated smoke " else "isolated first turn") })
            check(original.last().text.startsWith(if (claude) "local reply " else "first reply"))
            val prompt = "isolated mobile followup"
            val operation = "b".repeat(32)
            check(client.send(peer, liveId, liveEpoch, operation, prompt) == "queued")
            awaitCondition(15) {
                val messages = client.history(peer, liveId, liveEpoch).messages
                messages.size > original.size && messages.any { it.text == prompt } &&
                    messages.last().role == "assistant" && messages.last().text.startsWith("local reply ")
            }
            check(File(directory, "received").createNewFile())
        }
        awaitCondition(20) {
            try {
                client.sync(peer)
                false
            } catch (e: LanFailure) {
                if (e.reason != "revoked") throw e
                true
            }
        }
        check(File(directory, "done").createNewFile())
    }
}
