package dev.clawd.companion

import android.app.Application
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Persist credentials only. Never save a QR token, grants or session summaries. */
private class LanVault(app: Application) {
    private val file = AtomicFile(File(app.noBackupFilesDir, "lan-v1"))
    private val alias = "companion-lan-v1"

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setKeySize(256).build())
        return generator.generateKey()
    }

    fun load(): List<LanCredentials> {
        val bytes = try { file.readFully() } catch (_: FileNotFoundException) { return emptyList() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
        val json = cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
        return Gson().fromJson(json, Array<LanCredentials>::class.java).toList()
    }

    fun save(peers: List<LanCredentials>) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        check(cipher.iv.size == 12)
        val bytes = cipher.iv + cipher.doFinal(Gson().toJson(peers).toByteArray())
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        check(file.readFully().contentEquals(bytes))
    }
}

internal class LanController(application: Application, private val scope: CoroutineScope) {
    private val vault = LanVault(application)
    private val client = LanClient()
    private var peers = emptyList<LanCredentials>()
    private var ready = false
    private var foreground = false
    private var polling: Job? = null
    private var expiry: Job? = null
    val chat = LanChat(client) { row, write ->
        val current = visibleSessions(devices).find { it.stableKey == row.stableKey }
        if (!foreground || busy || current?.chat == null ||
            (write && (current.chat != "write" || current.activity == "attention"))) null
        else peers.singleOrNull { it.pin == row.deviceId }
    }
    private var snapshot by mutableStateOf(emptyList<LanDevice>())
    var devices: List<LanDevice>
        get() = snapshot
        private set(value) {
            snapshot = value
            chat.drafts.retain(visibleSessions(value))
        }
    var pending by mutableStateOf<LanInvite?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    init {
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { vault.load() } }
            peers = result.getOrElse { error = "storage"; return@launch }
            devices = peers.map { it.device() }
            ready = true
            refresh()
        }
    }

    fun start() {
        foreground = true
        refresh()
    }

    fun stop() {
        foreground = false
        polling?.cancel()
        expiry?.cancel()
        devices = devices.map { it.copy(allowed = false, sessions = emptyList()) }
    }

    // A stalled socket, retry, or concurrent pairing must never extend a share's lifetime.
    private fun scheduleExpiry() {
        expiry?.cancel()
        val first = devices.flatMap { it.sessions }.mapNotNull { it.reply?.expires }.minOrNull() ?: return
        expiry = scope.launch {
            delay((first - System.currentTimeMillis()).coerceAtLeast(1L))
            val now = System.currentTimeMillis()
            devices = devices.map { device ->
                device.copy(sessions = device.sessions.map { session ->
                    if (session.reply != null && session.reply.expires <= now) session.copy(reply = null) else session
                })
            }
            scheduleExpiry()
        }
    }

    fun refresh() {
        if (!foreground || busy || !ready) return
        polling?.cancel()
        polling = scope.launch {
            // A slow or unreachable computer must not delay updates on any other computer.
            peers.forEach { peer ->
                if (devices.any { it.id == peer.pin && it.status == LanStatus.Revoked }) return@forEach
                launch {
                    while (isActive) {
                        val result = withContext(Dispatchers.IO) { runCatching { client.sync(peer) } }
                        val next = result.getOrElse {
                            peer.device(when ((it as? LanFailure)?.reason) {
                                "revoked" -> LanStatus.Revoked
                                "untrusted" -> LanStatus.Untrusted
                                else -> LanStatus.Offline
                            })
                        }
                        devices = devices.map { if (it.id == peer.pin) next else it }
                        scheduleExpiry()
                        if (next.status == LanStatus.Revoked) break
                        delay(5000)
                    }
                }
            }
        }
    }

    fun clearError() { error = null }
    fun cancel() { pending = null }

    fun scan(raw: String) {
        if (busy) return
        clearError()
        pending = try {
            client.parse(raw)
        } catch (e: LanFailure) {
            error = e.reason
            null
        }
    }

    private fun change(operation: suspend () -> Unit) {
        if (busy) return
        if (!ready) { error = "storage"; return }
        busy = true
        clearError()
        polling?.cancel()
        scope.launch {
            try {
                operation()
            } finally {
                busy = false
                refresh()
            }
        }
    }

    fun confirm() {
        val invite = pending ?: return
        change {
            pending = null
            val existing = peers.find { it.pin == invite.pin }
            if (existing != null) {
                val result = withContext(Dispatchers.IO) {
                    runCatching { client.reconnect(existing, invite) }
                }
                val restored = result.getOrElse {
                    error = (it as? LanFailure)?.reason ?: "offline"
                    if (error == "revoked") {
                        devices = devices.map { row ->
                            if (row.id == existing.pin) existing.device(LanStatus.Revoked) else row
                        }
                    }
                    return@change
                }
                val next = peers.map { if (it === existing) restored else it }
                if (withContext(Dispatchers.IO) { runCatching { vault.save(next) }.isFailure }) {
                    error = "storage"
                    return@change
                }
                peers = next
                devices = devices.map { if (it.id == restored.pin) restored.device() else it }
                return@change
            }
            val peer = invite.credentials()
            val name = Build.MODEL.orEmpty().replace(Regex("""[\\/\p{Cc}\p{Cf}]"""), "").take(64).ifBlank { "Android" }
            val result = withContext(Dispatchers.IO) {
                runCatching { client.pair(peer, invite, name) }
            }
            val online = result.getOrElse {
                error = (it as? LanFailure)?.reason ?: "offline"
                return@change
            }
            val next = peers + peer
            val saved = withContext(Dispatchers.IO) {
                runCatching { vault.save(next) }.onFailure { runCatching { client.forget(peer) } }.isSuccess
            }
            if (!saved) { error = "storage"; return@change }
            peers = next
            devices = devices + online
        }
    }

    fun forget(id: String) {
        val peer = peers.find { it.pin == id } ?: return
        change {
            val next = peers - peer
            val saved = withContext(Dispatchers.IO) { runCatching { vault.save(next) }.isSuccess }
            if (!saved) { error = "storage"; return@change }
            peers = next
            chat.forget(id)
            devices = devices.filterNot { it.id == id }
            val failure = withContext(Dispatchers.IO) { runCatching { client.forget(peer) }.exceptionOrNull() }
            if (failure != null && (failure as? LanFailure)?.reason != "revoked") error = "forgetOffline"
        }
    }
}
