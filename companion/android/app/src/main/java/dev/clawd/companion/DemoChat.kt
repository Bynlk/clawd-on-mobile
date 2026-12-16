package dev.clawd.companion

import dev.clawd.companion.protocol.LocalPeer
import dev.clawd.companion.protocol.MAX_OPERATIONS
import dev.clawd.companion.protocol.SimulationClient
import dev.clawd.companion.protocol.Target
import dev.clawd.companion.protocol.validMessage
import java.util.concurrent.atomic.AtomicLong

enum class ChatStatus { Queued, Unknown, Completed }

data class ChatMessage(
    val operationId: String,
    val text: String,
    val status: ChatStatus,
    val reply: String? = null,
)

data class ChatSnapshot(
    val draft: String = "",
    val messages: List<ChatMessage> = emptyList(),
    val enabled: Boolean = false,
) {
    val validDraft = validMessage(draft)
    val full = messages.size >= MAX_OPERATIONS
    val canSend = enabled && validDraft && !full &&
        (messages.isEmpty() || messages.last().status == ChatStatus.Completed)
}

// A stale callback from an earlier demo must never match a new operation.
private val operationSequence = AtomicLong()

/** UI-thread only. One conversation per explicitly granted identity, including run generation. */
class DemoChat(targets: Set<Target>) {
    private val conversations = targets.associateWith { Conversation(it) }.toMutableMap()

    fun snapshot(target: Target): ChatSnapshot = conversations[target]?.snapshot() ?: ChatSnapshot()

    fun edit(target: Target, text: String): ChatSnapshot {
        conversations[target]?.draft = text
        return snapshot(target)
    }

    fun send(target: Target, loseReceipt: Boolean = false): ChatSnapshot {
        conversations[target]?.send(loseReceipt)
        return snapshot(target)
    }

    fun complete(target: Target, operationId: String): ChatSnapshot {
        conversations[target]?.resolve(operationId, ChatStatus.Queued)
        return snapshot(target)
    }

    fun recover(target: Target, operationId: String): ChatSnapshot {
        conversations[target]?.resolve(operationId, ChatStatus.Unknown)
        return snapshot(target)
    }

    fun revoke(target: Target): ChatSnapshot {
        conversations.remove(target)?.dispose()
        return snapshot(target)
    }

    fun close() {
        conversations.values.forEach { it.dispose() }
        conversations.clear()
    }

    private class Conversation(val target: Target) {
        private val client = SimulationClient(target.computer, "phone-1")
        private val peer = LocalPeer(target, "phone-1", "clawd-app")
        private val messages = mutableListOf<ChatMessage>()
        var draft = ""

        init { connect() }

        private fun connect() {
            val hello = client.hello()
            client.accept(hello, peer.hello(hello))
        }

        fun snapshot() = ChatSnapshot(draft, messages.toList(), enabled = true)

        fun send(loseReceipt: Boolean) {
            if (!snapshot().canSend) return
            val id = "op-" + operationSequence.incrementAndGet()
            val request = client.send(target, id, draft, deadline = 2000, now = 1000)
            val receipt = peer.send(request)
            val status = if (loseReceipt) {
                client.disconnect()
                peer.disconnect()
                peer.finish(id)
                ChatStatus.Unknown
            } else {
                check(client.accept(request, receipt) == "queued")
                ChatStatus.Queued
            }
            messages.add(ChatMessage(id, draft, status))
            draft = ""
        }

        fun resolve(id: String, expected: ChatStatus) {
            val last = messages.lastOrNull() ?: return
            if (last.operationId != id || last.status != expected) return
            when (expected) {
                ChatStatus.Queued -> peer.finish(id)
                ChatStatus.Unknown -> {
                    connect()
                    val query = client.query(target, id)
                    if (client.accept(query, peer.query(query)) != "completed") return
                }
                ChatStatus.Completed -> return
            }
            // Only one write can be pending. Its three events always fit in one replay page.
            val replay = client.replay(target)
            val events = client.accept(replay, peer.replay(replay))
            val reply = events.singleOrNull { it.operationId == id && it.status == "completed" }?.reply ?: return
            messages[messages.lastIndex] = last.copy(status = ChatStatus.Completed, reply = reply)
        }

        fun dispose() {
            client.disconnect()
            peer.revoke()
            messages.clear()
            draft = ""
        }
    }
}
