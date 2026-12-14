package com.motionsalt.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.motionsalt.agent.data.KeystoreCrypto
import com.motionsalt.agent.data.PatKeystoreStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import android.app.Application
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PatKeystoreStorageTest {
    private class FakeCrypto : KeystoreCrypto {
        override fun encrypt(plaintext: String): Pair<ByteArray, ByteArray> {
            val iv = byteArrayOf(1, 2, 3, 4)
            val ct = plaintext.toByteArray(Charsets.UTF_8).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
            return iv to ct
        }

        override fun decrypt(iv: ByteArray, ciphertext: ByteArray): String {
            val pt = ciphertext.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
            return String(pt, Charsets.UTF_8)
        }
    }

    @Test
    fun encryptsMasksAndClearsPat() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("pat_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val storage = PatKeystoreStorage(prefs, FakeCrypto())

        assertFalse(storage.hasPat())
        assertNull(storage.loadPat())

        storage.savePat("github_pat_11TESTTOKEN9999")
        assertTrue(storage.hasPat())
        assertEquals("github_pat_11TESTTOKEN9999", storage.loadPat())
        assertFalse(prefs.all.values.any { it.toString().contains("TESTTOKEN") })
        assertTrue(storage.maskedSummary().contains("..."))

        storage.clearPat()
        assertFalse(storage.hasPat())
        assertNull(storage.loadPat())
    }
}
