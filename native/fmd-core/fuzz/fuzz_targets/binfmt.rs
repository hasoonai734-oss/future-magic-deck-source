#![no_main]
use fmd_core::{binfmt, proto, text};
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    let mut copy = data.to_vec();
    if let Ok(n) = binfmt::elf_seccomp_patch(&mut copy) {
        // patching is idempotent: a second pass finds nothing left
        if n > 0 {
            assert_eq!(binfmt::elf_seccomp_patch(&mut copy.clone()), Ok(0));
        }
    } else {
        assert_eq!(copy, data);
    }
    if data.len() >= 64 {
        let _ = binfmt::elf_runpath_from(data);
    }
    let _ = binfmt::pe_version_info_bytes(data);
    let parsed = proto::parse(data);
    let _ = proto::encode(&parsed);
    let _ = text::java_utf8(data);
});
