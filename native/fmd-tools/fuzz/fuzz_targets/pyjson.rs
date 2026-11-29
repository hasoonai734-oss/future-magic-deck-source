#![no_main]
use fmd_tools::pyjson::{dumps, loads, Dump};
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let Ok(text) = std::str::from_utf8(data) else { return };
    if let Ok(v) = loads(text) {
        // what we write must read back to the same value (NaN aside)
        for opts in [Dump::default(), Dump::indent(3), Dump { ensure_ascii: false, sort_keys: true, ..Dump::default() }] {
            let out = dumps(&v, &opts);
            let back = loads(&out).expect("own output parses");
            assert_eq!(dumps(&back, &opts), out);
        }
    }
});
