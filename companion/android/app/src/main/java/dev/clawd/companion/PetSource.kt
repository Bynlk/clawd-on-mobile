package dev.clawd.companion

import android.app.Application
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.MessageDigest

internal data class PetSourceOption(val token: String, val label: String, val code: String)
internal data class PetSources(
    val options: List<PetSourceOption>, val selected: String?, val busy: Boolean, val failed: Boolean,
)

// Pin and phone secret are stable across an address update, but not a fresh pairing.
internal fun LanCredentials.petToken(): String {
    val bytes = "pet-source-v1\u0000$pin\u0000$key".toByteArray()
    val hex = "0123456789abcdef"
    return buildString(64) {
        for (b in MessageDigest.getInstance("SHA-256").digest(bytes)) {
            append(hex[(b.toInt() ushr 4) and 15])
            append(hex[b.toInt() and 15])
        }
    }
}

// Reference identity distinguishes A -> B -> A even if a collector skips an update.
internal class PetSelection(val token: String?, val busy: Boolean = false, val failed: Boolean = false) {
    fun resolve(peers: List<LanCredentials>): List<LanCredentials> = when {
        busy -> emptyList()
        token == null -> peers
        else -> listOfNotNull(peers.singleOrNull { it.petToken() == token })
    }
}

internal class PetSourceStore(
    private val scope: CoroutineScope,
    read: () -> String?,
    private val write: (String?) -> Unit,
) {
    // Empty is unavailable. Only an absent file or an explicit "all" means aggregate.
    private val changes = MutableStateFlow(PetSelection("", busy = true))
    val selections = changes.asStateFlow()
    var current by mutableStateOf(changes.value)
        private set

    init {
        scope.launch {
            val selection = withContext(Dispatchers.IO) {
                runCatching {
                    val token = read()
                    require(token == null || token.matches(Regex("[0-9a-f]{64}")))
                    PetSelection(token)
                }.getOrElse { PetSelection("", failed = true) }
            }
            publish(selection)
        }
    }

    private fun publish(selection: PetSelection) {
        current = selection
        changes.value = selection
    }

    fun choose(token: String?) {
        val previous = current
        if (previous.busy || (previous.token == token && !previous.failed)) return
        publish(PetSelection(token, busy = true))
        scope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { write(token) }.isSuccess }
            publish(if (saved) PetSelection(token) else PetSelection(previous.token, failed = true))
        }
    }

    companion object {
        private val instances = java.util.WeakHashMap<Application, PetSourceStore>()
        fun shared(app: Application): PetSourceStore = synchronized(instances) {
            instances.getOrPut(app) {
                val base = File(app.noBackupFilesDir, "pet-source-v1")
                val file = AtomicFile(base)
                PetSourceStore(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), read = {
                    if (!hasPairingFile(base)) null else file.readFully().decodeToString().takeUnless { it == "all" }
                }, write = { token ->
                    val bytes = (token ?: "all").toByteArray()
                    val stream = file.startWrite()
                    try {
                        stream.write(bytes)
                        file.finishWrite(stream)
                    } catch (error: Exception) {
                        file.failWrite(stream)
                        throw error
                    }
                    check(file.readFully().contentEquals(bytes))
                })
            }
        }
    }
}
