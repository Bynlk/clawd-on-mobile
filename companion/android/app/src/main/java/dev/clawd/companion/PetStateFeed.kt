package dev.clawd.companion

import android.app.Application
import android.content.Context
import android.os.PowerManager
import com.google.gson.JsonObject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onEach

// bb0f7767 src/state-priority.js. Ties retain the first paired computer.
private val priority = mapOf("error" to 8, "notification" to 7, "sweeping" to 6,
    "attention" to 5, "carrying" to 4, "juggling" to 4, "working" to 3,
    "thinking" to 2, "idle" to 1)

internal fun parsePetState(obj: JsonObject): String {
    require(obj.keySet() == setOf("v", "ok", "state"))
    val value = obj.getAsJsonPrimitive("state")
    require(value.isString && value.asString in priority)
    return value.asString
}

internal fun dominantPetState(states: List<String>): String =
    states.maxByOrNull { priority[it] ?: 0 }?.takeIf { it in priority } ?: "idle"

internal class PetPoll {
    private var failures = 0

    // A reachable desktop may re-enable activity at any time. Only back off on
    // transport failures or an invalid pairing, never on a current grant decision.
    fun next(result: Result<String>): Pair<String, Long> {
        val denied = (result.exceptionOrNull() as? LanFailure)?.reason == "denied"
        val state = result.getOrNull() ?: "idle"
        failures = if (result.isSuccess || denied) 0 else (failures + 1).coerceAtMost(4)
        return state to when {
            failures > 0 -> 1500L shl failures
            state == "idle" -> 2500L
            else -> 1500L
        }
    }
}

internal class PetStateFeed(
    private val revisions: StateFlow<Long>,
    private val selections: StateFlow<PetSelection>,
    private val load: () -> List<LanCredentials>,
    private val read: (LanCredentials) -> String,
    private val interactive: () -> Boolean,
) {
    constructor(context: Context) : this(
        LanVault.revisions,
        PetSourceStore.shared(context.applicationContext as Application).selections,
        LanVault(context.applicationContext as Application)::load,
        LanClient()::petState,
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)::isInteractive,
    )

    // Main dispatcher owns the aggregate. Never keep chat history or start LanController here.
    suspend fun collect(onState: (String) -> Unit) {
        var last = "idle"
        fun publish(state: String) {
            if (state != last) {
                last = state
                onState(state)
            }
        }
        revisions.combine(selections) { revision, source -> revision to source }
            .onEach { publish("idle") }.collectLatest { (generation, selection) ->
            fun current() = generation == revisions.value && selections.value === selection
            if (selection.busy || !current()) return@collectLatest
            val peers = selection.resolve(whileLoading(load))
            val states = MutableList(peers.size) { "idle" }
            coroutineScope {
                peers.forEachIndexed { index, peer ->
                    launch {
                        val poll = PetPoll()
                        while (isActive && current()) {
                            if (!interactive()) {
                                states[index] = "idle"
                                publish("idle")
                                delay(500L)
                                continue
                            }
                            val result = withContext(Dispatchers.IO) {
                                if (!current()) null else runCatching { read(peer) }
                            } ?: break
                            ensureActive()
                            if (!current()) break
                            val (state, interval) = poll.next(result)
                            states[index] = state
                            val next = if (interactive()) dominantPetState(states) else "idle"
                            LanVault.withStableRevision {
                                if (current()) publish(next)
                            }
                            delay(interval)
                        }
                    }
                }
            }
        }
    }

    private suspend fun whileLoading(read: () -> List<LanCredentials>): List<LanCredentials> {
        while (true) {
            withContext(Dispatchers.IO) { runCatching(read).getOrNull() }?.let { return it }
            delay(15000)
        }
    }
}
