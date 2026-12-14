package com.motionsalt.agent

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.motionsalt.agent.data.ApiKeysKeystoreStorage
import com.motionsalt.agent.data.GitHubDataRepoClient
import com.motionsalt.agent.data.KeystoreCrypto
import com.motionsalt.agent.data.ProviderKeyTester
import com.motionsalt.agent.ui.AgentUiState
import com.motionsalt.agent.ui.SettingsScreenContent
import com.motionsalt.agent.ui.theme.MsaTheme
import com.motionsalt.core.ApiProviders
import com.motionsalt.core.ProviderKeyRecord
import com.motionsalt.core.Redaction
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-mdpi", application = Application::class)
class PartBApiKeysTest {
    @get:Rule
    val rule = createComposeRule()

    private class FakeCrypto : KeystoreCrypto {
        override fun encrypt(plaintext: String): Pair<ByteArray, ByteArray> {
            val iv = byteArrayOf(5, 6, 7, 8)
            val ct = plaintext.toByteArray(Charsets.UTF_8).map { (it.toInt() xor 0x3C).toByte() }.toByteArray()
            return iv to ct
        }

        override fun decrypt(iv: ByteArray, ciphertext: ByteArray): String {
            val pt = ciphertext.map { (it.toInt() xor 0x3C).toByte() }.toByteArray()
            return String(pt, Charsets.UTF_8)
        }
    }

    @Test
    fun encryptedStorageAndRedactionAndLwwMerge() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("api_keys_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val storage = ApiKeysKeystoreStorage(prefs, FakeCrypto())

        storage.upsertKey("google", "AIzaTestKeyForUnitCheck999", nowMs = 100L)
        storage.upsertKey("groq", "gsk_TestGroqSecret999", nowMs = 200L)

        assertEquals(
            mapOf("google" to "AIzaTestKeyForUnitCheck999", "groq" to "gsk_TestGroqSecret999"),
            storage.activeKeys(),
        )
        assertFalse(prefs.all.values.any { it.toString().contains("AIzaTestKeyForUnitCheck999") })
        val redacted = Redaction.redact("failed header AIzaTestKeyForUnitCheck999 and gsk_TestGroqSecret999")
        assertFalse(redacted.contains("AIzaTestKeyForUnitCheck999"))
        assertFalse(redacted.contains("gsk_TestGroqSecret999"))

        // LWW merge across two devices
        val remote = mapOf(
            "google" to ProviderKeyRecord("google", "AIzaNewerFromTeammate", 300L, deleted = false),
            "groq" to ProviderKeyRecord("groq", "", 250L, deleted = true),
            "openrouter" to ProviderKeyRecord("openrouter", "sk-or-teammate", 150L, deleted = false),
        )
        val merged = ApiProviders.mergeRecords(storage.loadRecords(), remote)
        assertEquals("AIzaNewerFromTeammate", merged["google"]?.apiKey)
        assertTrue(merged["groq"]?.deleted == true)
        assertEquals("sk-or-teammate", merged["openrouter"]?.apiKey)
    }

    @Test
    fun providerKeyTesterDoesNotExposeSecrets() {
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/ok") { ex ->
            val h = ex.requestHeaders.getFirst("x-goog-api-key")
            val code = if (h == "AIzaGood123456") 200 else 401
            ex.sendResponseHeaders(code, 0)
            ex.responseBody.close()
        }
        srv.start()
        try {
            val tester = ProviderKeyTester()
            val good = tester.testKey("google", "AIzaGood123456", overrideUrl = "http://127.0.0.1:${srv.address.port}/ok")
            assertTrue(good.ok)
            assertFalse(good.message.contains("AIzaGood123456"))

            val bad = tester.testKey("google", "AIzaBad123456", overrideUrl = "http://127.0.0.1:${srv.address.port}/ok")
            assertFalse(bad.ok)
            assertFalse(bad.message.contains("AIzaBad123456"))
        } finally {
            srv.stop(0)
        }
    }

    @Test
    fun syncProviderKeysReadsAndWritesTeamKeysRelease() {
        val assets = mutableMapOf<String, ByteArray>()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = srv.address.port
        srv.createContext("/") { ex ->
            val path = ex.requestURI.path
            when {
                ex.requestMethod == "GET" && path == "/repos/org/priv" -> {
                    val b = """{"private":true,"permissions":{"push":true}}""".toByteArray()
                    ex.sendResponseHeaders(200, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
                ex.requestMethod == "GET" && path == "/repos/org/priv/releases/tags/team.keys" -> {
                    if (assets.isEmpty()) {
                        ex.sendResponseHeaders(404, 0)
                        ex.responseBody.close()
                    } else {
                        val b = """{"id":42,"upload_url":"http://127.0.0.1:$port/upload{?name}","assets":[{"id":7,"name":"api_keys.json","state":"uploaded"}]}""".toByteArray()
                        ex.sendResponseHeaders(200, b.size.toLong())
                        ex.responseBody.use { it.write(b) }
                    }
                }
                ex.requestMethod == "POST" && path == "/repos/org/priv/releases" -> {
                    val b = """{"id":42,"upload_url":"http://127.0.0.1:$port/upload{?name}","assets":[]}""".toByteArray()
                    ex.sendResponseHeaders(201, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
                ex.requestMethod == "GET" && path == "/repos/org/priv/releases/42/assets" -> {
                    val b = """[]""".toByteArray()
                    ex.sendResponseHeaders(200, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
                ex.requestMethod == "POST" && path == "/upload" -> {
                    val name = ex.requestURI.rawQuery.substringAfter("name=")
                    assets[name] = ex.requestBody.readBytes()
                    val b = """{"id":99,"name":"$name"}""".toByteArray()
                    ex.sendResponseHeaders(201, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
                ex.requestMethod == "PATCH" && path == "/repos/org/priv/releases/assets/99" -> {
                    val reqObj = org.json.JSONObject(ex.requestBody.readBytes().toString(Charsets.UTF_8))
                    val target = reqObj.getString("name")
                    assets[target] = assets.remove("api_keys.json.new") ?: ByteArray(0)
                    val b = """{"id":99,"name":"$target"}""".toByteArray()
                    ex.sendResponseHeaders(200, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
                ex.requestMethod == "GET" && path == "/repos/org/priv/releases/assets/7" -> {
                    val b = assets["api_keys.json"] ?: ByteArray(0)
                    ex.sendResponseHeaders(200, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
                else -> {
                    ex.sendResponseHeaders(404, 0)
                    ex.responseBody.close()
                }
            }
        }
        srv.start()
        try {
            val client = GitHubDataRepoClient(apiBaseUrl = "http://127.0.0.1:$port")
            val local = mapOf("google" to ProviderKeyRecord("google", "AIzaSyncTest1234", 500L, false))
            val synced = client.syncProviderKeys("ghp_pat", "org/priv", local)
            assertEquals("AIzaSyncTest1234", synced["google"]?.apiKey)
            val fetched = client.fetchProviderKeys("ghp_pat", "org/priv")
            assertEquals("AIzaSyncTest1234", fetched["google"]?.apiKey)
        } finally {
            srv.stop(0)
        }
    }

    @Test
    fun settingsScreenDisplaysWarningAndSavesApiKeys() {
        var saved: Pair<String, String>? = null
        var testedId: String? = null
        rule.setContent {
            MsaTheme {
                SettingsScreenContent(
                    ui = AgentUiState(
                        dataRepo = "team/shared-data",
                        apiKeyMasks = mapOf("groq" to "gsk_...1234"),
                    ),
                    onBack = {},
                    onSavePatAndRepo = { _, _ -> },
                    onClearPat = {},
                    onSetTheme = {},
                    onSetRunWithoutAsking = {},
                    onSaveTerminalStateNow = {},
                    onRefreshTerminalPersistence = {},
                    onSaveProviderKey = { id, key -> saved = id to key },
                    onTestProviderKey = { id -> testedId = id },
                )
            }
        }

        val notice = "Team sharing notice: Everyone with access to team/shared-data can use these keys."
        rule.onNodeWithTag("settings_list").performScrollToNode(hasText(notice))
        rule.onNodeWithText(notice).assertIsDisplayed()

        rule.onNodeWithTag("settings_list").performScrollToNode(hasText("Google AI Studio"))
        rule.onNodeWithText("Google AI Studio").assertIsDisplayed()

        rule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("provider_test_groq"))
        rule.onNodeWithText("Saved: gsk_...1234").assertIsDisplayed()
        rule.onNodeWithTag("provider_test_groq").performClick()
        assertEquals("groq", testedId)

        rule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("provider_btn_google"))
        rule.onNodeWithTag("provider_btn_google").performClick()
        rule.onNodeWithText("AIza...").performTextInput("AIzaUnitDialogKey123")
        rule.onNodeWithText("Save").performClick()
        assertEquals("google" to "AIzaUnitDialogKey123", saved)
    }
}
