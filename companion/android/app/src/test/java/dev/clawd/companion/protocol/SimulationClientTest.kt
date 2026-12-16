package dev.clawd.companion.protocol

import com.google.gson.Gson
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.charset.CharacterCodingException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private val gson = Gson()
private val companionRoot = generateSequence(File("").absoluteFile) { it.parentFile }
    .first { it.name == "companion" && File(it, "protocol/fixtures.json").isFile }
private val fixtures = gson.fromJson(File(companionRoot, "protocol/fixtures.json").readText(), JsonObject::class.java)
private inline fun <reified T> fixture(name: String): T = gson.fromJson(fixtures[name], T::class.java)

/** Test-only JSON bridge. Neither Gson nor process creation is part of the Android client. */
private class NodePeer(computer: String) : AutoCloseable {
    private val process = ProcessBuilder("node", "tests/protocol-peer.js", computer)
        .directory(companionRoot).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    private val input = process.outputStream.bufferedWriter(Charsets.UTF_8)
    private val output = process.inputStream.bufferedReader(Charsets.UTF_8)
    private val reader = Executors.newSingleThreadExecutor()

    fun exchange(message: Any): JsonObject {
        input.write(gson.toJson(message))
        input.newLine()
        input.flush()
        val line = reader.submit<String> { output.readLine() }.get(5, TimeUnit.SECONDS)
        return gson.fromJson(checkNotNull(line), JsonObject::class.java)
    }

    override fun close() {
        try {
            input.close()
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
        } finally {
            if (process.isAlive) process.destroyForcibly()
            reader.shutdownNow()
            output.close()
        }
    }
}

class SimulationClientTest {
    private val welcome = fixture<Welcome>("welcome")
    private val session = welcome.sessions.single()
    private val target = session.target
    private val client = SimulationClient(target.computer, welcome.device)

    private fun connect(response: Welcome = welcome) = client.accept(client.hello(), response)
    private fun send() = client.send(target, "op-1", "hello", deadline = 2000, now = 1000)
    private fun reject(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { block() }

    @Test fun nodePeersKeepSameNamedProjectsSeparateAndRecoverALostReceipt() {
        for (computer in listOf("pc-a", "pc-b")) NodePeer(computer).use { peer ->
            val local = SimulationClient(computer, welcome.device)
            val bound = target.copy(computer = computer)
            fun roundTrip(request: Any, expectedRequest: String, expectedResponse: String): JsonObject {
                if (computer == "pc-a") assertEquals(fixtures[expectedRequest], gson.toJsonTree(request))
                val response = peer.exchange(request)
                if (computer == "pc-a") assertEquals(fixtures[expectedResponse], response)
                return response
            }
            fun handshake() {
                val hello = local.hello()
                val response = roundTrip(hello, "hello", "welcome")
                val negotiated = gson.fromJson(response, Welcome::class.java)
                assertEquals("Atlas", negotiated.sessions.single().project)
                assertEquals(bound, negotiated.sessions.single().target)
                local.accept(hello, negotiated)
            }
            fun query(expected: String): String {
                val query = local.query(bound, "op-1")
                val result = roundTrip(query, "query", expected)
                return local.accept(query, gson.fromJson(result, Receipt::class.java))
            }
            handshake()
            val other = bound.copy(computer = if (computer == "pc-a") "pc-b" else "pc-a")
            reject { local.send(other, "op-1", "hello", 2000, 1000) }
            val sent = local.send(bound, "op-1", "hello", 2000, 1000)
            // The harness observes the receipt but withholds it from the simulated phone.
            roundTrip(sent, "send", "queued")
            local.disconnect()
            assertEquals("disconnected", peer.exchange(mapOf("type" to "disconnect"))["type"].asString)
            reject { local.query(bound, "op-1") }
            handshake()
            reject { local.send(bound, "op-1", "hello", 2000, 1000) }
            assertEquals("queued", query("queued"))
            assertEquals("finished", peer.exchange(mapOf("type" to "finish"))["type"].asString)
            assertEquals("completed", query("completed"))
            val replay = local.replay(bound)
            val result = roundTrip(replay, "replay", "events")
            val events = local.accept(replay, gson.fromJson(result, Events::class.java))
            assertEquals(listOf("queued", "running", "completed"), events.map { it.status })
            assertEquals("hello from $computer", events.last().reply)
            val next = local.replay(bound)
            assertEquals(3L, next.after)
            assertEquals(emptyList<Event>(), local.accept(next, gson.fromJson(peer.exchange(next), Events::class.java)))
        }
    }

    @Test fun missingDeliveryRemainsQueryOnlyAcrossReconnect() {
        connect()
        val lost = send()
        client.disconnect()
        connect()
        reject { client.accept(lost, fixture<Receipt>("queued")) }
        val query = client.query(target, "op-1")
        val unknown = fixture<Receipt>("queued").copy(status = "unknown")
        assertEquals("unknown", client.accept(query, unknown))
        reject { send() }
        reject { client.send(target, "op-1", "changed", 3000, 1000) }
        assertEquals("op-1", client.query(target, "op-1").operationId)
    }

    @Test fun staleQueriesAndLateReceiptsCannotRollBackCompletion() {
        connect()
        send()
        val old = client.query(target, "op-1")
        val recent = client.query(target, "op-1")
        val queued = fixture<Receipt>("queued")
        val completed = fixture<Receipt>("completed")
        assertEquals("completed", client.accept(recent, completed))
        reject { client.accept(old, queued) }
        connect()
        val check = client.query(target, "op-1")
        reject { client.accept(check, queued) }
        reject { client.accept(check, queued.copy(status = "failed")) }
        assertEquals("completed", client.accept(check, completed))
    }

    @Test fun handshakeRejectsIncompatibleOrAmbiguousIdentitiesAndClearsOldGrants() {
        for (bad in listOf(
            welcome.copy(major = 2), welcome.copy(minor = 1), welcome.copy(hostApi = 2),
            welcome.copy(device = "phone-2"), welcome.copy(sessions = listOf(session, session)),
            welcome.copy(sessions = listOf(session.copy(target = target.copy(computer = "pc-b")))),
        )) {
            connect()
            reject { connect(bad) }
            reject { send() }
        }
        val old = client.hello()
        val current = client.hello()
        reject { client.accept(old, welcome) }
        client.accept(current, welcome)
        send()
    }

    @Test fun readOnlyAllowsQueriesButNeverNewWritesAndRevocationStopsReads() {
        connect()
        send()
        connect(welcome.copy(sessions = listOf(session.copy(capabilities = listOf("read", "future")))))
        reject { client.send(target, "op-2", "hello", 2000, 1000) }
        client.query(target, "op-1")
        client.replay(target)
        connect(welcome.copy(sessions = emptyList()))
        reject { client.query(target, "op-1") }
        reject { client.replay(target) }
        connect(welcome.copy(sessions = listOf(session.copy(capabilities = listOf("send")))))
        reject { client.send(target, "op-2", "hello", 2000, 1000) }
    }

    @Test fun everyTargetFieldAndOperationIdMustMatchEvenAfterRestart() {
        connect()
        val request = send()
        val receipt = fixture<Receipt>("queued")
        for (wrong in listOf(
            target.copy(computer = "pc-b"), target.copy(environment = "wsl"),
            target.copy(agent = "claude"), target.copy(profile = "other"),
            target.copy(session = "thread-2"), target.copy(generation = 2),
        )) {
            reject { client.send(wrong, "op-2", "hello", 2000, 1000) }
            reject { client.accept(request, receipt.copy(target = wrong)) }
        }
        reject { client.accept(request, receipt.copy(operationId = "op-2")) }
        reject { client.accept(request, receipt.copy(status = "delivered")) }
        assertEquals("queued", client.accept(request, receipt))
        reject { client.accept(request, receipt) }
        val restarted = target.copy(generation = 2)
        connect(welcome.copy(sessions = listOf(session.copy(target = restarted))))
        reject { client.query(target, "op-1") }
        reject { client.query(restarted, "op-1") }
        reject { client.send(restarted, "op-1", "hello", 2000, 1000) }
    }

    @Test fun invalidTailNeverAdvancesCursorOrConsumesEarlierEvents() {
        connect()
        val batch = fixture<Events>("events")
        val first = batch.events.first()
        val replay = client.replay(target)
        reject { client.accept(replay, batch.copy(target = target.copy(generation = 2))) }
        reject { client.accept(replay, batch.copy(cursor = 4)) }
        reject { client.accept(replay, batch.copy(events = listOf(first, batch.events.last()))) }
        reject { client.accept(replay, batch.copy(events = listOf(first, first.copy(seq = 2)), cursor = 2)) }
        val retry = client.replay(target)
        assertEquals(0L, retry.after)
        reject { client.accept(replay, batch) }
        assertEquals(batch.events, client.accept(retry, batch))
        val next = client.replay(target)
        reject { client.accept(next, batch.copy(events = listOf(first.copy(seq = 4)), cursor = 4)) }
        assertEquals(3L, client.replay(target).after)
    }

    @Test fun invalidRequestsNeverReserveAnOperationId() {
        connect()
        reject { client.send(target, "bad id", "test", 2000, 1000) }
        reject { client.send(target, "op-1", "test", 1000, 1000) }
        for (bad in listOf("  ", "\u0000", "字".repeat(1366))) {
            reject { client.send(target, "op-1", bad, 2000, 1000) }
        }
        assertThrows(CharacterCodingException::class.java) {
            client.send(target, "op-1", "\uD800", 2000, 1000)
        }
        send()
    }
}

/** Feed the exact same Kotlin requests to the APK's peer and an independent Node process. */
class LocalPeerParityTest {
    @Test fun twoSimultaneousPeersMatchAcrossALostReceiptAndCursorReplay() {
        NodePeer("pc-a").use { a ->
            NodePeer("pc-b").use { b ->
                val base = fixture<Welcome>("welcome").sessions.single()
                val bindings = listOf("pc-a" to a, "pc-b" to b)
                val clients = bindings.map { (computer, _) -> SimulationClient(computer, "phone-1") }
                val targets = bindings.map { (computer, _) -> base.target.copy(computer = computer) }
                val peers = targets.map { LocalPeer(it, "phone-1", base.project) }
                fun compare(i: Int, request: Any, reply: Any) {
                    assertEquals(gson.toJsonTree(reply), bindings[i].second.exchange(request))
                }
                fun handshake(i: Int) {
                    val hello = clients[i].hello()
                    val welcome = peers[i].hello(hello)
                    compare(i, hello, welcome)
                    clients[i].accept(hello, welcome)
                }
                bindings.indices.forEach(::handshake)
                val id = "same-operation"
                val writes = clients.mapIndexed { i, client ->
                    client.send(targets[i], id, "第" + (i + 1) + "台电脑\n请核对 📂", 2000, 1000)
                }
                for (i in bindings.indices) {
                    val other = writes[1 - i]
                    assertThrows(IllegalArgumentException::class.java) { peers[i].send(other) }
                    assertEquals("WRONG_TARGET", bindings[i].second.exchange(other)["code"].asString)
                    compare(i, writes[i], peers[i].send(writes[i]))
                    // A duplicate in transit must not create another job or event.
                    compare(i, writes[i], peers[i].send(writes[i]))
                    assertEquals(1, peers[i].deliveries)
                    clients[i].disconnect()
                    peers[i].disconnect()
                    assertEquals("disconnected", bindings[i].second.exchange(mapOf("type" to "disconnect"))["type"].asString)
                }
                for (i in bindings.indices.reversed()) {
                    peers[i].finish(id)
                    val result = bindings[i].second.exchange(mapOf("type" to "finish"))
                    assertEquals("finished", result["type"].asString)
                    handshake(i)
                    val client = clients[i]
                    val query = client.query(targets[i], id)
                    val receipt = peers[i].query(query)
                    compare(i, query, receipt)
                    assertEquals("completed", client.accept(query, receipt))
                    repeat(2) { page ->
                        val replay = client.replay(targets[i])
                        val batch = peers[i].replay(replay)
                        compare(i, replay, batch)
                        val events = client.accept(replay, batch)
                        if (page == 0) {
                            assertEquals(3, events.size)
                            assertEquals("hello from " + targets[i].computer, events.last().reply)
                        } else assertEquals(emptyList<Event>(), events)
                    }
                    assertEquals(1, peers[i].deliveries)
                }
            }
        }
    }
}
