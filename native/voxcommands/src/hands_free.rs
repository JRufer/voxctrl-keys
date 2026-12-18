//! JNI for hands-free mode (`HandsFree.kt`, `VoxCommands.kt`): VoxCtrl's
//! `voxctrl-segments` (where a part ends, in order) and the end-phrase rules
//! of `voxctrl-commands` (`segment_end`), the code the desktop app runs. See
//! docs/voice-commands.md "Hands-free mode".
//!
//! A segmenter or an ordering lives in a box whose address the keyboard holds
//! as a `long`; `HandsFree.kt` frees it exactly once. Each is behind a mutex,
//! so a call from another thread can never race one in progress.

use crate::{give, guarded, quote, read};
use jni::objects::{JClass, JShortArray, JString};
use jni::sys::{jboolean, jint, jlong, jlongArray, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::sync::Mutex;
use voxctrl_commands::{end_part, join_parts, parse_conversation_turn, AgentCommand, EndPhrases, PartEnd};
use voxctrl_segments::{Config, Event, InOrder, Segmenter};

/// End phrases as the keyboard keeps them: one per line.
fn phrases(lines: &str) -> EndPhrases {
    let list: Vec<&str> = lines.lines().map(str::trim).filter(|l| !l.is_empty()).collect();
    EndPhrases::new(&list)
}

fn range(r: &std::ops::Range<usize>) -> String {
    format!("[{},{}]", r.start, r.end)
}

pub(crate) fn event_json(event: &Event) -> String {
    match event {
        Event::Candidate { id, island, part } => {
            format!(r#"{{"type":"candidate","id":{id},"island":{},"part":{}}}"#, range(island), range(part))
        }
        Event::Withdrawn { id } => format!(r#"{{"type":"withdrawn","id":{id}}}"#),
        Event::Cut { id, part } => format!(r#"{{"type":"cut","id":{id},"part":{}}}"#, range(part)),
        Event::Idle => r#"{"type":"idle"}"#.to_string(),
        Event::Paused { part } => format!(r#"{{"type":"paused","part":{}}}"#, range(part)),
        Event::Interrupt => r#"{"type":"interrupt"}"#.to_string(),
    }
}

pub(crate) fn part_end_json(end: PartEnd) -> String {
    match end {
        PartEnd::Send { text } => format!(r#"{{"type":"send","text":{}}}"#, quote(&text)),
        PartEnd::Carry { carry } => format!(r#"{{"type":"carry","carry":{}}}"#, quote(&carry)),
    }
}

/// The boxed value behind `handle`, or `None` for 0.
///
/// # Safety
/// `handle` is 0 or came from `Box::into_raw` of a `Mutex<T>` that has not
/// been freed: `HandsFree.kt` keeps that promise.
unsafe fn at<'a, T>(handle: jlong) -> Option<&'a Mutex<T>> {
    (handle as *const Mutex<T>).as_ref()
}

fn boxed<T>(value: T) -> jlong {
    Box::into_raw(Box::new(Mutex::new(value))) as jlong
}

/// # Safety
/// As [`at`]; and `handle` is not used again.
unsafe fn free<T>(handle: jlong) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut Mutex<T>));
    }
}

/// Gate 2: the island's transcript is exactly one of `phrases`.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nIsIsland<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    text: JString<'l>,
    phrase_lines: JString<'l>,
) -> jboolean {
    let (text, lines) = (read(&mut env, &text), read(&mut env, &phrase_lines));
    if guarded(false, || phrases(&lines).is_island(&text)) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

/// Gates 3 to 6 on a part's transcript after the carried text: `{"type":"send","text"}`
/// or `{"type":"carry","carry"}`. Carry when the rules panic.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nEndPart<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    carried: JString<'l>,
    transcript: JString<'l>,
    phrase_lines: JString<'l>,
) -> jstring {
    let (carried, transcript, lines) =
        (read(&mut env, &carried), read(&mut env, &transcript), read(&mut env, &phrase_lines));
    let fallback = part_end_json(PartEnd::Carry { carry: join_parts(&carried, &transcript) });
    let out = guarded(fallback.clone(), || part_end_json(end_part(&carried, &transcript, &phrases(&lines))));
    give(&mut env, Some(out))
}

/// Carried text and a part's transcript, joined as dictation joins them.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nJoinParts<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    carried: JString<'l>,
    transcript: JString<'l>,
) -> jstring {
    let (carried, transcript) = (read(&mut env, &carried), read(&mut env, &transcript));
    let out = guarded(format!("{carried} {transcript}").trim().to_string(), || join_parts(&carried, &transcript));
    give(&mut env, Some(out))
}

/// A new segmenter for one recording, stopping after `idle_secs` of quiet.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nSegmenterNew<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    idle_secs: jint,
) -> jlong {
    guarded(0, || boxed(Segmenter::new(Config::with_idle_secs(idle_secs.max(10) as u32))))
}

/// Feed 16-bit samples; the events they caused, as a JSON array.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nSegmenterPush<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
    samples: JShortArray<'l>,
) -> jstring {
    let length = env.get_array_length(&samples).unwrap_or(0).max(0) as usize;
    let mut buffer = vec![0i16; length];
    if length > 0 && env.get_short_array_region(&samples, 0, &mut buffer).is_err() {
        return give(&mut env, Some("[]".to_string()));
    }
    let out = guarded("[]".to_string(), || {
        // SAFETY: see `at`.
        let Some(seg) = (unsafe { at::<Segmenter>(handle) }) else { return "[]".to_string() };
        let events = seg.lock().unwrap_or_else(|e| e.into_inner()).push_i16(&buffer);
        format!("[{}]", events.iter().map(event_json).collect::<Vec<_>>().join(","))
    });
    give(&mut env, Some(out))
}

/// The island of candidate `id` was (or wasn't) the end phrase: a `cut` event, or null.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nSegmenterIslandHeard<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
    id: jlong,
    heard: jboolean,
) -> jstring {
    let out = guarded(None, || {
        // SAFETY: see `at`.
        let seg = unsafe { at::<Segmenter>(handle) }?;
        let event = seg.lock().unwrap_or_else(|e| e.into_inner()).island_heard(id as u64, heard != JNI_FALSE);
        event.as_ref().map(event_json)
    });
    give(&mut env, out)
}

/// A reply is playing: count everything as quiet.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nSegmenterMute<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
    on: jboolean,
) {
    guarded((), || {
        // SAFETY: see `at`.
        if let Some(seg) = unsafe { at::<Segmenter>(handle) } {
            seg.lock().unwrap_or_else(|e| e.into_inner()).mute(on != JNI_FALSE);
        }
    })
}

/// In a conversation with the agent, a pause of `ms` ends the turn (a
/// `paused` event); 0 turns it off.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nSegmenterSetPauseEnd<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
    ms: jint,
) {
    guarded((), || {
        // SAFETY: see `at`.
        if let Some(seg) = unsafe { at::<Segmenter>(handle) } {
            seg.lock().unwrap_or_else(|e| e.into_inner()).set_pause_end(ms.max(0) as u32);
        }
    })
}

/// A reply is playing and the phone's echo canceller takes it out of the
/// microphone: keep listening, and say when the user talks over it (an
/// `interrupt` event).
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nSegmenterHearOverReply<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
    on: jboolean,
) {
    guarded((), || {
        // SAFETY: see `at`.
        if let Some(seg) = unsafe { at::<Segmenter>(handle) } {
            seg.lock().unwrap_or_else(|e| e.into_inner()).hear_over_reply(on != JNI_FALSE);
        }
    })
}

/// A hands-free conversation turn said without the agent's name: 1 when it
/// ends the conversation ("we're done"), 2 when it stops the reply ("stop"),
/// 0 when it is the next message.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nConversationTurn<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    text: JString<'l>,
) -> jint {
    let text = read(&mut env, &text);
    guarded(0, || conversation_turn_code(&text))
}

pub(crate) fn conversation_turn_code(text: &str) -> jint {
    match parse_conversation_turn(text) {
        Some(AgentCommand::End) => 1,
        Some(AgentCommand::Stop) => 2,
        _ => 0,
    }
}

/// Where the current part started, in samples since the recording began.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nSegmenterPartStart<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
) -> jlong {
    guarded(0, || {
        // SAFETY: see `at`.
        unsafe { at::<Segmenter>(handle) }
            .map_or(0, |seg| seg.lock().unwrap_or_else(|e| e.into_inner()).part_start() as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nSegmenterFree<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
) {
    // SAFETY: see `free`; `HandsFree.close` calls this once.
    guarded((), || unsafe { free::<Segmenter>(handle) })
}

/// A new ordering of parts' results.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nInOrderNew<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jlong {
    guarded(0, || boxed(InOrder::<u64>::new()))
}

/// Part `index` finished: the indexes now ready, in order.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nInOrderPut<'l>(
    env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
    index: jlong,
) -> jlongArray {
    let ready: Vec<jlong> = guarded(Vec::new(), || {
        // SAFETY: see `at`.
        unsafe { at::<InOrder<u64>>(handle) }.map_or(Vec::new(), |order| {
            let mut order = order.lock().unwrap_or_else(|e| e.into_inner());
            order.put(index as u64, index as u64).into_iter().map(|i| i as jlong).collect()
        })
    });
    let Ok(array) = env.new_long_array(ready.len() as i32) else { return std::ptr::null_mut() };
    if env.set_long_array_region(&array, 0, &ready).is_err() {
        return std::ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nInOrderFree<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    handle: jlong,
) {
    // SAFETY: see `free`; `HandsFree.close` calls this once.
    guarded((), || unsafe { free::<InOrder<u64>>(handle) })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn events_and_endings_are_json_the_keyboard_can_read() {
        assert_eq!(
            event_json(&Event::Candidate { id: 2, island: 10..20, part: 0..18 }),
            r#"{"type":"candidate","id":2,"island":[10,20],"part":[0,18]}"#
        );
        assert_eq!(event_json(&Event::Cut { id: 2, part: 0..20 }), r#"{"type":"cut","id":2,"part":[0,20]}"#);
        assert_eq!(event_json(&Event::Idle), r#"{"type":"idle"}"#);
        assert_eq!(event_json(&Event::Paused { part: 0..30 }), r#"{"type":"paused","part":[0,30]}"#);
        assert_eq!(event_json(&Event::Interrupt), r#"{"type":"interrupt"}"#);
        assert_eq!(conversation_turn_code("We're done."), 1);
        assert_eq!(conversation_turn_code("Stop."), 2);
        assert_eq!(conversation_turn_code("Move it to Friday"), 0);
        let send = end_part("", "On my way. Send.", &phrases("send\n"));
        assert_eq!(part_end_json(send), r#"{"type":"send","text":"On my way."}"#);
        let carry = end_part("", "Hit \"send\"", &phrases(""));
        assert_eq!(part_end_json(carry), r#"{"type":"carry","carry":"Hit \"send\""}"#);
    }

    #[test]
    fn handles_free_once() {
        let seg = boxed(Segmenter::new(Config::default()));
        // SAFETY: just made, freed once below.
        unsafe {
            assert!(at::<Segmenter>(seg).is_some());
            free::<Segmenter>(seg);
            assert!(at::<Segmenter>(0).is_none());
            free::<Segmenter>(0);
        }
    }
}
