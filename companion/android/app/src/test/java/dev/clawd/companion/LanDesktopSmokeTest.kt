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
        check(File(directory, "synced").createNewFile())
        for ((expected, marker) in listOf("running" to "running", "done" to "finished", null to "hidden")) {
            awaitCondition(15) {
                val row = client.sync(peer).sessions.singleOrNull()
                row != null && row.activity == expected && row.reply == null
            }
            check(File(directory, marker).createNewFile())
        }
        awaitCondition(15) { client.sync(peer).sessions.single().reply?.text == "Isolated reply" }
        check(File(directory, "shown").createNewFile())
        awaitCondition(15) { client.sync(peer).sessions.single().reply == null }
        check(File(directory, "cleared").createNewFile())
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
