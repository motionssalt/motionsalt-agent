package com.motionsalt.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AppResourcesAndColabHostTest {
    private fun findResDir(): File {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
        )
        return candidates.first { it.isDirectory }
    }

    @Test
    fun adaptiveIconAndMonochromeVectorsExistAndAreDistinct() {
        val res = findResDir()
        for (name in listOf("ic_launcher.xml", "ic_launcher_round.xml")) {
            val xml = File(res, "mipmap-anydpi-v26/$name").readText()
            assertTrue("$name missing <adaptive-icon>", xml.contains("<adaptive-icon"))
            assertTrue("$name missing <background>", xml.contains("<background"))
            assertTrue("$name missing <foreground>", xml.contains("<foreground"))
            assertTrue("$name missing <monochrome>", xml.contains("<monochrome"))
        }

        val bg = File(res, "drawable/ic_launcher_background.xml").readText()
        val fg = File(res, "drawable/ic_launcher_foreground.xml").readText()
        val mono = File(res, "drawable/ic_launcher_monochrome.xml").readText()
        assertTrue(bg.contains("<vector"))
        assertTrue(fg.contains("<vector"))
        assertTrue(mono.contains("<vector"))
        assertTrue(mono.contains("#000000"))
        // Ensure Upscaler's M-mark path was completely replaced
        assertFalse(mono.contains("M29.12,35.04"))
        assertFalse(File(res, "drawable-xxxhdpi/ic_launcher_foreground.png").exists())
    }
}
