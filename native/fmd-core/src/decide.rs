//! Test 22, batch K2: device-mode / Tensor decisions and small session decisions, ported from
//! DeviceMode.kt (DeviceModeProbe), TensorMitigations.kt, SmartThermalController.kt and
//! BatteryRuntimeEstimator.kt.
//!
//! Kotlin's `lowercase()`, `toLongOrNull()` and friends follow full Unicode rules. Build and Vulkan strings are
//! ASCII, so these ports handle ASCII only and decline (`None`) any other input; Kotlin then answers itself.

use crate::text::kotlin_trim;

fn ascii(parts: &[&[u16]]) -> Option<Vec<Vec<u8>>> {
    parts.iter().map(|p| p.iter().map(|&c| u8::try_from(c).ok().filter(u8::is_ascii)).collect()).collect()
}

fn trim(s: &[u8]) -> Vec<u8> {
    let wide: Vec<u16> = s.iter().map(|&b| u16::from(b)).collect();
    kotlin_trim(&wide).iter().map(|&c| c as u8).collect()
}

fn lower(s: &[u8]) -> Vec<u8> {
    s.to_ascii_lowercase()
}

fn contains(hay: &[u8], needle: &[u8]) -> bool {
    needle.is_empty() || hay.windows(needle.len()).any(|w| w == needle)
}

fn positions<'a>(hay: &'a [u8], needle: &'a [u8]) -> impl Iterator<Item = usize> + 'a {
    (0..=hay.len().saturating_sub(needle.len()))
        .filter(move |&i| hay.len() >= needle.len() && &hay[i..i + needle.len()] == needle)
}

fn alnum(c: u8) -> bool {
    c.is_ascii_lowercase() || c.is_ascii_digit()
}

/// `(^|[^a-z0-9])word([^a-z0-9]|$)` found anywhere.
fn has_word(text: &[u8], word: &[u8]) -> bool {
    positions(text, word).any(|i| {
        (i == 0 || !alnum(text[i - 1])) && text.get(i + word.len()).is_none_or(|&c| !alnum(c))
    })
}

/// `(^|<not in class>)lit` found anywhere; `digits` adds 0-9 to the excluded class.
fn after_boundary(text: &[u8], lit: &[u8], digits: bool) -> bool {
    positions(text, lit).any(|i| {
        i == 0 || {
            let c = text[i - 1];
            !(c.is_ascii_lowercase() || (digits && c.is_ascii_digit()))
        }
    })
}

/// Kotlin `String.toLongOrNull(radix)` on ASCII.
pub fn to_long_or_null(s: &[u8], radix: u32) -> Option<i64> {
    let (neg, digits) = match s.first()? {
        b'-' => (true, &s[1..]),
        b'+' => (false, &s[1..]),
        _ => (false, s),
    };
    if digits.is_empty() {
        return None;
    }
    let mut v: i64 = 0;
    for &c in digits {
        let d = i64::from((c as char).to_digit(radix)?);
        // accumulate negatively, as Kotlin does, so Long.MIN_VALUE parses
        v = v.checked_mul(i64::from(radix))?.checked_sub(d)?;
    }
    if neg { Some(v) } else { v.checked_neg() }
}

fn to_int_or_null(s: &[u8]) -> Option<i32> {
    to_long_or_null(s, 10).and_then(|v| i32::try_from(v).ok())
}

// TensorGeneration ordinals.
pub const G1: i32 = 0;
pub const G2: i32 = 1;
pub const G3: i32 = 2;
pub const G4: i32 = 3;
pub const G5: i32 = 4;
pub const G6: i32 = 5;
pub const MALI_UNKNOWN: i32 = 6;
pub const PVR_UNKNOWN: i32 = 7;
pub const UNKNOWN: i32 = 8;

const TENSOR_SOC: [(&str, i32); 16] = [
    ("gs101", G1), ("s5p9845", G1), ("whitechapel", G1),
    ("gs201", G2), ("s5p9855", G2), ("cloudripper", G2),
    ("gs301", G3), ("s5p9865", G3),
    ("gs401", G4), ("s5p9875", G4), ("zumapro", G4), ("zuma", G3),
    ("gs501", G5), ("laguna", G5),
    ("gs601", G6), ("malibu", G6),
];

const TENSOR_DEVICES: [(&str, i32); 23] = [
    ("oriole", G1), ("raven", G1), ("bluejay", G1),
    ("panther", G2), ("cheetah", G2), ("lynx", G2), ("felix", G2), ("tangorpro", G2),
    ("shiba", G3), ("husky", G3), ("akita", G3),
    ("tokay", G4), ("caiman", G4), ("komodo", G4), ("comet", G4), ("tegu", G4),
    ("frankel", G5), ("blazer", G5), ("mustang", G5), ("rango", G5),
    ("cubs", G6), ("yogi", G6), ("grizzly", G6),
];

const SNAPDRAGON_MARKERS: [&str; 21] = [
    "qcom", "qualcomm", "sm8150", "sm8250", "sm8350", "sm8450", "sm8475",
    "sm8550", "sm8650", "sm8750", "sm8850", "sm8975", "lahaina", "taro",
    "cape", "kalama", "pineapple", "sun", "kona", "msmnile", "waipio",
];

fn device_gen(name: &[u8]) -> Option<i32> {
    TENSOR_DEVICES.iter().find(|(k, _)| k.as_bytes() == name).map(|&(_, g)| g)
}

pub fn is_power_vr(g: i32) -> bool {
    matches!(g, G5 | G6 | PVR_UNKNOWN)
}

pub fn is_mali(g: i32) -> bool {
    matches!(g, G1 | G2 | G3 | G4 | MALI_UNKNOWN)
}

const VENDOR_IMAGINATION: i64 = 0x1010;
const VENDOR_ARM: i64 = 0x13B5;
const DEVICE_ID_DXT_48_1536: i64 = 0x7106_1212;
const DEVICE_ID_CXTP_48_1536: i64 = 0x7006_1042;

fn parse_id(raw: &[u8]) -> Option<i64> {
    let t = lower(&trim(raw));
    if t.is_empty() {
        return None;
    }
    if let Some(hex) = t.strip_prefix(b"0x") { to_long_or_null(hex, 16) } else { to_long_or_null(&t, 10) }
}

fn vulkan_generation(vendor_id: &[u8], device_id: &[u8], device_name: &[u8]) -> Option<i32> {
    let vendor = parse_id(vendor_id);
    let device = parse_id(device_id);
    let name = lower(device_name);
    let pvr_name = contains(&name, b"powervr");
    let mali_name = has_word(&name, b"mali") || name.starts_with(b"mali-");
    if vendor == Some(VENDOR_IMAGINATION) || (vendor.is_none() && pvr_name) {
        return Some(if device == Some(DEVICE_ID_DXT_48_1536) {
            G5
        } else if device == Some(DEVICE_ID_CXTP_48_1536) {
            G6
        } else if has_word(&name, b"d-series") || after_boundary(&name, b"dxt-", false) {
            G5
        } else if has_word(&name, b"c-series") || after_boundary(&name, b"cxt-", false) || after_boundary(&name, b"cxtp-", false) {
            G6
        } else {
            PVR_UNKNOWN
        });
    }
    if vendor == Some(VENDOR_ARM) || (vendor.is_none() && mali_name) {
        return Some(MALI_UNKNOWN);
    }
    None
}

fn haystack(parts: &[Vec<u8>]) -> Vec<u8> {
    let mut out = Vec::new();
    for (i, p) in parts.iter().enumerate() {
        if i > 0 {
            out.push(b' ');
        }
        out.extend(lower(&trim(p)));
    }
    out
}

/// `Regex("google/([a-z0-9]+)").findAll(fp)` group values, in order.
fn google_slots(fp: &[u8]) -> Vec<&[u8]> {
    let mut out = Vec::new();
    let mut i = 0;
    while i + 7 <= fp.len() {
        if &fp[i..i + 7] == b"google/" {
            let start = i + 7;
            let end = start + fp[start..].iter().take_while(|&&c| alnum(c)).count();
            if end > start {
                out.push(&fp[start..end]);
                i = end;
                continue;
            }
        }
        i += 1;
    }
    out
}

/// Inputs in the order hardware, board, device, manufacturer, model, soc, fingerprint, gpuName.
fn build_generation(p: &[Vec<u8>]) -> i32 {
    let text = haystack(&p[..8]);
    for (token, g) in TENSOR_SOC {
        if has_word(&text, token.as_bytes()) {
            return g;
        }
    }
    let dev = lower(&trim(&p[2]));
    let product = dev.split(|&c| c == b':').next().unwrap_or(&[]);
    if let Some(g) = device_gen(product) {
        return g;
    }
    let fp = lower(&p[6]);
    for slot in google_slots(&fp) {
        if let Some(g) = device_gen(slot) {
            return g;
        }
    }
    let gpu = lower(&p[7]);
    let mali = has_word(&gpu, b"mali") || has_word(&text, b"mali") || after_boundary(&text, b"mali-", true);
    let pvr = contains(&text, b"powervr") || {
        ["dxt-", "cxt-", "cxtp-"].iter().any(|lit| {
            positions(&text, lit.as_bytes()).any(|i| {
                (i == 0 || !alnum(text[i - 1])) && text.get(i + lit.len()).is_some_and(u8::is_ascii_digit)
            })
        })
    };
    let google = contains(&lower(&p[3]), b"google") || contains(&fp, b"google/");
    if pvr && (after_boundary(&text, b"dxt", true) || has_word(&text, b"d-series")) {
        G5
    } else if pvr && (after_boundary(&text, b"cxt", true) || has_word(&text, b"c-series")) {
        G6
    } else if pvr && google {
        PVR_UNKNOWN
    } else if mali && google {
        MALI_UNKNOWN
    } else {
        UNKNOWN
    }
}

fn generation_ascii(p: &[Vec<u8>]) -> i32 {
    let from_build = build_generation(p);
    let Some(vk) = vulkan_generation(&p[8], &p[9], &p[10]) else { return from_build };
    let google = contains(&lower(&p[3]), b"google") || contains(&lower(&p[6]), b"google/") || from_build != UNKNOWN;
    if !google {
        return from_build;
    }
    if is_power_vr(vk) {
        if vk != PVR_UNKNOWN {
            vk
        } else if is_power_vr(from_build) {
            from_build
        } else {
            PVR_UNKNOWN
        }
    } else if is_mali(vk) {
        if is_mali(from_build) { from_build } else { MALI_UNKNOWN }
    } else {
        from_build
    }
}

/// `DeviceModeProbe.generation` (11 strings) → TensorGeneration ordinal; None for non-ASCII or a wrong count.
pub fn generation(parts: &[&[u16]]) -> Option<i32> {
    if parts.len() != 11 {
        return None;
    }
    Some(generation_ascii(&ascii(parts)?))
}

/// `DeviceModeProbe.recommended` → -1 (null), 0 (SNAPDRAGON) or 1 (TENSOR).
pub fn recommended(parts: &[&[u16]]) -> Option<i32> {
    if parts.len() != 11 {
        return None;
    }
    let p = ascii(parts)?;
    if generation_ascii(&p) != UNKNOWN {
        return Some(1);
    }
    let text = haystack(&p[..8]);
    Some(if SNAPDRAGON_MARKERS.iter().any(|m| has_word(&text, m.as_bytes())) { 0 } else { -1 })
}

// ---- TensorMitigations ---------------------------------------------------------------------------------

fn version_parts(raw: &[u8]) -> Option<Vec<i32>> {
    let t = trim(raw);
    let parts: Vec<&[u8]> = t.split(|&c| c == b'.').collect();
    if parts.len() < 2 {
        return None;
    }
    parts.into_iter().map(to_int_or_null).collect()
}

/// `compareVersions(a, b)`: Some(Some(-1|0|1)), Some(None) when unparsable, None for non-ASCII.
pub fn compare_versions(a: &[u16], b: &[u16]) -> Option<Option<i32>> {
    let p = ascii(&[a, b])?;
    let (Some(x), Some(y)) = (version_parts(&p[0]), version_parts(&p[1])) else { return Some(None) };
    for i in 0..x.len().max(y.len()) {
        let c = x.get(i).copied().unwrap_or(0).cmp(&y.get(i).copied().unwrap_or(0));
        if c != std::cmp::Ordering::Equal {
            return Some(Some(c as i32));
        }
    }
    Some(Some(0))
}

/// `isTurnipKey(key)`; None for non-ASCII.
pub fn is_turnip_key(key: Option<&[u16]>) -> Option<bool> {
    let Some(key) = key else { return Some(false) };
    let k = lower(&ascii(&[key])?.remove(0));
    if trim(&k).is_empty() {
        return Some(false);
    }
    Some(
        contains(&k, b"turnip") || contains(&k, b"freedreno") || k.starts_with(b"dd:turnip")
            || k.starts_with(b"nad:turnip") || contains(&k, b"adrenotools"),
    )
}

/// `mergeDxvk(existing, tensor)`; None for non-ASCII.
pub fn merge_dxvk(existing: &[u16], tensor: &[u16]) -> Option<Vec<u16>> {
    let p = ascii(&[existing, tensor])?;
    if trim(&p[1]).is_empty() {
        return Some(existing.to_vec());
    }
    if trim(&p[0]).is_empty() {
        return Some(tensor.to_vec());
    }
    let mut seen: Vec<Vec<u8>> = Vec::new();
    let mut parts: Vec<Vec<u8>> = Vec::new();
    for src in &p {
        for chunk in src.split(|&c| c == b';' || c == b'\n') {
            let mut line = trim(chunk);
            while line.last() == Some(&b';') {
                line.pop();
            }
            if line.is_empty() {
                continue;
            }
            let before = line.split(|&c| c == b'=').next().unwrap_or(&[]);
            let key = lower(&trim(before));
            if seen.contains(&key) {
                continue;
            }
            seen.push(key);
            parts.push(line);
        }
    }
    Some(parts.join(&b"; "[..]).into_iter().map(u16::from).collect())
}

/// `littleCoreCount(generation, cpuCount)`.
pub fn little_core_count(generation: i32, cpu: i32) -> i32 {
    let expected = match generation {
        G1 | G2 | G4 => Some((8, 4)),
        G3 => Some((9, 4)),
        G5 => Some((8, 2)),
        G6 => Some((7, 2)),
        MALI_UNKNOWN => Some(if cpu == 9 { (9, 4) } else { (8, 4) }),
        PVR_UNKNOWN => Some(if cpu == 7 { (7, 2) } else { (8, 2) }),
        _ => None,
    };
    if let Some((n, little)) = expected {
        if cpu == n {
            return little;
        }
    }
    if cpu >= 9 {
        4
    } else if cpu == 7 {
        2
    } else if cpu >= 6 {
        (cpu / 3).max(2)
    } else {
        1
    }
}

/// `formatCores(performanceCores(generation, cpuCount))`.
pub fn performance_cores(generation: i32, cpu: i32) -> String {
    if cpu <= 1 {
        return String::new();
    }
    let little = little_core_count(generation, cpu);
    if little <= 0 || little >= cpu {
        return String::new();
    }
    (little..cpu).map(|c| c.to_string()).collect::<Vec<_>>().join(",")
}

// ---- SmartThermalController ----------------------------------------------------------------------------

/// Controller state: level, lastStepMs, coolSinceMs, lastNoticeMs.
pub type ThermalState = [i64; 4];

pub struct ThermalParams {
    pub hot_c: f32,
    pub cool_c: f32,
    pub hot_headroom: f32,
    pub cool_headroom: f32,
    pub down_dwell_ms: i64,
    pub up_dwell_ms: i64,
    pub notice_every_ms: i64,
}

const MAX_LEVEL: i64 = 3;
const STATUS_MODERATE: i32 = 2;

/// `SmartThermalController.update`; true for Notice.THROTTLED. None when the state is out of range.
pub fn thermal_update(
    s: &mut ThermalState,
    p: &ThermalParams,
    now: i64,
    battery_c: Option<f32>,
    headroom: Option<f32>,
    status: i32,
) -> Option<bool> {
    if !(0..=MAX_LEVEL).contains(&s[0]) {
        return None;
    }
    let hot = battery_c.is_some_and(|b| b >= p.hot_c) || headroom.is_some_and(|h| h >= p.hot_headroom)
        || status >= STATUS_MODERATE;
    let cool = (battery_c.is_some() || headroom.is_some()) && battery_c.is_none_or(|b| b < p.cool_c)
        && headroom.is_none_or(|h| h < p.cool_headroom) && status < STATUS_MODERATE;
    if hot {
        s[2] = -1;
        let previous = s[0];
        if previous >= MAX_LEVEL || now.wrapping_sub(s[1]) < p.down_dwell_ms {
            return Some(false);
        }
        s[0] = previous + 1;
        s[1] = now;
        if previous != 0 || now.wrapping_sub(s[3]) < p.notice_every_ms {
            return Some(false);
        }
        s[3] = now;
        return Some(true);
    }
    if !cool {
        s[2] = -1;
        return Some(false);
    }
    if s[2] < 0 {
        s[2] = now;
    }
    if s[0] <= 0 || now.wrapping_sub(s[2]) < p.up_dwell_ms {
        return Some(false);
    }
    s[0] -= 1;
    s[1] = now;
    s[2] = now;
    Some(false)
}

/// `SmartThermalController.batteryCelsius(tenths)`.
pub fn battery_celsius(tenths: i32) -> Option<f32> {
    if tenths == i32::MIN {
        return None;
    }
    let c = tenths as f32 / 10.0;
    (-20.0..=90.0).contains(&c).then_some(c)
}

// ---- BatteryRuntimeEstimator ---------------------------------------------------------------------------

pub fn to_microamps(raw: i64) -> i64 {
    if raw == i64::MIN {
        return 0;
    }
    if raw.abs() < 10_000 { raw.wrapping_mul(1_000) } else { raw }
}

pub fn seconds_from_hours(hours: Option<f64>) -> i64 {
    let Some(h) = hours.filter(|h| h.is_finite() && *h > 0.0) else { return 0 };
    let seconds = h * 3_600.0;
    if seconds.is_finite() && seconds < i64::MAX as f64 { seconds as i64 } else { 0 }
}

pub fn format_duration(hours: Option<f64>) -> Option<String> {
    let h = hours.filter(|h| h.is_finite() && *h > 0.0)?;
    // Kotlin roundToLong is Math.round: floor(x + 0.5) exactly; for x >= 0 that is round-half-up.
    let total = java_round(h * 60.0).max(1);
    let (wh, m) = (total / 60, total % 60);
    let hu = if wh == 1 { "hr" } else { "hrs" };
    let mu = if m == 1 { "min" } else { "mins" };
    Some(if wh > 0 && m > 0 {
        format!("{wh} {hu} {m} {mu}")
    } else if wh > 0 {
        format!("{wh} {hu}")
    } else {
        format!("{m} {mu}")
    })
}

/// `Math.round(double)`: NaN → 0, saturating, ties toward positive infinity.
pub fn java_round(x: f64) -> i64 {
    if x.is_nan() {
        return 0;
    }
    let f = x.floor();
    let r = if x - f >= 0.5 { f + 1.0 } else { f };
    r as i64
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::text::u16s;

    fn gen(parts: [&str; 11]) -> i32 {
        let w: Vec<Vec<u16>> = parts.iter().map(|s| u16s(s)).collect();
        let r: Vec<&[u16]> = w.iter().map(|v| v.as_slice()).collect();
        generation(&r).unwrap()
    }

    #[test]
    fn device_mode_examples() {
        assert_eq!(gen(["", "", "tokay", "Google", "", "", "", "", "", "", ""]), G4);
        assert_eq!(gen(["", "", "", "Google", "", "", "google/frankel/frankel:16", "", "", "", ""]), G5);
        assert_eq!(gen(["", "malibu", "", "", "", "", "", "", "", "", ""]), G6);
        assert_eq!(gen(["", "", "", "samsung", "", "", "", "Mali-G78", "", "", ""]), UNKNOWN);
        assert_eq!(gen(["", "", "", "Google", "", "", "", "", "0x1010", "0x71061212", "PowerVR"]), G5);
    }

    #[test]
    fn rounding_and_merge() {
        assert_eq!(java_round(0.49999999999999994), 0);
        assert_eq!(java_round(2.5), 3);
        assert_eq!(format_duration(Some(1.0 / 60.0)).unwrap(), "1 min");
        let m = merge_dxvk(&u16s("a = 1;\nB=2"), &u16s("b = 3; c = 4")).unwrap();
        assert_eq!(String::from_utf16(&m).unwrap(), "a = 1; B=2; c = 4");
        assert_eq!(to_long_or_null(b"-9223372036854775808", 10), Some(i64::MIN));
        assert_eq!(to_long_or_null(b"+", 10), None);
    }
}
