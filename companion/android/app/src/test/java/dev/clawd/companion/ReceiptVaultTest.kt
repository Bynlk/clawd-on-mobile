package dev.clawd.companion

import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class ReceiptVaultTest {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val pin = "a".repeat(64)
    private val operation = "1".repeat(32)
    private val entries = mapOf(
        (pin to "session_1-A") to operation,
        ("b".repeat(64) to "session_1-A") to "2".repeat(32),
        (pin to "Z".repeat(64)) to "3".repeat(32)
    )

    @Test fun freshIvAndRoundTripAcrossDevicesAndSessions() {
        val bytes = ReceiptCodec.encrypt(entries, key)
        val again = ReceiptCodec.encrypt(entries, key)
        assertFalse(bytes.take(12) == again.take(12))
        assertEquals(entries, ReceiptCodec.decrypt(bytes, key))
        assertEquals(entries, ReceiptCodec.decrypt(again, key))
        assertTrue(ReceiptCodec.decrypt(ReceiptCodec.encrypt(emptyMap(), key), key).isEmpty())
    }

    @Test fun onlyLookupIdentifiersAreEncrypted() {
        val bytes = ReceiptCodec.encrypt(mapOf((pin to "s") to operation), key)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, javax.crypto.spec.GCMParameterSpec(128, bytes, 0, 12))
        assertEquals("$pin:s:$operation", cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString())
    }

    @Test fun wrongKeyTamperingAndTruncationNeverReturnEmptyState() {
        val bytes = ReceiptCodec.encrypt(entries, key)
        val other = KeyGenerator.getInstance("AES").generateKey()
        assertThrows(AEADBadTagException::class.java) { ReceiptCodec.decrypt(bytes, other) }
        for (index in listOf(0, 12, bytes.lastIndex)) {
            val damaged = bytes.copyOf()
            damaged[index] = (damaged[index].toInt() xor 1).toByte()
            assertThrows(AEADBadTagException::class.java) { ReceiptCodec.decrypt(damaged, key) }
        }
        for (size in listOf(0, 12, 27)) {
            assertThrows(IllegalArgumentException::class.java) { ReceiptCodec.decrypt(bytes.copyOf(size), key) }
        }
    }

    @Test fun invalidFieldsAreRejectedBeforeWriting() {
        for ((device, id, op) in listOf(
            Triple(pin.drop(1), "s", operation),
            Triple(pin.uppercase(), "s", operation),
            Triple(pin, "", operation),
            Triple(pin, "s".repeat(65), operation),
            Triple(pin, "s:body", operation),
            Triple(pin, "s\n$pin:s", operation),
            Triple(pin, "s", operation.drop(1)),
            Triple(pin, "s", "g".repeat(32))
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                ReceiptCodec.encrypt(mapOf((device to id) to op), key)
            }
        }
    }

    @Test fun authenticatedButMalformedRecordsRejectTheEntireSnapshot() {
        val valid = "$pin:s:$operation"
        for (bad in listOf(valid, "$valid:body", "$pin:s:invalid", "$pin::$operation", "")) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val bytes = cipher.iv + cipher.doFinal("$valid\n$bad".toByteArray())
            assertThrows(IllegalArgumentException::class.java) { ReceiptCodec.decrypt(bytes, key) }
        }
    }
}
