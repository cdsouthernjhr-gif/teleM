package com.smartiptv.multiplayer.caption

import android.content.Context
import com.smartiptv.multiplayer.core.DiagLog
import java.io.File

/** Speech-to-text for one chunk of 16 kHz mono audio. */
interface Transcriber {
    /** [lang]: "auto" or a Whisper code; [translate]: output English. Null when aborted/failed. */
    fun transcribe(pcm: FloatArray, lang: String, translate: Boolean, threads: Int): Transcript?
    fun abort()
    fun close()
}

/** JNI bridge to whisper.cpp (app/src/main/cpp). */
object WhisperNative {
    /** Null when the library loaded, otherwise why captions cannot run on this device. */
    val loadError: String? by lazy {
        try { System.loadLibrary("caption"); null } catch (t: Throwable) {
            DiagLog.w("caption", "native library unavailable: ${t.javaClass.simpleName}")
            t.message ?: t.javaClass.simpleName
        }
    }

    val available get() = loadError == null

    @JvmStatic external fun nativeInit(model: String, libDir: String, vad: String): Long
    @JvmStatic external fun nativeTranscribe(ctx: Long, pcm: FloatArray, lang: String, translate: Boolean, threads: Int, fast: Boolean): Array<String>?
    @JvmStatic external fun nativeAbort(ctx: Long)
    @JvmStatic external fun nativeFree(ctx: Long)
    @JvmStatic external fun nativeSystemInfo(): String

    fun open(context: Context, model: File): Transcriber? {
        if (!available) return null
        val h = nativeInit(model.absolutePath, context.applicationInfo.nativeLibraryDir, vadModel(context)?.absolutePath.orEmpty())
        if (h == 0L) { DiagLog.w("caption", "model failed to load: ${model.name}"); return null }
        DiagLog.i("caption", "whisper ready: ${model.name} · ${nativeSystemInfo().take(160)}")
        return NativeTranscriber(h)
    }

    /**
     * Silero voice-activity model (0.9 MB, MIT) shipped in the APK: Whisper then only hears the
     * parts with speech, so film music and sound effects do not turn into invented text.
     */
    private fun vadModel(context: Context): File? = try {
        val f = File(File(context.filesDir, "caption-models"), VAD_ASSET.substringAfterLast('/'))
        if (!f.isFile) {
            f.parentFile?.mkdirs()
            context.assets.open(VAD_ASSET).use { i -> f.outputStream().use { i.copyTo(it) } }
        }
        f
    } catch (e: Exception) { DiagLog.w("caption", "no VAD model: ${e.javaClass.simpleName}"); null }

    private const val VAD_ASSET = "caption/ggml-silero-v5.1.2.bin"

    /** Parses the JNI result [language, "noSpeech\ttext", ...]. */
    fun parse(rows: Array<String>): Transcript = Transcript(
        rows.firstOrNull().orEmpty(),
        rows.drop(1).map { r ->
            val tab = r.indexOf('\t')
            (if (tab > 0) r.substring(0, tab).toFloatOrNull() ?: 0f else 0f) to (if (tab >= 0) r.substring(tab + 1) else r)
        },
    )

    private class NativeTranscriber(@Volatile private var h: Long) : Transcriber {
        override fun transcribe(pcm: FloatArray, lang: String, translate: Boolean, threads: Int): Transcript? {
            val ctx = h.takeIf { it != 0L } ?: return null
            return nativeTranscribe(ctx, pcm, lang, translate, threads, true)?.let(::parse)
        }
        override fun abort() { h.takeIf { it != 0L }?.let(::nativeAbort) }
        override fun close() { val ctx = h; h = 0; if (ctx != 0L) nativeFree(ctx) }
    }
}
