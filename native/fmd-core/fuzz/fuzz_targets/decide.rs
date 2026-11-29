#![no_main]
use fmd_core::decide;
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let units: Vec<u16> = data.chunks(2).map(|c| u16::from(c[0]) | (u16::from(*c.get(1).unwrap_or(&0)) << 8) & 0x7F00).collect();
    let parts: Vec<&[u16]> = units.split(|&c| c == 0).collect();
    if parts.len() >= 11 {
        let g = decide::generation(&parts[..11]);
        let r = decide::recommended(&parts[..11]);
        assert_eq!(g.is_some(), r.is_some());
        if let (Some(g), Some(r)) = (g, r) {
            assert!((0..=8).contains(&g));
            assert_eq!(r == 1, g != decide::UNKNOWN);
        }
    }
    if parts.len() >= 2 {
        if let Some(Some(c)) = decide::compare_versions(parts[0], parts[1]) {
            assert_eq!(decide::compare_versions(parts[1], parts[0]), Some(Some(-c)));
        }
        let _ = decide::merge_dxvk(parts[0], parts[1]);
    }
    let _ = decide::is_turnip_key(Some(&units));
    if data.len() >= 8 {
        let x = f64::from_le_bytes(data[..8].try_into().unwrap());
        let _ = decide::format_duration(Some(x));
        let _ = decide::seconds_from_hours(Some(x));
        let _ = decide::to_microamps(x.to_bits() as i64);
        let _ = decide::performance_cores(data[0] as i32 % 10, i32::from(data[1] as i8));
    }
});
