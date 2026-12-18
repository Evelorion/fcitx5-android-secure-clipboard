/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.ai

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.Serializable
import org.fcitx.fcitx5.android.data.secureclipboard.crypto.ClipboardCrypto
import org.fcitx.fcitx5.android.data.secureclipboard.crypto.EncryptedPayload
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class CustomLlmConfig(
    val endpointUrl: String = "",
    val apiKey: String = "",
    val modelName: String = "gpt-4o-mini"
) {
    val isConfigured: Boolean
        get() = endpointUrl.isNotBlank() && modelName.isNotBlank()
}

interface AiKeyProvider {
    /**
     * Strictly retrieves an ALREADY-EXISTING key without ever generating or overwriting the alias.
     * Used during decryption/load so a transient Keystore glitch on boot/update can NEVER
     * regenerate the alias key and orphan existing ciphertext.
     */
    fun getExistingKey(): SecretKey?
    fun getOrCreateKey(): SecretKey?
    fun deleteKey()
}

class AndroidKeyStoreAiKeyProvider : AiKeyProvider {
    companion object {
        const val KEY_ALIAS = "smart_ai_memory_aes_v1"
        private const val PROVIDER = "AndroidKeyStore"
    }

    @Synchronized
    override fun getExistingKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (!ks.containsAlias(KEY_ALIAS)) return@runCatching null
        ks.getKey(KEY_ALIAS, null) as? SecretKey
    }.getOrNull()

    @Synchronized
    override fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (ks.containsAlias(KEY_ALIAS)) {
            // NEVER overwrite an existing alias if getKey() transiently fails!
            return@runCatching ks.getKey(KEY_ALIAS, null) as? SecretKey
        }
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .apply { init(spec) }
            .generateKey()
    }.getOrNull()

    @Synchronized
    override fun deleteKey() {
        runCatching {
            val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
            ks.deleteEntry(KEY_ALIAS)
        }
    }
}

class InMemoryAiKeyProvider(
    private var key: SecretKey? = ClipboardCrypto.generateAesKey()
) : AiKeyProvider {
    var simulateTransientUnavailable: Boolean = false

    override fun getExistingKey(): SecretKey? {
        if (simulateTransientUnavailable) return null
        return key
    }

    override fun getOrCreateKey(): SecretKey? {
        if (simulateTransientUnavailable) return null
        if (key == null) {
            key = ClipboardCrypto.generateAesKey()
        }
        return key
    }

    override fun deleteKey() {
        // Rotate to a brand-new key so old ciphertexts become permanently undecryptable
        key = ClipboardCrypto.generateAesKey()
    }
}

/**
 * Hardware-backed AES-256-GCM encrypted vault for Int8-quantized [ContinualNeuralNetwork]
 * checkpoints and optional BYOK credentials.
 *
 * Persisted exclusively as authenticated AES-256-GCM ciphertext bound to Android Keystore.
 * Never written to plaintext files, SharedPreferences, cloud backups, or Logcat.
 */
class EncryptedAiMemoryVault(
    private val vaultFile: File,
    private val keyProvider: AiKeyProvider = AndroidKeyStoreAiKeyProvider(),
    private val crypto: ClipboardCrypto = ClipboardCrypto()
) {
    companion object {
        const val VAULT_FILE_NAME = "ai_memory.enc"
        const val VAULT_BACKUP_FILE_NAME = "ai_memory.enc.bak"
        const val PORTABLE_BACKUP_EXTENSION = ".fcai"
        private val MAGIC = byteArrayOf(0x46, 0x35, 0x41, 0x49) // "F5AI"
        private const val ENVELOPE_VERSION: Byte = 3
        private val AAD = "fcitx5-neural-ai-vault|v3".toByteArray(Charsets.UTF_8)
        private val MIN_ENVELOPE_BYTES =
            MAGIC.size + 2 + ClipboardCrypto.IV_SIZE_BYTES + ClipboardCrypto.TAG_SIZE_BYTES

        // Portable password-encrypted backup envelope ("F5AB" + version 1 + 16B salt + 12B IV + AES-256-GCM)
        private val BACKUP_MAGIC = byteArrayOf(0x46, 0x35, 0x41, 0x42) // "F5AB"
        private const val BACKUP_VERSION: Byte = 1
        private const val PBKDF2_ITERATIONS = 210_000
        private const val PBKDF2_SALT_BYTES = 16
        private val BACKUP_AAD = "fcitx5-neural-ai-portable-backup|v1".toByteArray(Charsets.UTF_8)
    }

    data class RestoredMetadata(
        val customLlmConfig: CustomLlmConfig,
        val typoPairs: Map<String, Int>
    )

    sealed interface VaultLoadOutcome {
        data object NoVaultOnDisk : VaultLoadOutcome
        data class Loaded(val metadata: RestoredMetadata, val recoveredFromBackup: Boolean = false) : VaultLoadOutcome
        data object TransientOrDecryptError : VaultLoadOutcome
    }

    private val lock = Any()
    private val backupFile: File
        get() = File(vaultFile.parentFile, "${vaultFile.name}.bak")
    private val tmpFile: File
        get() = File(vaultFile.parentFile, "${vaultFile.name}.tmp")

    fun hasExistingVaultOnDisk(): Boolean = synchronized(lock) {
        (vaultFile.isFile && vaultFile.length() > 0L) ||
            (backupFile.isFile && backupFile.length() > 0L)
    }

    private fun serializeCheckpointGzip(
        network: ContinualNeuralNetwork,
        customLlmConfig: CustomLlmConfig,
        typoPairs: Map<String, Int>
    ): ByteArray? = runCatching {
        val baos = ByteArrayOutputStream(64 * 1024)
        GZIPOutputStream(baos).use { gz ->
            DataOutputStream(gz).use { out ->
                out.writeUTF(customLlmConfig.endpointUrl)
                out.writeUTF(customLlmConfig.apiKey)
                out.writeUTF(customLlmConfig.modelName)
                out.writeInt(typoPairs.size)
                for ((tag, cnt) in typoPairs) {
                    out.writeUTF(tag)
                    out.writeInt(cnt)
                }
                network.writeQuantizedCheckpoint(out)
                out.flush()
            }
        }
        baos.toByteArray()
    }.getOrNull()

    private fun deserializeCheckpointGzip(
        compressedPlaintext: ByteArray,
        network: ContinualNeuralNetwork,
        mergeIntoExisting: Boolean
    ): RestoredMetadata? = runCatching {
        GZIPInputStream(ByteArrayInputStream(compressedPlaintext)).use { gz ->
            DataInputStream(gz).use { inp ->
                val endpoint = inp.readUTF()
                val apiKey = inp.readUTF()
                val modelName = inp.readUTF()
                val typoSize = inp.readInt().coerceIn(0, 256)
                val typos = HashMap<String, Int>(typoSize)
                repeat(typoSize) {
                    val k = inp.readUTF()
                    val v = inp.readInt()
                    typos[k] = v
                }
                val ok = if (mergeIntoExisting) {
                    network.mergeQuantizedCheckpoint(inp)
                } else {
                    network.readQuantizedCheckpoint(inp)
                }
                if (!ok) return@runCatching null
                RestoredMetadata(
                    customLlmConfig = CustomLlmConfig(endpoint, apiKey, modelName),
                    typoPairs = typos
                )
            }
        }
    }.getOrNull()

    private fun writeBytesFsync(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { fos ->
            fos.write(bytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
    }

    private fun looksLikeValidEnvelopeHeader(file: File): Boolean {
        if (!file.isFile || file.length() < MIN_ENVELOPE_BYTES) return false
        return runCatching {
            file.inputStream().use { ins ->
                val hdr = ByteArray(6)
                if (ins.read(hdr) != 6) return@use false
                hdr[0] == MAGIC[0] && hdr[1] == MAGIC[1] &&
                    hdr[2] == MAGIC[2] && hdr[3] == MAGIC[3] &&
                    hdr[4] == ENVELOPE_VERSION &&
                    (hdr[5].toInt() and 0xFF) == ClipboardCrypto.IV_SIZE_BYTES
            }
        }.getOrDefault(false)
    }

    fun saveNeuralCheckpoint(
        network: ContinualNeuralNetwork,
        customLlmConfig: CustomLlmConfig,
        typoPairs: Map<String, Int>
    ): Boolean = synchronized(lock) {
        val key = keyProvider.getOrCreateKey() ?: return false
        val compressedPlaintext = serializeCheckpointGzip(network, customLlmConfig, typoPairs)
            ?: return false

        val payload = runCatching {
            crypto.encrypt(key, compressedPlaintext, AAD)
        }.getOrNull() ?: return false

        val totalSize = MAGIC.size + 2 + payload.iv.size + payload.ciphertext.size
        val envelope = ByteArray(totalSize)
        System.arraycopy(MAGIC, 0, envelope, 0, MAGIC.size)
        envelope[4] = ENVELOPE_VERSION
        envelope[5] = payload.iv.size.toByte()
        System.arraycopy(payload.iv, 0, envelope, 6, payload.iv.size)
        System.arraycopy(payload.ciphertext, 0, envelope, 6 + payload.iv.size, payload.ciphertext.size)

        return runCatching {
            vaultFile.parentFile?.mkdirs()
            // 1. Write new checkpoint to .tmp and force fsync to flash storage first
            writeBytesFsync(tmpFile, envelope)
            // 2. Preserve last-known-good primary vault as .bak before replacing primary
            if (looksLikeValidEnvelopeHeader(vaultFile)) {
                runCatching { vaultFile.copyTo(backupFile, overwrite = true) }
            }
            // 3. Atomically promote .tmp -> primary vaultFile
            if (!tmpFile.renameTo(vaultFile)) {
                writeBytesFsync(vaultFile, envelope)
                tmpFile.delete()
            }
            true
        }.getOrElse { false }
    }

    private fun tryDecryptFileInto(
        sourceFile: File,
        key: SecretKey,
        network: ContinualNeuralNetwork
    ): RestoredMetadata? {
        if (!sourceFile.isFile) return null
        val raw = runCatching { sourceFile.readBytes() }.getOrNull() ?: return null
        if (raw.size < MIN_ENVELOPE_BYTES) return null
        for (i in MAGIC.indices) {
            if (raw[i] != MAGIC[i]) return null
        }
        if (raw[4] != ENVELOPE_VERSION) return null
        val ivLen = raw[5].toInt() and 0xFF
        if (ivLen != ClipboardCrypto.IV_SIZE_BYTES) return null
        val ivStart = 6
        val cipherStart = ivStart + ivLen
        if (raw.size <= cipherStart) return null
        val iv = raw.copyOfRange(ivStart, cipherStart)
        val ciphertext = raw.copyOfRange(cipherStart, raw.size)

        val compressedPlaintext = runCatching {
            crypto.decrypt(key, EncryptedPayload(iv, ciphertext), AAD)
        }.getOrNull() ?: return null

        return deserializeCheckpointGzip(compressedPlaintext, network, mergeIntoExisting = false)
    }

    fun loadNeuralCheckpointOutcome(network: ContinualNeuralNetwork): VaultLoadOutcome = synchronized(lock) {
        val primaryExists = vaultFile.isFile && vaultFile.length() > 0L
        val bakExists = backupFile.isFile && backupFile.length() > 0L
        if (!primaryExists && !bakExists) {
            return VaultLoadOutcome.NoVaultOnDisk
        }
        // Strictly read existing key without generating/overwriting alias!
        val key = keyProvider.getExistingKey()
            ?: return VaultLoadOutcome.TransientOrDecryptError

        if (primaryExists) {
            val primaryMeta = tryDecryptFileInto(vaultFile, key, network)
            if (primaryMeta != null) {
                return VaultLoadOutcome.Loaded(primaryMeta, recoveredFromBackup = false)
            }
        }
        if (bakExists) {
            val bakMeta = tryDecryptFileInto(backupFile, key, network)
            if (bakMeta != null) {
                // Self-heal truncated/interrupted primary vault from verified .bak
                runCatching { backupFile.copyTo(vaultFile, overwrite = true) }
                return VaultLoadOutcome.Loaded(bakMeta, recoveredFromBackup = true)
            }
        }
        return VaultLoadOutcome.TransientOrDecryptError
    }

    fun loadNeuralCheckpointInto(network: ContinualNeuralNetwork): RestoredMetadata? =
        (loadNeuralCheckpointOutcome(network) as? VaultLoadOutcome.Loaded)?.metadata

    /**
     * Exports a portable password-encrypted AI memory backup (.fcai) using PBKDF2-HMAC-SHA256
     * (210,000 iterations, 16-byte random salt) + AES-256-GCM so learned habits survive even
     * full uninstall/reinstall or migrating to a new phone with zero cleartext on disk.
     */
    fun exportPasswordEncryptedBackup(
        passphrase: CharArray,
        network: ContinualNeuralNetwork,
        customLlmConfig: CustomLlmConfig,
        typoPairs: Map<String, Int>
    ): ByteArray? {
        if (passphrase.isEmpty()) return null
        val compressed = serializeCheckpointGzip(network, customLlmConfig, typoPairs) ?: return null
        val salt = ByteArray(PBKDF2_SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val keyBytes = derivePbkdf2AesBytes(passphrase, salt) ?: return null
        return try {
            val secretKey = SecretKeySpec(keyBytes, "AES")
            val payload = runCatching {
                crypto.encrypt(secretKey, compressed, BACKUP_AAD)
            }.getOrNull() ?: return null
            val out = ByteArray(
                BACKUP_MAGIC.size + 2 + salt.size + payload.iv.size + payload.ciphertext.size
            )
            var pos = 0
            System.arraycopy(BACKUP_MAGIC, 0, out, pos, BACKUP_MAGIC.size); pos += BACKUP_MAGIC.size
            out[pos++] = BACKUP_VERSION
            out[pos++] = payload.iv.size.toByte()
            System.arraycopy(salt, 0, out, pos, salt.size); pos += salt.size
            System.arraycopy(payload.iv, 0, out, pos, payload.iv.size); pos += payload.iv.size
            System.arraycopy(payload.ciphertext, 0, out, pos, payload.ciphertext.size)
            out
        } finally {
            keyBytes.fill(0)
        }
    }

    /**
     * Decrypts and merges/restores a portable password-encrypted AI memory backup (.fcai).
     * Returns null if the passphrase is wrong or the file was tampered with.
     */
    fun importPasswordEncryptedBackup(
        backupBytes: ByteArray,
        passphrase: CharArray,
        network: ContinualNeuralNetwork,
        mergeIntoExisting: Boolean = true
    ): RestoredMetadata? {
        if (passphrase.isEmpty()) return null
        val minBytes = BACKUP_MAGIC.size + 2 + PBKDF2_SALT_BYTES +
            ClipboardCrypto.IV_SIZE_BYTES + ClipboardCrypto.TAG_SIZE_BYTES
        if (backupBytes.size < minBytes) return null
        for (i in BACKUP_MAGIC.indices) {
            if (backupBytes[i] != BACKUP_MAGIC[i]) return null
        }
        if (backupBytes[4] != BACKUP_VERSION) return null
        val ivLen = backupBytes[5].toInt() and 0xFF
        if (ivLen != ClipboardCrypto.IV_SIZE_BYTES) return null

        val saltStart = 6
        val ivStart = saltStart + PBKDF2_SALT_BYTES
        val cipherStart = ivStart + ivLen
        if (backupBytes.size <= cipherStart) return null

        val salt = backupBytes.copyOfRange(saltStart, ivStart)
        val iv = backupBytes.copyOfRange(ivStart, cipherStart)
        val ciphertext = backupBytes.copyOfRange(cipherStart, backupBytes.size)

        val keyBytes = derivePbkdf2AesBytes(passphrase, salt) ?: return null
        val compressedPlaintext = try {
            val secretKey = SecretKeySpec(keyBytes, "AES")
            runCatching {
                crypto.decrypt(secretKey, EncryptedPayload(iv, ciphertext), BACKUP_AAD)
            }.getOrNull()
        } finally {
            keyBytes.fill(0)
        } ?: return null

        return deserializeCheckpointGzip(compressedPlaintext, network, mergeIntoExisting = mergeIntoExisting)
    }

    private fun derivePbkdf2AesBytes(passphrase: CharArray, salt: ByteArray): ByteArray? = runCatching {
        val spec = PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, 256)
        try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }.getOrNull()

    /**
     * Permanently destroys the encrypted vault, its .bak/.tmp companions, and rotates/deletes the
     * Keystore AES-256 key.
     */
    fun wipe() = synchronized(lock) {
        runCatching { tmpFile.delete() }
        runCatching { backupFile.delete() }
        runCatching { vaultFile.delete() }
        keyProvider.deleteKey()
    }
}
