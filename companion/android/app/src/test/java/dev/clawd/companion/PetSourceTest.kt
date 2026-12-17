package dev.clawd.companion

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PetSourceTest {
    private val a = LanCredentials("same", 1, "a", "Studio", "key-a")
    private val b = LanCredentials("same", 2, "b", "Studio", "key-b")
    private val selectA = PetSelection(a.petToken())

    @Test fun bindsWholePairingAndNotAddressOrName() {
        val moved = LanCredentials("other", 3, a.pin, "new", a.key)
        val repaired = LanCredentials(a.host, a.port, a.pin, a.name, "new")
        assertEquals(listOf(moved), selectA.resolve(listOf(b, moved)))
        assertTrue(selectA.resolve(listOf(repaired, b)).isEmpty())
        assertTrue(selectA.resolve(listOf(a, a)).isEmpty())
        assertTrue(selectA.resolve(listOf(b)).isEmpty())
        assertEquals(listOf(a, b), PetSelection(null).resolve(listOf(a, b)))
        assertTrue(PetSelection(null, busy = true).resolve(listOf(a, b)).isEmpty())
        assertTrue(a.petToken().matches(Regex("[a-f0-9]{64}")))
    }

    @Test fun storeReloadAndWriteFailureNeverConvertAnExplicitChoiceToAll() = runBlocking {
        withTimeout(5000) {
            var saved: String? = null
            val store = PetSourceStore(this, { saved }, { saved = it })
            suspend fun PetSourceStore.loaded() = selections.first { !it.busy }
            assertNull(store.loaded().token)
            store.choose(a.petToken())
            assertEquals(a.petToken(), store.loaded().token)
            assertEquals(a.petToken(), saved)
            var writable = false
            val restored = PetSourceStore(this, { saved }, { check(writable); saved = it })
            assertEquals(a.petToken(), restored.loaded().token)
            restored.choose(null)
            assertTrue(restored.loaded().failed)
            assertEquals(a.petToken(), restored.current.token)
            writable = true
            restored.choose(a.petToken())
            assertFalse(restored.loaded().failed)
            assertEquals(a.petToken(), saved)
            val damaged = PetSourceStore(this, { "bad" }, { saved = it })
            assertTrue(damaged.loaded().failed)
            assertTrue(damaged.current.resolve(listOf(a, b)).isEmpty())
            damaged.choose(null)
            assertNull(damaged.loaded().token)
            assertNull(saved)
        }
    }

    @Test fun removalAfterResultCheckBeforePublicationCannotEmitOldState() = runBlocking {
        withTimeout(5000) {
            val revisions = MutableStateFlow(1L)
            val reloaded = CompletableDeferred<Unit>()
            val emitted = mutableListOf<String>()
            var checks = 0
            val feed = PetStateFeed(revisions, MutableStateFlow(selectA), {
                if (revisions.value == 1L) listOf(a) else {
                    reloaded.complete(Unit)
                    listOf(b)
                }
            }, { "error" }, {
                // Second interactivity check happens after the response was accepted.
                if (++checks == 2) LanVault.withStableRevision { revisions.value++ }
                true
            })
            val job = launch { feed.collect { emitted.add(it) } }
            try {
                reloaded.await()
                assertTrue(emitted.isEmpty())
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test fun lateSelectedResponseCannotOverrideNewChoiceOrPollUnselectedComputer() = runBlocking {
        withTimeout(7000) {
            val selection = MutableStateFlow(selectA)
            val revisions = MutableStateFlow(1L)
            val calls = Channel<String>(Channel.UNLIMITED)
            val states = Channel<String>(Channel.UNLIMITED)
            val release = CountDownLatch(1)
            val feed = PetStateFeed(revisions, selection, { listOf(a, b) }, { peer ->
                calls.trySend(peer.pin)
                if (peer === a) {
                    release.await(5, TimeUnit.SECONDS)
                    "error"
                } else "working"
            }, { true })
            val job = launch { feed.collect { states.trySend(it) } }
            try {
                assertEquals("a", calls.receive())
                selection.value = PetSelection(b.petToken())
                release.countDown()
                assertEquals("b", calls.receive())
                assertEquals("working", states.receive())
                selection.value = PetSelection("missing")
                assertEquals("idle", states.receive())
                selection.value = PetSelection(b.petToken())
                assertEquals("b", calls.receive())
                assertEquals("working", states.receive())
                revisions.value++
                assertEquals("idle", states.receive())
                assertEquals("b", calls.receive())
            } finally {
                release.countDown()
                job.cancelAndJoin()
            }
        }
    }
}
