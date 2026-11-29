//! droiddeck-desktop-games [STEAM_ROOT]: one desktop entry per installed Steam game the client has
//! no entry for, plus "Steam Games" / "SD Games" links in $HOME.
use crate::common::{bpath, join_bytes, makedirs, oserror, oserror_class, read_text_replace, traceback};
use crate::pyunicode::{re_d, re_s};
use regex::Regex;
use std::ffi::OsString;
use std::os::unix::ffi::{OsStrExt, OsStringExt};

const NOT_GAMES: &[&str] = &["228980", "1070560", "1161040", "1391110", "1493710", "1628350", "1826330", "3127680", "4183110", "4185400", "4427310", "4628740"];
const PREFIX: &str = "droiddeck-game-";
const TOOL: &str = "droiddeck-desktop-games";

type PyErr = (String, String);

fn err(e: &std::io::Error, path: &[u8]) -> PyErr {
    (oserror_class(e).to_string(), oserror(e, Some(bpath(path)), None))
}

/// `str(int(digits))` for a string of Python `\d` digits: an exact, unbounded app id.
fn appid_of(digits: &str) -> String {
    let ascii: String = digits.chars().map(|c| char::from_digit(crate::pyunicode::decimal(c).unwrap_or(0), 10).unwrap_or('0')).collect();
    let trimmed = ascii.trim_start_matches('0');
    if trimmed.is_empty() { "0".into() } else { trimmed.into() }
}

struct Ctx {
    home: Vec<u8>,
    steam_root: Vec<u8>,
    libraries: [(Vec<u8>, &'static str); 2],
    apps_dir: Vec<u8>,
    name: Regex,
    state: Regex,
    installdir: Regex,
    manifest: Regex,
    rungame: Regex,
    path: Regex,
}

fn is_file(p: &[u8]) -> bool {
    std::fs::metadata(bpath(p)).is_ok_and(|m| m.is_file())
}
fn is_dir(p: &[u8]) -> bool {
    std::fs::metadata(bpath(p)).is_ok_and(|m| m.is_dir())
}
fn is_link(p: &[u8]) -> bool {
    std::fs::symlink_metadata(bpath(p)).is_ok_and(|m| m.file_type().is_symlink())
}

fn listdir(p: &[u8]) -> Result<Vec<Vec<u8>>, std::io::Error> {
    std::fs::read_dir(bpath(p))?.map(|e| e.map(|e| e.file_name().into_vec())).collect()
}

impl Ctx {
    fn new(argv: &[OsString]) -> Ctx {
        let env = |k: &str| std::env::var_os(k).map(OsString::into_vec);
        let home = env("HOME").unwrap_or_else(|| b"/root".to_vec());
        let x64 = env("DD_STEAM_CLIENT_ARCH").as_deref() == Some(b"x86_64");
        let client_home = if x64 {
            env("DD_X64_HOME").filter(|v| !v.is_empty()).unwrap_or_else(|| join_bytes(&home, b".droiddeck-x64"))
        } else {
            home.clone()
        };
        let steam_root = argv.get(1).map(|a| a.as_bytes().to_vec()).unwrap_or_else(|| join_bytes(&client_home, b".local/share/Steam"));
        let sd: &[u8] = if x64 { b"/mnt/droiddeck-sd/x86-64" } else { b"/mnt/droiddeck-sd" };
        let (s, d) = (re_s(), re_d());
        let re = |p: String| Regex::new(&p).expect("regex");
        Ctx {
            apps_dir: join_bytes(&home, b".local/share/applications"),
            libraries: [(steam_root.clone(), "Steam Games"), (sd.to_vec(), "SD Games")],
            home,
            steam_root,
            name: re(format!(r#"(?m)^{s}*"name"{s}*"([^"]*)""#)),
            state: re(format!(r#"(?m)^{s}*"StateFlags"{s}*"({d}+)""#)),
            installdir: re(format!(r#"(?m)^{s}*"installdir"{s}*"([^"]*)""#)),
            manifest: re(format!(r"^appmanifest_({d}+)\.acf$")),
            rungame: re(format!(r"steam://rungameid/({d}+)")),
            path: re(format!(r#""path"{s}+"((?:[^"\\]|\\.)*)""#)),
        }
    }

    fn games(&self, library: &[u8]) -> Result<Vec<(String, String)>, PyErr> {
        let steamapps = join_bytes(library, b"steamapps");
        let mut out = Vec::new();
        if !is_dir(&steamapps) {
            return Ok(out);
        }
        let mut entries = listdir(&steamapps).map_err(|e| err(&e, &steamapps))?;
        entries.sort();
        for entry in entries {
            let Ok(name) = std::str::from_utf8(&entry) else { continue };
            let Some(m) = self.manifest.captures(name) else { continue };
            let appid = appid_of(&m[1]);
            if NOT_GAMES.contains(&appid.as_str()) {
                continue;
            }
            let Ok(text) = read_text_replace(bpath(&join_bytes(&steamapps, &entry))) else { continue };
            let (Some(gname), Some(state)) = (self.name.captures(&text), self.state.captures(&text)) else { continue };
            let flags = appid_of(&state[1]);
            let low: u32 = flags[flags.len().saturating_sub(3)..].parse().unwrap_or(0);
            if low & 4 == 0 {
                continue;
            }
            if let Some(dir) = self.installdir.captures(&text) {
                let manifest = join_bytes(&join_bytes(&join_bytes(&steamapps, b"common"), dir[1].as_bytes()), b"toolmanifest.vdf");
                if is_file(&manifest) {
                    continue;
                }
            }
            out.push((appid, gname[1].to_string()));
        }
        Ok(out)
    }

    fn icon_for(&self, appid: &str) -> Vec<u8> {
        let cache = join_bytes(&join_bytes(&self.steam_root, b"appcache/librarycache"), appid.as_bytes());
        for candidate in [&b"logo.png"[..], b"library_600x900.jpg", b"header.jpg"] {
            let path = join_bytes(&cache, candidate);
            if is_file(&path) {
                return path;
            }
        }
        b"steam".to_vec()
    }

    fn client_entries(&self) -> Result<std::collections::HashSet<String>, PyErr> {
        let mut found = std::collections::HashSet::new();
        if !is_dir(&self.apps_dir) {
            return Ok(found);
        }
        for entry in listdir(&self.apps_dir).map_err(|e| err(&e, &self.apps_dir))? {
            if entry.starts_with(PREFIX.as_bytes()) || !entry.ends_with(b".desktop") {
                continue;
            }
            let Ok(text) = read_text_replace(bpath(&join_bytes(&self.apps_dir, &entry))) else { continue };
            if let Some(m) = self.rungame.captures(&text) {
                found.insert(appid_of(&m[1]));
            }
        }
        Ok(found)
    }

    fn registered(&self) -> Vec<Vec<u8>> {
        let file = join_bytes(&join_bytes(&self.steam_root, b"steamapps"), b"libraryfolders.vdf");
        match read_text_replace(bpath(&file)) {
            Ok(text) => self.path.captures_iter(&text).map(|m| m[1].replace("\\\\", "\\").into_bytes()).collect(),
            Err(_) => Vec::new(),
        }
    }

    fn write_entries(&self) -> Result<Vec<(String, String)>, PyErr> {
        makedirs(&self.apps_dir).map_err(|e| err(&e, &self.apps_dir))?;
        let mut wanted: Vec<(String, String)> = Vec::new();
        let theirs = self.client_entries()?;
        let mut libraries: Vec<Vec<u8>> = Vec::new();
        for l in self.libraries.iter().map(|(l, _)| l.clone()).chain(self.registered()) {
            if !libraries.contains(&l) {
                libraries.push(l);
            }
        }
        for library in &libraries {
            for (appid, name) in self.games(library)? {
                if !theirs.contains(&appid) && !wanted.iter().any(|(a, _)| *a == appid) {
                    wanted.push((appid, name));
                }
            }
        }
        for entry in listdir(&self.apps_dir).map_err(|e| err(&e, &self.apps_dir))? {
            if entry.starts_with(PREFIX.as_bytes()) && entry.ends_with(b".desktop") && entry.len() >= PREFIX.len() + 8 {
                let middle = &entry[PREFIX.len()..entry.len() - 8];
                let keep = match std::str::from_utf8(middle) {
                    Ok(m) if crate::common::py_isdigit(m) => {
                        if m.chars().any(|c| crate::pyunicode::decimal(c).is_none()) {
                            return Err(("ValueError".into(), format!("invalid literal for int() with base 10: {}", crate::common::py_repr(std::ffi::OsStr::new(m)))));
                        }
                        let id = appid_of(m);
                        wanted.iter().any(|(a, _)| *a == id)
                    }
                    _ => false,
                };
                if !keep {
                    let p = join_bytes(&self.apps_dir, &entry);
                    std::fs::remove_file(bpath(&p)).map_err(|e| err(&e, &p))?;
                }
            }
        }
        for (appid, name) in &wanted {
            let safe = crate::common::py_strip(&name.replace('\n', " ")).to_string();
            let safe = if safe.is_empty() { appid.clone() } else { safe };
            let icon_bytes = self.icon_for(appid);
            let head = format!("[Desktop Entry]\nType=Application\nName={safe}\nComment=Steam game {appid} - opens in Steam under gamescope\nExec=/usr/local/bin/droiddeck-steam-launch desktop {appid}\nIcon=");
            if let Some(msg) = crate::common::py_utf8_encode_error(head.chars().count(), &icon_bytes) {
                // Python built the text first, compared it with the file, then failed in write()
                let path = join_bytes(&self.apps_dir, format!("{PREFIX}{appid}.desktop").as_bytes());
                if let Err(Some(m)) = crate::common::read_text_strict(bpath(&path)) {
                    return Err(("UnicodeDecodeError".into(), m));
                }
                crate::common::write_new(bpath(&path), b"", 0o666, 0).map_err(|e| err(&e, &path))?;
                return Err(("UnicodeEncodeError".into(), msg));
            }
            let icon = String::from_utf8_lossy(&icon_bytes).into_owned();
            let body = format!(
                "[Desktop Entry]\nType=Application\nName={safe}\nComment=Steam game {appid} - opens in Steam under gamescope\nExec=/usr/local/bin/droiddeck-steam-launch desktop {appid}\nIcon={icon}\nTerminal=false\nCategories=Game;\nX-DroidDeck-AppId={appid}\n"
            );
            let path = join_bytes(&self.apps_dir, format!("{PREFIX}{appid}.desktop").as_bytes());
            match crate::common::read_text_strict(bpath(&path)) {
                Ok(current) if current == body => continue,
                Ok(_) | Err(None) => {}
                Err(Some(msg)) => return Err(("UnicodeDecodeError".into(), msg)),
            }
            crate::common::write_new(bpath(&path), body.as_bytes(), 0o666, 0).map_err(|e| err(&e, &path))?;
        }
        Ok(wanted)
    }

    fn link_libraries(&self) -> Result<(), PyErr> {
        for (library, label) in &self.libraries {
            let common = join_bytes(&join_bytes(library, b"steamapps"), b"common");
            let link = join_bytes(&self.home, label.as_bytes());
            if is_dir(&common) {
                if is_link(&link) && std::fs::read_link(bpath(&link)).is_ok_and(|t| t.as_os_str().as_bytes() == common.as_slice()) {
                    continue;
                }
                if is_link(&link) || is_file(&link) {
                    std::fs::remove_file(bpath(&link)).map_err(|e| err(&e, &link))?;
                }
                if std::fs::metadata(bpath(&link)).is_err() {
                    std::os::unix::fs::symlink(bpath(&common), bpath(&link))
                        .map_err(|e| (oserror_class(&e).to_string(), oserror(&e, Some(bpath(&common)), Some(bpath(&link)))))?;
                }
            } else if is_link(&link) {
                std::fs::remove_file(bpath(&link)).map_err(|e| err(&e, &link))?;
            }
        }
        Ok(())
    }
}

fn run(argv: &[OsString]) -> Result<(), PyErr> {
    let ctx = Ctx::new(argv);
    let wanted = ctx.write_entries()?;
    ctx.link_libraries()?;
    let n = wanted.len();
    let theirs = ctx.client_entries()?.len();
    println!("{TOOL}: {n} entr{} of ours, {theirs} the client's", if n == 1 { "y" } else { "ies" });
    Ok(())
}

pub fn main(argv: Vec<OsString>) -> i32 {
    match run(&argv) {
        Ok(()) => 0,
        Err((class, msg)) => traceback(TOOL, &class, &msg),
    }
}
