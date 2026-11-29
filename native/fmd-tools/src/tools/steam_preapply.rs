//! droiddeck-steam-preapply PACKAGE_DIR STEAM_ROOT MANIFEST NAME: extract Steam's cached update
//! packages (VZip/LZMA or plain zip) into the Steam root and write package/NAME.installed the way
//! Steam's own updater does.
use crate::common::{decode_replace, dirname, exit_message, inside, join_bytes, makedirs, oserror, oserror_class, realpath, splitlines, timegm, traceback, bpath};
use crate::pyzip::{PyErr, ZipFile};
use regex::Regex;
use std::ffi::OsString;
use std::os::unix::ffi::{OsStrExt, OsStringExt};
use std::os::unix::fs::PermissionsExt;

const TOOL: &str = "droiddeck-steam-preapply";
const OSVER: &str = "-184";
const MTIME_OFFSET: i64 = 28800;

enum Exit {
    /// `raise SystemExit(message)`
    System(String),
    /// an uncaught exception
    Py(PyErr),
}

impl From<PyErr> for Exit {
    fn from(e: PyErr) -> Self {
        Exit::Py(e)
    }
}

fn os_err(e: std::io::Error, file: &[u8], file2: Option<&[u8]>) -> Exit {
    Exit::Py(PyErr::new(oserror_class(&e), oserror(&e, Some(bpath(file)), file2.map(bpath))))
}

/// The manifest's blocks: `\t"name"` opens one, `\t\t"key" "value"` fills it.
pub fn blocks(manifest: &str) -> Vec<(String, Vec<(String, String)>)> {
    let re = Regex::new(r#"^(\t+)"([^"]+)"[\s\x1c-\x1f]*(?:"([^"]*)")?[\s\x1c-\x1f]*$"#).expect("regex");
    let mut out: Vec<(String, Vec<(String, String)>)> = Vec::new();
    let mut cur: Option<String> = None;
    for line in splitlines(manifest) {
        let Some(m) = re.captures(line) else { continue };
        let tabs = m.get(1).map_or(0, |t| t.as_str().len());
        let name = m.get(2).map_or("", |n| n.as_str()).to_string();
        match m.get(3) {
            None if tabs == 1 => {
                match out.iter_mut().find(|(n, _)| *n == name) {
                    Some(entry) => entry.1.clear(),
                    None => out.push((name.clone(), Vec::new())),
                }
                cur = Some(name);
            }
            Some(value) if tabs == 2 => {
                if let Some(c) = &cur {
                    let attrs = &mut out.iter_mut().find(|(n, _)| n == c).expect("current block").1;
                    match attrs.iter_mut().find(|(k, _)| *k == name) {
                        Some(slot) => slot.1 = value.as_str().to_string(),
                        None => attrs.push((name, value.as_str().to_string())),
                    }
                }
            }
            _ => {}
        }
    }
    out
}

/// Valve's VZip container: "VZa" + 4-byte stamp + LZMA properties + raw LZMA1 + crc + size + "zv".
pub fn unvz(d: &[u8]) -> Result<Vec<u8>, PyErr> {
    if !d.starts_with(b"VZa") || !d.ends_with(b"zv") {
        return Err(PyErr::new("ValueError", "not a VZip"));
    }
    let Some(&props) = d.get(7) else { return Err(PyErr::new("IndexError", "index out of range")) };
    if d.len() < 12 {
        return Err(PyErr::new("struct.error", "unpack requires a buffer of 4 bytes"));
    }
    if d.len() < 10 {
        return Err(PyErr::new("struct.error", "unpack requires a buffer of 8 bytes"));
    }
    let crc = u32::from_le_bytes(d[d.len() - 10..d.len() - 6].try_into().expect("4"));
    let size = u32::from_le_bytes(d[d.len() - 6..d.len() - 2].try_into().expect("4"));
    let (lc, lp, pb) = (props % 9, (props / 9) % 5, props / 45);
    if lc > 4 || lp > 4 || lc + lp > 4 || pb > 4 {
        return Err(PyErr::new("_lzma.LZMAError", "Internal error"));
    }
    let body: &[u8] = if d.len() >= 22 { &d[12..d.len() - 10] } else { &[] };
    let out = if size == 0 || body.is_empty() {
        Vec::new()
    } else {
        let mut stream = Vec::with_capacity(body.len() + 5);
        stream.extend_from_slice(&d[7..12]);
        stream.extend_from_slice(body);
        let mut out = Vec::new();
        let options = lzma_rs::decompress::Options {
            unpacked_size: lzma_rs::decompress::UnpackedSize::UseProvided(Some(size as u64)),
            memlimit: None,
            allow_incomplete: true,
        };
        match lzma_rs::lzma_decompress_with_options(&mut &stream[..], &mut out, &options) {
            Ok(()) => {}
            Err(lzma_rs::error::Error::IoError(_)) => {}
            Err(_) => return Err(PyErr::new("_lzma.LZMAError", "Corrupt input data")),
        }
        out.truncate(size as usize);
        out
    };
    if out.len() != size as usize || crc32fast::hash(&out) != crc {
        return Err(PyErr::new("ValueError", "bad VZip"));
    }
    Ok(out)
}

fn is_file(p: &[u8]) -> bool {
    std::fs::metadata(bpath(p)).is_ok_and(|m| m.is_file())
}

fn run(package_dir: &[u8], steam_root: &[u8], manifest_path: &[u8], name: &[u8]) -> Result<(), Exit> {
    let steam_root = realpath(bpath(steam_root)).into_os_string().into_vec();
    let raw = std::fs::read(bpath(manifest_path)).map_err(|e| os_err(e, manifest_path, None))?;
    let manifest = decode_replace(&raw).replace("\r\n", "\n").replace('\r', "\n");
    // rows: rel -> (size, mtime, crc), insertion ordered
    let mut rows: Vec<(String, (i64, i64, u32))> = Vec::new();
    let put = |rows: &mut Vec<(String, (i64, i64, u32))>, rel: &str, v: (i64, i64, u32)| match rows.iter_mut().find(|(k, _)| k == rel) {
        Some(slot) => slot.1 = v,
        None => rows.push((rel.to_string(), v)),
    };
    for (block, attrs) in blocks(&manifest) {
        let mut found = None;
        for key in ["zipvz", "file"] {
            if let Some((_, f)) = attrs.iter().find(|(k, _)| k == key) {
                if !f.is_empty() && is_file(&join_bytes(package_dir, f.as_bytes())) {
                    found = Some((key, f.clone()));
                    break;
                }
            }
        }
        let Some((key, f)) = found else { return Err(Exit::System(format!("missing package for {block}"))) };
        let path = join_bytes(package_dir, f.as_bytes());
        let data = std::fs::read(bpath(&path)).map_err(|e| os_err(e, &path, None))?;
        let zdata = if key == "zipvz" { unvz(&data)? } else { data };
        let z = ZipFile::new(&zdata)?;
        for info in &z.infolist {
            let rel = info.filename.replace('\\', "/");
            if rel.starts_with('/') || rel.split('/').any(|p| p == "..") {
                return Err(Exit::System(format!("unsafe path in {block}: {rel}")));
            }
            let dest = join_bytes(&steam_root, rel.as_bytes());
            let mut trimmed: &[u8] = &dest;
            while trimmed.last() == Some(&b'/') {
                trimmed = &trimmed[..trimmed.len() - 1];
            }
            let parent_real = realpath(bpath(dirname(trimmed))).into_os_string().into_vec();
            if !inside(&steam_root, &parent_real) {
                return Err(Exit::System(format!("path leaves the Steam root in {block}: {rel}")));
            }
            let mode = (info.external_attr >> 16) & 0xFFFF;
            let (y, mo, d, h, mi, s) = info.date_time;
            let mtime = timegm(y as i64, mo as i64, d as i64, h as i64, mi as i64, s as i64).map_err(|m| PyErr::new("ValueError", m))? + MTIME_OFFSET;
            if rel.ends_with('/') {
                makedirs(&dest).map_err(|e| os_err(e, &dest, None))?;
                put(&mut rows, &rel, (-1, mtime, 0));
                continue;
            }
            let parent = dirname(&dest).to_vec();
            makedirs(&parent).map_err(|e| os_err(e, &parent, None))?;
            if mode & 0o170000 == 0o120000 {
                if std::fs::symlink_metadata(bpath(&dest)).is_ok() {
                    std::fs::remove_file(bpath(&dest)).map_err(|e| os_err(e, &dest, None))?;
                }
                let target = z.read(info)?;
                let target = crate::pyjson::decode_utf8(&target).map_err(|m| PyErr::new("UnicodeDecodeError", m))?.to_string();
                std::os::unix::fs::symlink(&target, bpath(&dest)).map_err(|e| os_err(e, target.as_bytes(), Some(&dest)))?;
                put(&mut rows, &rel, (-2, mtime, info.crc));
                continue;
            }
            let mut tmp = dest.clone();
            tmp.extend_from_slice(b".dd-tmp");
            {
                use std::io::Write;
                let mut out = std::fs::File::create(bpath(&tmp)).map_err(|e| os_err(e, &tmp, None))?;
                let content = z.read(info)?;
                out.write_all(&content).map_err(|e| os_err(e, &tmp, None))?;
            }
            let perm = if mode != 0 { (mode & 0o777) | 0o644 } else { 0o644 };
            std::fs::set_permissions(bpath(&tmp), std::fs::Permissions::from_mode(perm)).map_err(|e| os_err(e, &tmp, None))?;
            std::fs::rename(bpath(&tmp), bpath(&dest)).map_err(|e| os_err(e, &tmp, Some(&dest)))?;
            put(&mut rows, &rel, (info.file_size as i64, mtime, info.crc));
        }
    }
    rows.sort_by_cached_key(|(k, _)| k.to_uppercase());
    let mut body: String = rows.iter().map(|(p, (s, m, c))| format!("{p},{s};{m};{c}\n")).collect();
    body.push_str(&format!("OSVER={OSVER}\nVERSION=3\n"));
    let sha = sha1_smol::Sha1::from(body.as_bytes()).digest().to_string().to_uppercase();
    let pkg = join_bytes(&steam_root, b"package");
    makedirs(&pkg).map_err(|e| os_err(e, &pkg, None))?;
    let mut tmp_name = name.to_vec();
    tmp_name.extend_from_slice(b".installed.dd-tmp");
    let tmp = join_bytes(&pkg, &tmp_name);
    {
        use std::io::Write;
        let mut f = std::fs::File::create(bpath(&tmp)).map_err(|e| os_err(e, &tmp, None))?;
        f.write_all(format!("{body}SHA1={sha}\n").as_bytes()).map_err(|e| os_err(e, &tmp, None))?;
    }
    let mut final_name = name.to_vec();
    final_name.extend_from_slice(b".installed");
    let dst = join_bytes(&pkg, &final_name);
    std::fs::rename(bpath(&tmp), bpath(&dst)).map_err(|e| os_err(e, &tmp, Some(&dst)))
}

pub fn main(argv: Vec<OsString>) -> i32 {
    if argv.len() < 5 {
        let missing = ["package_dir", "steam_root", "manifest_path", "name"][argv.len() - 1..].iter().map(|n| format!("'{n}'")).collect::<Vec<_>>();
        let list = match missing.len() {
            1 => missing[0].clone(),
            2 => format!("{} and {}", missing[0], missing[1]),
            _ => format!("{}, and {}", missing[..missing.len() - 1].join(", "), missing[missing.len() - 1]),
        };
        let s = if missing.len() == 1 { "" } else { "s" };
        return traceback(TOOL, "TypeError", &format!("main() missing {} required positional argument{s}: {list}", missing.len()));
    }
    let a: Vec<&[u8]> = argv.iter().map(|s| s.as_bytes()).collect();
    match run(a[1], a[2], a[3], a[4]) {
        Ok(()) => 0,
        Err(Exit::System(m)) => exit_message(&m),
        Err(Exit::Py(e)) => traceback(TOOL, e.class, &e.message),
    }
}
