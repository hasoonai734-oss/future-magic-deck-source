#![no_main]
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let text = String::from_utf8_lossy(data);
    let tokens = fmd_tools::vdf::tokenize(&text);
    let out = fmd_tools::tools::steam_language::with_language(&text, "english");
    // (not a fixed point on malformed input: neither is the Python original, see t22/bugs.md)
    assert!(out.contains("\"language\"\t\t\"english\""));
    let _ = fmd_tools::vdf::serialize(&tokens);
});
