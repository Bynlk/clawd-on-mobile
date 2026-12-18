package dev.clawd.companion

import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

private class RelayPeer : AutoCloseable {
    private val process = ProcessBuilder("node", "tests/relay-peer.js")
        .directory(File("../..")).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    private val writer = process.outputStream.bufferedWriter()
    private val reader = process.inputStream.bufferedReader()
    private val info = JsonParser.parseString(checkNotNull(reader.readLine())).asJsonObject
    val invite = info["invite"].asString

    fun route(pin: String = info["pin"].asString, secret: String = info["secret"].asString) =
        LoopbackRelay(info["port"].asInt, pin, info["route"].asString, secret)

    fun command(value: String) {
        writer.write("$value\n")
        writer.flush()
        assertEquals("ok", reader.readLine())
    }

    override fun close() {
        writer.close()
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor(5, TimeUnit.SECONDS)
        }
        reader.close()
        assertEquals(0, process.exitValue())
    }
}

class RelayTransportTest {
    @Test(timeout = 40_000) fun pairedDesktopKeepsIndependentPinsAndPermissionsOverRelay() {
        RelayPeer().use { desktop ->
            val client = LanClient(allowLoopback = true)
            val invite = client.parse(desktop.invite)
            val phone = invite.credentials()
            assertFalse(client.pair(phone, invite, "Test phone").allowed)
            desktop.command("grant")
            val direct = client.sync(phone)
            assertEquals("Isolated relay summary", direct.sessions.single().title)

            val invalidPin = "0".repeat(64)
            assertEquals("untrusted", assertThrows(LanFailure::class.java) {
                client.syncThroughRelay(phone, desktop.route(pin = invalidPin))
            }.reason)
            assertThrows(IOException::class.java) {
                client.syncThroughRelay(phone, desktop.route(secret = invalidPin))
            }

            desktop.command("arm")
            assertEquals("untrusted", assertThrows(LanFailure::class.java) {
                client.syncThroughRelay(LanCredentials(phone.host, phone.port, invalidPin, phone.name, phone.key),
                    desktop.route())
            }.reason)

            desktop.command("arm")
            val routed = client.syncThroughRelay(phone, desktop.route())
            assertEquals(direct.code, routed.code)
            assertEquals(direct.sessions, routed.sessions)

            desktop.command("deny")
            desktop.command("arm")
            val denied = client.syncThroughRelay(phone, desktop.route())
            assertFalse(denied.allowed)
            assertTrue(denied.sessions.isEmpty())
            desktop.command("revoke")
            assertThrows(IOException::class.java) { client.syncThroughRelay(phone, desktop.route()) }
        }
    }

    @Test fun strictUpgradeLeavesInnerBytesUnread() {
        val header = "HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: clawd-relay-v1"
        val stream = "$header\r\n\r\ninner-payload".byteInputStream(Charsets.US_ASCII)
        requireRelayUpgrade(stream)
        assertEquals("inner-payload", stream.readBytes().toString(Charsets.US_ASCII))
        for (bad in listOf(header.replace("101", "200"), header.replace("clawd-relay-v1", "wrong"),
            "$header\r\nuPgRaDe: clawd-relay-v1", "$header\r\nContent-Length: 0", "$header\r\n folded: field",
            "$header\r\nX-Long: ${"x".repeat(4096)}")) {
            assertThrows(IOException::class.java) { requireRelayUpgrade("$bad\r\n\r\n".byteInputStream()) }
        }
        assertThrows(IOException::class.java) { requireRelayUpgrade(header.byteInputStream()) }
    }
}
