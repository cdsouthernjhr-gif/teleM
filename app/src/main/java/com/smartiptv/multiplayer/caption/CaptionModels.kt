package com.smartiptv.multiplayer.caption

import android.content.Context
import android.os.StatFs
import com.smartiptv.multiplayer.core.DiagLog
import com.smartiptv.multiplayer.core.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** One file of a downloadable model, checked against [sha256] before it is used. */
data class RemoteFile(val name: String, val url: String, val sha256: String, val bytes: Long)

/** Something the caption feature downloads once: a speech model or the translation pack. */
interface Downloadable {
    val id: String
    val files: List<RemoteFile>
    val sizeMb: Int get() = (files.sumOf { it.bytes } / 1_000_000).toInt()
}

/**
 * Multilingual Whisper models (Malay, English, Indonesian, Chinese, Tamil ... in one file),
 * 5-bit quantised builds published by the whisper.cpp project.
 */
enum class CaptionModel(override val id: String, val file: String, bytes: Long, sha256: String) : Downloadable {
    TINY("tiny", "ggml-tiny-q5_1.bin", 32_152_673, "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"),
    BASE("base", "ggml-base-q5_1.bin", 59_707_625, "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"),
    SMALL("small", "ggml-small-q5_1.bin", 190_085_487, "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb");

    override val files = listOf(RemoteFile(file, "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$file", sha256, bytes))

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id } ?: BASE
    }
}

/**
 * English → Malay translation: Mesolitica's T5-small "standard bahasa" translation model,
 * converted to ONNX with 8-bit weights, plus its SentencePiece vocabulary. Hosted as assets of
 * this project's "caption-models-1" release (converted from huggingface.co/mesolitica).
 */
object TranslationPack : Downloadable {
    override val id = "t5-ms"
    private const val BASE_URL = "https://github.com/cdsouthernjhr-gif/teleM/releases/download/caption-models-1/"
    const val ENCODER = "t5-ms-encoder-int8.onnx"
    const val DECODER = "t5-ms-decoder-int8.onnx"
    const val VOCAB = "t5-ms-vocab.tsv"
    override val files = listOf(
        RemoteFile(ENCODER, BASE_URL + ENCODER, "dd313a1b835b226740b3682a88fd084e3ca1e0b66076c78f5412547056bb1d40", 35_507_454),
        RemoteFile(DECODER, BASE_URL + DECODER, "b7bd0b6475a3486bedf9d6b59398f82acf737f3b39407bcd9b09716779926d8b", 58_427_560),
        RemoteFile(VOCAB, BASE_URL + VOCAB, "d74b043a00d32d253de7dfa10de55e9b91afecf657bfd69ec10d5912e9e3d8d3", 1_003_878),
    )
}

data class ModelDownload(val item: Downloadable, val done: Long, val total: Long, val error: String? = null, val finished: Boolean = false) {
    val percent get() = if (total > 0) (done * 100 / total).toInt() else 0
}

class CaptionModels(private val context: Context, private val scope: CoroutineScope) {
    private val dir get() = File(context.filesDir, "caption-models").apply { mkdirs() }
    private val _download = MutableStateFlow<ModelDownload?>(null)
    val download: StateFlow<ModelDownload?> = _download
    private var job: Job? = null

    fun file(name: String) = File(dir, name)
    fun file(m: CaptionModel) = file(m.file)
    fun isInstalled(d: Downloadable) = d.files.all { f -> file(f.name).let { it.isFile && it.length() == f.bytes } }
    fun installed() = CaptionModel.entries.filter(::isInstalled)
    fun delete(d: Downloadable) = d.files.forEach { file(it.name).delete() }

    val isDownloading get() = job?.isActive == true

    /** Downloads [d] in the background; progress and the result are published in [download]. */
    fun start(d: Downloadable) {
        if (isDownloading) return
        job = scope.launch(Dispatchers.IO) {
            val total = d.files.sumOf { it.bytes }
            var base = 0L
            try {
                val free = StatFs(dir.path).availableBytes
                if (free < total * 11 / 10 + 50_000_000L) throw IOException("Not enough storage (${free / 1_000_000} MB free)")
                _download.value = ModelDownload(d, 0, total)
                for (f in d.files) {
                    if (file(f.name).let { it.isFile && it.length() == f.bytes }) { base += f.bytes; continue }
                    fetch(f) { done -> _download.value = ModelDownload(d, base + done, total) }
                    base += f.bytes
                }
                DiagLog.i("caption", "${d.id} installed")
                _download.value = ModelDownload(d, total, total, finished = true)
            } catch (e: Exception) {
                val cancelled = e is kotlinx.coroutines.CancellationException
                val msg = if (cancelled) "cancelled" else e.message ?: e.javaClass.simpleName
                DiagLog.w("caption", "${d.id} download failed: $msg")
                _download.value = ModelDownload(d, 0, 0, error = msg, finished = true)
                if (cancelled) throw e
            }
        }
    }

    private suspend fun fetch(f: RemoteFile, progress: (Long) -> Unit) {
        val tmp = file(f.name + ".part")
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            Http.client().newCall(Request.Builder().url(f.url).build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                val body = r.body ?: throw IOException("empty response")
                tmp.outputStream().use { out ->
                    body.byteStream().use { inp ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var last = 0L
                        while (true) {
                            kotlin.coroutines.coroutineContext.ensureActive()
                            val n = inp.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n); sha.update(buf, 0, n); done += n
                            if (done - last > 512 * 1024) { last = done; progress(done) }
                        }
                    }
                }
            }
            val got = sha.digest().joinToString("") { "%02x".format(it) }
            if (got != f.sha256) throw IOException("Checksum mismatch - download damaged, try again")
            if (!tmp.renameTo(file(f.name))) throw IOException("Could not save ${f.name}")
        } finally {
            tmp.delete()
        }
    }

    fun cancel() { job?.cancel() }
}
