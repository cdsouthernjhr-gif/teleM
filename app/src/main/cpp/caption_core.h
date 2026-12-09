// Small C API over whisper.cpp used by the app's live-caption engine.
// Shared by the Android JNI wrapper and the host test harness (tools/caption_bench.cpp).
#pragma once

#ifdef __cplusplus
extern "C" {
#endif

typedef struct cc_ctx cc_ctx;

/**
 * Loads CPU backends from [backend_dir] (when built with dynamic backends) and the model.
 * [vad_path] (may be NULL/empty): Silero VAD model; when given, only detected speech is sent
 * to Whisper, which keeps music and sound effects from turning into invented text.
 * NULL on failure.
 */
cc_ctx * cc_init(const char * model_path, const char * backend_dir, const char * vad_path);

/**
 * Transcribes (translate=0) or translates to English (translate=1) one chunk of 16 kHz mono
 * float PCM. [lang] is "auto" or a Whisper language code. Returns the number of segments,
 * or a negative value on failure / abort.
 */
int cc_transcribe(cc_ctx * ctx, const float * pcm, int n_samples, const char * lang,
                  int translate, int n_threads, int fast);

/** Language Whisper detected (or was told) for the last chunk, e.g. "ms". */
const char * cc_lang(cc_ctx * ctx);
const char * cc_segment_text(cc_ctx * ctx, int i);
/** Probability that segment [i] contains no speech (0..1). */
float cc_segment_no_speech(cc_ctx * ctx, int i);

/** Makes a running cc_transcribe return early (thread-safe). Cleared by the next call. */
void cc_abort(cc_ctx * ctx);
void cc_free(cc_ctx * ctx);
const char * cc_system_info(void);

#ifdef __cplusplus
}
#endif
