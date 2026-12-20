package dev.clawd.companion

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Main-thread signal shared by all peer loops. New loops start at the current version. */
internal class LanRecovery {
    private val version = MutableStateFlow(0L)
    private class Slot {
        val lock = Mutex()
        var users = 0
    }
    private val slots = mutableMapOf<String, Slot>()
    fun available() { version.value++ }

    // A cancelled poll may still be reading a blocking TLS socket. Count waiters too,
    // so a second refresh cannot create a fresh lock while the first read drains.
    private suspend fun serialRead(id: String, sync: suspend () -> LanDevice): LanDevice {
        val slot = synchronized(slots) {
            slots.getOrPut(id) { Slot() }.also { it.users++ }
        }
        try {
            return slot.lock.withLock {
                currentCoroutineContext().ensureActive()
                sync()
            }
        } finally {
            synchronized(slots) { if (--slot.users == 0) slots.remove(id) }
        }
    }

    suspend fun poll(
        id: String,
        sync: suspend () -> LanDevice,
        publish: suspend (LanDevice) -> Unit
    ) {
        val retry = LanRetry()
        var seen = version.value
        while (true) {
            currentCoroutineContext().ensureActive()
            val snapshot = serialRead(id, sync)
            currentCoroutineContext().ensureActive()
            publish(snapshot)
            if (snapshot.status == LanStatus.Revoked) return
            val delayMillis = retry.next(snapshot.transportLost)
            // A change during I/O is consumed once after this response. Multiple changes
            // collapse to the latest version, even when a peer was stalled on a socket.
            version.awaitChange(seen, delayMillis)
            seen = version.value
        }
    }

    private suspend fun StateFlow<Long>.awaitChange(seen: Long, delayMillis: Long) {
        withTimeoutOrNull(delayMillis) { first { it != seen } }
    }
}

internal class LanRetry {
    private var interval = 5000L
    fun next(disconnected: Boolean): Long {
        if (!disconnected) interval = 5000L
        val wait = interval
        if (disconnected) interval = (interval * 2).coerceAtMost(60_000L)
        return wait
    }
}
