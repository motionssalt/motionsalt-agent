package com.motionsalt.agent

import com.motionsalt.agent.data.AgentApiClient
import com.motionsalt.core.Pairing
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress

class TerminalApiClientTest {
    @Test
    fun sessionFilesUploadDownloadAndSaveRoundTrip() {
        var lastMethodPath = ""
        var lastBody = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path + (ex.requestURI.rawQuery?.let { "?$it" } ?: "")
            lastMethodPath = "${ex.requestMethod} $path"
            lastBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val auth = ex.requestHeaders.getFirst("Authorization")
            if (auth != "Bearer tok123") {
                val b = """{"error":{"code":"unauthorized"}}""".toByteArray()
                ex.sendResponseHeaders(401, b.size.toLong())
                ex.responseBody.use { it.write(b) }
                return@createContext
            }
            val (code, bytes) = when {
                ex.requestURI.path == "/api/v1/term/session" -> 200 to """{"ok":true,"restored":{"auth":2,"conv":1,"work":3},"last_saved":{"auth":1700000000},"last_error":"","has_credentials":true,"workdir":"/content/work","sync_rev":4,"teammate":"Victor","peers":[{"runtime":"rt2","who":"Sarah","status":"active","last_seen":1700000010}],"conflicts":["app.py.conflict-sarah-r4"]}""".toByteArray()
                ex.requestURI.path == "/api/v1/term/upload" -> 200 to """{"ok":true,"path":"/content/work/uploads/hello.txt","name":"hello.txt","size":5,"typed":true}""".toByteArray()
                ex.requestURI.path == "/api/v1/term/files" -> 200 to """{"root":"/content/work","path":"","items":[{"name":"uploads","dir":true,"size":0,"mtime":10,"path":"uploads"},{"name":"out.txt","dir":false,"size":4,"mtime":11,"path":"out.txt"}]}""".toByteArray()
                ex.requestURI.path == "/api/v1/term/files/download" -> 200 to "DATA".toByteArray()
                ex.requestURI.path == "/api/v1/term/persist/save" -> 200 to """{"ok":true,"saved":{"auth":"saved","work":"saved"}}""".toByteArray()
                else -> 404 to """{"detail":"not found"}""".toByteArray()
            }
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val client = AgentApiClient(Pairing("http://127.0.0.1:${server.address.port}", "tok123", "s1"))

            val sess = client.openTerminalSession("ghp_pat", "victor", "motionssalt/motionsalt-agent-data")
            assertEquals("POST /api/v1/term/session", lastMethodPath)
            assertTrue(lastBody.contains("victor"))
            assertTrue(sess.hasCredentials)
            assertEquals(2, sess.restored["auth"])
            assertEquals("/content/work", sess.workdir)
            assertEquals(4, sess.syncRev)
            assertEquals("Victor", sess.teammate)
            assertEquals(listOf("Sarah"), sess.peers.map { it.who })
            assertEquals(listOf("app.py.conflict-sarah-r4"), sess.conflicts)

            val up = client.uploadTerminalFile("hello.txt", "hello".toByteArray(), "text/plain", typePath = true)
            assertEquals("POST /api/v1/term/upload?type=true", lastMethodPath)
            assertEquals("/content/work/uploads/hello.txt", up.path)
            assertTrue(up.typed)

            val listing = client.listTerminalFiles("")
            assertEquals("/content/work", listing.root)
            assertEquals(2, listing.items.size)
            assertTrue(listing.items[0].isDir)
            assertEquals("out.txt", listing.items[1].name)

            val out = ByteArrayOutputStream()
            client.downloadTerminalFileTo("out.txt", out)
            assertEquals("DATA", out.toString(Charsets.UTF_8.name()))

            val saved = client.saveTerminalStateNow()
            assertEquals(mapOf("auth" to "saved", "work" to "saved"), saved)
        } finally {
            server.stop(0)
        }
    }
}
