package com.smartiptv.multiplayer.caption

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections

/**
 * End-to-end check with the real whisper.cpp: recorded broadcast audio goes through the same
 * audio tap, chunker, filters and engine as in the app. Skipped unless the host library,
 * a model and recordings are given (see app/build.gradle.kts); prints what a viewer would see.
 */
class CaptionNativeTest {
    @Test fun realSpeechBecomesCaptions() {
        val model = System.getProperty("caption.model")?.let(::File)
        val audio = System.getProperty("caption.audio")?.let(::File)
        assumeTrue(model?.isFile == true && audio?.isDirectory == true && WhisperNative.available)
        val wavs = audio!!.listFiles { f -> f.name.endsWith(".wav") }!!.sorted()
        for (mode in listOf(CaptionMode.ORIGINAL, CaptionMode.ENGLISH)) for (wav in wavs) {
            val shown = Collections.synchronizedList(ArrayList<String>())
            val engine = CaptionEngine(
                config = { CaptionConfig(model, "auto", 4) },
                openTranscriber = { f ->
                    val h = WhisperNative.nativeInit(f.absolutePath, "")
                    object : Transcriber {
                        override fun transcribe(pcm: FloatArray, lang: String, translate: Boolean, threads: Int) =
                            WhisperNative.nativeTranscribe(h, pcm, lang, translate, threads, true)?.let(WhisperNative::parse)
                        override fun abort() = WhisperNative.nativeAbort(h)
                        override fun close() = WhisperNative.nativeFree(h)
                    }
                },
                translator = object : CaptionTranslator {
                    override fun supports(lang: String) = false
                    override suspend fun translate(text: String, from: String, to: String): String? = null
                    override fun close() {}
                },
                unavailableReason = { null },
            )
            var last = 0L
            val watcher = Thread {
                try { while (true) { val u = engine.ui.value; if (u.at != last && u.text.isNotEmpty()) { last = u.at; shown += "[${u.lang}] ${u.text}" }; Thread.sleep(20) } }
                catch (_: InterruptedException) {}
            }.apply { start() }
            engine.setMode(mode)
            while (engine.ui.value.status != CaptionStatus.LISTENING) Thread.sleep(20)
            engine.tap.configure(AudioFormat(16_000, 1, C.ENCODING_PCM_16BIT))
            engine.tap.flush()
            val bytes = wav.readBytes()
            val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).slice().order(ByteOrder.LITTLE_ENDIAN)
            // Feed in real time x4 (one second of audio every 250 ms).
            while (pcm.hasRemaining()) {
                val n = minOf(32_000, pcm.remaining())
                val part = ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder())
                val src = pcm.duplicate(); src.limit(src.position() + n); part.put(src); part.flip()
                pcm.position(pcm.position() + n)
                engine.tap.queueInput(part)
                Thread.sleep(250)
            }
            Thread.sleep(4000)
            engine.setMode(CaptionMode.OFF)
            watcher.interrupt()
            println("=== ${wav.name} · $mode")
            shown.forEach { println("  $it") }
        }
    }
}
