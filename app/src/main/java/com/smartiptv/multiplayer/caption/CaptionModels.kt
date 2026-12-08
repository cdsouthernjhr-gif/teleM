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

/**
 * Multilingual Whisper models (Malay, English, Indonesian, Chinese, Tamil ... in one file),
 * 5-bit quantised builds published by the whisper.cpp project. Each download is checked
 * against the SHA-256 below before it is used.
 */
enum class CaptionModel(val id: String, val file: String, val sizeMb: Int, val sha256: String) {
    TINY("tiny", "ggml-tiny-q5_1.bin", 31, "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"),
    BASE("base", "ggml-base-q5_1.bin", 57, "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"),
    SMALL("small", "ggml-small-q5_1.bin", 182, "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb");

    val url get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$file"

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id } ?: BASE
    }
}

data class ModelDownload(val model: CaptionModel, val done: Long, val total: Long, val error: String? = null, val finished: Boolean = false) {
    val percent get() = if (total > 0) (done * 100 / total).toInt() else 0
}

class CaptionModels(private val context: Context, private val scope: CoroutineScope) {
    private val dir get() = File(context.filesDir, "caption-models").apply { mkdirs() }
    private val _download = MutableStateFlow<ModelDownload?>(null)
    val download: StateFlow<ModelDownload?> = _download
    private var job: Job? = null

    fun file(m: CaptionModel) = File(dir, m.file)
    fun isInstalled(m: CaptionModel) = file(m).let { it.isFile && it.length() > 1_000_000 }
    fun installed() = CaptionModel.entries.filter(::isInstalled)
    fun delete(m: CaptionModel) = file(m).delete()

    val isDownloading get() = job?.isActive == true

    /** Downloads [m] in the background; progress and the result are published in [download]. */
    fun start(m: CaptionModel) {
        if (isDownloading) return
        job = scope.launch(Dispatchers.IO) {
            val tmp = File(dir, m.file + ".part")
            try {
                val free = StatFs(dir.path).availableBytes
                if (free < m.sizeMb * 1_100_000L + 50_000_000L) throw IOException("Not enough storage (${free / 1_000_000} MB free)")
                _download.value = ModelDownload(m, 0, m.sizeMb * 1_000_000L)
                val req = Request.Builder().url(m.url).build()
                val sha = MessageDigest.getInstance("SHA-256")
                Http.client().newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    val body = r.body ?: throw IOException("empty response")
                    val total = body.contentLength().takeIf { it > 0 } ?: (m.sizeMb * 1_000_000L)
                    tmp.outputStream().use { out ->
                        body.byteStream().use { inp ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var last = 0L
                            while (true) {
                                ensureActive()
                                val n = inp.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n); sha.update(buf, 0, n); done += n
                                if (done - last > 512 * 1024) { last = done; _download.value = ModelDownload(m, done, total) }
                            }
                        }
                    }
                }
                val got = sha.digest().joinToString("") { "%02x".format(it) }
                if (got != m.sha256) throw IOException("Checksum mismatch - download damaged, try again")
                if (!tmp.renameTo(file(m))) throw IOException("Could not save the model")
                DiagLog.i("caption", "model ${m.id} installed")
                _download.value = ModelDownload(m, 1, 1, finished = true)
            } catch (e: Exception) {
                tmp.delete()
                val msg = if (e is kotlinx.coroutines.CancellationException) "cancelled" else e.message ?: e.javaClass.simpleName
                DiagLog.w("caption", "model ${m.id} download failed: $msg")
                _download.value = ModelDownload(m, 0, 0, error = msg, finished = true)
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
    }

    fun cancel() { job?.cancel() }
}
