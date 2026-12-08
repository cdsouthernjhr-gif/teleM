package com.smartiptv.multiplayer.caption

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.smartiptv.multiplayer.core.DiagLog
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Text translation for captions (e.g. English or Indonesian speech shown in Malay). */
interface CaptionTranslator {
    fun supports(lang: String): Boolean
    /** Translated text, or null when the language pack is missing / translation failed. */
    suspend fun translate(text: String, from: String, to: String): String?
    fun close()
}

/**
 * Google ML Kit on-device translation. Each language pack (about 30 MB) is downloaded once,
 * then translation runs offline. It may be unavailable on devices without Google services;
 * captions are then shown in the original language with a note.
 */
class MlKitTranslator : CaptionTranslator {
    private val translators = HashMap<String, Translator>()
    private val ready = HashSet<String>()
    private val failed = HashMap<String, Long>()

    override fun supports(lang: String) = TranslateLanguage.fromLanguageTag(lang) != null

    override suspend fun translate(text: String, from: String, to: String): String? {
        val src = TranslateLanguage.fromLanguageTag(from) ?: return null
        val dst = TranslateLanguage.fromLanguageTag(to) ?: return null
        if (src == dst) return text
        val key = "$src>$dst"
        failed[key]?.let { if (System.currentTimeMillis() - it < 60_000) return null }
        val t = translators.getOrPut(key) {
            Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(dst).build())
        }
        if (key !in ready) {
            val ok = withTimeoutOrNull(180_000) { t.downloadModelIfNeeded(DownloadConditions.Builder().build()).awaitOk() } == true
            if (!ok) { failed[key] = System.currentTimeMillis(); DiagLog.w("caption", "translation pack $key unavailable"); return null }
            ready += key
        }
        return withTimeoutOrNull(8_000) { t.translate(text).await() }
    }

    override fun close() { translators.values.forEach { runCatching { it.close() } }; translators.clear(); ready.clear() }
}

/** Awaits a Play-services [Task]; false on failure or cancellation. */
private suspend fun <T> Task<T>.awaitOk(): Boolean = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(true) }
    addOnFailureListener { e -> DiagLog.w("caption", "ML Kit: ${e.javaClass.simpleName} ${e.message.orEmpty().take(80)}"); c.resume(false) }
    addOnCanceledListener { c.resume(false) }
}

/** Awaits a Play-services [Task]; null on failure or cancellation. */
private suspend fun <T> Task<T>.await(): T? = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(it) }
    addOnFailureListener { e -> DiagLog.w("caption", "ML Kit: ${e.javaClass.simpleName} ${e.message.orEmpty().take(80)}"); c.resume(null) }
    addOnCanceledListener { c.resume(null) }
}
