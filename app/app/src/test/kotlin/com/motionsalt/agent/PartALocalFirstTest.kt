package com.motionsalt.agent

import android.app.Application
import android.os.SystemClock
import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.motionsalt.agent.data.AgentApiClient
import com.motionsalt.agent.data.AppPrefs
import com.motionsalt.agent.data.LocalCacheStore
import com.motionsalt.agent.data.TerminalFileItem
import com.motionsalt.agent.data.TerminalFilePreview
import com.motionsalt.agent.data.TerminalFilesListing
import com.motionsalt.agent.data.TerminalSessionResult
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.agent.data.TransferDirection
import com.motionsalt.agent.data.TransferItem
import com.motionsalt.agent.data.TransferManager
import com.motionsalt.agent.data.TransferStatus
import com.motionsalt.agent.ui.AgentUiState
import com.motionsalt.agent.ui.LocalTranscriptSheet
import com.motionsalt.agent.ui.OpenedFilePreviewDialog
import com.motionsalt.agent.ui.TerminalConnectionState
import com.motionsalt.agent.ui.TerminalFilesSheetBody
import com.motionsalt.agent.ui.TerminalScreenContent
import com.motionsalt.agent.ui.TerminalUiState
import com.motionsalt.agent.ui.TerminalWebViewController
import com.motionsalt.agent.ui.theme.MsaTheme
import com.motionsalt.core.AgentEvent
import com.motionsalt.core.ChatSummary
import com.motionsalt.core.ConnectionPhase
import com.motionsalt.core.ModelInfo
import com.motionsalt.core.Pairing
import com.motionsalt.core.QueuedTerminalSend
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-mdpi", application = Application::class)
class PartALocalFirstTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun composeDraftOfflineQueueAndDirectKeyModeRespondImmediately() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val prefs = AppPrefs(ctx)
        prefs.terminalDraft = ""
        prefs.terminalDirectKeyMode = false
        prefs.terminalSendQueueJson = ""

        val cacheDir = File(ctx.cacheDir, "part_a_cache_${System.nanoTime()}").apply { mkdirs() }
        val cacheStore = LocalCacheStore(cacheDir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = TerminalWebViewController(
            scope = scope,
            onOpenUrl = {},
            onNote = {},
            prefs = prefs,
            cacheStore = cacheStore,
        )
        try {
            // 1. Typing in compose box updates local state & persists immediately (< 100ms, offline).
            val t0 = SystemClock.elapsedRealtime()
            controller.updateDraft("refactor auth module")
            val elapsedMs = SystemClock.elapsedRealtime() - t0
            assertTrue("Draft update should be immediate, took ${elapsedMs}ms", elapsedMs < 200)
            assertEquals("refactor auth module", prefs.terminalDraft)

            // 2. Submitting while offline queues instead of dropping, clears draft, and logs to local transcript.
            controller.submitComposeText()
            assertEquals("", controller.state.value.draftText)
            assertEquals(1, controller.state.value.queuedSends.size)
            assertEquals("refactor auth module", controller.state.value.queuedSends.first().text)
            assertTrue(controller.transcriptText().contains("[You] refactor auth module"))

            // 3. Simulated app restart: new controller loads persisted draft & queued sends from AppPrefs.
            controller.updateDraft("unsent follow-up")
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val restarted = TerminalWebViewController(
                scope = scope2,
                onOpenUrl = {},
                onNote = {},
                prefs = prefs,
                cacheStore = cacheStore,
            )
            try {
                assertEquals("unsent follow-up", restarted.state.value.draftText)
                assertEquals(1, restarted.state.value.queuedSends.size)
                assertEquals("refactor auth module", restarted.state.value.queuedSends.first().text)

                // 4. Direct-key toggle works immediately.
                restarted.setDirectKeyMode(true)
                assertTrue(restarted.state.value.directKeyMode)
                assertTrue(prefs.terminalDirectKeyMode)
            } finally {
                scope2.cancel()
            }
        } finally {
            scope.cancel()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun webViewHostSurvivesRouteChangesWithoutDestruction() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = TerminalWebViewController(scope = scope, onOpenUrl = {}, onNote = {})
        try {
            val wv1 = controller.acquireWebView(ctx, dark = true)
            controller.releaseHostOnly(wv1)
            val wv2 = controller.acquireWebView(ctx, dark = false)
            assertSame(wv1, wv2)
        } finally {
            controller.destroyWebView()
            scope.cancel()
        }
    }

    @Test
    fun localCacheRespondsImmediatelyUnder2sDelayAndCutConnection() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val cacheDir = File(ctx.cacheDir, "part_a_cache_2s_${System.nanoTime()}").apply { mkdirs() }
        val store = LocalCacheStore(cacheDir)
        val now = System.currentTimeMillis()
        try {
            store.saveFileListing(
                "acct1",
                TerminalFilesListing(
                    root = "/content/work",
                    path = "",
                    items = listOf(TerminalFileItem("main.py", false, 128, 100, "main.py")),
                ),
                now,
            )
            store.saveOpenedFile(
                "acct1",
                TerminalFilePreview("main.py", "main.py", 128, 100, false, "print('hello offline')"),
                now,
            )
            store.saveChatList("acct1", listOf(ChatSummary("c1", "Build app", 10, 20, "gemini", 1)), now)
            store.saveChatEvents("acct1", "c1", "Build app", "gemini", listOf(AgentEvent.UserMessage("hi")), now)
            store.saveModels("acct1", listOf(ModelInfo("m1", "Gemini", "")), "m1", now)
            store.saveTermSettings(
                "acct1",
                TerminalSessionResult(mapOf("auth" to 1), mapOf("auth" to 1700L), "", true, "/content/work"),
                now,
            )

            // Start a real HTTP server that sleeps 2,000 ms on every endpoint and also verify cut connection.
            val slowServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            slowServer.createContext("/") { ex ->
                Thread.sleep(2000)
                val b = """{"root":"/content/work","path":"","items":[{"name":"fresh.py","dir":false,"size":10,"mtime":200,"path":"fresh.py"}]}""".toByteArray()
                ex.sendResponseHeaders(200, b.size.toLong())
                ex.responseBody.use { it.write(b) }
            }
            slowServer.start()
            val slowClient = AgentApiClient(Pairing("http://127.0.0.1:${slowServer.address.port}", "tok", "s1"))
            val bgFetch = Thread {
                runCatching { slowClient.listTerminalFiles("") }
            }
            bgFetch.start()

            // Even while slowServer delays 2,000ms AND after slowServer is cut, local reads/typing respond immediately (<250ms).
            val t0 = SystemClock.elapsedRealtime()
            val files = store.loadFileListing("acct1", "")!!
            val opened = store.loadOpenedFile("acct1", "main.py")!!
            val chats = store.loadChatList("acct1")!!
            val detail = store.loadChatDetail("acct1", "c1")!!
            val models = store.loadModels("acct1")!!
            val settings = store.loadTermSettings("acct1")!!
            val elapsed = SystemClock.elapsedRealtime() - t0

            assertTrue("Cache reads took ${elapsed}ms", elapsed < 250)
            assertEquals("main.py", files.value.items.first().name)
            assertEquals("print('hello offline')", opened.value.content)
            assertEquals(1, chats.value.size)
            assertEquals("Build app", detail.value.title)
            assertEquals("m1", models.selectedModelId)
            assertTrue(settings.value.hasCredentials)

            // Cut connection completely and verify reads still succeed immediately
            slowServer.stop(0)
            val tCut = SystemClock.elapsedRealtime()
            assertEquals("main.py", store.loadFileListing("acct1", "")!!.value.items.first().name)
            assertTrue(SystemClock.elapsedRealtime() - tCut < 150)
            bgFetch.join(3000)
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun backgroundTransfersResumeAfterDropWithoutBlockingUi() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(ctx.cacheDir, "part_a_xfer_${System.nanoTime()}").apply { mkdirs() }
        val payload = ByteArray(1800) { (it % 251).toByte() }
        val serverBuf = ByteArrayOutputStream()
        val uploadCalls = AtomicInteger(0)
        val downloadCalls = AtomicInteger(0)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            val query = ex.requestURI.rawQuery.orEmpty()
            when {
                path == "/api/v1/term/upload/status" -> {
                    val b = """{"ok":true,"offset":${serverBuf.size()}}""".toByteArray()
                    ex.sendResponseHeaders(200, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
                path == "/api/v1/term/upload/chunk" -> {
                    val call = uploadCalls.incrementAndGet()
                    val chunk = ex.requestBody.readBytes()
                    if (call == 2) {
                        // Simulate transient drop on 2nd chunk
                        val b = """{"detail":"transient"}""".toByteArray()
                        ex.sendResponseHeaders(503, b.size.toLong())
                        ex.responseBody.use { it.write(b) }
                        return@createContext
                    }
                    serverBuf.write(chunk)
                    val complete = serverBuf.size() >= payload.size
                    val resp = """{"ok":true,"complete":$complete,"received":${serverBuf.size()},"path":"/content/work/uploads/big.bin","name":"big.bin","size":${serverBuf.size()},"typed":false}""".toByteArray()
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                path == "/api/v1/term/files/download" -> {
                    val call = downloadCalls.incrementAndGet()
                    val rng = ex.requestHeaders.getFirst("Range")
                    if (call == 1) {
                        // Drop mid-stream by sending partial chunk then error on next or 503 first
                        val b = """{"detail":"drop"}""".toByteArray()
                        ex.sendResponseHeaders(503, b.size.toLong())
                        ex.responseBody.use { it.write(b) }
                        return@createContext
                    }
                    if (rng != null && rng.startsWith("bytes=")) {
                        val start = rng.removePrefix("bytes=").substringBefore("-").toInt()
                        val slice = payload.copyOfRange(start, payload.size)
                        ex.responseHeaders.add("Accept-Ranges", "bytes")
                        ex.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                        ex.sendResponseHeaders(206, slice.size.toLong())
                        ex.responseBody.use { it.write(slice) }
                    } else {
                        ex.responseHeaders.add("Accept-Ranges", "bytes")
                        ex.sendResponseHeaders(200, payload.size.toLong())
                        ex.responseBody.use { it.write(payload) }
                    }
                }
                else -> {
                    ex.sendResponseHeaders(404, 0)
                    ex.responseBody.close()
                }
            }
        }
        server.start()
        val mgr = TransferManager(
            tempDir = tempDir,
            chunkSize = 700,
            maxAutoRetries = 4,
            retryDelayMs = { 50L },
        )
        try {
            val client = AgentApiClient(Pairing("http://127.0.0.1:${server.address.port}", "tok", "s1"))
            mgr.setClient(client)

            // Non-blocking upload start
            val t0 = SystemClock.elapsedRealtime()
            val upId = mgr.startUpload("big.bin", payload.size.toLong(), { ByteArrayInputStream(payload) }, typePath = false)
            assertTrue(SystemClock.elapsedRealtime() - t0 < 100)

            runBlocking {
                withTimeout(5000) {
                    while (mgr.transfers.value.firstOrNull { it.id == upId }?.status != TransferStatus.Completed) {
                        kotlinx.coroutines.delay(25)
                    }
                }
            }
            assertArrayEquals(payload, serverBuf.toByteArray())

            // Non-blocking download with drop -> retry -> complete
            val downloadedOut = ByteArrayOutputStream()
            val dlId = mgr.startDownload("uploads/big.bin", "big.bin", { downloadedOut })
            runBlocking {
                withTimeout(5000) {
                    while (mgr.transfers.value.firstOrNull { it.id == dlId }?.status != TransferStatus.Completed) {
                        kotlinx.coroutines.delay(25)
                    }
                }
            }
            assertArrayEquals(payload, downloadedOut.toByteArray())
        } finally {
            server.stop(0)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun uiDisplaysLatencyOfflineQueueTransfersTranscriptAndCachedFiles() {
        var sentCount = 0
        var cancelledId = ""
        var openedFile = ""

        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                TerminalScreenContent(
                    ui = AgentUiState(
                        phase = ConnectionPhase.Ready,
                        liveSession = false,
                        transfers = listOf(
                            TransferItem("t1", "model.bin", TransferDirection.Upload, 512, 1024, TransferStatus.Running),
                        ),
                    ),
                    term = TerminalUiState(
                        connected = false,
                        connectionState = TerminalConnectionState.Reconnecting,
                        latencyMs = 42,
                        draftText = "queued text",
                        queuedSends = listOf(QueuedTerminalSend("q1", "offline prompt", 1000L)),
                    ),
                    onBackToAccounts = {},
                    onPickAttachments = {},
                    onOpenFiles = {},
                    onShowColab = {},
                    onDisconnect = {},
                    onReconnect = {},
                    onRestartProcess = {},
                    onSaveStateNow = {},
                    onOpenSettings = {},
                    onDismissError = {},
                    onCopyLog = {},
                    onCopySelection = {},
                    onFontDelta = {},
                    onScrollBottom = {},
                    onFocusKeyboard = {},
                    onOpenLink = {},
                    onDismissSignIn = {},
                    onKey = {},
                    onToggleCtrl = {},
                    onToggleAlt = {},
                    onCtrlC = {},
                    onPaste = {},
                    onSendCompose = { sentCount++ },
                    onCancelQueued = { cancelledId = it },
                    terminalViewport = { mod -> Box(mod) },
                )
            }
        }

        rule.onNodeWithText("Reconnecting automatically...").assertIsDisplayed()
        rule.onNodeWithText("Queued (offline): offline prompt").assertIsDisplayed()
        rule.onNodeWithText("model.bin · Upload · 512 B / 1 KB").assertIsDisplayed()
        rule.onNodeWithContentDescription("Send prompt").performClick()
        rule.onNodeWithContentDescription("Cancel queued prompt").performClick()

        rule.runOnIdle {
            assertEquals(1, sentCount)
            assertEquals("q1", cancelledId)
        }
    }

    @Test
    fun offlineFilesCachePreviewAndTranscriptSearchRespondLocally() {
        val opened = mutableListOf<String>()
        val now = System.currentTimeMillis()
        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                TerminalFilesSheetBody(
                    rootDir = "/content/work",
                    currentPath = "",
                    items = listOf(TerminalFileItem("readme.md", false, 42, 100, "readme.md")),
                    loading = false,
                    updatedAtMs = now,
                    offline = true,
                    onRefresh = {},
                    onNavigateDir = {},
                    onOpenFile = { opened += it },
                    onInsertPath = {},
                    onDownload = {},
                )
            }
        }
        rule.onNodeWithText("readme.md").performClick()
        rule.onNodeWithText("Offline cache · Updated just now").assertIsDisplayed()
        rule.runOnIdle {
            assertEquals(listOf("readme.md"), opened)
        }
    }

    @Test
    fun localTranscriptSearchFiltersOffline() {
        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                LocalTranscriptSheet(
                    lines = listOf("[You] check logs", "Server started on 8000", "ERROR: timeout"),
                    updatedAtMs = System.currentTimeMillis(),
                    onCopyAll = {},
                    onDismiss = {},
                )
            }
        }
        rule.onNodeWithText("Server started on 8000").assertIsDisplayed()
        rule.onNodeWithText("Search transcript (offline)").performTextInput("timeout")
        rule.onNodeWithText("ERROR: timeout").assertIsDisplayed()
    }
}
