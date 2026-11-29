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

use jni::objects::{JByteArray, JCharArray, JClass, JFloatArray, JLongArray};
use jni::sys::{jbyteArray, jcharArray, jdouble, jfloat, jint, jlong};
use jni::JNIEnv;

use crate::{binfmt, decide, focus, prefetch, proto, vdf, ABI_VERSION};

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

// ---- Test 22, batch K1: binary formats ----------------------------------------------------------------

fn read_bytes(env: &mut JNIEnv, array: &JByteArray) -> Option<Vec<u8>> {
    if array.is_null() {
        return None;
    }
    env.convert_byte_array(array).ok()
}

fn path_of(units: &[u16]) -> Option<String> {
    String::from_utf16(units).ok()
}

/// Patches the array in place; the number of sites patched, or -2 when Kotlin must run (it would
/// throw on this input, or JNI failed). The array is only written when the count is returned.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_elfSeccompPatch(
    mut env: JNIEnv,
    _class: JClass,
    data: JByteArray,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let mut bytes = read_bytes(&mut env, &data)?;
        let count = binfmt::elf_seccomp_patch(&mut bytes).ok()?;
        if count > 0 {
            let signed: Vec<i8> = bytes.iter().map(|b| *b as i8).collect();
            env.set_byte_array_region(&data, 0, &signed).ok()?;
        }
        Some(count)
    }));
    match result {
        Ok(Some(n)) => n,
        _ => FAILED_INT,
    }
}

/// The RUNPATH/RPATH directories as fields; null when Kotlin must run.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_elfRunpath(
    mut env: JNIEnv,
    _class: JClass,
    path: JCharArray,
) -> jcharArray {
    chars_to_chars(&mut env, &path, |p| {
        let dirs = binfmt::elf_runpath(&path_of(p)?).ok()?;
        let mut out = Vec::new();
        for d in dirs {
            field(&mut out, Some(&d));
        }
        Some(out)
    })
}

/// key, value, ... of the version strings; a single null field for "no version info"; null on failure.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_peVersionInfo(
    mut env: JNIEnv,
    _class: JClass,
    path: JCharArray,
) -> jcharArray {
    chars_to_chars(&mut env, &path, |p| {
        let mut out = Vec::new();
        match binfmt::pe_version_info(&path_of(p)?) {
            None => field(&mut out, None),
            Some(map) => {
                for (k, v) in map {
                    field(&mut out, Some(&k));
                    field(&mut out, Some(&v));
                }
            }
        }
        Some(out)
    })
}

/// ProtoMessage.parse in the proto::encode form; null on failure.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_protoParse(
    mut env: JNIEnv,
    _class: JClass,
    data: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let bytes = read_bytes(&mut env, &data)?;
        let encoded = proto::encode(&proto::parse(&bytes));
        env.byte_array_from_slice(&encoded).ok().map(|a| a.into_raw())
    }));
    match result {
        Ok(Some(a)) => a,
        _ => std::ptr::null_mut(),
    }
}

// ---- Test 22, batch K2: device-mode / Tensor and session decisions -------------------------------------

fn split0(t: &[u16]) -> Vec<&[u16]> {
    t.split(|&c| c == 0).collect()
}

fn guard_int(f: impl FnOnce() -> Option<jint>) -> jint {
    catch_unwind(AssertUnwindSafe(f)).ok().flatten().unwrap_or(FAILED_INT)
}

/// Eleven NUL-separated Build/Vulkan strings → generation ordinal * 4 + (recommended + 1); -2 to fall back.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_deviceProbe(
    mut env: JNIEnv,
    _class: JClass,
    parts: JCharArray,
) -> jint {
    let r = chars_to_long(&mut env, &parts, |t| {
        let p = split0(t);
        match (decide::generation(&p), decide::recommended(&p)) {
            (Some(g), Some(r)) => jlong::from(g * 4 + r + 1),
            _ => FAILED_LONG,
        }
    });
    i32::try_from(r).unwrap_or(FAILED_INT)
}

/// "a\0b" → -1, 0, 1, or 9 when either side is not a version; -2 to fall back.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_compareVersions(
    mut env: JNIEnv,
    _class: JClass,
    pair: JCharArray,
) -> jint {
    let r = chars_to_long(&mut env, &pair, |t| match split0(t).as_slice() {
        [a, b] => decide::compare_versions(a, b).map_or(FAILED_LONG, |c| jlong::from(c.unwrap_or(9))),
        _ => FAILED_LONG,
    });
    i32::try_from(r).unwrap_or(FAILED_INT)
}

/// 1 / 0, -2 to fall back.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_isTurnipKey(
    mut env: JNIEnv,
    _class: JClass,
    key: JCharArray,
) -> jint {
    let r = chars_to_long(&mut env, &key, |t| decide::is_turnip_key(Some(t)).map_or(FAILED_LONG, jlong::from));
    i32::try_from(r).unwrap_or(FAILED_INT)
}

/// "existing\0tensor" → merged DXVK config; null to fall back.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_mergeDxvk(
    mut env: JNIEnv,
    _class: JClass,
    pair: JCharArray,
) -> jcharArray {
    chars_to_chars(&mut env, &pair, |t| match split0(t).as_slice() {
        [a, b] => decide::merge_dxvk(a, b),
        _ => None,
    })
}

#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_littleCoreCount(
    _env: JNIEnv,
    _class: JClass,
    generation: jint,
    cpu: jint,
) -> jint {
    guard_int(|| Some(decide::little_core_count(generation, cpu)))
}

/// SmartThermalController.update. state = level, lastStepMs, coolSinceMs, lastNoticeMs (written back);
/// longs = downDwell, upDwell, noticeEvery; floats = hotC, coolC, hotHeadroom, coolHeadroom, batteryC, headroom;
/// flags bit 0 = batteryC present, bit 1 = headroom present. 1 = THROTTLED, 0 = NONE, -2 to fall back.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_thermalUpdate(
    env: JNIEnv,
    _class: JClass,
    state: JLongArray,
    longs: JLongArray,
    floats: JFloatArray,
    flags: jint,
    now: jlong,
    status: jint,
) -> jint {
    guard_int(|| {
        let mut s = [0i64; 4];
        let mut l = [0i64; 3];
        let mut f = [0f32; 6];
        if env.get_array_length(&state).ok()? != 4 || env.get_array_length(&longs).ok()? != 3
            || env.get_array_length(&floats).ok()? != 6
        {
            return None;
        }
        env.get_long_array_region(&state, 0, &mut s).ok()?;
        env.get_long_array_region(&longs, 0, &mut l).ok()?;
        env.get_float_array_region(&floats, 0, &mut f).ok()?;
        let p = decide::ThermalParams {
            hot_c: f[0], cool_c: f[1], hot_headroom: f[2], cool_headroom: f[3],
            down_dwell_ms: l[0], up_dwell_ms: l[1], notice_every_ms: l[2],
        };
        let battery = (flags & 1 != 0).then_some(f[4]);
        let headroom = (flags & 2 != 0).then_some(f[5]);
        let notice = decide::thermal_update(&mut s, &p, now, battery, headroom, status)?;
        env.set_long_array_region(&state, 0, &s).ok()?;
        Some(jint::from(notice))
    })
}

/// Celsius, NaN for null, -1000 to fall back.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_batteryCelsius(
    _env: JNIEnv,
    _class: JClass,
    tenths: jint,
) -> jfloat {
    catch_unwind(|| decide::battery_celsius(tenths).unwrap_or(f32::NAN)).unwrap_or(-1000.0)
}

/// Long.MIN_VALUE to fall back (never a real answer).
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_toMicroamps(
    _env: JNIEnv,
    _class: JClass,
    raw: jlong,
) -> jlong {
    catch_unwind(|| decide::to_microamps(raw)).unwrap_or(jlong::MIN)
}

/// -2 to fall back.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_secondsFromHours(
    _env: JNIEnv,
    _class: JClass,
    hours: jdouble,
) -> jlong {
    catch_unwind(|| decide::seconds_from_hours(Some(hours))).unwrap_or(FAILED_LONG)
}

/// One field: null or the text; a null array to fall back.
#[no_mangle]
pub extern "system" fn Java_com_droiddeck_launcher_core_FmdCoreNative_formatDuration(
    mut env: JNIEnv,
    _class: JClass,
    hours: jdouble,
) -> jcharArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let mut out = Vec::new();
        let text: Option<Vec<u16>> = decide::format_duration(Some(hours)).map(|s| s.encode_utf16().collect());
        field(&mut out, text.as_deref());
        write(&mut env, &out)
    }));
    match result {
        Ok(Some(a)) => a,
        _ => std::ptr::null_mut(),
    }
}
