package dev.clawd.companion

import android.app.Application
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The caller serializes IO. A failed save must block dispatch. */
internal interface ReceiptStore {
    fun load(): Map<Pair<String, String>, String>
    fun save(entries: Map<Pair<String, String>, String>)
}

internal class ReceiptVault(application: Application) : ReceiptStore {
    private val file = AtomicFile(File(application.noBackupFilesDir, "receipts-v1"))
    private val alias = "companion-receipts-v1"

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null)?.let { return it as SecretKey }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    override fun load(): Map<Pair<String, String>, String> {
        val input = try {
            file.openRead()
        } catch (e: FileNotFoundException) {
            // AtomicFile can leave a backup after an interrupted write on older Android.
            if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw e
            return emptyMap()
        }
        return ReceiptCodec.decrypt(input.use { it.readBytes() }, key(false))
    }

    override fun save(entries: Map<Pair<String, String>, String>) {
        val bytes = ReceiptCodec.encrypt(entries, key(true))
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        // AtomicFile can log a failed rename without throwing.
        check(file.readFully().contentEquals(bytes))
    }
}

/** Exactly three ASCII identifiers per record. No message, retry payload or grant. */
internal object ReceiptCodec {
    private val pin = Regex("[0-9a-f]{64}")
    private val session = Regex("[A-Za-z0-9_-]{1,64}")
    private val operation = Regex("[0-9a-f]{32}")
    private const val IV_SIZE = 12
    private const val TAG_BITS = 128

    private fun validate(device: String, id: String, op: String) {
        require(pin.matches(device) && session.matches(id) && operation.matches(op))
    }

    fun encrypt(entries: Map<Pair<String, String>, String>, key: SecretKey): ByteArray {
        val records = entries.entries.joinToString("\n") { (target, op) ->
            val (device, id) = target
            validate(device, id, op)
            "$device:$id:$op"
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV_SIZE)
        return cipher.iv + cipher.doFinal(records.toByteArray())
    }

    fun decrypt(bytes: ByteArray, key: SecretKey): Map<Pair<String, String>, String> {
        require(bytes.size >= IV_SIZE + TAG_BITS / 8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_SIZE))
        val records = cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE).decodeToString()
        if (records.isEmpty()) return emptyMap()
        return buildMap {
            for (record in records.split('\n')) {
                val fields = record.split(':')
                require(fields.size == 3)
                val (device, id, op) = fields
                validate(device, id, op)
                require(put(device to id, op) == null)
            }
        }
    }
}
