// The JNI layer between NeuVoice.kt and NeuTTS (neutts.h). Deliberately thin:
// open the model, open voices, speak, make a voice, close. Text crosses as
// UTF-8 bytes, because JNI's own strings are not real UTF-8 beyond the basic
// plane (an emoji in a reply). NeuVoice makes one call at a time.

#include <jni.h>

#include <map>
#include <string>

#include "neutts.h"

namespace {

struct Engine {
    neutts_model * model = nullptr;
    std::map<std::string, neutts_voice *> voices;
};

Engine * engine_of(jlong handle) { return reinterpret_cast<Engine *>(handle); }

void throw_io(JNIEnv * env, const char * message) {
    jclass cls = env->FindClass("java/io/IOException");
    if (cls != nullptr) env->ThrowNew(cls, message != nullptr && *message != 0 ? message : "NeuTTS failed");
}

std::string bytes_of(JNIEnv * env, jbyteArray array) {
    const jsize n = env->GetArrayLength(array);
    std::string out(static_cast<size_t>(n), '\0');
    if (n > 0) env->GetByteArrayRegion(array, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

struct Sink {
    JNIEnv * env;
    jobject sink;
    jmethodID on_pcm;
    bool stopped = false;
};

int on_audio(const float * samples, size_t n, void * user) {
    auto * s = static_cast<Sink *>(user);
    jfloatArray pcm = s->env->NewFloatArray(static_cast<jsize>(n));
    if (pcm == nullptr) {
        s->stopped = true;
        return 0;
    }
    s->env->SetFloatArrayRegion(pcm, 0, static_cast<jsize>(n), samples);
    const jboolean more = s->env->CallBooleanMethod(s->sink, s->on_pcm, pcm);
    s->env->DeleteLocalRef(pcm);
    if (s->env->ExceptionCheck() || !more) s->stopped = true;
    return s->stopped ? 0 : 1;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_ai_voxctrl_keys_speech_NeuTtsNative_nOpen(
    JNIEnv * env, jclass, jbyteArray backbone, jbyteArray decoder, jbyteArray data, jint threads) {
    const std::string b = bytes_of(env, backbone), d = bytes_of(env, decoder), dir = bytes_of(env, data);
    neutts_options options = neutts_options_default();
    options.n_threads = threads;
    options.data_dir = dir.c_str();
    options.telemetry = 0;
    neutts_model * model = nullptr;
    if (neutts_model_open(b.c_str(), d.c_str(), &options, &model) != NEUTTS_OK) {
        throw_io(env, neutts_last_error());
        return 0;
    }
    auto * engine = new Engine;
    engine->model = model;
    return reinterpret_cast<jlong>(engine);
}

// Opens the voice file at path as name; again under a name already open does nothing.
JNIEXPORT void JNICALL Java_ai_voxctrl_keys_speech_NeuTtsNative_nAddVoice(
    JNIEnv * env, jclass, jlong handle, jbyteArray name, jbyteArray path, jbyteArray transcript, jbyteArray language) {
    Engine * engine = engine_of(handle);
    const std::string key = bytes_of(env, name);
    if (engine->voices.count(key) != 0) return;
    const std::string p = bytes_of(env, path), t = bytes_of(env, transcript), l = bytes_of(env, language);
    neutts_voice * voice = nullptr;
    if (neutts_voice_open(engine->model, p.c_str(), t.c_str(), l.c_str(), &voice) != NEUTTS_OK) {
        throw_io(env, neutts_last_error());
        return;
    }
    engine->voices[key] = voice;
}

// True when all of text was spoken, false when the sink stopped it.
JNIEXPORT jboolean JNICALL Java_ai_voxctrl_keys_speech_NeuTtsNative_nSpeak(
    JNIEnv * env, jclass, jlong handle, jbyteArray name, jbyteArray text, jbyteArray language, jobject sink) {
    Engine * engine = engine_of(handle);
    const auto found = engine->voices.find(bytes_of(env, name));
    if (found == engine->voices.end()) {
        throw_io(env, "That voice is not open");
        return JNI_FALSE;
    }
    const std::string t = bytes_of(env, text), l = bytes_of(env, language);
    Sink s{env, sink, env->GetMethodID(env->GetObjectClass(sink), "onPcm", "([F)Z")};
    if (s.on_pcm == nullptr) return JNI_FALSE;
    const neutts_status status =
        neutts_synthesize_stream(engine->model, found->second, t.c_str(), l.c_str(), 0, on_audio, &s, nullptr);
    if (env->ExceptionCheck()) return JNI_FALSE;
    if (status != NEUTTS_OK && !s.stopped) throw_io(env, neutts_last_error());
    return status == NEUTTS_OK && !s.stopped ? JNI_TRUE : JNI_FALSE;
}

// Writes the voice in pcm (mono, at rate Hz) to out. Returns NEUTTS_VOICE_WARN_* bits.
JNIEXPORT jint JNICALL Java_ai_voxctrl_keys_speech_NeuTtsNative_nMakeVoice(
    JNIEnv * env, jclass, jlong handle, jbyteArray encoder, jfloatArray pcm, jint rate, jbyteArray transcript,
    jbyteArray language, jbyteArray out) {
    const std::string e = bytes_of(env, encoder), t = bytes_of(env, transcript), l = bytes_of(env, language),
                      o = bytes_of(env, out);
    const jsize n = env->GetArrayLength(pcm);
    jfloat * samples = env->GetFloatArrayElements(pcm, nullptr);
    if (samples == nullptr) return 0;
    uint32_t warnings = 0;
    const neutts_status status = neutts_voice_create_ex(engine_of(handle)->model, e.c_str(), samples,
        static_cast<size_t>(n), rate, t.c_str(), l.c_str(), o.c_str(), &warnings);
    env->ReleaseFloatArrayElements(pcm, samples, JNI_ABORT);
    if (status != NEUTTS_OK) throw_io(env, neutts_last_error());
    return static_cast<jint>(warnings);
}

// Whether this build could report usage: always false (build.sh compiles it out).
JNIEXPORT jboolean JNICALL Java_ai_voxctrl_keys_speech_NeuTtsNative_nReports(JNIEnv *, jclass) {
    return neutts_telemetry_enabled() != 0 || *neutts_telemetry_url() != 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_ai_voxctrl_keys_speech_NeuTtsNative_nFree(JNIEnv *, jclass, jlong handle) {
    Engine * engine = engine_of(handle);
    if (engine == nullptr) return;
    for (auto & v : engine->voices) neutts_voice_close(v.second); // before their model
    neutts_model_close(engine->model);
    delete engine;
}

} // extern "C"
