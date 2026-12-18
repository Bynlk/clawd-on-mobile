package dev.clawd.companion

import android.util.AtomicFile
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import javax.crypto.AEADBadTagException
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [AndroidAtomicReplace::class])
class RememberedRelayVaultSmoke {
    @Test fun encryptedLegacyPairingOnlyGetsItsOwnRememberedRouteAndCanClearIt() {
        val app = RuntimeEnvironment.getApplication()
        val key = SecretKeySpec(ByteArray(32) { 23 }, "AES")
        val vault = LanVault(app) { key }
        val b = LanCredentials("192.168.5.2", 8000, "b".repeat(64), "Studio", "d".repeat(64))
        val a = LanCredentials("192.168.5.3", 8000, "a".repeat(64), "Studio", "c".repeat(64))
        val secret = "e".repeat(64)
        val endpoint = RelayEndpoint("relay.example", 443, "f".repeat(64), "1".repeat(32), secret)
        vault.save(listOf(a, b)) // Same serialized shape as legacy pairings with no relay.
        assertTrue(vault.load().all { it.rememberedRelay == null })
        val earlier = LanVault.revisions.value
        vault.saveRememberedRelay(a, endpoint, earlier)
        val file = File(app.noBackupFilesDir, "lan-v1")
        val encrypted = file.readBytes()
        assertFalse(encrypted.toString(Charsets.ISO_8859_1).contains(secret))
        assertFalse(encrypted.toString(Charsets.ISO_8859_1).contains("relay.example"))
        val reloaded = LanVault(app) { key }.load()
        assertEquals("relay.example:443", reloaded.first().rememberedRelay?.authority)
        assertEquals("relay.example:443", backgroundRelay(reloaded.first(), emptyMap())
            ?.endpointFor(reloaded.first())?.authority)
        assertEquals(a.key, reloaded.first().key)
        assertEquals(b.key, reloaded.last().key)
        assertNull(reloaded.last().rememberedRelay)
        assertThrows(IllegalStateException::class.java) { vault.saveRememberedRelay(a, null, earlier) }
        val wrong = LanVault(app) { SecretKeySpec(ByteArray(32) { 45 }, "AES") }
        assertThrows(AEADBadTagException::class.java) { wrong.load() }
        vault.saveRememberedRelay(a, null, LanVault.revisions.value)
        assertNull(LanVault(app) { key }.load().first().rememberedRelay)
        assertNull(backgroundRelay(vault.load().first(), emptyMap()))
    }
}

@Implements(AtomicFile::class)
class AndroidAtomicReplace {
    @RealObject private lateinit var file: AtomicFile

    // Android replaces the destination when committing .new. Windows File.renameTo
    // in the JVM sandbox does not, so provide Android's replacement semantics here.
    @Implementation
    fun finishWrite(stream: FileOutputStream?) {
        if (stream == null) return
        stream.use { it.fd.sync() }
        val target = file.baseFile.toPath()
        Files.move(target.resolveSibling("${target.fileName}.new"), target, REPLACE_EXISTING, ATOMIC_MOVE)
    }
}
