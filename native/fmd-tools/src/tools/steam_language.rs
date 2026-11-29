//! droiddeck-steam-language HOME LANGUAGE: set Steam's client language in ~/.steam/registry.vdf
//! and ~/.steam/exportedsettings.json.
use crate::common::{bpath, join_bytes, makedirs, oserror, oserror_class, read_text_replace, read_text_strict, traceback};
use crate::pyjson::{dumps, loads, Dump, Object, Value};
use crate::vdf::{ensure_block, child, serialize, set_value, tokenize};
use std::ffi::OsString;
use std::os::unix::ffi::OsStrExt;

const LANGUAGES: &[&str] = &[
    "english", "german", "french", "italian", "koreana", "spanish", "schinese", "tchinese", "russian", "thai", "japanese",
    "portuguese", "polish", "danish", "dutch", "finnish", "norwegian", "swedish", "hungarian", "czech", "romanian", "turkish",
    "brazilian", "bulgarian", "greek", "arabic", "ukrainian", "latam", "vietnamese", "indonesian", "malay",
];
const KEYS: [&[&str]; 2] = [&["Registry", "HKCU", "Software", "Valve", "Steam"], &["Registry", "HKCU", "Software", "Valve", "Steamsteamglobal"]];

type PyErr = (&'static str, String);

pub fn with_language(text: &str, language: &str) -> String {
    let mut tokens = tokenize(text);
    if child(&tokens, 0, tokens.len(), "Registry").is_none() {
        tokens.clear();
    }
    for path in KEYS {
        let opening = ensure_block(&mut tokens, path);
        set_value(&mut tokens, opening, "language", language);
    }
    serialize(&tokens)
}

/// Write `text` unless the file already holds it; whether it was written.
pub fn write_changed(path: &[u8], text: &str) -> Result<bool, PyErr> {
    if let Ok(current) = read_text_replace(bpath(path)) {
        if current == text {
            return Ok(false);
        }
    }
    let dir = crate::common::dirname(path).to_vec();
    makedirs(&dir).map_err(|e| (oserror_class(&e), oserror(&e, Some(bpath(&dir)), None)))?;
    let mut tmp = path.to_vec();
    tmp.extend_from_slice(b".droiddeck");
    crate::common::write_new(bpath(&tmp), text.as_bytes(), 0o666, 0).map_err(|e| (oserror_class(&e), oserror(&e, Some(bpath(&tmp)), None)))?;
    std::fs::rename(bpath(&tmp), bpath(path)).map_err(|e| (oserror_class(&e), oserror(&e, Some(bpath(&tmp)), Some(bpath(path)))))?;
    Ok(true)
}

fn apply(home: &[u8], language: &str) -> Result<bool, PyErr> {
    let steam = join_bytes(home, b".steam");
    let registry = join_bytes(&steam, b"registry.vdf");
    let text = read_text_replace(bpath(&registry)).unwrap_or_default();
    let mut changed = write_changed(&registry, &with_language(&text, language))?;
    let exported = join_bytes(&steam, b"exportedsettings.json");
    let mut settings = match read_text_strict(bpath(&exported)).ok().and_then(|t| loads(&t).ok()) {
        Some(Value::Object(o)) => o,
        _ => Object::new(),
    };
    if settings.get("language").and_then(Value::as_str) != Some(language) {
        settings.insert("language", Value::Str(language.to_string()));
        write_changed(&exported, &dumps(&Value::Object(settings), &Dump::default()))?;
        changed = true;
    }
    Ok(changed)
}

pub fn main(argv: Vec<OsString>) -> i32 {
    let language = argv.get(2).map(|a| a.to_string_lossy().into_owned()).unwrap_or_default();
    if argv.len() != 3 || !LANGUAGES.contains(&language.as_str()) {
        eprintln!("usage: droiddeck-steam-language <home> <steam language name>");
        return 2;
    }
    match apply(argv[1].as_bytes(), &language) {
        Ok(changed) => {
            println!("== steam: language {language}{}", if changed { "" } else { " (already set)" });
            0
        }
        Err((class, msg)) => traceback("droiddeck-steam-language", class, &msg),
    }
}
