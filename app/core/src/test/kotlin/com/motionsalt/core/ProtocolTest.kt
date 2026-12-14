package com.motionsalt.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProtocolTest {
    @Test
    fun roundTripPairing() {
        val p = Pairing(url = "https://abc.trycloudflare.com", token = "secret1234", id = "sess1")
        val code = Protocol.encode(p)
        val parsed = Protocol.parse("Code: $code")
        assertEquals(p, parsed)
    }

    @Test
    fun deepLinkExtract() {
        val p = Pairing(url = "https://xyz.trycloudflare.com/", token = "tok9999", id = "s2")
        val code = Protocol.encode(p)
        val parsed = Protocol.parse("motionsalt-agent://connect?code=$code")
        assertEquals("https://xyz.trycloudflare.com", parsed.url)
        assertEquals("tok9999", parsed.token)
        assertEquals("s2", parsed.id)
    }

    @Test
    fun refusesPublicRepoForUserData() {
        assertThrows(IllegalStateException::class.java) {
            DataRepoGuard.requirePrivateTarget(PUBLIC_CODE_REPO, isPrivate = false)
        }
        assertThrows(IllegalStateException::class.java) {
            DataRepoGuard.requirePrivateTarget("motionssalt/some-public-repo", isPrivate = false)
        }
        DataRepoGuard.requirePrivateTarget(DEFAULT_DATA_REPO, isPrivate = true)
    }

    @Test
    fun colabNotebookExistsIsValidAndHasLaunchCell() {
        val relPath = COLAB_NOTEBOOK.substringAfter("/blob/main/")
        val candidates = listOf(
            File(relPath),
            File("../$relPath"),
            File("../../$relPath"),
        )
        val nbFile = candidates.firstOrNull { it.isFile }
        assertTrue("Could not find $relPath from ${File(".").absolutePath}", nbFile != null)

        val root = JSONObject(nbFile!!.readText())
        assertEquals(4, root.optInt("nbformat", -1))
        val minor = root.optInt("nbformat_minor", -1)
        assertTrue("nbformat_minor must be >= 0", minor >= 0)

        val cells = root.optJSONArray("cells")
        assertTrue("Notebook must have non-empty cells array", cells != null && cells.length() > 0)

        var foundCodeCell = false
        for (i in 0 until cells!!.length()) {
            val cell = cells.getJSONObject(i)
            if (minor >= 5) {
                assertTrue("Cell $i missing id required by nbformat 4.5", cell.optString("id").isNotBlank())
            }
            if (cell.optString("cell_type") == "code") {
                val cellView = cell.optJSONObject("metadata")?.optString("cellView").orEmpty()
                assertEquals("form", cellView)
                val srcArr = cell.optJSONArray("source")
                assertTrue("Code cell must have non-empty source", srcArr != null && srcArr.length() > 0)
                val src = (0 until srcArr!!.length()).joinToString("") { srcArr.getString(it) }
                assertTrue("Code cell missing #@title", src.contains("#@title"))
                assertTrue("Code cell missing start_motionsalt_agent()", src.contains("start_motionsalt_agent()"))
                foundCodeCell = true
            }
        }
        assertTrue("Notebook must contain at least one code cell", foundCodeCell)
    }
}
