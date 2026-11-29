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
    if let Some(n) = fmd_core::vdf::compat_tool_name(&t) { assert!(!n.is_empty()); }
    for (id, _) in fmd_core::vdf::compat_mappings(&t) { assert!(!id.is_empty()); }
    if let Some(id) = fmd_core::vdf::require_tool_app_id(&t) { assert!(id >= 0); }
});
