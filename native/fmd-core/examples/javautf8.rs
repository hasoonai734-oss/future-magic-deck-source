//! Test 22 helper: decode hex lines from stdin with text::java_utf8, print the UTF-16 units as hex.
use std::io::BufRead;
fn main() {
    for line in std::io::stdin().lock().lines() {
        let line = line.expect("line");
        let bytes: Vec<u8> = (0..line.len() / 2).map(|i| u8::from_str_radix(&line[2 * i..2 * i + 2], 16).expect("hex")).collect();
        let out = fmd_core::text::java_utf8(&bytes);
        println!("{}", out.iter().map(|u| format!("{u:04x}")).collect::<String>());
    }
}
