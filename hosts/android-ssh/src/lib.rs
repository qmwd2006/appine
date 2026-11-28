#![cfg(target_os = "android")]

//! The standalone SSH demo's terminal-only native library. It reuses `hosts/android/src/vt.rs`
//! with the `terminal-only` cfg and compiles `vt.c` + libghostty-vt, without the guest kernel,
//! SQLite, Venus or any kernel JNI.

use jni::JNIEnv;
use jni::objects::JString;
use jni::sys::JNIEnv as RawJNIEnv;

/// Runs a JNI body, turning a panic into a failure of that call instead of an app abort.
macro_rules! guarded {
    ($function:literal, $fallback:expr, $body:block) => {
        match std::panic::catch_unwind(std::panic::AssertUnwindSafe(move || $body)) {
            Ok(r) => r,
            Err(_) => {
                crate::panicked($function, None);
                $fallback
            }
        }
    };
    ($function:literal, throws $env:ident, $fallback:expr, $body:block) => {{
        let raw = $env.get_raw();
        match std::panic::catch_unwind(std::panic::AssertUnwindSafe(move || $body)) {
            Ok(r) => r,
            Err(_) => {
                crate::panicked($function, Some(raw));
                $fallback
            }
        }
    }};
}

fn panicked(function: &str, env: Option<RawJNIEnv>) {
    eprintln!("appine-ssh: internal error in {function}; the call failed");
    // SAFETY: the pointer is the JNIEnv of this call, on this thread
    if let Some(Ok(mut env)) = env.map(|raw| unsafe { JNIEnv::from_raw(raw) })
        && !env.exception_check().unwrap_or(true)
    {
        throw(&mut env, format!("internal error in {function}"));
    }
}

fn throw(env: &mut JNIEnv<'_>, message: impl AsRef<str>) {
    let _ = env.throw_new("java/io/IOException", message.as_ref());
}

fn string(env: &mut JNIEnv<'_>, s: &JString<'_>) -> Option<String> {
    env.get_string(s).ok().map(Into::into)
}

#[path = "../../android/src/vt.rs"]
mod vt;
