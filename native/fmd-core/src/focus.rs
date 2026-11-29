//! Steam focus text for Android screen readers (port of `SteamFocusLabel.clean` / `isCode`).

use crate::text::{code_points, format_char, iso_control, kotlin_trim, kotlin_whitespace};

/// Longest text read for one focused item, in UTF-16 units (as Kotlin's `String.length`).
pub const MAX_CHARS: usize = 300;

fn push_cp(out: &mut Vec<u16>, cp: u32) {
    if cp >= 0x10000 {
        let v = cp - 0x10000;
        out.push(0xD800 + (v >> 10) as u16);
        out.push(0xDC00 + (v & 0x3FF) as u16);
    } else {
        out.push(cp as u16);
    }
}

/// Collapses whitespace, drops control and invisible format characters (except ZWNJ/ZWJ), keeps every letter.
pub fn clean(text: &[u16]) -> Vec<u16> {
    let mut out = Vec::with_capacity(text.len().min(MAX_CHARS));
    let mut space = false;
    for (_, cp) in code_points(text) {
        if out.len() >= MAX_CHARS {
            break;
        }
        if kotlin_whitespace(cp) {
            space = !out.is_empty();
            continue;
        }
        if iso_control(cp) {
            continue;
        }
        // Test 18 (found by cargo-fuzz): a lone surrogate is not text. Kept, two of them could end up side by
        // side once the characters between are dropped and form a new character (even an invisible one).
        if (0xD800..0xE000).contains(&cp) {
            continue;
        }
        if format_char(cp) && cp != 0x200C && cp != 0x200D {
            continue;
        }
        let width = if cp >= 0x10000 { 2 } else { 1 };
        // Test 18: the pending space counts too, so the text never ends in a space at the limit.
        if out.len() + usize::from(space) + width > MAX_CHARS {
            break;
        }
        if space {
            out.push(b' ' as u16);
            space = false;
        }
        push_cp(&mut out, cp);
    }
    out
}

/// Tree positions, ids and similar machine codes ("1-0-1-0-2", "3.2", "12_4"):
/// `^[0-9]+([-_.:/ ][0-9]+)+$` on the trimmed text.
pub fn is_code(text: &[u16]) -> bool {
    let t = kotlin_trim(text);
    let digit = |c: u16| (b'0' as u16..=b'9' as u16).contains(&c);
    let sep = |c: u16| matches!(c, 0x2D | 0x5F | 0x2E | 0x3A | 0x2F | 0x20);
    let mut i = 0;
    let run = |i: &mut usize| {
        let s = *i;
        while *i < t.len() && digit(t[*i]) {
            *i += 1;
        }
        *i > s
    };
    if !run(&mut i) {
        return false;
    }
    let mut groups = 0;
    while i < t.len() {
        if !sep(t[i]) {
            return false;
        }
        i += 1;
        if !run(&mut i) {
            return false;
        }
        groups += 1;
    }
    groups > 0
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::text::u16s;

    fn c(s: &str) -> String {
        String::from_utf16(&clean(&u16s(s))).unwrap()
    }

    #[test]
    fn cleans_like_kotlin() {
        assert_eq!(c("  Store \n\t Button "), "Store Button");
        assert_eq!(c("\u{200F}مكتبة\u{200F}"), "مكتبة");
        assert_eq!(c("a\u{200C}b"), "a\u{200C}b");
        assert_eq!(c("x\u{0007}y\u{0000}"), "xy");
        assert_eq!(clean(&u16s(&"x".repeat(100_000))).len(), MAX_CHARS);
    }

    #[test]
    fn lone_surrogates_never_pair_up() {
        let t = [0xDB40u16, 0x0090, 0, 0xDC31, 0xD8];
        let out = clean(&t);
        assert_eq!(out, vec![0xD8]);
        assert_eq!(clean(&out), out);
    }

    #[test]
    fn never_ends_with_a_space_at_the_limit() {
        let s = format!("{} b", "a".repeat(299));
        let out = clean(&u16s(&s));
        assert_eq!(out.len(), 299);
        assert_ne!(out.last(), Some(&(b' ' as u16)));
    }

    #[test]
    fn codes() {
        for s in ["1-0-1-0-2", " 3.2 ", "12_4", "1:2/3 4"] {
            assert!(is_code(&u16s(s)), "{s}");
        }
        for s in ["", "5", "1-", "-1", "1--2", "a-1", "1-0-1\u{0085}", "١-٢"] {
            assert!(!is_code(&u16s(s)), "{s}");
        }
        assert!(is_code(&clean(&u16s("\u{200E}1-0-1-0-2\u{200F}"))));
    }
}
