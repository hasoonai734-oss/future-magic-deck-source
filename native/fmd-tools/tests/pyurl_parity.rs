//! Differential test: fmd_tools::pyurl (urlsplit scheme/hostname, ValueError cases) against CPython.
use fmd_tools::pyurl::{hostname, urlsplit};
use proptest::prelude::*;
use proptest::strategy::ValueTree;
use proptest::test_runner::{Config, TestRunner};
use std::io::Write;
use std::process::{Command, Stdio};

const PARTS: &[&str] = &[
    "https", "http", "HTTPS", "steam", "1x", "a+b.c-d", ":", "//", "/", "?", "#", "@", "[", "]", "::1", "v1.x", "v.", "127.0.0.1",
    "fe80::1%eth0", "Example.COM", "user:pw", ":8080", " ", "\t", "\n", "\u{0}", "é", "\u{2100}", "ｅｘａｍｐｌｅ", "\u{ff0f}",
    "İ", "x", "localhost", "%", "www.epicgames.com", "activate?code=1",
];

fn hex(s: &str) -> String {
    s.bytes().map(|b| format!("{b:02x}")).collect()
}

#[test]
fn pyurl_matches_cpython() {
    let mut runner = TestRunner::new(Config::default());
    let strategy = prop::collection::vec(prop::sample::select(PARTS), 0..9).prop_map(|t| t.concat());
    let urls: Vec<String> = (0..6000).map(|_| strategy.new_tree(&mut runner).unwrap().current()).collect();
    let script = r#"
import sys
from urllib.parse import urlsplit
for line in sys.stdin:
    url = bytes.fromhex(line.strip()).decode()
    try:
        u = urlsplit(url)
        out = 'OK %s://%s' % (u.scheme, u.hostname or '')
    except ValueError as e:
        out = 'ERR ' + str(e)
    print(out.encode().hex())
"#;
    let Ok(mut child) = Command::new("python3").args(["-c", script]).stdin(Stdio::piped()).stdout(Stdio::piped()).spawn() else {
        return;
    };
    let input: String = urls.iter().map(|u| hex(u) + "\n").collect();
    let mut stdin = child.stdin.take().unwrap();
    let w = std::thread::spawn(move || stdin.write_all(input.as_bytes()));
    let out = child.wait_with_output().unwrap();
    w.join().unwrap().unwrap();
    let mut bad = 0;
    for (url, line) in urls.iter().zip(std::str::from_utf8(&out.stdout).unwrap().lines()) {
        let bytes: Vec<u8> = (0..line.len()).step_by(2).map(|i| u8::from_str_radix(&line[i..i + 2], 16).unwrap()).collect();
        let py = String::from_utf8(bytes).unwrap();
        let rs = match urlsplit(url) {
            Ok(u) => format!("OK {}://{}", u.scheme, hostname(&u.netloc).unwrap_or_default()),
            Err(e) => format!("ERR {e}"),
        };
        if py != rs {
            bad += 1;
            if bad < 12 {
                eprintln!("MISMATCH {url:?}\n  py={py:?}\n  rs={rs:?}");
            }
        }
    }
    assert_eq!(bad, 0);
}
