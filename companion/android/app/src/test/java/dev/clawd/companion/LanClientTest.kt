package dev.clawd.companion

import com.google.zxing.RGBLuminanceSource
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

// The Android SDK compile classpath excludes java.desktop. The test runs on the host JDK.
internal fun decodeLanGif(bytes: ByteArray): String {
    val image = Class.forName("javax.imageio.ImageIO")
        .getMethod("read", java.io.InputStream::class.java).invoke(null, bytes.inputStream())
    val type = image.javaClass
    val w = type.getMethod("getWidth").invoke(image) as Int
    val h = type.getMethod("getHeight").invoke(image) as Int
    val int = Integer.TYPE
    val pixels = type.getMethod("getRGB", int, int, int, int, IntArray::class.java, int, int)
        .invoke(image, 0, 0, w, h, null, 0, w) as IntArray
    val source = RGBLuminanceSource(w, h, pixels)
    return checkNotNull(readQr(source)) { "Unreadable desktop QR" }
}

private class LanPeer : AutoCloseable {
    private val process = ProcessBuilder("node", "tests/lan-peer.js")
        .directory(File("../..")).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    private val writer = process.outputStream.bufferedWriter()
    private val reader = process.inputStream.bufferedReader()

    fun command(name: String): String {
        writer.write("$name\n")
        writer.flush()
        return checkNotNull(reader.readLine()).also { if (name != "invite") check(it == "ok") }
    }

    fun decode(): String {
        val bytes = Base64.getDecoder().decode(command("invite").substringAfter(","))
        return decodeLanGif(bytes)
    }

    override fun close() {
        writer.close()
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
        reader.close()
        assertEquals(0, process.exitValue())
    }
}

class LanClientTest {
    private val client = LanClient(allowLoopback = true)

    @Test(timeout = 60_000) fun decisionNoticeIsOnlyReadableWithAuthorizedPairedActivity() {
        LanPeer().use { fixture ->
            val invite = client.parse(fixture.decode())
            val phone = invite.credentials()
            client.pair(phone, invite, "Test phone")
            fixture.command("grant")
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.decisionNoticeState(phone) }.reason)
            fixture.command("activity")
            assertEquals("b".repeat(32), client.decisionNoticeState(phone))
            fixture.command("disableActivity")
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.decisionNoticeState(phone) }.reason)
        }
    }

    @Test(timeout = 60_000) fun sharedQuestionRequiresAnAuthorizedPinnedPhoneAndSingleAnswer() {
        LanPeer().use { fixture ->
            val invite = client.parse(fixture.decode())
            val phone = invite.credentials()
            client.pair(phone, invite, "Test phone")
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.questions(phone) }.reason)
            fixture.command("grant")
            val card = client.questions(phone).single()
            assertEquals("bbbbbbbb", card.sessionCode)
            assertEquals("Choose one", card.question)
            assertEquals("Second option", card.options[1].description)
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.answerQuestion(phone, card.id, 0) }.reason)
            assertEquals(QuestionAnswer.Accepted, client.answerQuestion(phone, card.id, 1))
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.answerQuestion(phone, card.id, 1) }.reason)
            assertTrue(client.questions(phone).isEmpty())
        }
    }

    @Test(timeout = 60_000) fun sharedFileReadUsesItsOwnListAndExplicitDecision() {
        LanPeer().use { fixture ->
            val invite = client.parse(fixture.decode())
            val phone = invite.credentials()
            client.pair(phone, invite, "Test phone")
            fixture.command("grant")
            val approval = client.questions(phone, DecisionKind.ReadApproval).single()
            val question = client.questions(phone).single()
            assertEquals(DecisionKind.ReadApproval, approval.kind)
            assertEquals("src/example.txt", approval.question)
            assertEquals(2, approval.choices)
            assertNotEquals(question.id, approval.id)
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.answerQuestion(phone, approval.id, 1) }.reason)
            assertEquals(QuestionAnswer.Accepted, client.answerQuestion(phone, approval.id, 1, approval.kind))
            assertTrue(client.questions(phone, DecisionKind.ReadApproval).isEmpty())
            assertEquals(question.id, client.questions(phone).single().id)
            fixture.command("deny")
            assertEquals("denied", assertThrows(LanFailure::class.java) {
                client.questions(phone, DecisionKind.ReadApproval)
            }.reason)
        }
    }

    @Test(timeout = 60_000) fun codexCommandApprovalHasItsOwnWireAndNoSecondDecision() {
        LanPeer().use { fixture ->
            val invite = client.parse(fixture.decode())
            val phone = invite.credentials()
            client.pair(phone, invite, "Test phone")
            fixture.command("grant")
            val approval = client.questions(phone, DecisionKind.CommandApproval).single()
            assertEquals("Codex", approval.agent)
            assertEquals("Write-Output 'isolated test'", approval.question)
            assertEquals(2, approval.choices)
            assertEquals("denied", assertThrows(LanFailure::class.java) {
                client.answerQuestion(phone, approval.id, 1, DecisionKind.ReadApproval)
            }.reason)
            assertEquals(QuestionAnswer.Accepted, client.answerQuestion(phone, approval.id, 1, approval.kind))
            assertTrue(client.questions(phone, DecisionKind.CommandApproval).isEmpty())
            assertEquals("denied", assertThrows(LanFailure::class.java) {
                client.answerQuestion(phone, approval.id, 1, approval.kind)
            }.reason)
        }
    }

    @Test(timeout = 60_000) fun sharedMultipleChoiceUsesItsOwnSelectionMask() {
        LanPeer().use { fixture ->
            val invite = client.parse(fixture.decode())
            val phone = invite.credentials()
            client.pair(phone, invite, "Test phone")
            fixture.command("grant")
            fixture.command("multiple")
            val card = client.questions(phone).single { it.multiple }
            assertEquals(listOf("First", "Second", "Third"), card.options.map { it.label })
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.answerQuestion(phone, card.id, 1) }.reason)
            assertEquals(QuestionAnswer.Accepted, client.answerQuestion(phone, card.id, 5, multiple = true))
            assertFalse(client.questions(phone).single().multiple)
        }
    }

    @Test(timeout = 60_000) fun customAnswerIsAnExplicitCapabilityAndCommonWireText() {
        LanPeer().use { fixture ->
            val invite = client.parse(fixture.decode())
            val phone = invite.credentials()
            client.pair(phone, invite, "Test phone")
            fixture.command("grant")
            assertFalse(client.questions(phone).single().freeText)
            fixture.command("custom")
            val question = client.questions(phone).single()
            assertTrue(question.freeText)
            assertFalse(question.validCustomAnswer("文".repeat(401)))
            assertFalse(question.validCustomAnswer("第一行\n第二行"))
            assertTrue(question.validCustomAnswer("自定义回答"))
            assertEquals(QuestionAnswer.Accepted, client.answerQuestion(phone, question.id, 0, custom = "自定义回答"))
            assertTrue(client.questions(phone).isEmpty())
        }
    }

    @Test(timeout = 60_000) fun questionFormRequiresEveryAnswerTogether() {
        LanPeer().use { fixture ->
            val invite = client.parse(fixture.decode())
            val phone = invite.credentials()
            client.pair(phone, invite, "Test phone")
            fixture.command("grant")
            fixture.command("form")
            val form = client.questions(phone).single()
            assertEquals(listOf("Choose one", "Choose several"), form.prompts.map { it.question })
            val valid = listOf(FormAnswer(2, null), FormAnswer(5, "追加"))
            assertThrows(IllegalArgumentException::class.java) { client.answerQuestionForm(phone, form.id, valid.take(1)) }
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.answerQuestion(phone, form.id, 1) }.reason)
            assertEquals(QuestionAnswer.Accepted, client.answerQuestionForm(phone, form.id, valid))
            assertTrue(client.questions(phone).single().followUps.isEmpty())
        }
    }

    @Test(timeout = 60_000) fun backgroundNoticeStateRequiresWorkSharingAndRotatesBaseline() {
        LanPeer().use { fixture ->
            val invite = client.parse(fixture.decode())
            val phone = invite.credentials()
            client.pair(phone, invite, "Test phone")
            fixture.command("grant")
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.noticeState(phone) }.reason)
            fixture.command("activity")
            val original = client.noticeState(phone)
            assertEquals(mapOf("one" to NoticeActivity.Attention), original.items)
            assertEquals(original, client.noticeState(phone))
            fixture.command("disableActivity")
            assertEquals("denied", assertThrows(LanFailure::class.java) { client.noticeState(phone) }.reason)
            fixture.command("activity")
            val restored = client.noticeState(phone)
            assertNotEquals(original.epoch, restored.epoch)
            assertEquals(original.items, restored.items)
        }
    }

    @Test fun rejectsNoticeSnapshotsThatCannotSafelyEstablishABaseline() {
        val prefix = """{"v":1,"ok":true,"epoch":"${"a".repeat(32)}","items": """
        val valid = """{"id":"one","activity":"attention"}"""
        fun parse(rows: String, extra: String = "") = parseBackgroundNoticeState(
            com.google.gson.JsonParser.parseString("$prefix$rows$extra}").asJsonObject)
        assertTrue(parse("[]").items.isEmpty())
        assertEquals(NoticeActivity.Attention, parse("[$valid]").items["one"])
        for (rows in listOf("[$valid,$valid]", "[$valid,null]", "{}", "[${valid.replace("attention", "approval")}]",
            "[${valid.replace("\"one\"", "4")}]", "[${(1..65).joinToString { valid.replace("one", "s$it") }}]")) {
            assertThrows(LanFailure::class.java) { parse(rows) }
        }
        assertThrows(LanFailure::class.java) { parse("[]", ",\"text\":\"private\"") }
    }

    @Test(timeout = 60000) fun generatedQrImagesRoundTripWithProductionDecoder() {
        LanPeer().use { peer ->
            val tokens = mutableSetOf<String>()
            repeat(64) {
                val invitation = client.parse(peer.decode())
                assertTrue(tokens.add(invitation.token))
            }
        }
    }

    @Test fun temporaryReplyRequiresGrantMatchingSessionValidBodyAndLiveExpiry() {
        val sessions = listOf(LanSession("one", "codex", "demo", "test", 42))
        val reply = com.google.gson.JsonObject().apply {
            addProperty("sessionId", "one")
            addProperty("updatedAtMillis", 42L)
            addProperty("truncated", false)
            addProperty("text", "x".repeat(2048))
            addProperty("expires", 301000L)
        }
        val obj = com.google.gson.JsonObject().apply {
            addProperty("allowed", true)
            add("reply", reply)
        }
        assertNotNull(authorizedReply(obj, sessions, 1000L))
        assertNull(authorizedReply(obj, sessions, 301000L))
        assertNull(authorizedReply(obj, sessions, 999L))
        assertNull(authorizedReply(obj, emptyList(), 1000L))
        obj.addProperty("allowed", false)
        assertNull(authorizedReply(obj, sessions, 1000L))
        obj.addProperty("allowed", true)
        for (bad in listOf("x".repeat(2049), "x\r", "x\u0000", "x\u007f", "x\u202e", "\ud800", " ")) {
            reply.addProperty("text", bad)
            assertNull(authorizedReply(obj, sessions, 1000L))
        }
    }

    @Test fun phoneCodeHashesTheUtf8KeyText() {
        val peer = LanCredentials("192.168.1.1", 5000, "a".repeat(64), "PC", "0".repeat(64))
        assertEquals("60e05bd1b195", peer.device().code)
    }

    @Test fun malformedPublicOrExpiredCodesAreRejectedBeforeConnecting() {
        fun code(host: String, expires: Long = Long.MAX_VALUE) =
            """{"v":1,"host":"$host","port":5000,"pin":"0000000000000000000000000000000000000000000000000000000000000000","name":"desktop","token":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","expires":$expires}"""
        val production = LanClient()
        for (host in listOf("127.0.0.1", "172.32.0.1", "8.8.8.8", "host", "10.0.01.1", "10.1", "::1", "169.254.1.1"))
            assertThrows(LanFailure::class.java) { production.parse(code(host)) }
        val valid = code("172.31.0.1")
        assertEquals("desktop", production.parse(valid).name)
        for (bad in listOf("", "{", valid + "{}", valid.replace("{", """{"v":1,"""), code("10.0.0.1", 1)))
            assertThrows(LanFailure::class.java) { production.parse(bad) }
    }

    @Test(timeout = 60000) fun desktopQrThroughPinnedTlsWithIndependentComputers() {
        LanPeer().use { a ->
            LanPeer().use { b ->
                val first = client.parse(a.decode())
                val second = client.parse(b.decode())
                val wrong = LanInvite(first.host, first.port, second.pin, first.name, first.token, first.expires)
                assertEquals("untrusted", assertThrows(LanFailure::class.java) {
                    client.pair(wrong.credentials(), wrong, "Phone")
                }.reason)
                val alice = first.credentials()
                val bob = second.credentials()
                assertFalse(client.pair(alice, first, "手机").allowed)
                assertEquals("expired", assertThrows(LanFailure::class.java) {
                    client.pair(first.credentials(), first, "Replay")
                }.reason)
                client.pair(bob, second, "手机")
                a.command("grant")
                assertEquals("测试", client.sync(alice).sessions.single().title)
                val stale = LanCredentials("192.168.0.9", 1, alice.pin, alice.name, alice.key)
                assertEquals("untrusted", assertThrows(LanFailure::class.java) {
                    client.reconnect(stale, second)
                }.reason)
                val current = client.parse(a.decode())
                val accepted = client.reconnect(stale, current)
                assertTrue(accepted.allowed)
                val restored = accepted.credentials
                assertEquals(first.host, restored.host)
                assertEquals(first.port, restored.port)
                assertEquals(alice.device().code, restored.device().code)
                assertTrue(client.sync(restored).allowed)
                assertFalse(client.sync(bob).allowed)
                b.command("grant")
                a.command("share")
                val shared = client.sync(alice).sessions.single()
                val reply = requireNotNull(shared.reply)
                assertTrue(reply.text == "Reply\n\t测试" && reply.truncated && reply.updatedAtMillis == 42L)
                assertFalse(shared.toString().contains(reply.text))
                assertNull(client.sync(bob).sessions.single().reply)
                a.command("clear")
                assertNull(client.sync(alice).sessions.single().reply)
                a.command("share")
                a.command("deny")
                val denied = client.reconnect(stale, client.parse(a.decode()))
                assertTrue(client.sync(alice).sessions.isEmpty())
                a.command("grant")
                assertTrue(client.sync(denied.credentials).allowed)
                assertFalse(denied.allowed)
                assertTrue(client.sync(bob).allowed)
                assertNull(client.sync(alice).sessions.single().reply)
                a.command("stop")
                assertThrows(IOException::class.java) { client.sync(alice) }
                assertEquals(LanStatus.Online, client.sync(bob).status)
                a.command("restart")
                assertEquals(LanStatus.Online, client.sync(alice).status)
                a.command("revoke")
                assertEquals("revoked", assertThrows(LanFailure::class.java) {
                    client.reconnect(stale, client.parse(a.decode()))
                }.reason)
                assertEquals("revoked", assertThrows(LanFailure::class.java) { client.sync(alice) }.reason)
                client.forget(bob)
                assertEquals("revoked", assertThrows(LanFailure::class.java) { client.sync(bob) }.reason)
            }
        }
    }
}
