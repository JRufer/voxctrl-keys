// The JNI layer between LocalEngine.kt and transcribe.cpp. Deliberately thin:
// load a model into one session, run 16 kHz mono float audio through it,
// report its timings, stop it, free it. Everything else (which model, what
// to do with the text, measuring) is in Kotlin. See docs/on-device.md.

#include <jni.h>

#include <atomic>
#include <string>

#include "transcribe.h"

namespace {

struct Engine {
    transcribe_session * session = nullptr;
    std::atomic<bool>    abort{false};
};

bool should_abort(void * user_data) {
    return static_cast<Engine *>(user_data)->abort.load(std::memory_order_relaxed);
}

void throw_java(JNIEnv * env, const std::string & message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls != nullptr) env->ThrowNew(cls, message.c_str());
}

std::string status_message(const char * what, int status) {
    const char * text = transcribe_status_string(status);
    return std::string(what) + ": " + (text != nullptr ? text : "error") + " (" + std::to_string(status) + ")";
}

Engine * engine_of(jlong handle) { return reinterpret_cast<Engine *>(handle); }

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_ai_voxctrl_keys_LocalEngine_nativeVersion(JNIEnv * env, jclass) {
    std::string v = std::string(transcribe_version()) + " (" + transcribe_version_commit() + ")";
    return env->NewStringUTF(v.c_str());
}

JNIEXPORT jlong JNICALL
Java_ai_voxctrl_keys_LocalEngine_nativeLoad(JNIEnv * env, jclass, jstring jpath, jint threads) {
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    transcribe_model_load_params load;
    transcribe_model_load_params_init(&load);
    load.backend = TRANSCRIBE_BACKEND_CPU;  // memory-mapped: the weights stay in the page cache, not the heap
    transcribe_session_params params;
    transcribe_session_params_init(&params);
    params.n_threads = threads > 0 ? threads : 0;

    auto * engine = new Engine();
    int status = transcribe_open(path, &load, &params, &engine->session);
    env->ReleaseStringUTFChars(jpath, path);
    if (status != TRANSCRIBE_OK || engine->session == nullptr) {
        delete engine;
        throw_java(env, status_message("Could not load the model", status));
        return 0;
    }
    transcribe_set_abort_callback(engine->session, should_abort, engine);
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT jstring JNICALL
Java_ai_voxctrl_keys_LocalEngine_nativeTranscribe(
    JNIEnv * env, jclass, jlong handle, jfloatArray jpcm, jstring jlanguage, jboolean clean) {
    Engine * engine = engine_of(handle);
    if (engine == nullptr || engine->session == nullptr) {
        throw_java(env, "No model loaded");
        return nullptr;
    }
    const jsize n = env->GetArrayLength(jpcm);
    if (n <= 0) return env->NewStringUTF("");

    const char * language = jlanguage != nullptr ? env->GetStringUTFChars(jlanguage, nullptr) : nullptr;
    transcribe_run_params run;
    transcribe_run_params_init(&run);
    run.language = language;
    if (clean) run.transcript_style = TRANSCRIBE_TRANSCRIPT_STYLE_CLEAN;

    engine->abort.store(false);
    transcribe_reset_timings(engine->session);
    jfloat * pcm = env->GetFloatArrayElements(jpcm, nullptr);
    int status = transcribe_run(engine->session, pcm, static_cast<int>(n), &run);
    env->ReleaseFloatArrayElements(jpcm, pcm, JNI_ABORT);
    if (language != nullptr) env->ReleaseStringUTFChars(jlanguage, language);

    if (status == TRANSCRIBE_ERR_ABORTED) {
        throw_java(env, "Stopped");
        return nullptr;
    }
    if (status != TRANSCRIBE_OK) {
        throw_java(env, status_message("Transcription failed", status));
        return nullptr;
    }
    const char * text = transcribe_full_text(engine->session);
    return env->NewStringUTF(text != nullptr ? text : "");
}

// load, mel, encode, decode, in milliseconds; 0 when not measured.
JNIEXPORT jfloatArray JNICALL
Java_ai_voxctrl_keys_LocalEngine_nativeTimings(JNIEnv * env, jclass, jlong handle) {
    jfloat values[4] = {0, 0, 0, 0};
    Engine * engine = engine_of(handle);
    if (engine != nullptr && engine->session != nullptr) {
        transcribe_timings t;
        transcribe_timings_init(&t);
        if (transcribe_get_timings(engine->session, &t) == TRANSCRIBE_OK) {
            values[0] = t.load_ms;
            values[1] = t.mel_ms;
            values[2] = t.encode_ms;
            values[3] = t.decode_ms;
        }
    }
    jfloatArray out = env->NewFloatArray(4);
    env->SetFloatArrayRegion(out, 0, 4, values);
    return out;
}

// Any thread: the run in progress stops at its next check and throws "Stopped".
JNIEXPORT void JNICALL
Java_ai_voxctrl_keys_LocalEngine_nativeAbort(JNIEnv *, jclass, jlong handle) {
    Engine * engine = engine_of(handle);
    if (engine != nullptr) engine->abort.store(true);
}

JNIEXPORT void JNICALL
Java_ai_voxctrl_keys_LocalEngine_nativeFree(JNIEnv *, jclass, jlong handle) {
    Engine * engine = engine_of(handle);
    if (engine == nullptr) return;
    transcribe_session_free(engine->session);  // frees the model transcribe_open loaded with it
    delete engine;
}

}  // extern "C"
