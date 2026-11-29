#![no_main]
use fmd_tools::tools::steam_preapply::{blocks, unvz};
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    // claimed sizes beyond 16 MiB are skipped to keep the fuzzer within memory
    if data.len() >= 10 {
        let size = u32::from_le_bytes(data[data.len() - 6..data.len() - 2].try_into().unwrap());
        if size <= 1 << 24 {
            if let Ok(out) = unvz(data) {
                assert_eq!(out.len(), size as usize);
            }
        }
    }
    let text = String::from_utf8_lossy(data);
    for (name, attrs) in blocks(&text) {
        assert!(!name.is_empty());
        for (k, _) in attrs {
            assert!(!k.is_empty());
        }
    }
});
