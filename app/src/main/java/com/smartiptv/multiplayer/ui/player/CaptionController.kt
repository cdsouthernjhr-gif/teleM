package com.smartiptv.multiplayer.ui.player

import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.ServiceLocator
import com.smartiptv.multiplayer.caption.CaptionMode
import com.smartiptv.multiplayer.caption.CaptionModel
import com.smartiptv.multiplayer.caption.CaptionNote
import com.smartiptv.multiplayer.caption.CaptionStatus
import com.smartiptv.multiplayer.caption.CaptionUi
import com.smartiptv.multiplayer.caption.ModelDownload
import com.smartiptv.multiplayer.caption.TranslationPack
import com.smartiptv.multiplayer.caption.WhisperNative
import com.smartiptv.multiplayer.databinding.ActivityPlayerBinding
import com.smartiptv.multiplayer.ui.common.toast
import com.smartiptv.multiplayer.ui.common.visible
import kotlinx.coroutines.launch
import java.util.Locale

/** Live-caption overlay and menus of the full-screen player. */
class CaptionController(private val a: AppCompatActivity, private val b: ActivityPlayerBinding) {
    private val engine get() = ServiceLocator.captions
    private val models get() = ServiceLocator.captionModels
    private val settings get() = ServiceLocator.settings
    private val main = Handler(Looper.getMainLooper())
    private var ui = CaptionUi()
    private var download: ModelDownload? = null
    private val refresh = Runnable { render() }
    /** The last two captions, so a sentence split across chunks can still be read. */
    private val lines = ArrayDeque<Pair<Long, String>>()

    fun attach() {
        b.btnCc.setOnClickListener { showMenu() }
        a.lifecycleScope.launch {
            a.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    engine.ui.collect { u ->
                        if (u.text.isEmpty()) lines.clear()
                        else if (u.at != lines.lastOrNull()?.first) {
                            val t = if (u.note == CaptionNote.MUSIC && u.text == "♪") a.getString(R.string.cc_music) else u.text
                            if (lines.lastOrNull()?.second == a.getString(R.string.cc_music) && t == a.getString(R.string.cc_music)) lines.removeLast()
                            lines.addLast(u.at to t)
                            while (lines.size > 2) lines.removeFirst()
                        }
                        ui = u
                        render()
                    }
                }
                launch {
                    models.download.collect { d ->
                        val was = download
                        download = d
                        if (d != null && d.finished && was?.finished == false) {
                            if (d.error == null) { a.toast(a.getString(R.string.cc_download_done)); engine.stop(); engine.start(); ensurePack() }
                            else a.toast(a.getString(R.string.cc_download_failed, d.error))
                        }
                        render()
                    }
                }
            }
        }
    }

    /** Player screen visible: resume the last caption mode. */
    fun onStart() {
        val size = when (settings.captionTextSize) { "small" -> 18f; "large" -> 28f; else -> 22f }
        b.captionText.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        engine.setMode(CaptionMode.of(settings.captionMode))
        engine.start()
    }

    fun onStop() { engine.stop(); main.removeCallbacks(refresh) }

    /** New channel / programme. */
    fun reset() = engine.reset()

    fun showMenu() {
        val modes = CaptionMode.entries
        val labels = modes.map { a.getString(label(it)) }.toTypedArray()
        AlertDialog.Builder(a).setTitle(R.string.captions)
            .setSingleChoiceItems(labels, modes.indexOf(engine.mode)) { d, w ->
                d.dismiss()
                choose(modes[w])
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun label(m: CaptionMode) = when (m) {
        CaptionMode.OFF -> R.string.cc_off
        CaptionMode.ORIGINAL -> R.string.cc_original
        CaptionMode.ENGLISH -> R.string.cc_english
        CaptionMode.MALAY -> R.string.cc_malay
    }

    private fun choose(m: CaptionMode) {
        if (m != CaptionMode.OFF && !WhisperNative.available) { a.toast(a.getString(R.string.cc_unavailable)); return }
        settings.captionMode = m.id
        engine.setMode(m)
        if (m != CaptionMode.OFF && models.installed().isEmpty() && !models.isDownloading) pickModel()
        else ensurePack()
    }

    /** Malay captions need the English → Malay translation pack (asked once, after the speech model). */
    private fun ensurePack() {
        if (engine.mode != CaptionMode.MALAY || models.isInstalled(TranslationPack) || models.isDownloading) return
        AlertDialog.Builder(a).setTitle(R.string.cc_pack_title)
            .setMessage(a.getString(R.string.cc_pack_msg, TranslationPack.sizeMb))
            .setPositiveButton(R.string.download) { _, _ -> models.start(TranslationPack) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun pickModel() {
        val all = CaptionModel.entries
        var sel = all.indexOf(CaptionModel.of(settings.captionModel))
        val labels = all.map { modelLabel(it) }.toTypedArray()
        AlertDialog.Builder(a).setTitle(R.string.cc_pick_model)
            .setSingleChoiceItems(labels, sel) { _, w -> sel = w }
            .setPositiveButton(R.string.download) { _, _ ->
                val m = all[sel]
                settings.captionModel = m.id
                models.start(m)
            }
            .setNegativeButton(R.string.cancel, null).show()
        a.toast(a.getString(R.string.cc_experimental))
    }

    private fun modelLabel(m: CaptionModel) = when (m) {
        CaptionModel.TINY -> a.getString(R.string.cc_model_tiny, m.sizeMb)
        CaptionModel.BASE -> a.getString(R.string.cc_model_base, m.sizeMb)
        CaptionModel.SMALL -> a.getString(R.string.cc_model_small, m.sizeMb)
    }

    private fun langName(code: String): String = when (code) {
        "ms" -> "BM"
        "" -> "?"
        else -> Locale(code).getDisplayLanguage(Locale.getDefault()).ifEmpty { code }
    }

    private fun render() {
        main.removeCallbacks(refresh)
        val u = ui
        val d = download
        val on = u.mode != CaptionMode.OFF
        b.btnCc.alpha = if (on) 1f else 0.6f
        b.captionBox.visible(on)
        if (!on) return
        val now = System.currentTimeMillis()
        val shown = lines.filter { now - it.first < TEXT_TTL_MS }
        val fresh = shown.isNotEmpty()
        val status = when {
            d != null && !d.finished -> a.getString(R.string.cc_downloading, d.percent)
            u.status == CaptionStatus.UNAVAILABLE -> a.getString(R.string.cc_unavailable)
            u.status == CaptionStatus.ERROR -> a.getString(R.string.cc_error)
            u.status == CaptionStatus.NEED_MODEL -> a.getString(R.string.cc_need_model)
            u.status == CaptionStatus.LOADING -> a.getString(R.string.cc_loading)
            u.note == CaptionNote.SLOW -> a.getString(R.string.cc_slow)
            u.note == CaptionNote.NO_TRANSLATION && fresh -> a.getString(R.string.cc_no_translation, langName(u.lang))
            u.status == CaptionStatus.LISTENING && !fresh -> a.getString(R.string.cc_listening)
            fresh && u.lang.isNotEmpty() -> "CC · " + langName(u.lang) + when (u.mode) {
                CaptionMode.ENGLISH -> if (u.translated) " → EN" else ""
                CaptionMode.MALAY -> if (u.translated) " → BM" else ""
                else -> ""
            }
            else -> ""
        }
        b.captionStatus.text = status
        b.captionStatus.visible(status.isNotEmpty())
        b.captionText.text = shown.joinToString("\n") { it.second }
        b.captionText.visible(fresh)
        if (fresh) main.postDelayed(refresh, TEXT_TTL_MS - (now - shown.first().first) + 50)
    }

    companion object {
        /** Captions disappear when nothing new was said for this long. */
        const val TEXT_TTL_MS = 9_000L
    }
}
