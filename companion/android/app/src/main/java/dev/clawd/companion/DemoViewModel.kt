package dev.clawd.companion

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import dev.clawd.companion.protocol.Target

/** Deliberately no SavedStateHandle, storage, transport or background delivery. */
internal class DemoViewModel : ViewModel() {
    var current by mutableStateOf<DemoRun?>(null)
        private set

    fun enter() {
        if (current == null) current = DemoRun()
    }

    fun exit(run: DemoRun) {
        if (current !== run) return
        current = null
        run.close()
    }

    override fun onCleared() {
        current?.let(::exit)
    }
}

/** One opt-in demo lifetime. The UI never receives the protocol client itself. */
internal class DemoRun {
    val state = mutableStateOf(DemoState.start())
    val aggregate = mutableStateOf(false)
    val chatOnly = mutableStateOf(false)
    val searching = mutableStateOf(false)
    val query = mutableStateOf("")
    val collapsed = mutableStateOf(emptySet<String>())

    private val targets = state.value.sessions.filter { it.chatCapable }.map { it.target }.toSet()
    private val chat = DemoChat(targets)
    private val snapshots = mutableStateMapOf<Target, ChatSnapshot>()
    private var closed = false

    fun snapshot(target: Target): ChatSnapshot? {
        if (closed || target !in targets || state.value.sessions.none { it.target == target && it.chatAvailable }) {
            return null
        }
        return snapshots[target] ?: chat.snapshot(target)
    }

    private fun update(target: Target, action: (ChatSnapshot) -> ChatSnapshot) {
        if (state.value.selected?.target != target) return
        val current = snapshot(target) ?: return
        if (current.enabled) snapshots[target] = action(current)
    }

    fun edit(target: Target, text: String) = update(target) {
        chat.edit(target, text)
    }

    fun send(target: Target, draft: String, loseReceipt: Boolean) = update(target) {
        if (it.canSend && it.draft == draft) chat.send(target, loseReceipt) else it
    }

    fun resolve(target: Target, message: ChatMessage) = update(target) {
        if (it.messages.lastOrNull() != message) return@update it
        when (message.status) {
            ChatStatus.Queued -> chat.complete(target, message.operationId)
            ChatStatus.Unknown -> chat.recover(target, message.operationId)
            ChatStatus.Completed -> it
        }
    }

    fun revoke(target: Target) = update(target) { chat.revoke(target) }

    fun close() {
        if (closed) return
        closed = true
        chat.close()
        snapshots.clear()
        query.value = ""
    }
}
