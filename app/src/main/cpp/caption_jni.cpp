#include <jni.h>

#include <cstdio>
#include <cstring>
#include <string>

#include "caption_core.h"

#define JNI_FN(name) Java_com_smartiptv_multiplayer_caption_WhisperNative_##name

static std::string str(JNIEnv * env, jstring s) {
    if (!s) return "";
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string out = c ? c : "";
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

// Whisper emits UTF-8 and may cut a multi-byte character at a token boundary;
// NewStringUTF aborts on invalid (modified) UTF-8, so go through a byte array.
static jstring utf8(JNIEnv * env, const char * s) {
    jsize n = (jsize) strlen(s);
    jbyteArray bytes = env->NewByteArray(n);
    env->SetByteArrayRegion(bytes, 0, n, reinterpret_cast<const jbyte *>(s));
    jclass cls = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(cls, "<init>", "([BLjava/lang/String;)V");
    jstring cs = env->NewStringUTF("UTF-8");
    auto out = (jstring) env->NewObject(cls, ctor, bytes, cs);
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(cs);
    env->DeleteLocalRef(cls);
    return out;
}

extern "C" {

JNIEXPORT jlong JNICALL JNI_FN(nativeInit)(JNIEnv * env, jclass, jstring model, jstring libDir, jstring vad) {
    return (jlong) cc_init(str(env, model).c_str(), str(env, libDir).c_str(), str(env, vad).c_str());
}

/** Returns [language, "noSpeechProb\ttext", ...] or null on failure/abort. */
JNIEXPORT jobjectArray JNICALL JNI_FN(nativeTranscribe)(JNIEnv * env, jclass, jlong h, jfloatArray pcm,
                                                        jstring lang, jboolean translate, jint threads, jboolean fast) {
    auto * c = (cc_ctx *) h;
    if (!c || !pcm) return nullptr;
    jsize n = env->GetArrayLength(pcm);
    jfloat * data = env->GetFloatArrayElements(pcm, nullptr);
    int segs = cc_transcribe(c, data, n, str(env, lang).c_str(), translate, threads, fast);
    env->ReleaseFloatArrayElements(pcm, data, JNI_ABORT);
    if (segs < 0) return nullptr;
    jclass sc = env->FindClass("java/lang/String");
    jobjectArray out = env->NewObjectArray(segs + 1, sc, nullptr);
    jstring l = utf8(env, cc_lang(c));
    env->SetObjectArrayElement(out, 0, l);
    env->DeleteLocalRef(l);
    for (int i = 0; i < segs; i++) {
        char p[16];
        snprintf(p, sizeof p, "%.3f\t", cc_segment_no_speech(c, i));
        std::string row = std::string(p) + cc_segment_text(c, i);
        jstring s = utf8(env, row.c_str());
        env->SetObjectArrayElement(out, i + 1, s);
        env->DeleteLocalRef(s);
    }
    return out;
}

JNIEXPORT void JNICALL JNI_FN(nativeAbort)(JNIEnv *, jclass, jlong h) { cc_abort((cc_ctx *) h); }

JNIEXPORT void JNICALL JNI_FN(nativeFree)(JNIEnv *, jclass, jlong h) { cc_free((cc_ctx *) h); }

JNIEXPORT jstring JNICALL JNI_FN(nativeSystemInfo)(JNIEnv * env, jclass) { return utf8(env, cc_system_info()); }

}
