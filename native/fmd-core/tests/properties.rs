//! Property tests: every parser total (no panic) on arbitrary UTF-16, and the security invariants hold.
use fmd_core::{focus, prefetch, vdf};
use proptest::prelude::*;

fn utf16() -> impl Strategy<Value = Vec<u16>> {
    let unit = prop_oneof![
        4 => prop::sample::select(vec![
            b'"' as u16, b'{' as u16, b'}' as u16, b' ' as u16, b'\t' as u16, b'\n' as u16, b'\r' as u16,
            b'.' as u16, b'/' as u16, b'\\' as u16, b'=' as u16, b',' as u16, b'-' as u16, b'0' as u16,
            b'5' as u16, b'9' as u16, 0, 0x0B, 0x0C, 0x85, 0x2028, 0x2029, 0xA0, 0x3000, 0x200B, 0x200E,
            0x200F, 0x200C, 0xFEFF, 0xD800, 0xDC00, 0x0627, 0x0644,
        ]),
        1 => any::<u16>(),
    ];
    let words = prop::sample::select(vec![
        "\"appid\"", "\"installdir\"", "\"name\"", "\"StateFlags\"", "\"SizeOnDisk\"", "\"compat_tools\"",
        "\"CompatToolMapping\"", "\"require_tool_appid\"", "require_tool_appid", "downloading Steam: ", ", ",
        " of ", " MB", "..", "99999999999999999999", "2147483648",
    ])
    .prop_map(|w| w.encode_utf16().collect::<Vec<u16>>());
    prop::collection::vec(prop_oneof![3 => unit.prop_map(|u| vec![u]), 1 => words], 0..80)
        .prop_map(|parts| parts.concat())
}

proptest! {
    #![proptest_config(ProptestConfig { cases: std::env::var("PROPTEST_CASES").ok().and_then(|v| v.parse().ok()).unwrap_or(20_000), ..ProptestConfig::default() })]

    #[test]
    fn manifest_install_dir_is_always_one_plain_name(t in utf16()) {
        let m = vdf::manifest(&t);
        if let Some(d) = m.install_dir {
            prop_assert!(!d.is_empty());
            prop_assert!(!d.contains(&(b'/' as u16)) && !d.contains(&(b'\\' as u16)));
            prop_assert!(d != [b'.' as u16] && d != [b'.' as u16, b'.' as u16]);
        }
        if let Some(id) = m.app_id { prop_assert!(id >= 0); }
        if let Some(s) = m.size_on_disk { prop_assert!(s >= 0); }
        prop_assert!(m.last_played >= 0);
    }

    #[test]
    fn install_dir_guard_refuses_every_separator_and_dot_name(t in utf16()) {
        let ok = vdf::install_dir_ok(&t);
        if t.iter().any(|&c| c == b'/' as u16 || c == b'\\' as u16 || c == 0) { prop_assert!(!ok); }
        if t == [b'.' as u16] || t == [b'.' as u16, b'.' as u16] || t.is_empty() { prop_assert!(!ok); }
    }

    #[test]
    fn other_vdf_parsers_are_total(t in utf16()) {
        if let Some(n) = vdf::compat_tool_name(&t) {
            prop_assert!(!n.is_empty() && !n.contains(&(b'"' as u16)));
        }
        for (id, name) in vdf::compat_mappings(&t) {
            prop_assert!(!id.is_empty() && id.iter().all(|c| (b'0' as u16..=b'9' as u16).contains(c)));
            prop_assert!(!name.contains(&(b'"' as u16)));
        }
        if let Some(id) = vdf::require_tool_app_id(&t) { prop_assert!(id >= 0); }
    }

    #[test]
    fn prefetch_progress_is_bounded(t in utf16()) {
        if let Some((pct, total)) = prefetch::parse(&t) {
            prop_assert!((0..=100).contains(&pct));
            prop_assert!(total > 0);
        }
    }

    #[test]
    fn prefetch_numbers_clamp(done in any::<u64>(), total in any::<u64>()) {
        let line: Vec<u16> = format!("downloading Steam: x, {done} of {total} MB").encode_utf16().collect();
        let got = prefetch::parse(&line);
        if total == 0 || total > i32::MAX as u64 {
            prop_assert_eq!(got, None);
        } else if done > i64::MAX as u64 {
            prop_assert_eq!(got, None);
        } else {
            let d = done.min(total);
            prop_assert_eq!(got, Some(((d * 100 / total) as i32, total as i32)));
        }
    }

    #[test]
    fn focus_text_is_clean_and_bounded(t in utf16()) {
        let c = focus::clean(&t);
        prop_assert!(c.len() <= focus::MAX_CHARS);
        prop_assert!(c.first() != Some(&(b' ' as u16)) && c.last() != Some(&(b' ' as u16)));
        prop_assert!(!c.windows(2).any(|w| w == [b' ' as u16, b' ' as u16]));
        for &u in &c {
            prop_assert!(u >= 0x20 && !(0x7F..=0x9F).contains(&u));
            prop_assert!(!matches!(u, 0x200B | 0x200E | 0x200F | 0xFEFF | 0x202A..=0x202E | 0x2066..=0x2069));
        }
        // idempotent
        prop_assert_eq!(focus::clean(&c), c.clone());
        if focus::is_code(&c) {
            prop_assert!(c.iter().all(|&u| (b'0' as u16..=b'9' as u16).contains(&u) || b"-_.:/ ".contains(&(u as u8)) && u < 0x80));
        }
    }

    #[test]
    fn direction_marks_never_hide_a_code(parts in prop::collection::vec(0u32..1000, 2..8), mark in prop::sample::select(vec![0x200Eu16, 0x200F, 0x200B, 0x2066, 0xFEFF])) {
        let code: String = parts.iter().map(|p| p.to_string()).collect::<Vec<_>>().join("-");
        let mut t: Vec<u16> = vec![mark];
        for u in code.encode_utf16() { t.push(u); t.push(mark); }
        prop_assert!(focus::is_code(&focus::clean(&t)));
    }
}
