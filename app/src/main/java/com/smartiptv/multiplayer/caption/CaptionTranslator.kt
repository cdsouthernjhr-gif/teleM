package com.smartiptv.multiplayer.caption

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.smartiptv.multiplayer.core.DiagLog
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** English → Malay translation of caption text, on the device. */
interface CaptionTranslator {
    /** True when the translation model is installed. */
    fun ready(): Boolean
    /** Malay translation of [english], or null when it failed / is not installed. */
    fun toMalay(english: String): String?
    fun close()
}

/** Files of the installed translation pack, or null if it is not (fully) installed. */
class TranslatorFiles(val encoder: File, val decoder: File, val vocab: File)

/**
 * Mesolitica T5-small translation model (trained on Malaysian English↔Malay data) running
 * with ONNX Runtime: the encoder reads "terjemah ke Melayu: <English>", the decoder then writes
 * the Malay sentence one token at a time (greedy, no repeated 3-token phrases).
 * Loaded on first use and released by [close] (when captions stop) to free ~150 MB.
 */
class T5Translator(private val files: () -> TranslatorFiles?, private val threads: Int = 2) : CaptionTranslator {
    private var env: OrtEnvironment? = null
    private var encoder: OrtSession? = null
    private var decoder: OrtSession? = null
    private var sp: SentencePiece? = null
    private var broken = false

    override fun ready() = !broken && files() != null

    @Synchronized private fun load(): Boolean {
        if (encoder != null) return true
        if (broken) return false
        val f = files() ?: return false
        return try {
            val e = OrtEnvironment.getEnvironment()
            val o = OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) }
            encoder = e.createSession(f.encoder.absolutePath, o)
            decoder = e.createSession(f.decoder.absolutePath, o)
            sp = SentencePiece.load(f.vocab)
            env = e
            true
        } catch (t: Throwable) {
            DiagLog.e("caption", "translator failed to load", t)
            broken = true
            close()
            false
        }
    }

    @Synchronized override fun toMalay(english: String): String? {
        val text = english.trim()
        if (text.isEmpty()) return ""
        if (!load()) return null
        val e = env!!
        val tok = sp!!
        // One sentence at a time: the model was trained on sentences and stays more faithful.
        val out = StringBuilder()
        for (s in Sentences.split(text)) {
            val ids = tok.encode(PREFIX + s) + EOS
            val t = try { translate(e, ids) } catch (t: Throwable) {
                DiagLog.w("caption", "translate failed: ${t.javaClass.simpleName}")
                return null
            }
            if (out.isNotEmpty()) out.append(' ')
            out.append(tok.decode(t))
        }
        return out.toString().trim()
    }

    private fun translate(e: OrtEnvironment, ids: IntArray): IntArray {
        val shape = longArrayOf(1, ids.size.toLong())
        val input = LongBuffer.wrap(LongArray(ids.size) { ids[it].toLong() })
        val mask = LongBuffer.wrap(LongArray(ids.size) { 1L })
        OnnxTensor.createTensor(e, input, shape).use { inT ->
            OnnxTensor.createTensor(e, mask, shape).use { maskT ->
                encoder!!.run(mapOf("input_ids" to inT, "attention_mask" to maskT)).use { enc ->
                    val hidden = enc[0] as OnnxTensor
                    return Greedy.decode(maxNew = (ids.size * 2 + 8).coerceAtMost(160)) { prefix ->
                        val d = LongBuffer.wrap(LongArray(prefix.size) { prefix[it].toLong() })
                        OnnxTensor.createTensor(e, d, longArrayOf(1, prefix.size.toLong())).use { dT ->
                            decoder!!.run(mapOf("decoder_input_ids" to dT, "hidden" to hidden, "attention_mask" to maskT)).use { r ->
                                val fb: FloatBuffer = (r[0] as OnnxTensor).floatBuffer
                                FloatArray(fb.remaining()).also { fb.get(it) }
                            }
                        }
                    }
                }
            }
        }
    }

    @Synchronized override fun close() {
        runCatching { encoder?.close() }; runCatching { decoder?.close() }
        encoder = null; decoder = null; sp = null; env = null
    }

    companion object {
        const val PREFIX = "terjemah ke Melayu: "
        const val EOS = 1
    }
}

/** Greedy decoding for an encoder-decoder model; pure, unit-tested with a fake model. */
object Greedy {
    const val START = 0
    const val EOS = 1

    /** [logits]: next-token scores given the tokens so far (starting with [START]). */
    fun decode(maxNew: Int, noRepeatNgram: Int = 3, logits: (IntArray) -> FloatArray): IntArray {
        val out = ArrayList<Int>()
        out += START
        repeat(maxNew) {
            val l = logits(out.toIntArray())
            banRepeats(out, noRepeatNgram, l)
            var best = 0
            for (i in 1 until l.size) if (l[i] > l[best]) best = i
            if (best == EOS) return out.drop(1).toIntArray()
            out += best
        }
        return out.drop(1).toIntArray()
    }

    /** Forbids any token that would repeat an n-gram already produced (stops loops). */
    private fun banRepeats(seq: List<Int>, n: Int, l: FloatArray) {
        if (seq.size < n) return
        val tail = seq.subList(seq.size - (n - 1), seq.size)
        for (i in 0..seq.size - n) {
            if (seq.subList(i, i + n - 1) == tail) {
                val t = seq[i + n - 1]
                if (t in l.indices) l[t] = Float.NEGATIVE_INFINITY
            }
        }
    }
}

/** Sentence splitting and assembly of caption fragments into whole sentences. */
object Sentences {
    private val boundary = Regex("""(?<=[.!?…])\s+""")
    private val ends = Regex("""[.!?…]["')\]]?$""")

    fun split(text: String): List<String> = text.split(boundary).map { it.trim() }.filter { it.isNotEmpty() }
    fun isComplete(text: String) = ends.containsMatchIn(text.trim())
}

/**
 * Whisper cuts speech every 4–9 s, often mid-sentence. Translating half a sentence gives poor
 * Malay, so fragments are held until a sentence ends, a second fragment arrives, the text gets
 * long, or [flushAfterMs] passes without new speech.
 */
class SentenceAssembler(private val maxChars: Int = 180, val flushAfterMs: Long = 2_500) {
    private var pending = ""
    private var since = 0L

    val hasPending get() = pending.isNotEmpty()

    /** Adds a fragment; returns text ready to translate (complete sentences), or "". */
    fun add(fragment: String, now: Long): String {
        val wasPending = pending.isNotEmpty()
        val all = (pending + " " + fragment).trim()
        pending = ""
        if (all.isEmpty()) return ""
        if (Sentences.isComplete(all) || wasPending || all.length >= maxChars) return all
        // Keep the unfinished tail, release finished sentences now.
        val parts = Sentences.split(all)
        val done = parts.dropLast(1).joinToString(" ")
        pending = parts.last()
        since = now
        return done
    }

    /** Text held for too long ([force]: regardless of age). */
    fun flush(now: Long, force: Boolean = false): String {
        if (pending.isEmpty() || (!force && now - since < flushAfterMs)) return ""
        return pending.also { pending = "" }
    }

    fun clear() { pending = "" }
}
