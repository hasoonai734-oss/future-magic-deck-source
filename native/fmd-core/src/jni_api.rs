//! JNI entry points for `com.droiddeck.launcher.core.FmdCoreNative`.
//!
//! The only boundary with the JVM. Every entry point:
//! - takes Java `char[]` (UTF-16, so lone surrogates and lengths survive unchanged) and copies it into a Rust
//!   buffer with the safe `jni` API, so no raw pointers are touched here;
//! - runs inside `catch_unwind`, so a panic never unwinds into the JVM; a panic or JNI error returns the
//!   documented failure value (null / -2) and Kotlin falls back to its own implementation.
//!
//! Results with several strings come back as one `char[]`: per field a tag (0 = null, 1 = value), the length
//! as two chars (high, low 16 bits), then the UTF-16 units.

use std::panic::{catch_unwind, AssertUnwindSafe};

use jni::objects::{JCharArray, JClass};
use jni::sys::{jcharArray, jint, jlong};
use jni::JNIEnv;

use crate::{focus, prefetch, vdf, ABI_VERSION};

const FAILED_LONG: jlong = -2;
const FAILED_INT: jint = -2;

fn read(env: &mut JNIEnv, array: &JCharArray) -> Option<Vec<u16>> {
    if array.is_null() {
        return None;
    }
    let len = env.get_array_length(array).ok()?;
    let mut buf = vec![0u16; usize::try_from(len).ok()?];
    env.get_char_array_region(array, 0, &mut buf).ok()?;
    Some(buf)
}

fn write(env: &mut JNIEnv, data: &[u16]) -> Option<jcharArray> {
    let len = i32::try_from(data.len()).ok()?;
    let out = env.new_char_array(len).ok()?;
    env.set_char_array_region(&out, 0, data).ok()?;
    Some(out.into_raw())
}

fn field(out: &mut Vec<u16>, value: Option<&[u16]>) {
    match value {
        None => out.extend_from_slice(&[0, 0, 0]),
        Some(v) => {
            let n = v.len() as u32;
            out.extend_from_slice(&[1, (n >> 16) as u16, (n & 0xFFFF) as u16]);
            out.extend_from_slice(v);
        }
    }
}

fn num(v: impl ToString) -> Vec<u16> {
    v.to_string().encode_utf16().collect()
}

/// Runs `f` with the input array; null on a panic, a JNI error or when `f` gives None.
fn chars_to_chars(env: &mut JNIEnv, input: &JCharArray, f: impl FnOnce(&[u16]) -> Option<Vec<u16>>) -> jcharArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let text = read(env, input)?;
        let out = f(&text)?;
        write(env, &out)
    }));
    match result {
        Ok(Some(array)) => array,
        _ => std::ptr::null_mut(),
    }
}

fn chars_to_long(env: &mut JNIEnv, input: &JCharArray, f: impl FnOnce(&[u16]) -> jlong) -> jlong {
    catch_unwind(AssertUnwindSafe(|| read(env, input).map(|t| f(&t)))).ok().flatten().unwrap_or(FAILED_LONG)
}

#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_abiVersion(_env: JNIEnv, _class: JClass) -> jint {
    ABI_VERSION
}

/// appId, name, installDir, installed ("1"/"0"), lastPlayed, sizeOnDisk.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_manifest(
    mut env: JNIEnv,
    _class: JClass,
    text: JCharArray,
) -> jcharArray {
    chars_to_chars(&mut env, &text, |t| {
        let m = vdf::manifest(t);
        let mut out = Vec::with_capacity(t.len() / 4 + 32);
        field(&mut out, m.app_id.map(num).as_deref());
        field(&mut out, Some(&m.name));
        field(&mut out, m.install_dir.as_deref());
        field(&mut out, Some(&num(u8::from(m.installed))));
        field(&mut out, Some(&num(m.last_played)));
        field(&mut out, m.size_on_disk.map(num).as_deref());
        Some(out)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_compatToolName(
    mut env: JNIEnv,
    _class: JClass,
    text: JCharArray,
) -> jcharArray {
    chars_to_chars(&mut env, &text, |t| {
        let mut out = Vec::new();
        field(&mut out, vdf::compat_tool_name(t).as_deref());
        Some(out)
    })
}

/// id, name, id, name, ... in file order.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_compatMappings(
    mut env: JNIEnv,
    _class: JClass,
    text: JCharArray,
) -> jcharArray {
    chars_to_chars(&mut env, &text, |t| {
        let mut out = Vec::new();
        for (id, name) in vdf::compat_mappings(t) {
            field(&mut out, Some(&id));
            field(&mut out, Some(&name));
        }
        Some(out)
    })
}

/// The app id, -1 for none, -2 on failure.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_requireToolAppId(
    mut env: JNIEnv,
    _class: JClass,
    text: JCharArray,
) -> jlong {
    chars_to_long(&mut env, &text, |t| vdf::require_tool_app_id(t).map_or(-1, jlong::from))
}

/// 1 when the name is one plain folder name, 0 when not, -2 on failure.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_installDirOk(
    mut env: JNIEnv,
    _class: JClass,
    name: JCharArray,
) -> jint {
    let r = chars_to_long(&mut env, &name, |t| jlong::from(vdf::install_dir_ok(t)));
    if r < 0 {
        FAILED_INT
    } else {
        r as jint
    }
}

/// (percent << 32) | total, -1 for no progress line, -2 on failure.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_prefetchParse(
    mut env: JNIEnv,
    _class: JClass,
    line: JCharArray,
) -> jlong {
    chars_to_long(&mut env, &line, |t| {
        prefetch::parse(t).map_or(-1, |(pct, total)| (jlong::from(pct) << 32) | jlong::from(total))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_focusClean(
    mut env: JNIEnv,
    _class: JClass,
    text: JCharArray,
) -> jcharArray {
    chars_to_chars(&mut env, &text, |t| Some(focus::clean(t)))
}

/// 1 for a machine code, 0 for text, -2 on failure.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_focusIsCode(
    mut env: JNIEnv,
    _class: JClass,
    text: JCharArray,
) -> jint {
    let r = chars_to_long(&mut env, &text, |t| jlong::from(focus::is_code(t)));
    if r < 0 {
        FAILED_INT
    } else {
        r as jint
    }
}

/// Test hook: panics inside the guard, proving a panic comes back as the failure value (-2), never an abort.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_panicProbe(
    mut env: JNIEnv,
    _class: JClass,
    text: JCharArray,
) -> jlong {
    chars_to_long(&mut env, &text, |_| panic!("fmd-core panic probe"))
}
