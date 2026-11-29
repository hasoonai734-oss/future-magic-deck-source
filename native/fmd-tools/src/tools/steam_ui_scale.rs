//! droiddeck-steam-ui-scale STEAM_ROOT WIDTH HEIGHT: one-time seeds of Steam's config.vdf (handheld
//! UI scale, native resolution, no screensaver over a game, bouncing-logo screensaver). The edits
//! insert text and keep every other byte of the file.
use crate::common::{mkstemp, oserror, pathlib, pathlib_mkdir, pathlib_stat, py_int_checked, py_str, py_strip, traceback};
use regex::Regex;
use std::ffi::{OsStr, OsString};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

pub const DISPLAY: &str = "External: gamescope|||Windowed";
const NATIVE_RESOLUTION: &str = "EnableSteamNativeExternalResolution";
const TOOL: &str = "droiddeck-steam-ui-scale";

/// The Python helper's caught errors (OSError, ValueError, RecursionError): `str(error)`.
#[derive(Debug)]
pub struct Error(pub String);
pub type Res<T> = Result<T, Error>;
fn value_error<T>(msg: &str) -> Res<T> {
    Err(Error(msg.to_string()))
}
pub fn os_error(e: &std::io::Error, path: &Path, path2: Option<&Path>) -> Error {
    Error(oserror(e, Some(path), path2))
}

pub fn token_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(&format!(r#"{}+|//[^\n]*|"(?:\\.|[^"\\])*"|[{{}}]"#, crate::pyunicode::re_s())).expect("regex"))
}

#[derive(Debug, Clone)]
pub enum Value {
    Str(String),
    Block(Block),
}

#[derive(Debug, Clone)]
pub struct Block {
    pub pairs: Vec<(String, Value)>,
    /// byte offset of the closing brace (the end of the text for the root)
    pub end: usize,
    pub offsets: Vec<usize>,
}

impl Block {
    pub fn get(&self, name: &str) -> Res<Option<&Value>> {
        let want = name.to_lowercase();
        let mut matches = self.pairs.iter().filter(|(k, _)| k.to_lowercase() == want).map(|(_, v)| v);
        let first = matches.next();
        if matches.next().is_some() {
            return value_error("duplicate UI setting");
        }
        Ok(first)
    }
    pub fn get_block(&self, name: &str) -> Res<Option<&Block>> {
        Ok(match self.get(name)? {
            Some(Value::Block(b)) => Some(b),
            _ => None,
        })
    }
    pub fn offset(&self, name: &str) -> usize {
        let want = name.to_lowercase();
        self.pairs.iter().zip(&self.offsets).find(|((k, _), _)| k.to_lowercase() == want).map(|(_, at)| *at).expect("offset of a present key")
    }
}

static WARM: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// `parse(text)`; `depth_limit` is the deepest block nesting (the root is 1) the Python original
/// reached before RecursionError at this call site. CPython 3.13 allows one level more until the
/// first nested block() call has returned in the process (an interpreter warm-up effect measured on
/// the original; see t22/bugs.md R7).
pub fn parse(text: &str, depth_limit: usize) -> Res<Block> {
    let mut tokens: Vec<(&str, usize)> = Vec::new();
    let mut position = 0;
    for m in token_re().find_iter(text) {
        if m.start() != position {
            return value_error("invalid config.vdf");
        }
        position = m.end();
        let t = m.as_str();
        if !t.chars().all(crate::pyunicode::isspace) && !t.starts_with("//") {
            tokens.push((t, m.start()));
        }
    }
    if position != text.len() {
        return value_error("invalid config.vdf");
    }
    fn block(text: &str, tokens: &[(&str, usize)], mut index: usize, nested: bool, depth: usize, limit: usize) -> Res<(Block, usize)> {
        if depth > limit + usize::from(!WARM.load(std::sync::atomic::Ordering::Relaxed)) {
            return value_error("maximum recursion depth exceeded");
        }
        let (mut pairs, mut offsets) = (Vec::new(), Vec::new());
        while index < tokens.len() {
            let (token, offset) = tokens[index];
            if token == "}" {
                if !nested {
                    return value_error("unexpected closing brace");
                }
                return Ok((Block { pairs, end: offset, offsets }, index + 1));
            }
            if !token.starts_with('"') || index + 1 == tokens.len() {
                return value_error("missing config value");
            }
            let key = token[1..token.len() - 1].to_string();
            let (value, at) = tokens[index + 1];
            index += 2;
            let value = if value == "{" {
                let (b, next) = block(text, tokens, index, true, depth + 1, limit)?;
                WARM.store(true, std::sync::atomic::Ordering::Relaxed);
                index = next;
                Value::Block(b)
            } else if value.starts_with('"') {
                Value::Str(value[1..value.len() - 1].to_string())
            } else {
                return value_error("invalid config value");
            };
            pairs.push((key, value));
            offsets.push(at);
        }
        if nested {
            return value_error("unclosed config block");
        }
        Ok((Block { pairs, end: text.len(), offsets }, index))
    }
    Ok(block(text, &tokens, 0, false, 1, depth_limit)?.0)
}

pub fn initial_scale(width: i128, height: i128) -> Res<f64> {
    if !(320..=16384).contains(&width) || !(320..=16384).contains(&height) {
        return value_error("invalid session size");
    }
    Ok(1.3281567096710205 * ((width * height) as f64 / (1280.0 * 720.0)).sqrt())
}

fn install_config(text: &str, limit: usize) -> Res<Block> {
    match parse(text, limit)?.get("InstallConfigStore")? {
        Some(Value::Block(b)) => Ok(b.clone()),
        _ => value_error("missing InstallConfigStore"),
    }
}

pub fn seed_text(text: &str, scale: f64, limit: usize) -> Res<(String, bool)> {
    seed_text_inner(text, scale, limit)
}

fn seed_text_inner(text: &str, scale: f64, limit: usize) -> Res<(String, bool)> {
    let root = install_config(text, limit)?;
    let ui = root.get("UI")?;
    let display = match ui {
        Some(Value::Block(b)) => b.get("display")?,
        _ => None,
    };
    if matches!(ui, Some(Value::Str(_))) {
        return value_error("invalid UI settings");
    }
    if matches!(display, Some(Value::Str(_))) {
        return value_error("invalid display settings");
    }
    if let Some(Value::Block(d)) = display {
        for (name, value) in &d.pairs {
            if name.to_lowercase() != "current" {
                if let Value::Block(b) = value {
                    if b.get("ScaleFactor")?.is_some() {
                        return Ok((text.to_string(), false));
                    }
                }
            }
        }
    }
    let mut entry = format!("\"{DISPLAY}\"\n{{\n\"ScaleFactor\" \"{scale:.9}\"\n}}\n");
    let (at, indent) = if let Some(Value::Block(d)) = display {
        (d.end, 3)
    } else if let Some(Value::Block(u)) = ui {
        entry = format!("\"display\"\n{{\n{entry}}}\n");
        (u.end, 2)
    } else {
        entry = format!("\"UI\"\n{{\n\"display\"\n{{\n{entry}}}\n}}\n");
        (root.end, 1)
    };
    let lines: Vec<String> = entry.lines().map(|l| format!("{}{l}", "\t".repeat(indent))).collect();
    let insertion = format!("\n{}\n", lines.join("\n"));
    Ok((format!("{}{insertion}{}", &text[..at], &text[at..]), true))
}

pub fn seed_value(text: &str, path: &[&str], value: &str, limit: usize) -> Res<(String, bool)> {
    seed_value_inner(text, path, value, limit)
}

fn seed_value_inner(text: &str, path: &[&str], value: &str, limit: usize) -> Res<(String, bool)> {
    let root = install_config(text, limit)?;
    let (sections, name) = path.split_at(path.len() - 1);
    let name = name[0];
    let mut sections: Vec<&str> = sections.to_vec();
    let mut block = root;
    let mut depth = 1;
    while !sections.is_empty() {
        let child = match block.get(sections[0])? {
            None => break,
            Some(Value::Str(_)) => return Err(Error(format!("invalid {} settings", sections[0]))),
            Some(Value::Block(b)) => b.clone(),
        };
        block = child;
        depth += 1;
        sections.remove(0);
    }
    if sections.is_empty() && block.get(name)?.is_some() {
        return Ok((text.to_string(), false));
    }
    let mut lines: Vec<(usize, String)> = vec![(sections.len(), format!("\"{name}\"\t\t\"{value}\""))];
    for (level, section) in sections.iter().enumerate().rev() {
        let mut l = vec![(level, format!("\"{section}\"")), (level, "{".to_string())];
        l.extend(lines);
        l.push((level, "}".to_string()));
        lines = l;
    }
    let insertion: String = lines.iter().map(|(level, line)| format!("{}{line}\n", "\t".repeat(depth + level))).collect();
    let mut at = text[..block.end].rfind('\n').map_or(0, |i| i + 1);
    let mut insertion = insertion;
    if !py_strip(&text[at..block.end]).is_empty() {
        at = block.end;
        insertion = format!("\n{insertion}");
    }
    Ok((format!("{}{insertion}{}", &text[..at], &text[at..]), true))
}

/// The config path for a steam root, as `Path(steam_root) / 'config/config.vdf'`.
pub fn config_path(steam_root: &OsStr) -> PathBuf {
    pathlib(steam_root).join("config/config.vdf")
}

/// `config.read_text() if config.exists() else default`
pub fn read_config(config: &Path) -> Res<String> {
    match pathlib_stat(config).map_err(|e| os_error(&e, config, None))? {
        None => Ok("\"InstallConfigStore\"\n{\n}\n".to_string()),
        Some(_) => {
            let raw = std::fs::read(config).map_err(|e| os_error(&e, config, None))?;
            let text = crate::pyjson::decode_utf8(&raw).map_err(Error)?;
            Ok(text.replace("\r\n", "\n").replace('\r', "\n"))
        }
    }
}

pub fn atomic_write(path: &Path, text: &str) -> Res<()> {
    let parent = match path.parent() {
        Some(p) if !p.as_os_str().is_empty() => p.to_path_buf(),
        _ => PathBuf::from("."),
    };
    pathlib_mkdir(&parent).map_err(|(e, p)| os_error(&e, &p, None))?;
    let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
    let (mut file, temporary) = mkstemp(&parent, &format!(".{name}")).map_err(|(e, p)| os_error(&e, &p, None))?;
    let result = file
        .write_all(text.as_bytes())
        .map_err(|e| os_error(&e, &temporary, None))
        .and_then(|_| {
            drop(file);
            std::fs::rename(&temporary, path).map_err(|e| os_error(&e, &temporary, Some(path)))
        });
    if std::fs::metadata(&temporary).is_ok() {
        let _ = std::fs::remove_file(&temporary);
    }
    result
}

fn seed_once(steam_root: &OsStr, marker_name: &str, seed: &dyn Fn(&str) -> Res<(String, bool)>, message: &str) -> Res<bool> {
    let config = config_path(steam_root);
    let marker = config.with_file_name(marker_name);
    if pathlib_stat(&marker).map_err(|e| os_error(&e, &marker, None))?.is_some() {
        return Ok(false);
    }
    let text = read_config(&config)?;
    let (updated, changed) = seed(&text)?;
    if changed {
        atomic_write(&config, &updated)?;
        println!("{message}");
    }
    atomic_write(&marker, "1\n")?;
    Ok(changed)
}

// RecursionError depths measured on the Python original (CPython 3.13) per call path
const DEPTH_INITIALIZE: usize = 992;
const DEPTH_STEP: usize = 992;

pub fn main(argv: Vec<OsString>) -> i32 {
    let mut status = 0;
    let Some(root) = argv.get(1).cloned() else {
        return traceback(TOOL, "IndexError", "list index out of range");
    };
    let first = (|| -> Result<Res<bool>, i32> {
        let Some(w) = argv.get(2) else { return Err(traceback(TOOL, "IndexError", "list index out of range")) };
        let width = match py_int_checked(w) {
            Ok(v) => v,
            Err(m) => return Ok(Err(Error(m))),
        };
        let Some(h) = argv.get(3) else { return Err(traceback(TOOL, "IndexError", "list index out of range")) };
        let height = match py_int_checked(h) {
            Ok(v) => v,
            Err(m) => return Ok(Err(Error(m))),
        };
        Ok((|| {
            let scale = initial_scale(width, height)?;
            seed_once(&root, "droiddeck-ui-scale-initialized", &|t| seed_text(t, scale, DEPTH_INITIALIZE), &format!("== steam: initial handheld UI scale {scale:.3}"))
        })())
    })();
    match first {
        Err(code) => return code,
        Ok(Err(Error(m))) => {
            eprintln!("== steam: left UI scale unchanged: {}", py_str(OsStr::new(&m)));
            status = 1;
        }
        Ok(Ok(_)) => {}
    }
    type Step = (&'static str, &'static str, &'static [&'static str], &'static str, &'static str);
    let steps: [Step; 3] = [
        ("native resolution", "droiddeck-native-resolution-initialized", &["Gamescope", NATIVE_RESOLUTION], "1", "== steam: native resolution on the session display"),
        ("screensaver", "droiddeck-screensaver-initialized", &["Customization", "Screensaver", "WhileInGame"], "0", "== steam: no screensaver over a running game"),
        ("screensaver choice", "droiddeck-screensaver-choice-initialized", &["Customization", "Screensaver", "CurrentScreensaver"], "steam-bouncinglogo", "== steam: bouncing logo screensaver"),
    ];
    for (what, marker, path, value, message) in steps {
        if let Err(Error(m)) = seed_once(&root, marker, &|t| seed_value(t, path, value, DEPTH_STEP), message) {
            eprintln!("== steam: left {what} unchanged: {}", py_str(OsStr::new(&m)));
            status = 1;
        }
    }
    status
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matches_the_thor_setting_and_scales() {
        assert!((initial_scale(1280, 720).unwrap() - 1.3281567096710205).abs() < 1e-6);
        assert!((initial_scale(2560, 1440).unwrap() - 2.0 * initial_scale(1280, 720).unwrap()).abs() < 1e-12);
        assert!(initial_scale(0, 720).is_err());
    }

    #[test]
    fn unrelated_bytes_are_kept() {
        let text = "// Keep this comment\n\"InstallConfigStore\" {\n\"Software\" { \"Valve\" { \"Steam\" { \"keep\" \"quoted \\\"text\\\" and { braces }\" } } }\n\"UI\" { // comment inside UI\n\"other\" \"unchanged\"\n}\n}";
        let (updated, changed) = seed_text(text, 1.328, 1000).unwrap();
        assert!(changed);
        let at = install_config(text, 1000).unwrap().get_block("UI").unwrap().unwrap().end;
        assert_eq!(text, format!("{}{}", &updated[..at], &updated[at + updated.len() - text.len()..]));
        assert!(updated.contains("\"ScaleFactor\" \"1.328000000\""));
    }

    #[test]
    fn other_display_choice_is_kept() {
        let text = "\"InstallConfigStore\" { \"UI\" { \"display\" { \"External: other\" { \"ScaleFactor\" \"-1\" } } } }";
        assert_eq!(seed_text(text, 1.328, 1000).unwrap(), (text.to_string(), false));
    }

    #[test]
    fn invalid_configs_are_errors() {
        for t in ["\"InstallConfigStore\" {", "garbage", "\"InstallConfigStore\" { \"UI\" \"bad\" }"] {
            assert!(seed_text(t, 1.0, 1000).is_err(), "{t}");
        }
    }
}
