//! Steam VDF / ACF / toolmanifest text parsers (ports of `SteamStorage` and `CompatToolPrune` helpers).
//!
//! The Kotlin versions are regular expressions; these are hand-written matchers with exactly the same
//! java.util.regex meaning (`\s` = `[ \t\n\x0B\f\r]`, `\d` = ASCII, MULTILINE `^` after any line terminator,
//! first match wins, a number that overflows gives "none" without searching further), so both give the same
//! answers. Input and output are UTF-16 so lengths, indices and lone surrogates match Kotlin.

use crate::text::{digits_to_i32, digits_to_i64, kotlin_trim, kotlin_whitespace, line_terminator, regex_digit, regex_space, starts_with_at};

const QUOTE: u16 = b'"' as u16;

/// True when `^\s*` can match right before `at` in MULTILINE mode.
fn line_start_before(text: &[u16], at: usize) -> bool {
    let mut r = at;
    let mut newline_in_run = false;
    while r > 0 && regex_space(text[r - 1]) {
        if text[r - 1] == 0x0A || text[r - 1] == 0x0D {
            newline_in_run = true;
        }
        r -= 1;
    }
    r == 0 || newline_in_run || line_terminator(text[r - 1])
}

fn skip_space(text: &[u16], mut i: usize) -> usize {
    while i < text.len() && regex_space(text[i]) {
        i += 1;
    }
    i
}

fn digit_run(text: &[u16], start: usize) -> usize {
    let mut i = start;
    while i < text.len() && regex_digit(text[i]) {
        i += 1;
    }
    i
}

#[derive(Clone, Copy)]
enum Value {
    /// `"(\d+)"`
    Digits,
    /// `"([^"]*)"`
    Text,
}

/// After the key: `\s*"(VALUE)"`. Returns the group's range.
fn quoted_value(text: &[u16], after_key: usize, kind: Value) -> Option<(usize, usize)> {
    let i = skip_space(text, after_key);
    if i >= text.len() || text[i] != QUOTE {
        return None;
    }
    let start = i + 1;
    let end = match kind {
        Value::Digits => {
            let e = digit_run(text, start);
            if e == start {
                return None;
            }
            e
        }
        Value::Text => {
            let mut e = start;
            while e < text.len() && text[e] != QUOTE {
                e += 1;
            }
            e
        }
    };
    if end < text.len() && text[end] == QUOTE {
        Some((start, end))
    } else {
        None
    }
}

/// `^\s*"KEY"\s*"(VALUE)"` (MULTILINE), first match.
fn line_value<'a>(text: &'a [u16], key: &str, kind: Value) -> Option<&'a [u16]> {
    let lit: Vec<u16> = format!("\"{key}\"").encode_utf16().collect();
    if text.len() < lit.len() {
        return None;
    }
    for q in 0..=text.len() - lit.len() {
        if text[q] != QUOTE || text[q..q + lit.len()] != lit[..] || !line_start_before(text, q) {
            continue;
        }
        if let Some((s, e)) = quoted_value(text, q + lit.len(), kind) {
            return Some(&text[s..e]);
        }
    }
    None
}

/// What `SteamStorage.parseManifest` reads from an appmanifest_*.acf (the file-name fallback for the app id
/// stays with the caller).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Manifest {
    /// `"appid"`: None when missing or too large for an Int.
    pub app_id: Option<i32>,
    pub name: Vec<u16>,
    /// Trimmed `"installdir"`, None when empty, ".", ".." or holding a slash.
    pub install_dir: Option<Vec<u16>>,
    pub installed: bool,
    pub last_played: i64,
    /// `"SizeOnDisk"`, None when missing or too large.
    pub size_on_disk: Option<i64>,
}

pub fn manifest(text: &[u16]) -> Manifest {
    let app_id = line_value(text, "appid", Value::Digits).and_then(digits_to_i32);
    let install_dir = line_value(text, "installdir", Value::Text)
        .map(kotlin_trim)
        .filter(|d| plain_dir_name(d))
        .map(|d| d.to_vec());
    let name = line_value(text, "name", Value::Text).map(kotlin_trim).unwrap_or(&[]).to_vec();
    let state = line_value(text, "StateFlags", Value::Digits).and_then(digits_to_i32).unwrap_or(0);
    let last_played = line_value(text, "LastPlayed", Value::Digits).and_then(digits_to_i64).unwrap_or(0);
    let size_on_disk = line_value(text, "SizeOnDisk", Value::Digits).and_then(digits_to_i64);
    Manifest { app_id, name, install_dir, installed: state & 4 != 0, last_played, size_on_disk }
}

/// `parseManifest`'s installdir filter: not empty, not "." or "..", no '/' or '\'.
fn plain_dir_name(d: &[u16]) -> bool {
    let dot = b'.' as u16;
    !d.is_empty() && d != [dot] && d != [dot, dot] && !d.iter().any(|&c| c == b'/' as u16 || c == b'\\' as u16)
}

/// The lexical half of `CompatToolInventory.safeCommonDir` (Audit 2): one plain folder name.
/// Rejects blank (Kotlin `isBlank`), ".", "..", '/', '\' and NUL. The caller still checks the canonical path.
pub fn install_dir_ok(name: &[u16]) -> bool {
    let blank = name.iter().all(|&c| kotlin_whitespace(c as u32));
    let dot = b'.' as u16;
    !(blank
        || name == [dot]
        || name == [dot, dot]
        || name.iter().any(|&c| c == b'/' as u16 || c == b'\\' as u16 || c == 0))
}

/// `"compat_tools"\s*\{\s*"([^"]+)"`, first match.
pub fn compat_tool_name(text: &[u16]) -> Option<Vec<u16>> {
    let lit: Vec<u16> = "\"compat_tools\"".encode_utf16().collect();
    if text.len() < lit.len() {
        return None;
    }
    for q in 0..=text.len() - lit.len() {
        if text[q..q + lit.len()] != lit[..] {
            continue;
        }
        let mut i = skip_space(text, q + lit.len());
        if i >= text.len() || text[i] != b'{' as u16 {
            continue;
        }
        i = skip_space(text, i + 1);
        if i >= text.len() || text[i] != QUOTE {
            continue;
        }
        let s = i + 1;
        let mut e = s;
        while e < text.len() && text[e] != QUOTE {
            e += 1;
        }
        if e > s && e < text.len() {
            return Some(text[s..e].to_vec());
        }
    }
    None
}

/// `SteamStorage.compatMappings`: the (app id, tool name) pairs inside the first "CompatToolMapping" block,
/// in file order (the caller's `associate` keeps the last value per id).
pub fn compat_mappings(text: &[u16]) -> Vec<(Vec<u16>, Vec<u16>)> {
    let lit: Vec<u16> = "\"CompatToolMapping\"".encode_utf16().collect();
    let Some(start) = find(text, &lit, 0) else { return Vec::new() };
    let Some(open) = (start..text.len()).find(|&i| text[i] == b'{' as u16) else { return Vec::new() };
    let mut depth = 0i64;
    let mut end = text.len();
    for (i, &c) in text.iter().enumerate().skip(open) {
        if c == b'{' as u16 {
            depth += 1;
        } else if c == b'}' as u16 {
            depth -= 1;
            if depth == 0 {
                end = i;
                break;
            }
        }
    }
    let block = &text[open..end];
    let name_lit: Vec<u16> = "\"name\"".encode_utf16().collect();
    let mut out = Vec::new();
    let mut p = 0;
    while p < block.len() {
        if let Some((m_end, id, tool)) = mapping_at(block, p, &name_lit) {
            out.push((id, tool));
            p = if m_end > p { m_end } else { p + 1 };
        } else {
            p += 1;
        }
    }
    out
}

/// `"(\d+)"\s*\{\s*"name"\s*"([^"]*)"` anchored at `p`.
fn mapping_at(b: &[u16], p: usize, name_lit: &[u16]) -> Option<(usize, Vec<u16>, Vec<u16>)> {
    if b[p] != QUOTE {
        return None;
    }
    let ds = p + 1;
    let de = digit_run(b, ds);
    if de == ds || de >= b.len() || b[de] != QUOTE {
        return None;
    }
    let mut i = skip_space(b, de + 1);
    if i >= b.len() || b[i] != b'{' as u16 {
        return None;
    }
    i = skip_space(b, i + 1);
    if !starts_with_at(b, i, "\"name\"") {
        return None;
    }
    let (s, e) = quoted_value(b, i + name_lit.len(), Value::Text)?;
    Some((e + 1, b[ds..de].to_vec(), b[s..e].to_vec()))
}

fn find(text: &[u16], lit: &[u16], from: usize) -> Option<usize> {
    if lit.is_empty() || text.len() < lit.len() {
        return None;
    }
    (from..=text.len() - lit.len()).find(|&i| text[i..i + lit.len()] == *lit)
}

/// Java `CASE_INSENSITIVE | UNICODE_CASE` for a lowercase ASCII pattern letter: also U+0130 / U+0131 for 'i'.
fn unicode_ci(c: u16, p: u16) -> bool {
    lower_ascii(c) == p || (p == b'i' as u16 && (c == 0x130 || c == 0x131))
}

fn lower_ascii(c: u16) -> u16 {
    if (b'A' as u16..=b'Z' as u16).contains(&c) {
        c + 32
    } else {
        c
    }
}

/// `CompatToolPrune.parseRequireToolAppId`: `"require_tool_appid"\s+"(\d+)"` (Kotlin IGNORE_CASE, so Unicode
/// case), else TOML `(?im)^\s*require_tool_appid\s*=\s*"?(\d+)` (ASCII case). None on overflow.
pub fn require_tool_app_id(text: &[u16]) -> Option<i32> {
    vdf_require(text).and_then(digits_to_i32).or_else(|| toml_require(text).and_then(digits_to_i32))
}

const KEY: &str = "require_tool_appid";

fn vdf_require(text: &[u16]) -> Option<&[u16]> {
    let key: Vec<u16> = format!("\"{KEY}\"").encode_utf16().collect();
    if text.len() < key.len() {
        return None;
    }
    for q in 0..=text.len() - key.len() {
        if !text[q..q + key.len()].iter().zip(&key).all(|(&c, &p)| unicode_ci(c, p)) {
            continue;
        }
        let after = q + key.len();
        let i = skip_space(text, after);
        if i == after || i >= text.len() || text[i] != QUOTE {
            continue;
        }
        let e = digit_run(text, i + 1);
        if e > i + 1 && e < text.len() && text[e] == QUOTE {
            return Some(&text[i + 1..e]);
        }
    }
    None
}

fn toml_require(text: &[u16]) -> Option<&[u16]> {
    let key: Vec<u16> = KEY.encode_utf16().collect();
    if text.len() < key.len() {
        return None;
    }
    for q in 0..=text.len() - key.len() {
        if !text[q..q + key.len()].iter().zip(&key).all(|(&c, &p)| lower_ascii(c) == p) || !line_start_before(text, q) {
            continue;
        }
        let mut i = skip_space(text, q + key.len());
        if i >= text.len() || text[i] != b'=' as u16 {
            continue;
        }
        i = skip_space(text, i + 1);
        if i < text.len() && text[i] == QUOTE && i + 1 < text.len() && regex_digit(text[i + 1]) {
            i += 1;
        }
        let e = digit_run(text, i);
        if e > i {
            return Some(&text[i..e]);
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::text::u16s;

    fn s(v: &[u16]) -> String {
        String::from_utf16(v).unwrap()
    }

    #[test]
    fn reads_a_manifest() {
        let acf = "\"AppState\"\n{\n\t\"appid\"\t\t\"2805730\"\n\t\"name\"\t\t\" Proton 9.0 \"\n\t\"StateFlags\"\t\t\"4\"\n\t\"installdir\"\t\t\"Proton 9.0\"\n\t\"LastPlayed\"\t\t\"1700000000\"\n\t\"SizeOnDisk\"\t\t\"123456789\"\n}\n";
        let m = manifest(&u16s(acf));
        assert_eq!(m.app_id, Some(2805730));
        assert_eq!(s(&m.name), "Proton 9.0");
        assert_eq!(m.install_dir.as_deref().map(s), Some("Proton 9.0".into()));
        assert!(m.installed);
        assert_eq!(m.last_played, 1_700_000_000);
        assert_eq!(m.size_on_disk, Some(123_456_789));
    }

    #[test]
    fn keys_must_start_a_line() {
        let m = manifest(&u16s("x \"appid\" \"5\"\n  \"appid\" \"7\""));
        assert_eq!(m.app_id, Some(7));
        assert_eq!(manifest(&u16s("\u{2028}\"appid\" \"9\"")).app_id, Some(9));
        assert_eq!(manifest(&u16s("\"appid\" \"99999999999\"\n\"appid\" \"3\"")).app_id, None);
    }

    #[test]
    fn traversal_installdirs_are_refused() {
        for bad in ["..", ".", "", "../..", "a/b", "a\\b", " .. "] {
            let m = manifest(&u16s(&format!("\"installdir\" \"{bad}\"")));
            assert_eq!(m.install_dir, None, "{bad}");
        }
        for bad in ["", " ", "\u{3000}", ".", "..", "a/b", "..\\x", "a\u{0}b"] {
            assert!(!install_dir_ok(&u16s(bad)), "{bad:?}");
        }
        assert!(install_dir_ok(&u16s("Proton 9.0")));
        assert!(install_dir_ok(&u16s("...")));
        assert!(install_dir_ok(&u16s("\u{0085}")));
    }

    #[test]
    fn compat_tool_names_and_mappings() {
        let vdf = "\"compatibilitytools\" { \"compat_tools\" { \"GE-Proton9\" { } } }";
        assert_eq!(compat_tool_name(&u16s(vdf)).map(|v| s(&v)), Some("GE-Proton9".into()));
        assert_eq!(compat_tool_name(&u16s("\"compat_tools\" { \"\" }")), None);
        let cfg = "\"CompatToolMapping\"\n{\n\"0\"\n{\n\"name\" \"proton_9\"\n}\n\"730\" { \"name\" \"x\" \"config\" \"\" }\n}\n\"999\" { \"name\" \"outside\" }";
        let pairs: Vec<(String, String)> = compat_mappings(&u16s(cfg)).iter().map(|(a, b)| (s(a), s(b))).collect();
        assert_eq!(pairs, vec![("0".into(), "proton_9".into()), ("730".into(), "x".into())]);
    }

    #[test]
    fn require_tool_app_id_both_forms() {
        assert_eq!(require_tool_app_id(&u16s("\"manifest\" { \"require_tool_appid\" \"1628350\" }")), Some(1628350));
        assert_eq!(require_tool_app_id(&u16s("\"REQUIRE_TOOL_APPID\"\t\"1391110\"")), Some(1391110));
        assert_eq!(require_tool_app_id(&u16s("\"requ\u{0131}re_tool_appid\" \"5\"")), Some(5));
        assert_eq!(require_tool_app_id(&u16s("\"require_tool_appid\"\"5\"")), None);
        assert_eq!(require_tool_app_id(&u16s("[manifest]\nrequire_tool_appid = \"1628350\"\n")), Some(1628350));
        assert_eq!(require_tool_app_id(&u16s("  Require_Tool_AppId=42")), Some(42));
        assert_eq!(require_tool_app_id(&u16s("x require_tool_appid = 42")), None);
        assert_eq!(require_tool_app_id(&u16s("\"require_tool_appid\" \"99999999999\"\nrequire_tool_appid = 7")), Some(7));
    }
}
