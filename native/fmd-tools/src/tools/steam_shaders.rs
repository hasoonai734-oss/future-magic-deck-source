//! droiddeck-steam-shaders 0|1 STEAM_ROOT...: Steam's shader pre-caching switch in config.vdf.
use super::steam_ui_scale::{atomic_write, config_path, parse, read_config, seed_value, token_re, Error, Res, Value};
use crate::common::{oserror, pathlib, pathlib_stat, py_str, traceback};
use std::ffi::{OsStr, OsString};
use std::io::Write;
use std::os::unix::ffi::OsStrExt;

const PATH: [&str; 5] = ["Software", "Valve", "Steam", "ShaderCacheManager", "DisableShaderCache"];
const TOOL: &str = "droiddeck-steam-shaders";
const DEPTH: usize = 993; // RecursionError depth of the Python original on this call path

pub fn set_text(text: &str, enabled: bool) -> Res<(String, bool)> {
    let value = if enabled { "0" } else { "1" };
    let (updated, changed) = seed_value(text, &PATH, value, DEPTH)?;
    if changed {
        return Ok((updated, true));
    }
    let root = parse(text, DEPTH)?;
    let mut block = match root.get("InstallConfigStore")? {
        Some(Value::Block(b)) => b.clone(),
        _ => unreachable!("seed_value checked it"),
    };
    for section in &PATH[..PATH.len() - 1] {
        block = match block.get(section)? {
            Some(Value::Block(b)) => b.clone(),
            _ => unreachable!("seed_value walked it"),
        };
    }
    let current = block.get(PATH[PATH.len() - 1])?;
    let current = match current {
        Some(Value::Block(_)) => return Err(Error("invalid DisableShaderCache setting".into())),
        Some(Value::Str(s)) => s.clone(),
        None => unreachable!("seed_value found it"),
    };
    if current == value {
        return Ok((text.to_string(), false));
    }
    let at = block.offset(PATH[PATH.len() - 1]);
    let end = at + token_re().find(&text[at..]).map_or(0, |m| m.end());
    Ok((format!("{}\"{value}\"{}", &text[..at], &text[end..]), true))
}

fn apply(root: &OsStr, enabled: bool) -> Res<bool> {
    let config = config_path(root);
    let text = read_config(&config)?;
    let (updated, changed) = set_text(&text, enabled)?;
    if changed {
        atomic_write(&config, &updated)?;
    }
    Ok(changed)
}

pub fn main(argv: Vec<OsString>) -> i32 {
    if argv.len() < 3 || !(argv[1] == "0" || argv[1] == "1") {
        eprintln!("usage: droiddeck-steam-shaders <0|1> <steam root>...");
        return 2;
    }
    let enabled = argv[1] == "1";
    let mut status = 0;
    for root in &argv[2..] {
        let path = pathlib(root);
        match pathlib_stat(&path) {
            Ok(Some(m)) if m.is_dir() => {}
            Ok(_) => continue,
            Err(e) => return traceback(TOOL, crate::common::oserror_class(&e), &oserror(&e, Some(&path), None)),
        }
        match apply(root, enabled) {
            Ok(true) => {
                let mut out = std::io::stdout().lock();
                let _ = out.write_all(format!("== steam: shader pre-caching {} in ", if enabled { "on" } else { "off" }).as_bytes());
                let _ = out.write_all(root.as_bytes());
                let _ = out.write_all(b"\n");
            }
            Ok(false) => {}
            Err(Error(m)) => {
                eprintln!("== steam: left shader pre-caching unchanged in {}: {}", py_str(root), py_str(OsStr::new(&m)));
                status = 1;
            }
        }
    }
    status
}
