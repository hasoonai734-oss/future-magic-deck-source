#![no_main]
use fmd_tools::pyurl::{hostname, urlsplit};
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let text = String::from_utf8_lossy(data);
    if let Ok(u) = urlsplit(&text) {
        let _ = hostname(&u.netloc);
        assert!(!u.scheme.chars().any(|c| c.is_ascii_uppercase()));
    }
    let _ = fmd_tools::tools::open_url::where_(data);
});
