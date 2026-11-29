#![no_main]
use libfuzzer_sys::fuzz_target;
fn units(data: &[u8]) -> Vec<u16> {
    // Two bytes per UTF-16 unit, so lone surrogates and every BMP character are reachable; a trailing odd
    // byte is taken as ASCII so plain-text seeds work too.
    let mut v: Vec<u16> = data.chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
    if data.len() % 2 == 1 { v.push(data[data.len() - 1] as u16); }
    if data.first() == Some(&b"A"[0]) { v = data.iter().map(|&b| b as u16).collect(); }
    v
}
fuzz_target!(|data: &[u8]| {
    let t = units(data);
    let c = fmd_core::focus::clean(&t);
    assert!(c.len() <= fmd_core::focus::MAX_CHARS);
    assert!(c.first() != Some(&32) && c.last() != Some(&32));
    assert!(c.iter().all(|&u| u >= 0x20 && !(0x7F..=0x9F).contains(&u)));
    assert_eq!(fmd_core::focus::clean(&c), c);
    let _ = fmd_core::focus::is_code(&t);
});
