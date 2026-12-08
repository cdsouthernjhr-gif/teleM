package com.smartiptv.multiplayer.caption

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

const val CAPTION_RATE = 16_000

/**
 * Streaming down-mixer and resampler to the 16 kHz mono that Whisper expects.
 * Each output sample is the mean of the input samples it covers (a box low-pass), which is
 * enough for speech and costs one add per input sample on the audio thread.
 */
class Resampler16k(inRate: Int, private val channels: Int) {
    private val step = inRate.toDouble() / CAPTION_RATE
    private var phase = 0.0
    private var acc = 0f
    private var count = 0

    /** [frames] interleaved frames read by [sample](frame, channel) → mono 16 kHz into [out]. */
    inline fun process(frames: Int, sample: (Int, Int) -> Float, out: (Float) -> Unit) {
        for (f in 0 until frames) {
            var m = 0f
            for (c in 0 until channelCount) m += sample(f, c)
            push(m / channelCount, out)
        }
    }

    val channelCount get() = channels.coerceAtLeast(1)

    inline fun push(mono: Float, out: (Float) -> Unit) {
        if (accumulate(mono)) out(take())
    }

    @PublishedApi internal fun accumulate(x: Float): Boolean {
        acc += x; count++
        phase += 1.0
        return phase >= step
    }

    @PublishedApi internal fun take(): Float {
        val v = acc / count
        acc = 0f; count = 0; phase -= step
        return v
    }

    fun reset() { phase = 0.0; acc = 0f; count = 0 }
}

/** Fixed-size FIFO of 16 kHz samples shared by the audio thread (writer) and the caption worker. */
class PcmRing(seconds: Int = 30) {
    private val buf = FloatArray(seconds * CAPTION_RATE)
    private var start = 0
    private var size = 0

    @get:Synchronized val length: Int get() = size

    @Synchronized fun add(x: Float) {
        if (size == buf.size) { start = (start + 1) % buf.size; size-- }
        buf[(start + size) % buf.size] = x
        size++
    }

    @Synchronized fun addAll(xs: FloatArray, n: Int = xs.size) { for (i in 0 until n) add(xs[i]) }

    /** Copy of the oldest [n] samples without removing them. */
    @Synchronized fun peek(n: Int): FloatArray {
        val k = n.coerceAtMost(size)
        return FloatArray(k) { buf[(start + it) % buf.size] }
    }

    @Synchronized fun take(n: Int): FloatArray = peek(n).also { drop(it.size) }

    @Synchronized fun drop(n: Int) {
        val k = n.coerceIn(0, size)
        start = (start + k) % buf.size; size -= k
    }

    /** Keeps only the newest [n] samples (used when the device cannot keep up). */
    @Synchronized fun keepLast(n: Int) { if (size > n) drop(size - n) }

    @Synchronized fun clear() { start = 0; size = 0 }
}

object Pcm {
    fun rms(x: FloatArray, from: Int = 0, to: Int = x.size): Float {
        if (to <= from) return 0f
        var s = 0.0
        for (i in from until to) s += x[i] * x[i]
        return sqrt(s / (to - from)).toFloat()
    }

    /** Below this level a chunk is treated as silence and not sent to Whisper. */
    const val SILENCE_RMS = 0.004f

    /**
     * How many samples of [x] (oldest first) form the next chunk, or 0 to wait for more audio.
     * Prefers to cut in a pause between [minS] and [maxS] seconds so words are not split;
     * at [maxS] it cuts at the quietest 100 ms it found.
     */
    fun cutPoint(x: FloatArray, minS: Float = 4f, maxS: Float = 9f): Int {
        val min = (minS * CAPTION_RATE).toInt()
        val max = (maxS * CAPTION_RATE).toInt()
        if (x.size < min) return 0
        val win = CAPTION_RATE / 10
        val end = x.size.coerceAtMost(max)
        var best = -1
        var bestRms = Float.MAX_VALUE
        var i = min - win / 2
        while (i + win <= end) {
            val r = rms(x, i, i + win)
            if (r < bestRms) { bestRms = r; best = i + win / 2 }
            i += win / 2
        }
        if (best < 0) return if (x.size >= max) max else 0
        if (x.size >= max) return best
        // Before the limit, only cut in a real pause: much quieter than the chunk itself.
        val level = rms(x, 0, end)
        return if (bestRms < level * 0.2f || bestRms < SILENCE_RMS) best else 0
    }
}

/**
 * Pass-through audio processor in the player's audio sink. It never changes the sound; while
 * captions are on it copies the decoded PCM, down-mixed and resampled to 16 kHz, to [sink].
 * Encoded pass-through audio (AC-3/E-AC-3 sent to an amplifier) never reaches processors,
 * so captions are unavailable in that mode.
 */
@OptIn(UnstableApi::class)
class CaptionAudioTap(private val sink: (FloatArray, Int) -> Unit) : BaseAudioProcessor() {
    @Volatile var enabled = false
    private var resampler: Resampler16k? = null
    private var out = FloatArray(4096)
    private var outN = 0

    override fun onConfigure(f: AudioFormat): AudioFormat {
        if (f.encoding != C.ENCODING_PCM_16BIT && f.encoding != C.ENCODING_PCM_FLOAT) return AudioFormat.NOT_SET
        resampler = Resampler16k(f.sampleRate, f.channelCount)
        return f
    }

    override fun queueInput(input: ByteBuffer) {
        val n = input.remaining()
        if (n == 0) return
        val r = resampler
        if (enabled && r != null) tap(input.duplicate().order(ByteOrder.nativeOrder()), r)
        replaceOutputBuffer(n).put(input).flip()
    }

    private fun tap(b: ByteBuffer, r: Resampler16k) {
        val ch = r.channelCount
        outN = 0
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
            val s = b.asShortBuffer()
            val base = s.position()
            r.process(s.remaining() / ch, { f, c -> s.get(base + f * ch + c) / 32768f }, ::emit)
        } else {
            val s = b.asFloatBuffer()
            val base = s.position()
            r.process(s.remaining() / ch, { f, c -> s.get(base + f * ch + c) }, ::emit)
        }
        if (outN > 0) sink(out, outN)
    }

    private fun emit(x: Float) {
        if (outN == out.size) { sink(out, outN); outN = 0 }
        out[outN++] = x
    }

    override fun onFlush() { resampler?.reset() }
    override fun onReset() { resampler = null }
}
