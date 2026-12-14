//! JNI for `ai.voxctrl.keys.speech.PhononNative`: Gradium's Phonon
//! text-to-speech (`ptts`), the same runtime and model VoxCtrl desktop uses.
//! The same runtime loads Kyutai's Pocket TTS, whose checkpoint carries the
//! speaker encoder that clones a voice from a sample on the phone
//! ([nCanClone], [nDecodeVoiceSample], [nAddVoicePcm]).
//!
//! A loaded model is a `Box<Engine>` handed to Kotlin as a `long`. Kotlin
//! calls one function at a time per handle (LocalSpeech owns a single thread
//! for it); the mutex only guards against a mistake there.
//!
//! Errors come back as a thrown `java.io.IOException` with the message.
//! Nothing may unwind into the JVM: each call is wrapped in `catch_unwind`.

use jni::objects::{JByteArray, JClass, JFloatArray, JObject, JString, JValue};
use jni::sys::{jboolean, jfloatArray, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use ptts::checkpoint::{Checkpoint, ResolveOptions};
use ptts::preprocess::Lang;
use ptts::synth::{DeviceKind, Quant, SpeechOptions, Synth};
use std::collections::HashSet;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Mutex;

struct Engine {
    synth: Synth,
    voices: HashSet<String>,
}

type Handle = Mutex<Engine>;

fn read(env: &mut JNIEnv, s: &JString) -> Option<String> {
    if s.is_null() {
        return None;
    }
    env.get_string(s).map(Into::into).ok()
}

fn throw(env: &mut JNIEnv, message: &str) {
    if !env.exception_check().unwrap_or(false) {
        let _ = env.throw_new("java/io/IOException", message);
    }
}

/// Runs `f`; an error or a panic becomes an IOException and `fallback`.
fn guarded<T>(env: &mut JNIEnv, fallback: T, f: impl FnOnce(&mut JNIEnv) -> Result<T, String>) -> T {
    match catch_unwind(AssertUnwindSafe(|| f(env))) {
        Ok(Ok(value)) => value,
        Ok(Err(message)) => {
            throw(env, &message);
            fallback
        }
        Err(_) => {
            throw(env, "Phonon stopped unexpectedly");
            fallback
        }
    }
}

fn engine<'a>(handle: jlong) -> Result<&'a Handle, String> {
    if handle == 0 {
        return Err("Phonon is not loaded".into());
    }
    // SAFETY: handles come only from nLoad and are freed once by nFree.
    Ok(unsafe { &*(handle as *const Handle) })
}

/// Loads the checkpoint in `dir` (config.json, tokenizer.json, and
/// model.q8.gguf for Phonon or model.safetensors for Pocket TTS, plus any
/// voices) and returns its handle.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_speech_PhononNative_nLoad(
    mut env: JNIEnv,
    _class: JClass,
    dir: JString,
    threads: jint,
) -> jlong {
    guarded(&mut env, 0, |env| {
        let dir = read(env, &dir).ok_or("no model folder")?;
        // Process-wide; only this library uses xn in the app.
        xn::set_num_threads(threads.max(1) as usize);
        let checkpoint = Checkpoint::resolve(&dir, ResolveOptions { quant: Quant::Q80, weights: None })
            .map_err(|e| format!("open the Phonon model: {e}"))?;
        let mut synth = checkpoint
            .builder(Lang::En)
            .device(DeviceKind::Cpu)
            .build()
            .map_err(|e| format!("load the Phonon model: {e}"))?;
        checkpoint.register_voices(&mut synth);
        let voices = synth.voices().into_iter().collect();
        Ok(Box::into_raw(Box::new(Mutex::new(Engine { synth, voices }))) as jlong)
    })
}

/// Registers the voice file at `path` (a .safetensors from
/// gradium/phonon-voices) under `name`. Registering a name again is a no-op.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_speech_PhononNative_nAddVoice(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    name: JString,
    path: JString,
) {
    guarded(&mut env, (), |env| {
        let name = read(env, &name).ok_or("no voice name")?;
        let path = read(env, &path).ok_or("no voice file")?;
        let mut engine = engine(handle)?.lock().map_err(|_| "Phonon is unusable after an earlier failure")?;
        if engine.voices.contains(&name) {
            return Ok(());
        }
        engine.synth.add_voice_file(&name, std::path::Path::new(&path)).map_err(|e| format!("load the voice {name}: {e}"))?;
        engine.voices.insert(name);
        Ok(())
    })
}

/// True when the loaded checkpoint can clone a voice from a sample (Pocket
/// TTS with its speaker encoder; never Phonon, whose encoder is unreleased).
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_speech_PhononNative_nCanClone(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jboolean {
    guarded(&mut env, JNI_FALSE, |_| {
        let engine = engine(handle)?.lock().map_err(|_| "Phonon is unusable after an earlier failure")?;
        Ok(if engine.synth.supports_voice_cloning() { JNI_TRUE } else { JNI_FALSE })
    })
}

/// Decodes a voice sample (WAV, MP3, M4A/AAC, FLAC, Ogg: anything symphonia
/// reads), keeps its first channel, resamples it to `rate` and returns at
/// most `max_seconds` of it. Needs no loaded model.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_speech_PhononNative_nDecodeVoiceSample(
    mut env: JNIEnv,
    _class: JClass,
    bytes: JByteArray,
    rate: jint,
    max_seconds: jint,
) -> jfloatArray {
    guarded(&mut env, std::ptr::null_mut(), |env| {
        let bytes = env.convert_byte_array(&bytes).map_err(|e| e.to_string())?;
        let (pcm, source_rate) =
            ptts::audio::decode_bytes(bytes).map_err(|e| format!("read the recording: {e}"))?;
        let rate = rate.max(1) as usize;
        let mut pcm = ptts::audio::resample(pcm, source_rate as usize, rate)
            .map_err(|e| format!("resample the recording: {e}"))?;
        pcm.truncate(rate * max_seconds.max(1) as usize);
        let array = env.new_float_array(pcm.len() as i32).map_err(|e| e.to_string())?;
        env.set_float_array_region(&array, 0, &pcm).map_err(|e| e.to_string())?;
        Ok(array.into_raw())
    })
}

/// Clones a voice from `pcm` (mono, at the checkpoint's voice-prompt rate,
/// 24 kHz for Pocket TTS) and registers it as `name`, replacing any voice of
/// that name. Fails on a checkpoint without a speaker encoder, or a sample
/// shorter than the checkpoint's minimum.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_speech_PhononNative_nAddVoicePcm(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    name: JString,
    pcm: JFloatArray,
) {
    guarded(&mut env, (), |env| {
        let name = read(env, &name).ok_or("no voice name")?;
        let len = env.get_array_length(&pcm).map_err(|e| e.to_string())? as usize;
        let mut samples = vec![0f32; len];
        env.get_float_array_region(&pcm, 0, &mut samples).map_err(|e| e.to_string())?;
        let mut engine = engine(handle)?.lock().map_err(|_| "Phonon is unusable after an earlier failure")?;
        engine.synth.add_voice_from_pcm(&name, &samples).map_err(|e| format!("make the voice {name}: {e}"))?;
        engine.voices.insert(name);
        Ok(())
    })
}

/// Speaks `text` in `voice` (null or unknown: the model's default voice),
/// calling `sink.onPcm(float[])` with each piece of 24 kHz mono audio as it is
/// made. `onPcm` returns false to stop. Returns true when the whole text was
/// spoken.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_speech_PhononNative_nSpeak(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    text: JString,
    voice: JString,
    sink: JObject,
) -> jboolean {
    guarded(&mut env, JNI_FALSE, |env| {
        let text = read(env, &text).unwrap_or_default();
        let voice = read(env, &voice);
        let engine = engine(handle)?.lock().map_err(|_| "Phonon is unusable after an earlier failure")?;
        let options = match voice {
            Some(v) if engine.voices.contains(&v) => SpeechOptions::default().voice(v),
            _ => SpeechOptions::default(),
        };
        let stream = engine.synth.stream_with(&text, &options).map_err(|e| format!("speak: {e}"))?;
        for pcm in stream {
            let pcm = pcm.map_err(|e| format!("speak: {e}"))?;
            if pcm.is_empty() {
                continue;
            }
            let array = env.new_float_array(pcm.len() as i32).map_err(|e| e.to_string())?;
            env.set_float_array_region(&array, 0, &pcm).map_err(|e| e.to_string())?;
            let more = env
                .call_method(&sink, "onPcm", "([F)Z", &[JValue::Object(&array)])
                .and_then(|v| v.z());
            let _ = env.delete_local_ref(array);
            match more {
                Ok(true) => {}
                Ok(false) => return Ok(JNI_FALSE),
                // The Kotlin callback threw: leave its exception to surface.
                Err(_) => return Ok(JNI_FALSE),
            }
        }
        Ok(JNI_TRUE)
    })
}

/// The output sample rate (24000 for Phonon).
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_speech_PhononNative_nSampleRate(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jint {
    guarded(&mut env, 0, |_| {
        let engine = engine(handle)?.lock().map_err(|_| "Phonon is unusable after an earlier failure")?;
        Ok(engine.synth.sample_rate() as jint)
    })
}

/// Frees a handle from nLoad. Zero is ignored.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_speech_PhononNative_nFree(_env: JNIEnv, _class: JClass, handle: jlong) {
    if handle != 0 {
        let _ = catch_unwind(|| {
            // SAFETY: handles come only from nLoad and are freed once.
            drop(unsafe { Box::from_raw(handle as *mut Handle) });
        });
    }
}
