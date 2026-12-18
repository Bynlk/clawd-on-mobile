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
        RelayEndpoint("127.0.0.1", info["port"].asInt, pin, info["route"].asString, secret)

    fun configuration(desktopPin: String): String = info.deepCopy().apply {
        remove("invite")
        addProperty("fingerprint", remove("pin").asString)
        addProperty("dialSecret", remove("secret").asString)
        addProperty("host", "127.0.0.1")
        addProperty("desktopPin", desktopPin)
        addProperty("version", 1)
    }.toString()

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
    @Test(timeout = 40_000) fun relaySendRequiresAnExplicitGrantAndReconcilesTheOriginalReceipt() {
        RelayPeer().use { desktop ->
            val client = LanClient(allowLoopback = true)
            val invite = client.parse(desktop.invite)
            val phone = invite.credentials()
            client.pair(phone, invite, "Fixture")
            desktop.command("grant")
            val route = parseRelayImport(desktop.configuration(phone.pin)).endpoint
            fun <T> through(call: () -> T): T {
                desktop.command("armWrites")
                return call()
            }
            assertFalse(through { client.syncThroughRelay(phone, route) }.relayCanWrite)
            desktop.command("grantWrite")
            val view = through { client.syncThroughRelay(phone, route) }
            assertTrue(view.relayCanWrite)
            val row = view.sessions.single()
            assertEquals("write", row.chat)
            val epoch = checkNotNull(row.chatEpoch)
            val original = "a".repeat(32)
            assertEquals("unknown", through {
                client.sendThroughRelay(phone, row.id, epoch, original, "Fixture message", route)
            })
            assertEquals("failed", through { client.resultThroughRelay(phone, row.id, epoch, "b".repeat(32), route) })
            assertEquals("queued", through { client.resultThroughRelay(phone, row.id, epoch, original, route) })
            desktop.command("denyHistory")
            assertEquals("denied", assertThrows(LanFailure::class.java) {
                through { client.resultThroughRelay(phone, row.id, epoch, original, route) }
            }.reason)
            assertFalse(through { client.syncThroughRelay(phone, route) }.relayCanWrite)
        }
    }

    @Test(timeout = 40_000) fun historyUsesOnlyThePairedRelayAndCurrentReadGrant() {
        RelayPeer().use { desktop ->
            val client = LanClient(allowLoopback = true)
            val invite = client.parse(desktop.invite)
            val phone = invite.credentials()
            client.pair(phone, invite, "Fixture")
            desktop.command("grant")
            val route = desktop.route()
            desktop.command("armHistory")
            assertNull(client.syncThroughRelay(phone, route).sessions.single().chat)
            desktop.command("grantHistory")
            desktop.command("armHistory")
            val view = client.syncThroughRelay(phone, route)
            assertFalse(view.relayCanWrite)
            val row = view.sessions.single()
            assertEquals("read", row.chat)
            val epoch = checkNotNull(row.chatEpoch)
            desktop.command("armHistory")
            assertEquals("Relay history", client.historyThroughRelay(phone, row.id, epoch, null, route).messages.single().text)
            desktop.command("denyHistory")
            desktop.command("armHistory")
            assertEquals("denied", assertThrows(LanFailure::class.java) {
                client.historyThroughRelay(phone, row.id, epoch, null, route)
            }.reason)
        }
    }
    @Test(timeout = 40_000) fun anonymousBackgroundRouteRequiresTheSamePairingAndBothSettings() {
        RelayPeer().use { desktop ->
            val client = LanClient(allowLoopback = true)
            val invite = client.parse(desktop.invite)
            val phone = invite.credentials()
            client.pair(phone, invite, "Test phone")
            desktop.command("grant")
            desktop.command("activity")
            val direct = client.noticeState(phone)
            val routes = RelayRoutes()
            routes.enable(phone, desktop.route())
            val route = routes.current[phone.pin]
            val wrongPairing = LanCredentials(phone.host, phone.port, phone.pin, phone.name, "0".repeat(64))
            assertThrows(RelayIdentityFailure::class.java) { client.noticeState(wrongPairing, route) }
            desktop.command("arm")
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.noticeState(phone, route) }.reason)
            desktop.command("armNotices")
            val via = client.noticeState(phone, route)
            assertEquals(direct.items, via.items)
            assertNotEquals(direct.epoch, via.epoch)
            desktop.command("denyActivity")
            desktop.command("armNotices")
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.noticeState(phone, route) }.reason)
            desktop.command("activity")
            routes.disable(phone.pin)
            assertTrue(routes.current.isEmpty())
            assertEquals(direct.items, client.noticeState(phone).items)
        }
    }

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
            assertThrows(RelayIdentityFailure::class.java) {
                client.syncThroughRelay(phone, desktop.route(pin = invalidPin))
            }
            assertThrows(IOException::class.java) {
                client.syncThroughRelay(phone, desktop.route(secret = invalidPin))
            }

            desktop.command("arm")
            assertEquals("untrusted", assertThrows(LanFailure::class.java) {
                client.syncThroughRelay(LanCredentials(phone.host, phone.port, invalidPin, phone.name, phone.key),
                    desktop.route())
            }.reason)

            desktop.command("arm")
            val imported = parseRelayImport(desktop.configuration(phone.pin))
            assertEquals(phone.pin, imported.desktopPin)
            val routed = client.syncThroughRelay(phone, imported.endpoint)
            assertFalse(routed.relayCanWrite)
            assertEquals(direct.code, routed.code)
            assertEquals(direct.sessions, routed.sessions)

            desktop.command("deny")
            desktop.command("arm")
            val denied = client.syncThroughRelay(phone, desktop.route())
            assertFalse(denied.relayCanWrite)
            assertFalse(denied.allowed)
            assertTrue(denied.sessions.isEmpty())
            desktop.command("revoke")
            assertThrows(IOException::class.java) { client.syncThroughRelay(phone, desktop.route()) }
        }
    }

    @Test fun relayFileRejectsUnknownFieldsDuplicateKeysAndWrongTypes() {
        val file = """{"version":1,"host":"relay.example","port":443,"fingerprint":"${"a".repeat(64)}",
            "route":"${"b".repeat(32)}","dialSecret":"${"c".repeat(64)}","desktopPin":"${"d".repeat(64)}"}"""
        assertEquals("relay.example:443", parseRelayImport(file).endpoint.authority)
        for (invalid in listOf(file.replace("relay.example", "relay.example/path"), file.replace("443", "\"443\""),
            file.replace("\"version\":1", "\"version\":1,\"version\":1"), file.replace("dialSecret", "offerSecret"),
            file.dropLast(1) + ",\"future\":true}", file + "{}")) {
            assertTrue(runCatching { parseRelayImport(invalid) }.isFailure)
        }
    }

    @Test fun relayResponseRejectsChatInformationAndUnavailableBodies() {
        val row = """{"id":"one","agent":"Claude","project":"Projects","title":"Title","updatedAtMillis":1}"""
        fun response(rows: String, extra: String = "", allowed: Boolean = true) =
            JsonParser.parseString("""{"v":1,"ok":true,"name":"Studio","sessions":$rows,"allowed":$allowed$extra}""").asJsonObject
        validateRelaySummary(response("[$row]"))
        assertThrows(IllegalArgumentException::class.java) { validateRelaySummary(response("[$row]", allowed = false)) }
        assertThrows(IllegalArgumentException::class.java) { validateRelaySummary(response("[]", """, "reply":{}""")) }
        assertThrows(IllegalArgumentException::class.java) {
            validateRelaySummary(response("[" + row.dropLast(1) + ""","chat":"read"}]"""))
        }
    }

    @Test fun decisionScopeRequiresAnAuthorizedInteractiveRelayAndExactEpoch() {
        fun response(epoch: String, allowed: Boolean = true) =
            JsonParser.parseString("""{"v":1,"ok":true,"name":"Studio","sessions":[],"allowed":$allowed,"decisionEpoch":"$epoch"}""").asJsonObject
        val valid = response("1".repeat(32))
        validateRelaySummary(valid, interactive = true)
        assertThrows(IllegalArgumentException::class.java) { validateRelaySummary(valid, history = true) }
        assertThrows(IllegalArgumentException::class.java) { validateRelaySummary(valid) }
        assertThrows(IllegalArgumentException::class.java) { validateRelaySummary(response("a".repeat(32), false), interactive = true) }
        assertThrows(IllegalArgumentException::class.java) { validateRelaySummary(response("bad"), interactive = true) }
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
