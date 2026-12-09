package com.smartiptv.multiplayer.caption

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs the real translation pack through ONNX Runtime (desktop build, same Java API as on
 * Android). Skipped unless -Pcaption.pack=<dir with the three pack files> is given.
 */
class T5TranslatorTest {
    @Test fun missingPackIsNotReady() {
        val t = T5Translator({ null })
        assertTrue(!t.ready())
        assertNull(t.toMalay("Hello."))
    }

    @Test fun brokenPackFailsOnceAndStops() {
        val bad = File.createTempFile("bad", ".onnx").apply { writeText("not a model") }
        val t = T5Translator({ TranslatorFiles(bad, bad, bad) })
        assertNull(t.toMalay("Hello."))
        assertTrue(!t.ready())
        bad.delete()
    }

    @Test fun translatesMovieLines() {
        val dir = System.getProperty("caption.pack")?.let(::File)
        assumeTrue(dir?.isDirectory == true)
        val t = T5Translator({
            TranslatorFiles(File(dir, TranslationPack.ENCODER), File(dir, TranslationPack.DECODER), File(dir, TranslationPack.VOCAB))
        })
        assertTrue(t.ready())
        val lines = listOf(
            "I told you not to come back here.",
            "Drop the weapon! Get down on the ground!",
            "Let's get out of here before the cops show up.",
            "I don't know what you're talking about.",
            "She's been missing for three days.",
        )
        val start = System.nanoTime()
        for (l in lines) {
            val ms = t.toMalay(l)
            println("$l\n  → $ms")
            assertNotNull(ms)
            assertTrue(ms!!.isNotBlank())
        }
        println("avg ${(System.nanoTime() - start) / 1_000_000 / lines.size} ms/line")
        assertEquals("", t.toMalay("  "))
        t.close()
        assertNotNull(t.toMalay("Thank you.")) // reloads after close
        t.close()
    }
}
