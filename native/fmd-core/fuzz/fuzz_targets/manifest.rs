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
    let m = fmd_core::vdf::manifest(&t);
    if let Some(d) = &m.install_dir {
        assert!(!d.is_empty() && !d.contains(&(b'/' as u16)) && !d.contains(&(b'\\' as u16)));
        assert!(d.as_slice() != [b'.' as u16] && d.as_slice() != [b'.' as u16, b'.' as u16]);
    }
    let ok = fmd_core::vdf::install_dir_ok(&t);
    if t.iter().any(|&c| c == b'/' as u16 || c == b'\\' as u16 || c == 0) { assert!(!ok); }
});
