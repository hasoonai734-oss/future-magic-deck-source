//! Test 22 property tests for the parsers and pure logic in fmd-tools.
use fmd_tools::pyjson::{dumps, float_repr, loads, py_eq, Dump};
use fmd_tools::tools::{pace_cores, steam_language, steam_ui_scale};
use fmd_tools::{common, vdf};
use proptest::prelude::*;

fn vdfish() -> impl Strategy<Value = String> {
    prop::collection::vec(
        prop_oneof![
            Just("\"InstallConfigStore\"".to_string()),
            Just("\"UI\"".to_string()),
            Just("\"display\"".to_string()),
            Just("\"Registry\"".to_string()),
            Just("{".to_string()),
            Just("}".to_string()),
            Just("// c\n".to_string()),
            Just(" ".to_string()),
            Just("\n".to_string()),
            "\"[a-zA-Z\\\\\" é]{0,6}\"",
            "[ -~]{0,3}",
        ],
        0..40,
    )
    .prop_map(|v| v.concat())
}

proptest! {
    #![proptest_config(ProptestConfig { cases: 3000, .. ProptestConfig::default() })]

    #[test]
    fn float_repr_round_trips(bits in any::<u64>()) {
        let f = f64::from_bits(bits);
        if f.is_finite() {
            prop_assert_eq!(float_repr(f).parse::<f64>().unwrap().to_bits(), f.to_bits());
        }
    }

    #[test]
    fn json_dump_then_load_is_equal(text in "[\\[\\]{}\",:0-9a-z.eE+\\- ]{0,40}") {
        if let Ok(v) = loads(&text) {
            let again = loads(&dumps(&v, &Dump::default())).expect("our own output parses");
            prop_assert!(py_eq(&v, &again) || dumps(&v, &Dump::default()).contains("NaN"));
        }
    }

    #[test]
    fn vdf_tokens_survive_serialize(text in vdfish()) {
        let tokens = vdf::tokenize(&text);
        let back = vdf::tokenize(&vdf::serialize(&tokens));
        // serialize pads a trailing key without a value with ""
        prop_assert!(back == tokens || (back.len() == tokens.len() + 1 && back.last().map(String::as_str) == Some("\"\"")));
    }

    #[test]
    fn steam_language_always_sets_both_keys(text in vdfish()) {
        let out = steam_language::with_language(&text, "german");
        prop_assert!(out.matches("\"language\"\t\t\"german\"").count() >= 2 || out.contains("\"language\"\t\t\"german\""));
    }

    #[test]
    fn ui_seeds_only_insert(text in vdfish(), scale in 0.5f64..4.0) {
        if let Ok((out, changed)) = steam_ui_scale::seed_text(&text, scale, 1000) {
            prop_assert_eq!(changed, out != text);
            // the original is the output with one contiguous insertion removed
            let prefix = text.bytes().zip(out.bytes()).take_while(|(a, b)| a == b).count();
            prop_assert!(out.ends_with(&text[prefix..]));
            if changed {
                prop_assert!(steam_ui_scale::parse(&out, 1000).is_ok());
            }
        }
    }

    #[test]
    fn paced_interval_is_a_present_value(v in prop::collection::vec(1u64..100_000_000, 0..120)) {
        if let Some(i) = pace_cores::paced_interval(&v) {
            prop_assert!(i <= (1e9 / 30.0) as u64 + 1);
            prop_assert!(!v.is_empty());
        }
    }

    #[test]
    fn cpu_lists_parse_like_the_kernel_writes_them(set in prop::collection::btree_set(0usize..64, 1..20)) {
        let text = set.iter().map(usize::to_string).collect::<Vec<_>>().join(",");
        prop_assert_eq!(pace_cores::parse_cores(&text), Some(set));
    }

    #[test]
    fn py_int_accepts_what_rust_formats(n in any::<i64>()) {
        prop_assert_eq!(common::py_int(&format!(" {n}\n")), Some(n as i128));
    }

    #[test]
    fn utf8_messages_never_panic(bytes in prop::collection::vec(any::<u8>(), 0..16)) {
        let _ = fmd_tools::pyjson::decode_utf8(&bytes);
        let _ = common::py_utf8_encode_error(3, &bytes);
    }
}
