package com.motionsalt.colabhost

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ColabAccountStoreTest {
    private class FakeBackend : ProfileBackend {
        val ensured = mutableSetOf<String>()
        val deleted = mutableListOf<String>()
        override fun isMultiProfileSupported(): Boolean = true
        override fun ensureProfile(profileName: String): Boolean = ensured.add(profileName)
        override fun applyProfile(webView: android.webkit.WebView, profileName: String): Boolean = ensured.add(profileName)
        override fun deleteProfile(profileName: String): Boolean {
            deleted += profileName
            ensured.remove(profileName)
            return true
        }
        override fun clearFallbackStorage() {}
        override fun purgeUnownedProfiles(keepProfileNames: Set<String>) {}
    }

    @Test
    fun isolatesAndRemovesAccounts() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("test_accounts", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val backend = FakeBackend()
        val store = ColabAccountStore(prefs, ColabProfileEngine(backend))

        val a1 = store.addAccount("Victor Main")
        val a2 = store.addAccount("Team Member")
        assertTrue(a1.profileName != a2.profileName)
        assertTrue(a1.profileName in backend.ensured)
        assertTrue(a2.profileName in backend.ensured)

        val removed = store.removeAccount(a1.id)
        assertEquals(a1.id, removed?.id)
        assertNull(store.getAccount(a1.id))
        assertTrue(a1.profileName in backend.deleted)
        assertEquals(1, store.listAccounts().size)
    }
}
