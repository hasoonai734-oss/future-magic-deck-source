//! `SteamClientPrefetch.parse`: `downloading Steam: .*, (\d+) of (\d+) MB` with the Audit 2 clamping.

use crate::text::{digits_to_i64, line_terminator, regex_digit, starts_with_at};

const HEAD: &str = "downloading Steam: ";

/// `, (\d+) of (\d+) MB` anchored at `p`: the two digit ranges.
fn tail_at(t: &[u16], p: usize) -> Option<((usize, usize), (usize, usize))> {
    if !starts_with_at(t, p, ", ") {
        return None;
    }
    let a = p + 2;
    let mut e = a;
    while e < t.len() && regex_digit(t[e]) {
        e += 1;
    }
    if e == a || !starts_with_at(t, e, " of ") {
        return None;
    }
    let b = e + 4;
    let mut f = b;
    while f < t.len() && regex_digit(t[f]) {
        f += 1;
    }
    if f == b || !starts_with_at(t, f, " MB") {
        return None;
    }
    Some(((a, e), (b, f)))
}

/// Percent done (0..=100) and the total in MB, or None.
pub fn parse(line: &[u16]) -> Option<(i32, i32)> {
    let head: Vec<u16> = HEAD.encode_utf16().collect();
    if line.len() < head.len() {
        return None;
    }
    let mut s = 0;
    while s + head.len() <= line.len() {
        if line[s..s + head.len()] != head[..] {
            s += 1;
            continue;
        }
        // `.*` is greedy and stops at a line terminator: the last tail on this line wins.
        let from = s + head.len();
        let mut stop = from;
        while stop < line.len() && !line_terminator(line[stop]) {
            stop += 1;
        }
        let found = (from..=stop).rev().find_map(|p| tail_at(line, p));
        if let Some(((a, e), (b, f))) = found {
            let total = digits_to_i64(&line[b..f]).filter(|t| (1..=i32::MAX as i64).contains(t))?;
            let done = digits_to_i64(&line[a..e])?.clamp(0, total);
            return Some(((done * 100 / total) as i32, total as i32));
        }
        // Every later start on this line sees a subset of the same tails, so none can match: skip the line.
        // (Keeps this linear where the regex backtracks quadratically.)
        s = stop.max(s + 1);
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::text::u16s;

    #[test]
    fn progress_is_clamped() {
        assert_eq!(parse(&u16s("downloading Steam: x, 100 of 200 MB")), Some((50, 200)));
        assert_eq!(parse(&u16s("downloading Steam: x, 999999999999999 of 200 MB")), Some((100, 200)));
        assert_eq!(parse(&u16s("downloading Steam: x, 1 of 99999999999 MB")), None);
        assert_eq!(parse(&u16s("downloading Steam: x, 1 of 0 MB")), None);
        assert_eq!(parse(&u16s("downloading Steam: , 3 of 4 MB")), Some((75, 4)));
        assert_eq!(parse(&u16s("downloading Steam: a, 1 of 4 MB, 2 of 4 MB")), Some((50, 4)));
        assert_eq!(parse(&u16s("downloading Steam: a\n, 1 of 4 MB")), None);
        assert_eq!(parse(&u16s("downloading Steam: a, 99999999999999999999 of 4 MB")), None);
    }
}
