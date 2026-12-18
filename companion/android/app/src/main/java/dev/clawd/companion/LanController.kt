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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Persist pairing credentials and explicitly remembered routes. No QR tokens, grants or summaries. */
internal class LanVault(app: Application, private val keyOverride: (() -> SecretKey)? = null) {
    companion object {
        private val files = Any()
        private val version = kotlinx.coroutines.flow.MutableStateFlow(0L)
        val revisions: kotlinx.coroutines.flow.StateFlow<Long> = version
        // Separate from files: a main-thread publication never waits for keystore or disk IO.
        private val revisionLock = Any()
        fun withStableRevision(action: () -> Unit) = synchronized(revisionLock) { action() }
    }
    private val base = File(app.noBackupFilesDir, "lan-v1")
    private val file = AtomicFile(base)
    private val alias = "companion-lan-v1"

    private fun key(create: Boolean): SecretKey {
        keyOverride?.let { return it() }
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setKeySize(256).build())
        return generator.generateKey()
    }

    fun load(): List<LanCredentials> = synchronized(files) {
        if (!hasPairingFile(base)) return emptyList()
        val bytes = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
        val json = cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString(throwOnInvalidSequence = true)
        return LanClient().validateSaved(Gson().fromJson(json, Array<LanCredentials>::class.java).toList())
    }

    fun save(peers: List<LanCredentials>) = synchronized(files) {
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
        withStableRevision { version.value = version.value + 1 }
    }

    fun saveRememberedRelay(peer: LanCredentials, endpoint: RelayEndpoint?, revision: Long): List<LanCredentials> =
        synchronized(files) {
            check(version.value == revision)
            load().rememberRelay(peer, endpoint).also(::save)
        }
}

// A failed open is not proof of absence. AtomicFile may also have a recoverable backup.
internal fun hasPairingFile(base: File): Boolean {
    val files = checkNotNull(base.parentFile?.list())
    return files.any { it == base.name || it == base.name + ".bak" || it == base.name + ".new" }
}

internal enum class PairingLoad { Loading, Failed, Ready }

// A denied rescan must invalidate access even when the new address cannot be saved.
internal suspend fun LanReconnect.persistAddress(
    existing: LanCredentials,
    publish: (LanDevice) -> Unit,
    save: suspend () -> Boolean,
): Boolean {
    require(credentials.pin == existing.pin)
    if (!allowed) publish(existing.device().copy(summaryDenied = true))
    if (!save()) return false
    publish(credentials.device().copy(summaryDenied = !allowed))
    return true
}

internal fun LanDevice.acceptSummary(next: LanDevice, clock: () -> Long): LanDevice {
    require(next.id == id && next.host == host)
    val denied = summaryDenied || (status == LanStatus.Online && !allowed)
    val readAt = when {
        next.status == LanStatus.Online && next.allowed -> clock()
        next.status == LanStatus.Offline && next.transportLost -> summaryReadAtMillis
        else -> null
    }
    return next.copy(summaryDenied = denied && next.status != LanStatus.Online, summaryReadAtMillis = readAt)
}

// A failed address change never supplies a new read time. Only a transport outage
// preserves the previous one, even if the next poll of the old address also fails.
internal fun List<LanDevice>.afterReconnectFailure(peer: LanCredentials, failure: Throwable): List<LanDevice> {
    val failed = peer.failedSync(failure)
    if (failed.transportLost) return this
    return map {
        when {
            it.id != peer.pin -> it
            failed.status == LanStatus.Revoked -> failed
            else -> it.copy(summaryReadAtMillis = null)
        }
    }
}

/** Isolated fixtures replace both removal side effects without receiving pairing secrets. */
internal interface DeviceRemoval {
    fun saveWithout(id: String)
    fun forget(id: String)
}

/** Only peers polled since the last pause or pairing change can establish continuity. */
internal class ForegroundNotices(private val observe: (List<StatusNotices.Kind>) -> Unit) {
    private val model = StatusNotices()
    private val fresh = mutableSetOf<String>()

    fun reset() {
        fresh.clear()
        model.reset()
    }

    fun accepted(pin: String, devices: List<LanDevice>) {
        fresh.add(pin)
        val kinds = model.update(devices.filter { it.id in fresh }).mapNotNull(model::take)
        if (kinds.isNotEmpty()) observe(kinds)
    }
}

internal class LanController(
    application: Application,
    private val scope: CoroutineScope,
    private val loadPeers: (() -> List<LanCredentials>)? = null,
    private val pairingRevision: () -> Long = { LanVault.revisions.value },
    receiptLedger: ReceiptLedger = ledgerFor(application),
    private val syncPeer: ((LanCredentials) -> LanDevice)? = null,
    onStatusNotices: ((List<StatusNotices.Kind>) -> Unit)? = null,
    private val removal: DeviceRemoval? = null,
    private val summaryClock: () -> Long = System::currentTimeMillis,
    sourceStore: PetSourceStore? = null,
    private val noticeClock: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val syncRelay: ((LanCredentials, RelayEndpoint) -> LanDevice)? = null,
    private val relayRoutes: RelayRoutes = RelayRoutes(),
    private val saveRemembered: ((LanCredentials, RelayEndpoint?, Long) -> List<LanCredentials>)? = null,
) {
    val relayChanges get() = relayRoutes.changes
    fun relayPath(id: String): RelayPath? = relayRoutes.current[id]
    fun usesRelay(id: String): Boolean = relayPath(id) != null

    fun relayTarget(id: String): Any? {
        if (busy || !ready) return null
        return peers.singleOrNull { it.pin == id }
    }

    suspend fun takeRelayProfile(id: String, target: Any): RelayImport? {
        val peer = target as? LanCredentials ?: return null
        fun current() = foreground && relayTarget(id) === peer && !usesRelay(id) &&
            devices.singleOrNull { it.id == id }?.let { !it.relayed && it.status == LanStatus.Online } == true
        if (!current()) return null
        val profile = withContext(Dispatchers.IO) { runCatching { client.takeRelayProfile(peer) }.getOrNull() }
        return profile?.takeIf { current() && it.desktopPin == id }
    }

    fun enableRelay(id: String, target: Any, profile: RelayImport, remember: Boolean = false): Boolean {
        val peer = relayTarget(id) as? LanCredentials ?: return false
        if (!foreground || usesRelay(id) || peer !== target || profile.desktopPin != peer.pin ||
            devices.singleOrNull { it.id == id }?.status == LanStatus.Revoked) return false
        if (remember) changeRememberedRelay(peer, profile.endpoint)
        else {
            relayRoutes.enable(peer, profile.endpoint)
            refreshPath(peer)
        }
        return true
    }

    fun disableRelay(id: String, target: Any): Boolean {
        val peer = relayTarget(id) as? LanCredentials ?: return false
        if (!foreground || peer !== target || !usesRelay(id)) return false
        if (peer.rememberedRelay != null) changeRememberedRelay(peer, null)
        else {
            relayRoutes.disable(id)
            refreshPath(peer)
        }
        return true
    }

    private fun changeRememberedRelay(peer: LanCredentials, endpoint: RelayEndpoint?) {
        val revision = pairingRevision()
        change {
            val saved = withContext(Dispatchers.IO) {
                runCatching { saveRemembered?.invoke(peer, endpoint, revision)
                    ?: vault.saveRememberedRelay(peer, endpoint, revision) }
            }.getOrElse {
                error = "storage"
                return@change
            }
            val previous = peers.associateBy { it.pin }
            val visible = devices.associateBy { it.id }
            peers = saved
            relayRoutes.retain(saved)
            devices = saved.map { current ->
                val before = previous[current.pin]
                val beforeRoute = before?.rememberedRelay
                val sameRoute = if (beforeRoute == null) current.rememberedRelay == null
                    else beforeRoute.matches(current.rememberedRelay)
                val prior = visible[current.pin]
                when {
                    before == null || prior == null || !before.samePairing(current) -> current.device()
                    current.pin != peer.pin && !sameRoute -> current.device()
                    else -> prior
                }
            }
            refreshPath(peers.single { it.pin == peer.pin })
        }
    }

    private fun refreshPath(peer: LanCredentials) {
        questionGeneration = Any()
        resetNotices()
        polling?.cancel()
        devices = devices.map {
            if (it.id == peer.pin && it.status != LanStatus.Revoked) {
                peer.device().copy(summaryDenied = it.summaryDenied || it.status == LanStatus.Online && !it.allowed)
            } else it
        }
        refresh()
    }

    private val petStore by lazy { sourceStore ?: PetSourceStore.shared(application) }

    fun petSources(): PetSources {
        val selection = petStore.current
        val rows = devices
        val labels = deviceLabels(rows)
        val options = if (!ready) emptyList() else peers.mapNotNull { peer ->
            val row = rows.singleOrNull { it.id == peer.pin } ?: return@mapNotNull null
            if (row.status == LanStatus.Revoked || row.status == LanStatus.Untrusted) return@mapNotNull null
            PetSourceOption(peer.petToken(), labels.getValue(peer.pin), peer.device().code)
        }
        return PetSources(options, selection.token, selection.busy || busy, selection.failed)
    }

    fun choosePetSource(token: String?) {
        val sources = petSources()
        if (sources.busy || (token != null && sources.options.singleOrNull { it.token == token } == null)) return
        petStore.choose(token)
    }

    private companion object {
        private val ledgers = java.util.WeakHashMap<Application, ReceiptLedger>()

        fun ledgerFor(app: Application) = synchronized(ledgers) {
            ledgers.getOrPut(app) { ReceiptLedger(ReceiptVault(app)) }
        }
    }

    private val vault = LanVault(application)
    private var receiptLoadFailed = false
    private val client = LanClient()
    private var peers = emptyList<LanCredentials>()
    var pairingLoad by mutableStateOf(PairingLoad.Loading)
        private set
    private val ready get() = pairingLoad == PairingLoad.Ready
    private var foreground = false
    private var questionGeneration = Any()
    private val attemptedQuestions = mutableMapOf<Pair<String, String>, Long>()

    internal data class QuestionAccess(val peer: LanCredentials, val route: DecisionRoute?, val generation: Any)

    fun questionAccess(id: String): QuestionAccess? {
        if (!foreground || busy || !ready) return null
        val device = devices.singleOrNull { it.id == id } ?: return null
        if (device.status != LanStatus.Online || !device.allowed) return null
        val peer = peers.singleOrNull { it.pin == id } ?: return null
        val path = relayPath(id)
        if (device.relayed != (path != null)) return null
        val route = path?.let {
            val epoch = device.decisionEpoch?.takeIf(questionId::matches) ?: return null
            if (!it.matches(peer)) return null
            DecisionRoute(it, epoch)
        }
        return QuestionAccess(peer, route, questionGeneration)
    }

    private fun expireQuestionAttempts(now: Long) {
        attemptedQuestions.entries.removeAll { (_, deadline) -> deadline <= now }
    }

    suspend fun questions(id: String, kind: DecisionKind): List<PhoneQuestion>? {
        val access = questionAccess(id) ?: return null
        val revision = pairingRevision()
        val cards = try {
            withContext(Dispatchers.IO) { client.questions(access.peer, kind, access.route) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return null
        }
        if (questionAccess(id) != access || revision != pairingRevision()) return null
        expireQuestionAttempts(android.os.SystemClock.elapsedRealtime())
        return cards.filterNot { (id to it.id) in attemptedQuestions }.onEach { it.access = access }
    }

    suspend fun answerQuestion(id: String, request: PhoneQuestion, draft: QuestionDraft): QuestionAnswer {
        if (request.followUps.isNotEmpty()) return QuestionAnswer.Unavailable
        val answer = draft.encode(request) ?: return QuestionAnswer.Unavailable
        val choice = if (request.multiple || answer.text != null) answer.mask else Integer.numberOfTrailingZeros(answer.mask)
        return sendQuestionDecision(id, request) {
            client.answerQuestion(it.peer, request.id, choice, request.kind, request.multiple, answer.text, it.route)
        }
    }

    suspend fun answerQuestionForm(id: String, request: PhoneQuestion, drafts: List<QuestionDraft>): QuestionAnswer {
        val prompts = request.prompts
        if (request.kind != DecisionKind.Question || prompts.size !in 2..4 || drafts.size != prompts.size) {
            return QuestionAnswer.Unavailable
        }
        val answers = prompts.zip(drafts).map { (prompt, draft) ->
            draft.encode(prompt) ?: return QuestionAnswer.Unavailable
        }
        return sendQuestionDecision(id, request) { client.answerQuestionForm(it.peer, request.id, answers, it.route) }
    }

    private suspend fun sendQuestionDecision(
        id: String, request: PhoneQuestion, send: (QuestionAccess) -> QuestionAnswer,
    ): QuestionAnswer {
        val access = questionAccess(id) ?: return QuestionAnswer.Unavailable
        if (request.access != access) return QuestionAnswer.Unavailable
        val revision = pairingRevision()
        val now = android.os.SystemClock.elapsedRealtime()
        expireQuestionAttempts(now)
        val key = id to request.id
        if (key in attemptedQuestions || attemptedQuestions.size >= 64) return QuestionAnswer.Unavailable
        attemptedQuestions[key] = now + 60_000L
        val outcome = try {
            withContext(Dispatchers.IO) { send(access) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: LanFailure) {
            if (error.reason in setOf("denied", "revoked", "offline", "untrusted")) QuestionAnswer.Unavailable
            else QuestionAnswer.Unknown
        } catch (_: Exception) {
            QuestionAnswer.Unknown
        }
        if (questionAccess(id) != access || revision != pairingRevision())
            return QuestionAnswer.Unknown
        return outcome
    }
    private var polling: Job? = null
    private val recovery = LanRecovery()
    // The optional observation hook stays independent of the user preference.
    private val notices = onStatusNotices?.let(::ForegroundNotices)
    private var window: NoticeWindow? = null
    private var noticeTimer: Job? = null
    var foregroundNotice by mutableStateOf<ForegroundNotice?>(null)
        private set

    fun setForegroundNotices(enabled: Boolean) {
        if (enabled == (window != null)) return
        window = if (enabled) NoticeWindow(noticeClock) else null
        publishNotice()
    }

    private fun resetNotices() {
        notices?.reset()
        window?.reset()
        publishNotice()
    }

    private fun publishNotice() {
        val active = window
        val next = active?.current
        if (next === foregroundNotice) return
        noticeTimer?.cancel()
        noticeTimer = null
        foregroundNotice = next
        if (active == null || next == null) return
        noticeTimer = scope.launch {
            while (window === active && foregroundNotice === next) {
                val remaining = active.remaining(next)
                if (remaining == 0L) {
                    publishNotice()
                    break
                }
                delay(remaining)
            }
        }
    }

    fun takeForegroundNotice(notice: ForegroundNotice): Boolean {
        if (!foreground || !ready || busy || foregroundNotice !== notice) return false
        val taken = window?.take(notice) == true
        publishNotice()
        return taken
    }

    fun dismissForegroundNotice(notice: ForegroundNotice) {
        takeForegroundNotice(notice)
    }
    private var expiry: Job? = null
    val chat = LanChat(client, receiptLedger, { relayPath(it.pin) }) { row, write ->
        val current = visibleSessions(devices).find { it.stableKey == row.stableKey }
        val relayed = usesRelay(row.deviceId)
        if (!foreground || busy || current?.chat == null || current.chatEpoch != row.chatEpoch || current.chat != row.chat ||
            (relayed != (devices.singleOrNull { it.id == row.deviceId }?.relayed == true)) ||
            (relayed && current.chatEpoch == null) ||
            (write && (current.chat != "write" || current.activity == "attention"))) null
        else peers.singleOrNull { it.pin == row.deviceId }
    }
    private var snapshot by mutableStateOf(emptyList<LanDevice>())
    val marks = SessionMarks(application) { row ->
        foreground && !busy && visibleSessions(snapshot).singleOrNull { it.stableKey == row.stableKey } == row
    }
    var devices: List<LanDevice>
        get() = snapshot
        private set(value) {
            snapshot = value
            value.filter(::shouldClearMarks).forEach { marks.clearDevice(it.id) }
            val suspended = value.filter { it.status == LanStatus.Offline || it.status == LanStatus.Connecting }
                .map { it.id }.toSet()
            chat.drafts.retain(visibleSessions(value), suspended)
        }
    var pending by mutableStateOf<LanInvite?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    init { readPairings() }

    fun retryPairingLoad() {
        if (pairingLoad == PairingLoad.Failed) readPairings()
    }

    private fun readPairings() {
        pairingLoad = PairingLoad.Loading
        scope.launch {
            while (true) {
                val revision = pairingRevision()
                val result = withContext(Dispatchers.IO) {
                    runCatching { loadPeers?.let { client.validateSaved(it()) } ?: vault.load() }
                }
                if (revision != pairingRevision()) continue
                peers = result.getOrElse { pairingLoad = PairingLoad.Failed; return@launch }
                relayRoutes.retain(peers)
                devices = peers.map { it.device() }
                pairingLoad = PairingLoad.Ready
                refresh()
                break
            }
        }
    }

    fun start() {
        if (foreground) return
        foreground = true
        retryPairingLoad()
        refresh()
    }

    fun stop() {
        foreground = false
        questionGeneration = Any()
        resetNotices()
        polling?.cancel()
        expiry?.cancel()
        devices = devices.map {
            if (it.status == LanStatus.Online) it.copy(status = LanStatus.Connecting, summaryDenied = !it.allowed, allowed = false,
                sessions = emptyList(), summaryReadAtMillis = null)
            else it.copy(summaryReadAtMillis = null)
        }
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

    fun networkAvailable() {
        if (foreground && !busy && ready && polling?.isActive == true) recovery.available()
    }

    fun refresh() {
        if (!foreground || busy || !ready) return
        polling?.cancel()
        polling = scope.launch {
            // Retry a failed load on foreground entry or manual refresh. A healthy ledger
            // is shared and already initialized, so it never reloads stale disk snapshots.
            try {
                val revoked = devices.filter { it.status == LanStatus.Revoked }.map { it.id }.toSet()
                chat.restore(peers.map { it.pin }.toSet() - revoked)
                if (receiptLoadFailed && error == "storage") error = null
                receiptLoadFailed = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                receiptLoadFailed = true
                error = "storage"
            }
            // A slow or unreachable computer must not delay updates on any other computer.
            peers.forEach { peer ->
                if (devices.any { it.id == peer.pin && it.status == LanStatus.Revoked }) return@forEach
                val path = relayRoutes.current[peer.pin]
                launch {
                    recovery.poll(peer.pin, sync = {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val result = if (path == null) syncPeer?.invoke(peer) ?: client.sync(peer)
                                else {
                                    val endpoint = path.endpointFor(peer)
                                    val routed = syncRelay?.invoke(peer, endpoint)
                                        ?: client.syncThroughRelay(peer, endpoint)
                                    routed.copy(relayed = true, sessions = routed.sessions.map {
                                        val allowedChat = it.chat == "read" || (it.chat == "write" && routed.relayCanWrite)
                                        if (allowedChat && it.chatEpoch?.let(messageId::matches) == true) it.copy(reply = null)
                                        else it.copy(chat = null, chatEpoch = null, reply = null)
                                    })
                                }
                                if (result.id != peer.pin || result.host != peer.host) throw LanFailure("untrusted")
                                result
                            }
                        }
                            .getOrElse { peer.failedSync(it) }
                    }) { next ->
                        if (!foreground || busy || peers.none { it === peer } || relayRoutes.current[peer.pin] !== path) return@poll
                        devices = devices.map { if (it.id == peer.pin) it.acceptSummary(next, summaryClock) else it }
                        scheduleExpiry()
                        // Only accepted poll results advance the model, never timer or UI updates.
                        window?.accepted(peer.pin, devices)
                        publishNotice()
                        notices?.accepted(peer.pin, devices)
                        if (next.status == LanStatus.Revoked) clearReceipts(peer.pin)
                    }
                }
            }
        }
    }

    private suspend fun clearReceipts(pin: String): Boolean = try {
        chat.forget(pin)
        true
    } catch (_: LanFailure) {
        error = "storage"
        false
    }

    fun clearError() { error = null }
    fun cancel() { pending = null }

    fun scan(raw: String) {
        if (!ready || busy) return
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
        resetNotices()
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
                val reconnect = result.getOrElse {
                    error = (it as? LanFailure)?.reason ?: "offline"
                    devices = devices.afterReconnectFailure(existing, it)
                    if (error == "revoked") clearReceipts(existing.pin)
                    return@change
                }
                // Consume a denial before saving the address or waiting for the next poll.
                // The desktop can grant access again while either operation is in flight.
                if (!reconnect.allowed) marks.clearDevice(existing.pin)
                val restored = reconnect.credentials
                val next = peers.map { if (it === existing) restored else it }
                val saved = reconnect.persistAddress(existing, { device ->
                    devices = devices.map { if (it.id == device.id) device else it }
                }) {
                    val success = withContext(Dispatchers.IO) { runCatching { vault.save(next) }.isSuccess }
                    if (success) {
                        relayRoutes.disable(existing.pin)
                        peers = next
                    }
                    success
                }
                if (!saved) error = "storage"
                return@change
            }
            // A new phone secret must never inherit a previous pairing on the same certificate.
            marks.clearDevice(invite.pin)
            if (!clearReceipts(invite.pin)) return@change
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

    fun forget(id: String, target: Any? = relayTarget(id)) {
        val peer = relayTarget(id) as? LanCredentials ?: return
        if (peer !== target) return
        val localOnly = usesRelay(id)
        change {
            val next = peers - peer
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    if (removal == null) vault.save(next) else removal.saveWithout(id)
                }.isSuccess
            }
            if (!saved) { error = "storage"; return@change }
            peers = next
            relayRoutes.disable(id)
            devices = devices.filterNot { it.id == id }
            marks.clearDevice(id)
            clearReceipts(id)
            if (localOnly) return@change
            val failure = withContext(Dispatchers.IO) {
                runCatching {
                    if (removal == null) client.forget(peer) else removal.forget(id)
                }.exceptionOrNull()
            }
            if (failure != null && (failure as? LanFailure)?.reason != "revoked") error = "forgetOffline"
        }
    }
}
