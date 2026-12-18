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
import java.security.KeyStore
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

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
    fun getOrCreateKey(): SecretKey?
    fun deleteKey()
}

class AndroidKeyStoreAiKeyProvider : AiKeyProvider {
    companion object {
        const val KEY_ALIAS = "smart_ai_memory_aes_v1"
        private const val PROVIDER = "AndroidKeyStore"
    }

    @Synchronized
    override fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return@runCatching existing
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
    override fun getOrCreateKey(): SecretKey? {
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
        private val MAGIC = byteArrayOf(0x46, 0x35, 0x41, 0x49) // "F5AI"
        private const val ENVELOPE_VERSION: Byte = 3
        private val AAD = "fcitx5-neural-ai-vault|v3".toByteArray(Charsets.UTF_8)
    }

    data class RestoredMetadata(
        val customLlmConfig: CustomLlmConfig,
        val typoPairs: Map<String, Int>
    )

    private val lock = Any()

    fun saveNeuralCheckpoint(
        network: ContinualNeuralNetwork,
        customLlmConfig: CustomLlmConfig,
        typoPairs: Map<String, Int>
    ): Boolean = synchronized(lock) {
        val key = keyProvider.getOrCreateKey() ?: return false
        val compressedPlaintext = runCatching {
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
        }.getOrNull() ?: return false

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
            val tmpFile = File(vaultFile.parentFile, "${vaultFile.name}.tmp")
            tmpFile.writeBytes(envelope)
            if (!tmpFile.renameTo(vaultFile)) {
                tmpFile.copyTo(vaultFile, overwrite = true)
                tmpFile.delete()
            }
            true
        }.getOrElse { false }
    }

    fun loadNeuralCheckpointInto(network: ContinualNeuralNetwork): RestoredMetadata? = synchronized(lock) {
        if (!vaultFile.isFile) return null
        val raw = runCatching { vaultFile.readBytes() }.getOrNull() ?: return null
        if (raw.size < MAGIC.size + 2 + ClipboardCrypto.IV_SIZE_BYTES + ClipboardCrypto.TAG_SIZE_BYTES) {
            return null
        }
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

        val key = keyProvider.getOrCreateKey() ?: return null
        val compressedPlaintext = runCatching {
            crypto.decrypt(key, EncryptedPayload(iv, ciphertext), AAD)
        }.getOrNull() ?: return null

        return runCatching {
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
                    if (!network.readQuantizedCheckpoint(inp)) {
                        return@runCatching null
                    }
                    RestoredMetadata(
                        customLlmConfig = CustomLlmConfig(endpoint, apiKey, modelName),
                        typoPairs = typos
                    )
                }
            }
        }.getOrNull()
    }

    /**
     * Permanently destroys the encrypted vault file and rotates/deletes the Keystore AES-256 key.
     */
    fun wipe() = synchronized(lock) {
        runCatching { File(vaultFile.parentFile, "${vaultFile.name}.tmp").delete() }
        runCatching { vaultFile.delete() }
        keyProvider.deleteKey()
    }
}
