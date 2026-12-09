package com.smartiptv.multiplayer.caption

import com.smartiptv.multiplayer.core.DiagLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors

enum class CaptionMode(val id: String) {
    OFF("off"), ORIGINAL("original"), ENGLISH("en"), MALAY("ms");
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: OFF }
}

enum class CaptionStatus { OFF, NEED_MODEL, LOADING, LISTENING, UNAVAILABLE, ERROR }

enum class CaptionNote { NONE, MUSIC, NO_TRANSLATION, SLOW }

data class CaptionUi(
    val mode: CaptionMode = CaptionMode.OFF,
    val status: CaptionStatus = CaptionStatus.OFF,
    val text: String = "",
    /** Language Whisper heard, e.g. "ms", "en", "id". */
    val lang: String = "",
    val translated: Boolean = false,
    val note: CaptionNote = CaptionNote.NONE,
    val detail: String = "",
    /** When [text] was produced (ms); the overlay hides text that is too old. */
    val at: Long = 0,
)

/** What the engine needs from settings each time it starts. */
data class CaptionConfig(val model: File?, val audioLang: String = "auto", val threads: Int = 2)

/**
 * Live captions: the player's audio (via [tap]) is cut into 4-9 s chunks at pauses, Whisper
 * turns each chunk into text on the device, and the text is shown as it was spoken, in
 * English (Whisper's own translation) or in Malay (on-device T5 English→Malay translation,
 * whole sentences at a time, when the speech is in another language). Text appears a few seconds after the speech; nothing leaves the device
 * except the one-time model and language-pack downloads.
 */
class CaptionEngine(
    private val config: () -> CaptionConfig,
    private val openTranscriber: (File) -> Transcriber?,
    private val translator: CaptionTranslator,
    private val unavailableReason: () -> String? = { WhisperNative.loadError },
    worker: CoroutineDispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "captions").apply { priority = Thread.NORM_PRIORITY - 1 } }.asCoroutineDispatcher(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val idleWaitMs: Long = 150,
) {
    private val scope = CoroutineScope(SupervisorJob() + worker)
    private val ring = PcmRing(30)
    private val lock = LanguageLock()
    private var job: Job? = null
    @Volatile private var transcriber: Transcriber? = null
    @Volatile var mode: CaptionMode = CaptionMode.OFF
        private set

    private val _ui = MutableStateFlow(CaptionUi())
    val ui: StateFlow<CaptionUi> = _ui

    val tap = CaptionAudioTap { buf, n -> ring.addAll(buf, n) }

    /** Changes the caption mode; starts or stops the worker accordingly. */
    fun setMode(m: CaptionMode) {
        val was = mode
        mode = m
        if (m == CaptionMode.OFF) { stop(); _ui.value = CaptionUi(); return }
        if (was != m) _ui.value = _ui.value.copy(mode = m, text = "", note = CaptionNote.NONE)
        start()
    }

    /** Starts listening if a mode is selected (player screen became visible). */
    fun start() {
        if (mode == CaptionMode.OFF || job?.isActive == true) return
        job = scope.launch { run() }
    }

    /** Stops listening and frees the model (player screen hidden). The mode is kept. */
    fun stop() {
        tap.enabled = false
        transcriber?.abort()
        job?.cancel()
        job = null
        ring.clear()
        if (mode != CaptionMode.OFF) _ui.value = _ui.value.copy(status = CaptionStatus.OFF, text = "")
    }

    /** New channel or programme: drop buffered audio and the language lock. */
    fun reset() {
        ring.clear()
        lock.reset()
        assembler.clear()
        _ui.value = _ui.value.copy(text = "", lang = "", note = CaptionNote.NONE, translated = false)
    }

    private fun publish(f: CaptionUi.() -> CaptionUi) { _ui.value = _ui.value.f() }

    private val assembler = SentenceAssembler()
    private var sourceLang = ""

    private fun flushMalay(m: CaptionMode) { if (m == CaptionMode.MALAY) showMalay(assembler.flush(clock(), force = true), _ui.value.note) }

    /** Translates finished English sentences into Malay and shows them. */
    private fun showMalay(english: String, note: CaptionNote) {
        if (english.isEmpty() || mode != CaptionMode.MALAY) return
        val ms = if (translator.ready()) translator.toMalay(english) else null
        if (mode != CaptionMode.MALAY) return
        if (ms.isNullOrBlank()) {
            publish { copy(status = CaptionStatus.LISTENING, text = english, lang = sourceLang, translated = false, note = CaptionNote.NO_TRANSLATION, at = clock()) }
        } else {
            publish { copy(status = CaptionStatus.LISTENING, text = ms, lang = sourceLang, translated = true, note = note, at = clock()) }
        }
    }

    private suspend fun CoroutineScope.run() {
        unavailableReason()?.let { r -> publish { copy(status = CaptionStatus.UNAVAILABLE, detail = r) }; return }
        val cfg = config()
        val file = cfg.model
        if (file == null || !file.isFile) { publish { copy(status = CaptionStatus.NEED_MODEL) }; return }
        publish { copy(status = CaptionStatus.LOADING, text = "") }
        val t = try { openTranscriber(file) } catch (e: Throwable) { DiagLog.e("caption", "load failed", e); null }
        if (t == null) { publish { copy(status = CaptionStatus.ERROR, detail = "model") }; return }
        transcriber = t
        ring.clear()
        tap.enabled = true
        publish { copy(status = CaptionStatus.LISTENING) }
        var slow = 0
        try {
            while (isActive) {
                if (ring.length > 20 * CAPTION_RATE) {
                    // Device is slower than real time: skip ahead instead of drifting further behind.
                    ring.keepLast(6 * CAPTION_RATE)
                    publish { copy(note = CaptionNote.SLOW) }
                }
                val head = ring.peek(9 * CAPTION_RATE)
                val cut = Pcm.cutPoint(head)
                if (cut == 0) {
                    if (assembler.hasPending) showMalay(assembler.flush(clock()), _ui.value.note)
                    delay(idleWaitMs); continue
                }
                ring.drop(cut)
                val chunk = if (cut == head.size) head else head.copyOf(cut)
                if (Pcm.rms(chunk) < Pcm.SILENCE_RMS) continue
                val m = mode
                val fixed = cfg.audioLang.takeIf { it.isNotBlank() && it != "auto" }
                val lang = fixed ?: lock.next()
                // Malay captions of speech that is neither Malay nor English: let Whisper put it
                // into English first, then translate English → Malay.
                val viaEnglish = m == CaptionMode.MALAY && lang != "auto" && lang != "ms" && lang != "en"
                val t0 = clock()
                var r = t.transcribe(chunk, lang, m == CaptionMode.ENGLISH || viaEnglish, cfg.threads) ?: continue
                val rtf = (clock() - t0).toFloat() / (cut * 1000f / CAPTION_RATE)
                slow = if (rtf > 1f) slow + 1 else 0
                if (r.segments.isEmpty()) { flushMalay(m); continue } // no speech found (VAD)
                if (fixed == null) lock.onResult(r.lang)
                if (!isActive || mode != m) continue
                if (CaptionText.isMusicOnly(r)) {
                    flushMalay(m)
                    publish { copy(text = "♪", lang = r.lang, translated = false, note = CaptionNote.MUSIC, at = clock()) }
                    continue
                }
                if (m == CaptionMode.MALAY && !viaEnglish && r.lang.isNotEmpty() && r.lang != "ms" && r.lang != "en") {
                    r = t.transcribe(chunk, r.lang, true, cfg.threads)?.copy(lang = r.lang) ?: continue
                }
                val text = CaptionText.render(r)
                if (text.isEmpty()) continue
                val note = if (slow >= 3) CaptionNote.SLOW else CaptionNote.NONE
                if (m == CaptionMode.MALAY && r.lang.isNotEmpty() && r.lang != "ms") {
                    sourceLang = r.lang
                    showMalay(assembler.add(text, clock()), note)
                    continue
                }
                val translated = m == CaptionMode.ENGLISH && r.lang.isNotEmpty() && r.lang != "en"
                if (!isActive || mode != m) continue
                publish { copy(status = CaptionStatus.LISTENING, text = text, lang = r.lang, translated = translated, note = note, at = clock()) }
            }
        } finally {
            tap.enabled = false
            transcriber = null
            assembler.clear()
            t.close()
            translator.close() // frees the translation model's memory until captions start again
        }
    }

    fun release() { stop(); translator.close() }
}
