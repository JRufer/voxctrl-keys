//! JNI for `ai.voxctrl.keys.core.VoxCommands`: VoxCtrl's voice command rules
//! (`voxctrl-commands`), the same code the desktop app runs.
//!
//! Every function takes and returns plain strings. A result with fields comes
//! back as a small JSON object that `VoxCommands.kt` reads with `Json`; "no
//! command" is a Java `null`. The agent's other spellings ("also heard as")
//! arrive as one string, one spelling per line.
//!
//! Nothing here may unwind into the JVM: each call is wrapped in
//! `catch_unwind` and answers "no command" if the rules ever panic.

mod hands_free;

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jstring, JNI_FALSE};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};
use voxctrl_commands::{
    after_wake_word, identity_instructions, is_selection_edit, parse_agent_command, parse_field_command,
    parse_field_command_after_wake_word, parse_yes_no, recognition_opening, AgentCommand, FieldCommand, WakeWords,
};

fn read(env: &mut JNIEnv, s: &JString) -> String {
    if s.is_null() {
        return String::new();
    }
    env.get_string(s).map(Into::into).unwrap_or_default()
}

fn give(env: &mut JNIEnv, s: Option<String>) -> jstring {
    match s {
        Some(s) => env.new_string(s).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

/// `s` as a JSON string literal.
fn quote(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

fn wake(name: &str, also_heard: &str) -> WakeWords {
    let also: Vec<&str> = also_heard.lines().map(str::trim).filter(|l| !l.is_empty()).collect();
    WakeWords::new(name, &also)
}

/// Runs `f`, or answers `fallback` if it panics.
fn guarded<T>(fallback: T, f: impl FnOnce() -> T) -> T {
    catch_unwind(AssertUnwindSafe(f)).unwrap_or(fallback)
}

fn agent_json(command: AgentCommand) -> String {
    match command {
        AgentCommand::Send { text, new_conversation } => {
            format!(r#"{{"type":"send","text":{},"new_conversation":{new_conversation}}}"#, quote(&text))
        }
        AgentCommand::Reply { text } => format!(r#"{{"type":"reply","text":{}}}"#, quote(&text)),
        AgentCommand::End => r#"{"type":"end"}"#.to_string(),
        AgentCommand::Stop => r#"{"type":"stop"}"#.to_string(),
    }
}

fn field_json(command: FieldCommand) -> String {
    match command {
        FieldCommand::TypeLast => r#"{"type":"type_last"}"#.to_string(),
        FieldCommand::Type { request } => format!(r#"{{"type":"type","request":{}}}"#, quote(&request)),
        FieldCommand::Rewrite { request, whole } => {
            format!(r#"{{"type":"rewrite","request":{},"whole":{whole}}}"#, quote(&request))
        }
        FieldCommand::Write { text } => format!(r#"{{"type":"write","text":{}}}"#, quote(&text)),
    }
}

/// The agent's name as it is said: the one given, or "Vox".
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nWakeName<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    name: JString<'l>,
) -> jstring {
    let name = read(&mut env, &name);
    let out = guarded(None, || Some(WakeWords::named(&name).name().to_string()));
    give(&mut env, out)
}

/// `{"rest", "by_name"}` after the wake phrase, or null.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nAfterWakeWord<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    text: JString<'l>,
    name: JString<'l>,
    also_heard: JString<'l>,
) -> jstring {
    let (text, name, also) = (read(&mut env, &text), read(&mut env, &name), read(&mut env, &also_heard));
    let out = guarded(None, || {
        after_wake_word(&text, &wake(&name, &also))
            .map(|w| format!(r#"{{"rest":{},"by_name":{}}}"#, quote(w.rest), w.by_name))
    });
    give(&mut env, out)
}

/// The agent command in `text`, or null. The keyboard has no output targets.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nAgentCommand<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    text: JString<'l>,
    name: JString<'l>,
    also_heard: JString<'l>,
) -> jstring {
    let (text, name, also) = (read(&mut env, &text), read(&mut env, &name), read(&mut env, &also_heard));
    let out = guarded(None, || parse_agent_command(&text, &wake(&name, &also), &[]).map(agent_json));
    give(&mut env, out)
}

/// What `text` (already for the agent) asks of the text field, or null.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nFieldCommand<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    text: JString<'l>,
    name: JString<'l>,
    has_typed: jboolean,
    can_rewrite: jboolean,
) -> jstring {
    let (text, name) = (read(&mut env, &text), read(&mut env, &name));
    let out = guarded(None, || {
        parse_field_command(&text, &name, has_typed != JNI_FALSE, can_rewrite != JNI_FALSE).map(field_json)
    });
    give(&mut env, out)
}

/// Whether `text` (already for the agent) asks to change the text the user has selected.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nSelectionEdit<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    text: JString<'l>,
    name: JString<'l>,
) -> jboolean {
    let (text, name) = (read(&mut env, &text), read(&mut env, &name));
    guarded(false, || is_selection_edit(&text, &name)).into()
}

/// "Hey Carl, type that" or "Hey Carl, write …" right after the wake phrase, or null.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nFieldCommandAfterWakeWord<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    text: JString<'l>,
    name: JString<'l>,
    also_heard: JString<'l>,
) -> jstring {
    let (text, name, also) = (read(&mut env, &text), read(&mut env, &name), read(&mut env, &also_heard));
    let out = guarded(None, || parse_field_command_after_wake_word(&text, &wake(&name, &also)).map(field_json));
    give(&mut env, out)
}

/// 1 for yes, 0 for no, -1 for neither.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nYesNo<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    text: JString<'l>,
) -> jint {
    let text = read(&mut env, &text);
    guarded(-1, || match parse_yes_no(&text) {
        Some(true) => 1,
        Some(false) => 0,
        None => -1,
    })
}

/// The opening of the recognition prompt, naming the wake phrases.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nRecognitionOpening<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    name: JString<'l>,
) -> jstring {
    let name = read(&mut env, &name);
    let out = guarded(None, || Some(recognition_opening(&WakeWords::named(&name))));
    give(&mut env, out)
}

/// The sentence that tells the agent its name, ahead of its instructions.
#[no_mangle]
pub extern "system" fn Java_ai_voxctrl_keys_core_VoxCommands_nIdentity<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    name: JString<'l>,
) -> jstring {
    let name = read(&mut env, &name);
    let out = guarded(None, || Some(identity_instructions(&WakeWords::named(&name))));
    give(&mut env, out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn results_are_json_the_keyboard_can_read() {
        let send = parse_agent_command("Hey Carl, say \"hi\"\n", &wake("Carl", ""), &[]).map(agent_json);
        assert_eq!(send.as_deref(), Some(r#"{"type":"send","text":"say \"hi\"","new_conversation":false}"#));
        assert_eq!(
            field_json(FieldCommand::Rewrite { request: "fix it".into(), whole: true }),
            r#"{"type":"rewrite","request":"fix it","whole":true}"#
        );
        assert_eq!(quote("a\u{1}b"), "\"a\\u0001b\"");
    }

    #[test]
    fn other_spellings_come_one_per_line() {
        let w = wake("Carl", "Karl\n\n  Carle \n");
        assert!(after_wake_word("Hey Carle, hi", &w).is_some());
        assert!(after_wake_word("Hey Karl, hi", &w).is_some());
    }
}
