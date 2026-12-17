package dev.clawd.companion

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PairingLoadTest {
    @get:Rule val temp = TemporaryFolder()
    private val client = LanClient()
    private fun peer(host: String = "192.168.1.2", port: Int = 3333, pin: String = "b".repeat(64),
        name: String = "Desk", key: String = "a".repeat(64)) = LanCredentials(host, port, pin, name, key)

    @Test fun absenceRequiresReadableParentAndNoAtomicFileArtifacts() {
        val base = File(temp.root, "lan-v1")
        assertFalse(hasPairingFile(base))
        assertThrows(IllegalStateException::class.java) { hasPairingFile(File(temp.newFile(), "lan-v1")) }
        temp.newFolder("lan-v1")
        assertTrue(hasPairingFile(base))
    }

    @Test fun interruptedWritesAndBackupsMustNotBeMistakenForFirstRun() {
        for (suffix in listOf(".new", ".bak", "")) {
            val base = File(temp.newFolder(), "lan-v1")
            assertTrue(File(base.parentFile, base.name + suffix).createNewFile())
            assertTrue(hasPairingFile(base))
        }
    }

    @Test fun emptyAndDistinctValidPairingsRemainSupported() {
        assertTrue(client.validateSaved(emptyList()).isEmpty())
        val peers = listOf(peer(), peer(pin = "c".repeat(64)))
        assertEquals(peers, client.validateSaved(peers))
    }

    @Test fun invalidOrDuplicateSavedIdentityRejectsTheWholeSnapshot() {
        for (invalid in listOf(peer(host = "localhost"), peer(host = "8.8.8.8"), peer(port = 0),
            peer(pin = "bad"), peer(key = "bad"), peer(name = "bad\nname"))) {
            assertThrows(IllegalArgumentException::class.java) { client.validateSaved(listOf(invalid)) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            client.validateSaved(listOf(peer(), peer(host = "192.168.1.3")))
        }
    }
}
