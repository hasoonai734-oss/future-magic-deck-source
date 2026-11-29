//! Differential test: fmd_tools::pyjson against CPython's json module on generated documents.
//! Skips (passes) when python3 is not installed.
use fmd_tools::pyjson::{dumps, loads, Dump};
use proptest::prelude::*;
use proptest::strategy::ValueTree;
use proptest::test_runner::{Config, TestRunner};
use std::io::Write;
use std::process::{Command, Stdio};

const TOKENS: &[&str] = &[
    "{", "}", "[", "]", ",", ":", " ", "\n", "\t", "\"a\"", "\"b\"", "\"\\u00e9\"", "\"\\ud83d\\ude00\"", "\"\u{e9}\u{1f600}\"",
    "1", "-0", "0.5", "1e5", "1E400", "-", "01", "NaN", "Infinity", "-Infinity", "true", "false", "null", "\"\\x\"",
    "\"\t\"", "1.", ".5", "\"abc", "\u{feff}", "12345678901234567890123", "-1.25e-7", "3.0", "\"\\\"\\\\\\/\\b\\f\\n\\r\\t\"",
    "\"\u{7f}\u{1}\"", "\"\\u12\"", "0.1", "100000000000000000.0", "1e-5", "nul", "tru", "{\"a\": 1, \"a\": [2, {}]}",
];

fn hex(s: &str) -> String {
    s.bytes().map(|b| format!("{b:02x}")).collect()
}

fn rust_side(doc: &str) -> String {
    match loads(doc) {
        Ok(v) => format!("OK {}\n{}", dumps(&v, &Dump::default()), dumps(&v, &Dump { indent: Some(3), sort_keys: true, ..Dump::default() })),
        Err(e) => format!("ERR {e}"),
    }
}

#[test]
fn pyjson_matches_cpython() {
    let mut runner = TestRunner::new(Config { cases: 1, ..Config::default() });
    let strategy = prop::collection::vec(prop::sample::select(TOKENS), 0..14).prop_map(|t| t.concat());
    let mut docs: Vec<String> = Vec::new();
    for _ in 0..4000 {
        docs.push(strategy.new_tree(&mut runner).unwrap().current());
    }
    // structured, mostly valid documents
    let leaf = prop_oneof![
        Just("null".to_string()),
        any::<bool>().prop_map(|b| b.to_string()),
        any::<i64>().prop_map(|i| i.to_string()),
        any::<f64>().prop_filter("finite", |f| f.is_finite()).prop_map(|f| format!("{f:e}")),
        "\\PC{0,8}".prop_map(|s| {
            let mut out = String::new();
            fmd_tools::pyjson::quote(&s, false, &mut out);
            out
        }),
    ];
    let tree = leaf.prop_recursive(4, 32, 4, |inner| {
        prop_oneof![
            prop::collection::vec(inner.clone(), 0..4).prop_map(|v| format!("[{}]", v.join(","))),
            prop::collection::vec(("[a-c]{1,2}", inner), 0..4)
                .prop_map(|v| format!("{{{}}}", v.iter().map(|(k, x)| format!("\"{k}\": {x}")).collect::<Vec<_>>().join(", "))),
        ]
    });
    for _ in 0..3000 {
        docs.push(tree.new_tree(&mut runner).unwrap().current());
    }
    // random bit patterns: float repr and tie-breaking
    let bits = any::<u64>().prop_map(f64::from_bits).prop_filter("finite", |f| f.is_finite());
    for _ in 0..20000 {
        docs.push(format!("[{:e}]", bits.new_tree(&mut runner).unwrap().current()));
    }
    let script = r#"
import json, sys
for line in sys.stdin:
    doc = bytes.fromhex(line.strip()).decode()
    try:
        v = json.loads(doc)
        out = 'OK ' + json.dumps(v) + '\n' + json.dumps(v, indent=3, sort_keys=True)
    except json.JSONDecodeError as e:
        out = 'ERR ' + str(e)
    print(out.encode().hex(), flush=False)
"#;
    let Ok(mut child) = Command::new("python3").args(["-c", script]).stdin(Stdio::piped()).stdout(Stdio::piped()).spawn() else {
        eprintln!("python3 missing; skipping");
        return;
    };
    let input: String = docs.iter().map(|d| hex(d) + "\n").collect();
    let mut stdin = child.stdin.take().unwrap();
    let writer = std::thread::spawn(move || stdin.write_all(input.as_bytes()));
    let out = child.wait_with_output().unwrap();
    writer.join().unwrap().unwrap();
    let lines: Vec<&str> = std::str::from_utf8(&out.stdout).unwrap().lines().collect();
    assert_eq!(lines.len(), docs.len());
    let mut bad = 0;
    for (doc, line) in docs.iter().zip(lines) {
        let bytes: Vec<u8> = (0..line.len()).step_by(2).map(|i| u8::from_str_radix(&line[i..i + 2], 16).unwrap()).collect();
        let py = String::from_utf8(bytes).unwrap();
        let rs = rust_side(doc);
        if py != rs {
            bad += 1;
            if bad < 15 {
                eprintln!("MISMATCH doc={doc:?}\n  py={py:?}\n  rs={rs:?}");
            }
        }
    }
    let distinct: std::collections::HashSet<&String> = docs.iter().collect();
    let ok = docs.iter().filter(|d| loads(d).is_ok()).count();
    eprintln!("{} docs, {} distinct, {} valid", docs.len(), distinct.len(), ok);
    assert!(distinct.len() > 20000 && ok > 20000 && docs.len() - ok > 1500);
    assert_eq!(bad, 0, "{bad} mismatches out of {}", docs.len());
}
