//! droiddeck-open-url (xdg-open for Steam/Wine): web addresses go to the launcher's browser
//! through $DD_LAUNCH_DIR/stores/req; anything else goes to the next xdg-open on PATH.
use crate::common::{abspath, bpath, exec, join_bytes, mkdir_parents, oserror, oserror_class, pathlib, py_strip, realpath, self_path, traceback, write_new};
use crate::pyjson::{decode_utf8, quote_os};
use std::ffi::{OsStr, OsString};
use std::io::Write;
use std::os::unix::ffi::{OsStrExt, OsStringExt};

const TOOL: &str = "droiddeck-open-url";
const LAUNCH_DIR_FILE: &str = "/tmp/droiddeck-browser/launch-dir";

type PyErr = (&'static str, String);

fn os(e: std::io::Error, p: &[u8], p2: Option<&[u8]>) -> PyErr {
    (oserror_class(&e), oserror(&e, Some(bpath(p)), p2.map(bpath)))
}

fn hand_over(url: &[u8], launch_dir: &[u8]) -> Result<(), PyErr> {
    let req = pathlib(OsStr::from_bytes(&join_bytes(&join_bytes(launch_dir, b"stores"), b"req"))).into_os_string().into_vec();
    mkdir_parents(bpath(&req), 0o777).map_err(|e| os(e, &req, None))?;
    let ms = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0);
    let rid = format!("url-{}-{}", std::process::id(), ms);
    let tmp = join_bytes(&req, format!("{rid}.json.tmp").as_bytes());
    let mut body = String::from("{\"op\": \"open-url\", \"url\": ");
    quote_os(url, &mut body);
    body.push('}');
    write_new(bpath(&tmp), body.as_bytes(), 0o666, 0).map_err(|e| os(e, &tmp, None))?;
    let dst = join_bytes(&req, format!("{rid}.json").as_bytes());
    std::fs::rename(bpath(&tmp), bpath(&dst)).map_err(|e| os(e, &tmp, Some(&dst)))
}

/// "scheme://host" for the log, or "?" when the address does not parse.
pub fn where_(url: &[u8]) -> String {
    let text = String::from_utf8_lossy(url);
    match crate::pyurl::urlsplit(&text) {
        Ok(u) => format!("{}://{}", u.scheme, crate::pyurl::hostname(&u.netloc).unwrap_or_default()),
        Err(_) => "?".into(),
    }
}

fn run(args: &[OsString]) -> Result<i32, PyErr> {
    let mut url: &[u8] = args.first().map_or(b"", |a| a.as_bytes());
    if let Some(rest) = url.strip_prefix(b"steam://openurl/") {
        url = rest;
    }
    let mut launch_dir = std::env::var_os("DD_LAUNCH_DIR").unwrap_or_default().into_vec();
    if launch_dir.is_empty() {
        launch_dir = match std::fs::read(LAUNCH_DIR_FILE) {
            Ok(raw) => {
                let text = decode_utf8(&raw).map_err(|m| ("UnicodeDecodeError", m))?;
                let text = text.replace("\r\n", "\n").replace('\r', "\n");
                py_strip(&text).as_bytes().to_vec()
            }
            Err(_) => Vec::new(),
        };
    }
    let _ = writeln!(std::io::stderr(), "droiddeck xdg-open: {}", where_(url));
    if (url.starts_with(b"https://") || url.starts_with(b"http://")) && !launch_dir.is_empty() {
        hand_over(url, &launch_dir)?;
        return Ok(0);
    }
    let me = realpath(bpath(&self_path())).into_os_string().into_vec();
    let here = crate::common::dirname(&me).to_vec();
    let path = std::env::var_os("PATH").unwrap_or_default().into_vec();
    for d in path.split(|c| *c == b':') {
        let candidate = join_bytes(d, b"xdg-open");
        let Ok(c) = std::ffi::CString::new(candidate.clone()) else { continue };
        // SAFETY: valid C string.
        let executable = unsafe { libc::access(c.as_ptr(), libc::X_OK) } == 0;
        if executable && realpath(bpath(&candidate)).into_os_string().into_vec() != me && abspath(d) != here {
            let mut argv = vec![OsString::from_vec(candidate.clone())];
            argv.extend_from_slice(args);
            let (class, msg) = exec(&candidate, &argv, None);
            return Err((class, msg));
        }
    }
    Ok(1)
}

pub fn main(argv: Vec<OsString>) -> i32 {
    match run(&argv[1..]) {
        Ok(code) => code,
        Err((class, msg)) => traceback(TOOL, class, &msg),
    }
}
