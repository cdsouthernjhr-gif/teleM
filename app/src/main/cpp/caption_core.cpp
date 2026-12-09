#include "caption_core.h"

#include <atomic>
#include <cstring>
#include <mutex>
#include <string>

#include "ggml-backend.h"
#include "whisper.h"

struct cc_ctx {
    whisper_context * w = nullptr;
    std::atomic<bool> abort{false};
    std::string lang;
    std::string vad;
};

static void cc_quiet_log(ggml_log_level, const char *, void *) {}

static bool cc_should_abort(void * user) {
    return static_cast<cc_ctx *>(user)->abort.load();
}

cc_ctx * cc_init(const char * model_path, const char * backend_dir, const char * vad_path) {
    static std::once_flag once;
    std::call_once(once, [backend_dir]() {
        whisper_log_set(cc_quiet_log, nullptr);
#ifdef CC_BACKEND_DL
        // arm64 ships several CPU builds (ARMv8.0 ... ARMv9); ggml scores them
        // against the CPU features and keeps the best one this device can run.
        if (backend_dir && *backend_dir) ggml_backend_load_all_from_path(backend_dir);
        else ggml_backend_load_all();
#else
        (void) backend_dir;
#endif
    });
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    cp.flash_attn = false;
    whisper_context * w = whisper_init_from_file_with_params(model_path, cp);
    if (!w) return nullptr;
    auto * c = new cc_ctx();
    c->w = w;
    if (vad_path && *vad_path) c->vad = vad_path;
    return c;
}

int cc_transcribe(cc_ctx * c, const float * pcm, int n, const char * lang, int translate, int n_threads, int fast) {
    if (!c || !c->w || !pcm || n <= 0) return -1;
    c->abort.store(false);
    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = n_threads > 0 ? n_threads : 2;
    p.translate = translate != 0;
    p.no_context = true;          // every chunk stands alone: no runaway repetition across chunks
    p.no_timestamps = true;
    p.single_segment = false;
    p.print_special = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_timestamps = false;
    p.suppress_blank = true;
    p.suppress_nst = true;        // drop [MUSIC], (applause) ... tokens
    p.temperature_inc = 0.4f;     // at most two fallbacks per chunk keeps latency bounded
    p.max_tokens = 96;
    const bool autodetect = !lang || !*lang || std::strcmp(lang, "auto") == 0;
    p.language = autodetect ? "auto" : lang;
    p.detect_language = false;
    if (fast) {
        // The encoder normally always works on 30 s. Shrinking its window to the chunk
        // (50 frames per second plus a margin) makes short chunks several times cheaper.
        int ctx = n / 320 + 128;
        p.audio_ctx = ctx < 1500 ? ctx : 0;
    }
    if (!c->vad.empty()) {
        p.vad = true;
        p.vad_model_path = c->vad.c_str();
        p.vad_params = whisper_vad_default_params();
        p.vad_params.min_silence_duration_ms = 300;
        p.vad_params.speech_pad_ms = 200;
    }
    p.abort_callback = cc_should_abort;
    p.abort_callback_user_data = c;
    if (whisper_full(c->w, p, pcm, n) != 0) return -2;
    if (c->abort.load()) return -3;
    int id = whisper_full_lang_id(c->w);
    const char * code = id >= 0 ? whisper_lang_str(id) : nullptr;
    c->lang = code ? code : (autodetect ? "" : lang);
    return whisper_full_n_segments(c->w);
}

const char * cc_lang(cc_ctx * c) { return c ? c->lang.c_str() : ""; }

const char * cc_segment_text(cc_ctx * c, int i) {
    if (!c || !c->w || i < 0 || i >= whisper_full_n_segments(c->w)) return "";
    return whisper_full_get_segment_text(c->w, i);
}

float cc_segment_no_speech(cc_ctx * c, int i) {
    if (!c || !c->w || i < 0 || i >= whisper_full_n_segments(c->w)) return 1.0f;
    return whisper_full_get_segment_no_speech_prob(c->w, i);
}

void cc_abort(cc_ctx * c) { if (c) c->abort.store(true); }

void cc_free(cc_ctx * c) {
    if (!c) return;
    if (c->w) whisper_free(c->w);
    delete c;
}

const char * cc_system_info(void) { return whisper_print_system_info(); }
