//! JNI for `ai.voxctrl.keys.speech.PhononNative`: Gradium's Phonon
//! text-to-speech (`ptts`), the same runtime and model VoxCtrl desktop uses.
//!
//! A loaded model is a `Box<Engine>` handed to Kotlin as a `long`. Kotlin
//! calls one function at a time per handle (LocalSpeech owns a single thread
//! for it); the mutex only guards against a mistake there.
//!
//! Errors come back as a thrown `java.io.IOException` with the message.
//! Nothing may unwind into the JVM: each call is wrapped in `catch_unwind`.

use jni::objects::{JClass, JObject, JString, JValue};
use jni::sys::{jboolean, jint, jlong, JNI_FALSE, JNI_TRUE};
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

/// Loads the checkpoint in `dir` (config.json, tokenizer.json,
/// model.q8.gguf, default-voice.safetensors) and returns its handle.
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
