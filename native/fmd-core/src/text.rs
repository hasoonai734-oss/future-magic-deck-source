//! Character classes with the exact meaning the Kotlin (JVM) code gives them.
//!
//! All text is UTF-16 code units, as Java strings are, so lone surrogates and lengths match Kotlin exactly.

/// Iterates UTF-16 as code points the way `String.codePointAt` does: a lone surrogate is its own code point.
pub fn code_points(text: &[u16]) -> impl Iterator<Item = (usize, u32)> + '_ {
    let mut i = 0;
    std::iter::from_fn(move || {
        if i >= text.len() {
            return None;
        }
        let at = i;
        let hi = text[i] as u32;
        if (0xD800..0xDC00).contains(&hi) && i + 1 < text.len() {
            let lo = text[i + 1] as u32;
            if (0xDC00..0xE000).contains(&lo) {
                i += 2;
                return Some((at, 0x10000 + ((hi - 0xD800) << 10) + (lo - 0xDC00)));
            }
        }
        i += 1;
        Some((at, hi))
    })
}

/// Unicode Zs (space separators), as in the JDK 17 tables.
fn is_space_separator(cp: u32) -> bool {
    matches!(cp, 0x20 | 0xA0 | 0x1680 | 0x2000..=0x200A | 0x202F | 0x205F | 0x3000)
}

/// Kotlin's `Char.isWhitespace()` / `CharSequence.isBlank()` / `trim()`:
/// `Character.isWhitespace(c) || Character.isSpaceChar(c)`.
pub fn kotlin_whitespace(cp: u32) -> bool {
    matches!(cp, 0x09..=0x0D | 0x1C..=0x1F) || is_space_separator(cp) || cp == 0x2028 || cp == 0x2029
}

/// `Character.isISOControl`.
pub fn iso_control(cp: u32) -> bool {
    cp <= 0x1F || (0x7F..=0x9F).contains(&cp)
}

/// `Character.getType(cp) == Character.FORMAT` (general category Cf, Unicode 13 as in JDK 17).
pub fn format_char(cp: u32) -> bool {
    matches!(
        cp,
        0x00AD
            | 0x0600..=0x0605
            | 0x061C
            | 0x06DD
            | 0x070F
            | 0x08E2
            | 0x180E
            | 0x200B..=0x200F
            | 0x202A..=0x202E
            | 0x2060..=0x2064
            | 0x2066..=0x206F
            | 0xFEFF
            | 0xFFF9..=0xFFFB
            | 0x110BD
            | 0x110CD
            | 0x13430..=0x13438
            | 0x1BCA0..=0x1BCA3
            | 0x1D173..=0x1D17A
            | 0xE0001
            | 0xE0020..=0xE007F
    )
}

/// `\s` in java.util.regex without UNICODE_CHARACTER_CLASS: `[ \t\n\x0B\f\r]`.
pub fn regex_space(c: u16) -> bool {
    matches!(c, 0x20 | 0x09 | 0x0A | 0x0B | 0x0C | 0x0D)
}

/// `\d` in java.util.regex: ASCII digits only.
pub fn regex_digit(c: u16) -> bool {
    (b'0' as u16..=b'9' as u16).contains(&c)
}

/// Line terminators for `^` in MULTILINE mode and for `.` (java.util.regex, no UNIX_LINES).
pub fn line_terminator(c: u16) -> bool {
    matches!(c, 0x0A | 0x0D | 0x85 | 0x2028 | 0x2029)
}

/// Kotlin `String.toIntOrNull()` for a run of ASCII digits (no sign): None on overflow.
pub fn digits_to_i32(d: &[u16]) -> Option<i32> {
    let mut v: i32 = 0;
    if d.is_empty() {
        return None;
    }
    for &c in d {
        if !regex_digit(c) {
            return None;
        }
        v = v.checked_mul(10)?.checked_add((c - b'0' as u16) as i32)?;
    }
    Some(v)
}

/// Kotlin `String.toLongOrNull()` for a run of ASCII digits (no sign).
pub fn digits_to_i64(d: &[u16]) -> Option<i64> {
    let mut v: i64 = 0;
    if d.is_empty() {
        return None;
    }
    for &c in d {
        if !regex_digit(c) {
            return None;
        }
        v = v.checked_mul(10)?.checked_add((c - b'0' as u16) as i64)?;
    }
    Some(v)
}

/// Kotlin `trim()` on UTF-16 (per UTF-16 unit: whitespace is all BMP, so units suffice).
pub fn kotlin_trim(text: &[u16]) -> &[u16] {
    let mut start = 0;
    let mut end = text.len();
    while start < end && kotlin_whitespace(text[start] as u32) {
        start += 1;
    }
    while end > start && kotlin_whitespace(text[end - 1] as u32) {
        end -= 1;
    }
    &text[start..end]
}

pub fn starts_with_at(text: &[u16], at: usize, lit: &str) -> bool {
    (at..).zip(lit.encode_utf16()).all(|(i, b)| text.get(i) == Some(&b))
}

pub fn u16s(s: &str) -> Vec<u16> {
    s.encode_utf16().collect()
}


/// `String(bytes, Charsets.UTF_8)` on the JVM (JDK 17 decoder): one U+FFFD per malformed sequence as
/// the JDK measures it (a surrogate encoding is one 3-byte malformed sequence; a truncated sequence
/// at the end is one replacement).
pub fn java_utf8(b: &[u8]) -> Vec<u16> {
    const REPL: u16 = 0xFFFD;
    let cont = |x: u8| x & 0xc0 == 0x80;
    let mut out = Vec::with_capacity(b.len());
    let mut sp = 0usize;
    let sl = b.len();
    while sp < sl {
        let b1 = b[sp];
        sp += 1;
        if b1 < 0x80 {
            out.push(u16::from(b1));
        } else if (0xc2..=0xdf).contains(&b1) {
            if sp < sl {
                let b2 = b[sp];
                if !cont(b2) {
                    out.push(REPL);
                } else {
                    out.push((u16::from(b1 & 0x1f) << 6) | u16::from(b2 & 0x3f));
                    sp += 1;
                }
                continue;
            }
            out.push(REPL);
            break;
        } else if (0xe0..=0xef).contains(&b1) {
            let malformed3_2 = |b2: u8| (b1 == 0xe0 && b2 & 0xe0 == 0x80) || !cont(b2);
            if sp + 1 < sl {
                let (b2, b3) = (b[sp], b[sp + 1]);
                if malformed3_2(b2) {
                    out.push(REPL); // length 1
                } else if !cont(b3) {
                    out.push(REPL);
                    sp += 1; // length 2
                } else {
                    let c = (u32::from(b1 & 0x0f) << 12) | (u32::from(b2 & 0x3f) << 6) | u32::from(b3 & 0x3f);
                    out.push(if (0xd800..0xe000).contains(&c) { REPL } else { c as u16 });
                    sp += 2;
                }
                continue;
            }
            if sp < sl && malformed3_2(b[sp]) {
                out.push(REPL);
                continue;
            }
            out.push(REPL);
            break;
        } else if (0xf0..=0xf4).contains(&b1) {
            let malformed4_2 = |b2: u8| (b1 == 0xf0 && !(0x90..=0xbf).contains(&b2)) || (b1 == 0xf4 && b2 & 0xf0 != 0x80) || !cont(b2);
            if sp + 2 < sl {
                let (b2, b3, b4) = (b[sp], b[sp + 1], b[sp + 2]);
                if malformed4_2(b2) {
                    out.push(REPL);
                } else if !cont(b3) {
                    out.push(REPL);
                    sp += 1;
                } else if !cont(b4) {
                    out.push(REPL);
                    sp += 2;
                } else {
                    let uc = (u32::from(b1 & 0x07) << 18) | (u32::from(b2 & 0x3f) << 12) | (u32::from(b3 & 0x3f) << 6) | u32::from(b4 & 0x3f);
                    let ch = char::from_u32(uc).unwrap_or('\u{FFFD}');
                    let mut buf = [0u16; 2];
                    out.extend_from_slice(ch.encode_utf16(&mut buf));
                    sp += 3;
                }
                continue;
            }
            if sp < sl && malformed4_2(b[sp]) {
                out.push(REPL);
                continue;
            }
            if sp + 1 < sl && !cont(b[sp + 1]) {
                out.push(REPL);
                sp += 1;
                continue;
            }
            out.push(REPL);
            break;
        } else {
            out.push(REPL);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn surrogates_pair_or_stand_alone() {
        let pair: Vec<u16> = "a😀".encode_utf16().collect();
        assert_eq!(code_points(&pair).map(|(_, c)| c).collect::<Vec<_>>(), vec![0x61, 0x1F600]);
        let lone = [0xD800u16, 0x61];
        assert_eq!(code_points(&lone).map(|(_, c)| c).collect::<Vec<_>>(), vec![0xD800, 0x61]);
    }

    #[test]
    fn whitespace_matches_kotlin() {
        for cp in [0x20, 0x09, 0x1C, 0x1F, 0xA0, 0x2007, 0x202F, 0x3000, 0x2028] {
            assert!(kotlin_whitespace(cp), "{cp:x}");
        }
        for cp in [0x85, 0x200B, 0x41, 0x180E] {
            assert!(!kotlin_whitespace(cp), "{cp:x}");
        }
    }

    #[test]
    fn number_parsing_overflows_to_none() {
        assert_eq!(digits_to_i32(&u16s("2147483647")), Some(i32::MAX));
        assert_eq!(digits_to_i32(&u16s("2147483648")), None);
        assert_eq!(digits_to_i64(&u16s("9223372036854775808")), None);
        assert_eq!(digits_to_i32(&u16s("")), None);
    }
}
