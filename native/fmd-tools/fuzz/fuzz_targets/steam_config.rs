#![no_main]
use fmd_tools::tools::{steam_shaders, steam_ui_scale};
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let Ok(text) = std::str::from_utf8(data) else { return };
    let _ = steam_ui_scale::parse(text, 1000);
    if let Ok((out, changed)) = steam_ui_scale::seed_text(text, 1.328, 1000) {
        // a seed only inserts text
        assert!(out.len() >= text.len());
        assert_eq!(changed, out != text);
    }
    if let Ok((out, _)) = steam_ui_scale::seed_value(text, &["Customization", "Screensaver", "WhileInGame"], "0", 1000) {
        assert!(out.len() >= text.len());
    }
    let _ = steam_shaders::set_text(text, data.len() % 2 == 0);
});
