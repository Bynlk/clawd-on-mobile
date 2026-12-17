package dev.clawd.companion

import android.app.Application
import android.content.Context
import android.os.PowerManager
import com.google.gson.JsonObject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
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

internal class PetStateFeed(context: Context) {
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val vault = LanVault(context.applicationContext as Application)
    private val client = LanClient()

    // Main dispatcher owns the aggregate. Never keep chat history or start LanController here.
    suspend fun collect(onState: (String) -> Unit) {
        var last = "idle"
        fun publish(state: String) {
            if (state != last) {
                last = state
                onState(state)
            }
        }
        LanVault.revisions.onEach { publish("idle") }.collectLatest { generation ->
            val peers = whileLoading { vault.load() }
            val states = MutableList(peers.size) { "idle" }
            coroutineScope {
                peers.forEachIndexed { index, peer ->
                    launch {
                        val poll = PetPoll()
                        while (isActive && generation == LanVault.revisions.value) {
                            if (!power.isInteractive) {
                                states[index] = "idle"
                                publish("idle")
                                delay(500L)
                                continue
                            }
                            val result = withContext(Dispatchers.IO) { runCatching { client.petState(peer) } }
                            ensureActive()
                            if (generation != LanVault.revisions.value) break
                            val (state, interval) = poll.next(result)
                            states[index] = state
                            publish(if (power.isInteractive) dominantPetState(states) else "idle")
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
