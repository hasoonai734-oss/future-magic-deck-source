#![no_main]
use fmd_tools::pyzip::ZipFile;
use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    if let Ok(z) = ZipFile::new(data) {
        for info in z.infolist.iter().take(64) {
            if info.file_size > 1 << 24 {
                continue;
            }
            if let Ok(out) = z.read(info) {
                assert!(out.len() as u64 <= info.file_size);
            }
        }
    }
});
