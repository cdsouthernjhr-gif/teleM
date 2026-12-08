package com.smartiptv.multiplayer.caption

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class CaptionTextTest {
    @Test fun collapsesWhisperLoops() {
        assertEquals("Okey, baik.", CaptionText.collapseRepeats("Okey, baik. baik. baik. baik. baik."))
        assertEquals("Ini lagu kita", CaptionText.collapseRepeats("Ini lagu kita lagu kita lagu kita"))
        // two repeats of a short phrase are normal speech and stay
        assertEquals("baik baik saja", CaptionText.collapseRepeats("baik baik saja"))
        assertEquals("But we kept investing. Our biggest assets are people.",
            CaptionText.collapseRepeats("But we kept investing. Our biggest assets are people. Our biggest assets are people."))
        assertEquals("Jadi semua sementara jiran pun tengok cantik dah dibuat. Jadi",
            CaptionText.collapseRepeats(("Jadi semua sementara jiran pun tengok cantik dah dibuat. ".repeat(5) + "Jadi").trim()))
        assertEquals("Alive!", CaptionText.collapseRepeats("AliveAliveAliveAlive!"))
    }

    @Test fun removesTagsAndDialogueDashes() {
        assertEquals("Saya telah panggil. Apa?", CaptionText.clean("[MUSIC] - Saya telah panggil. -  Apa? (Lirik)"))
    }

    @Test fun musicOnlyAndHallucinations() {
        assertTrue(CaptionText.isMusicOnly(Transcript("en", listOf(0f to " [MUSIC]"))))
        assertTrue(CaptionText.isMusicOnly(Transcript("ms", listOf(0f to " (Lirik) (Lirik)"))))
        assertFalse(CaptionText.isMusicOnly(Transcript("ms", listOf(0f to " Selamat pagi"))))
        assertEquals("", CaptionText.render(Transcript("ms", listOf(0.6f to " Terima kasih kerana menonton!"))))
        assertEquals("", CaptionText.render(Transcript("en", listOf(0.01f to " Thank you."))))
        assertEquals("", CaptionText.render(Transcript("ru", listOf(0f to " ТРЕВОЖНАЯ МУЗЫКА"))))
        assertEquals("", CaptionText.render(Transcript("en", listOf(0f to " THE END"))))
        assertEquals("", CaptionText.render(Transcript("ru", listOf(0f to " Редактор субтитров А. Синецкая Корректор А. Кулакова"))))
        val loop = "so there is no one, so all the men, the people, the people who were in the army, they were all doing the same thing, " +
            "so there was no one, so all the men, the people, the people who were in the army, they were all doing the same thing, " +
            "so there was no one, so all the men, the people who were in the army, they were all doing the same thing, so there was no one"
        assertEquals("so there is no one, so all the men, the people, the people who were in the army, they were all doing the same thing, so there was…",
            CaptionText.render(Transcript("ms", listOf(0f to loop))))
        // inside real speech the phrase stays
        assertEquals("Terima kasih Dato atas penjelasan tadi.",
            CaptionText.render(Transcript("ms", listOf(0.01f to " Terima kasih Dato atas penjelasan tadi."))))
        assertEquals("Ibu pula ke situ. Kita nak tahu.",
            CaptionText.render(Transcript("ms", listOf(0f to " Ibu pula ke situ.", 0.1f to " Kita nak tahu."))))
    }

    @Test fun languageLockSettlesAndUnlocks() {
        val l = LanguageLock()
        assertEquals("auto", l.next()); l.onResult("ms")
        assertEquals("auto", l.next()); l.onResult("id")
        assertEquals("auto", l.next()); l.onResult("ms")
        assertEquals("auto", l.next()); l.onResult("ms")
        assertEquals("ms", l.locked)
        // locked chunks are forced to Malay, every sixth one is detected again
        val seen = (1..12).map { l.next().also { lang -> l.onResult(if (lang == "auto") "en" else lang) } }
        assertEquals(listOf("ms", "ms", "ms", "ms", "ms", "auto", "ms", "ms", "ms", "ms", "ms", "auto"), seen)
        assertEquals(null, l.locked) // two English probes in a row: the channel changed language
    }

    @Test fun parsesNativeRows() {
        val t = WhisperNative.parse(arrayOf("ms", "0.120\t Selamat pagi", "0.900\t[MUSIC]"))
        assertEquals("ms", t.lang)
        assertEquals(listOf(0.12f to " Selamat pagi", 0.9f to "[MUSIC]"), t.segments)
    }
}

class CaptionAudioTest {
    @Test fun resamplesToSixteenKilohertz() {
        for (rate in listOf(48_000, 44_100, 32_000, 22_050)) {
            val r = Resampler16k(rate, 2)
            var out = 0
            r.process(rate * 3, { f, c -> if (c == 0) 0.5f else 0.1f }) { x -> out++; assertEquals(0.3f, x, 1e-4f) }
            assertTrue("$rate -> $out", abs(out - 48_000) <= 1)
        }
    }

    @Test fun ringKeepsNewestAudio() {
        val ring = PcmRing(1)
        ring.addAll(FloatArray(CAPTION_RATE + 10) { it.toFloat() })
        assertEquals(CAPTION_RATE, ring.length)
        assertEquals(10f, ring.peek(1)[0])
        ring.keepLast(5)
        assertEquals(listOf(16005f, 16006f, 16007f, 16008f, 16009f), ring.take(10).toList())
        assertEquals(0, ring.length)
    }

    @Test fun cutsAtPauses() {
        val speech = tone(5.0) + FloatArray(CAPTION_RATE / 2) + tone(2.0)
        val cut = Pcm.cutPoint(speech)
        assertTrue("cut $cut in the pause", cut in 5 * CAPTION_RATE..(5.5 * CAPTION_RATE).toInt())
        assertEquals(0, Pcm.cutPoint(tone(6.0))) // no pause yet, below 9 s: wait
        val long = Pcm.cutPoint(tone(10.0))
        assertTrue(long in 4 * CAPTION_RATE..9 * CAPTION_RATE)
        assertEquals(0, Pcm.cutPoint(tone(3.0)))
    }

    @Test fun tapPassesAudioThroughUnchanged() {
        val got = ArrayList<Float>()
        val tap = CaptionAudioTap { b, n -> for (i in 0 until n) got += b[i] }
        tap.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        tap.flush()
        val pcm = pcm16(tone(0.5, 48_000), channels = 2)
        tap.queueInput(pcm.duplicate())
        val out = tap.output
        assertEquals(pcm, out) // sound unchanged
        assertEquals(0, got.size) // captions off: nothing copied
        tap.enabled = true
        tap.queueInput(pcm.duplicate())
        assertEquals(8_000, got.size, 2)
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) =
        assertTrue("$actual ≈ $expected", abs(expected - actual) <= tolerance)
}

/** Whole engine with a fake Whisper and translator: audio in, caption text out. */
class CaptionEngineTest {
    private val calls = Collections.synchronizedList(ArrayList<String>())
    private val pool = Executors.newSingleThreadExecutor()
    private var lang = "en"
    private var text = " Good evening, here is the news."
    private var translation: String? = "Selamat malam, inilah berita."
    private val model = File.createTempFile("model", ".bin")

    private val fake = object : Transcriber {
        override fun transcribe(pcm: FloatArray, lang: String, translate: Boolean, threads: Int): Transcript {
            calls += "whisper lang=$lang translate=$translate ${pcm.size / CAPTION_RATE}s"
            return Transcript(this@CaptionEngineTest.lang, listOf(0.05f to text))
        }
        override fun abort() {}
        override fun close() { calls += "close" }
    }
    private val translator = object : CaptionTranslator {
        override fun supports(lang: String) = true
        override suspend fun translate(text: String, from: String, to: String): String? { calls += "translate $from>$to"; return translation }
        override fun close() {}
    }

    private fun engine(model: File? = this.model) = CaptionEngine(
        config = { CaptionConfig(model, "auto", 2) },
        openTranscriber = { fake },
        translator = translator,
        unavailableReason = { null },
        worker = pool.asCoroutineDispatcher(),
        idleWaitMs = 10,
    )

    @After fun tearDown() { pool.shutdownNow(); model.delete() }

    private fun feed(e: CaptionEngine, samples: FloatArray) {
        e.tap.configure(AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
        e.tap.flush()
        val b = pcm16(upsample3(samples), 1)
        e.tap.queueInput(b)
    }

    private fun waitFor(e: CaptionEngine, p: (CaptionUi) -> Boolean) = runBlocking { withTimeout(5_000) { e.ui.first(p) } }

    @Test fun originalLanguage() {
        val e = engine()
        e.setMode(CaptionMode.ORIGINAL)
        waitFor(e) { it.status == CaptionStatus.LISTENING }
        feed(e, tone(5.0) + FloatArray(CAPTION_RATE) + tone(1.0))
        val u = waitFor(e) { it.text.isNotEmpty() }
        assertEquals("Good evening, here is the news.", u.text)
        assertEquals("en", u.lang)
        assertFalse(u.translated)
        assertTrue(calls.first(), calls.first().startsWith("whisper lang=auto translate=false 5s"))
        e.setMode(CaptionMode.OFF)
    }

    @Test fun malayTranslatesOtherLanguages() {
        val e = engine()
        e.setMode(CaptionMode.MALAY)
        waitFor(e) { it.status == CaptionStatus.LISTENING }
        feed(e, tone(5.0) + FloatArray(CAPTION_RATE) + tone(1.0))
        val u = waitFor(e) { it.text.isNotEmpty() }
        assertEquals("Selamat malam, inilah berita.", u.text)
        assertTrue(u.translated)
        assertTrue(calls.contains("translate en>ms"))
        e.setMode(CaptionMode.OFF)
    }

    @Test fun malaySpeechIsNotTranslatedAndMissingPackFallsBack() {
        lang = "ms"; text = " Selamat pagi Malaysia."
        val e = engine()
        e.setMode(CaptionMode.MALAY)
        waitFor(e) { it.status == CaptionStatus.LISTENING }
        feed(e, tone(5.0) + FloatArray(CAPTION_RATE) + tone(1.0))
        assertEquals("Selamat pagi Malaysia.", waitFor(e) { it.text.isNotEmpty() }.text)
        assertFalse(calls.any { it.startsWith("translate") })

        lang = "id"; text = " Selamat pagi Indonesia."; translation = null
        e.reset()
        feed(e, tone(5.0) + FloatArray(CAPTION_RATE) + tone(1.0))
        val u = waitFor(e) { it.text.isNotEmpty() }
        assertEquals("Selamat pagi Indonesia.", u.text)
        assertEquals(CaptionNote.NO_TRANSLATION, u.note)
        e.setMode(CaptionMode.OFF)
    }

    @Test fun englishUsesWhisperTranslation() {
        lang = "ms"; text = " Good morning Malaysia."
        val e = engine()
        e.setMode(CaptionMode.ENGLISH)
        waitFor(e) { it.status == CaptionStatus.LISTENING }
        feed(e, tone(5.0) + FloatArray(CAPTION_RATE) + tone(1.0))
        val u = waitFor(e) { it.text.isNotEmpty() }
        assertTrue(u.translated)
        assertTrue(calls.first().contains("translate=true"))
        e.setMode(CaptionMode.OFF)
    }

    @Test fun silenceIsSkippedAndModelIsRequired() {
        val e = engine()
        e.setMode(CaptionMode.ORIGINAL)
        waitFor(e) { it.status == CaptionStatus.LISTENING }
        feed(e, FloatArray(10 * CAPTION_RATE))
        Thread.sleep(300)
        assertTrue(calls.none { it.startsWith("whisper") })
        e.setMode(CaptionMode.OFF)
        Thread.sleep(100)
        assertTrue(calls.contains("close"))

        val none = engine(model = null)
        none.setMode(CaptionMode.ORIGINAL)
        waitFor(none) { it.status == CaptionStatus.NEED_MODEL }
    }
}

private fun tone(seconds: Double, rate: Int = CAPTION_RATE) =
    FloatArray((seconds * rate).toInt()) { (0.3 * sin(2 * PI * 220 * it / rate)).toFloat() }

private fun upsample3(x: FloatArray) = FloatArray(x.size * 3) { x[it / 3] }

private fun pcm16(x: FloatArray, channels: Int): ByteBuffer {
    val b = ByteBuffer.allocateDirect(x.size * channels * 2).order(ByteOrder.nativeOrder())
    for (v in x) repeat(channels) { b.putShort((v * 32767).toInt().toShort()) }
    b.flip()
    return b
}
