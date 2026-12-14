package com.motionsalt.agent.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface KeystoreCrypto {
    fun encrypt(plaintext: String): Pair<ByteArray, ByteArray>
    fun decrypt(iv: ByteArray, ciphertext: ByteArray): String
}

class AndroidKeystoreCrypto(
    private val alias: String = KEY_ALIAS,
) : KeystoreCrypto {
    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    override fun encrypt(plaintext: String): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return cipher.iv to ct
    }

    override fun decrypt(iv: ByteArray, ciphertext: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "motionsalt_agent_pat_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

class PatKeystoreStorage(
    private val prefs: SharedPreferences,
    private val crypto: KeystoreCrypto = AndroidKeystoreCrypto(),
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    fun savePat(rawPat: String) {
        val trimmed = rawPat.trim()
        if (trimmed.isEmpty()) {
            clearPat()
            return
        }
        val (iv, ct) = crypto.encrypt(trimmed)
        prefs.edit()
            .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .putString(KEY_CT, Base64.encodeToString(ct, Base64.NO_WRAP))
            .commit()
    }

    fun loadPat(): String? {
        val ivB64 = prefs.getString(KEY_IV, null) ?: return null
        val ctB64 = prefs.getString(KEY_CT, null) ?: return null
        return runCatching {
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(ctB64, Base64.NO_WRAP)
            crypto.decrypt(iv, ct).takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun hasPat(): Boolean = !loadPat().isNullOrBlank()

    fun maskedSummary(): String {
        val pat = loadPat() ?: return "Not configured"
        return if (pat.length <= 12) "Configured" else "${pat.take(6)}...${pat.takeLast(4)}"
    }

    fun clearPat() {
        prefs.edit().remove(KEY_IV).remove(KEY_CT).commit()
    }

    companion object {
        const val PREFS_NAME = "msa_keystore_prefs"
        private const val KEY_IV = "pat_iv_v1"
        private const val KEY_CT = "pat_ct_v1"
    }
}
