//! Helpers that reproduce Python standard-library behaviour the ported scripts rely on.
#![allow(dead_code)]

use std::ffi::{OsStr, OsString};
use std::os::unix::ffi::{OsStrExt, OsStringExt};
use std::path::{Path, PathBuf};

/// `os.path.realpath(path)` (non-strict): symlinks are resolved where they exist, the rest is
/// normalised lexically, and errors are ignored.
pub fn realpath(path: &Path) -> PathBuf {
    let abs: Vec<u8> = if path.is_absolute() {
        path.as_os_str().as_bytes().to_vec()
    } else {
        let mut cwd = std::env::current_dir().map(|p| p.into_os_string().into_vec()).unwrap_or_else(|_| b"/".to_vec());
        if !path.as_os_str().is_empty() {
            if cwd.last() != Some(&b'/') {
                cwd.push(b'/');
            }
            cwd.extend_from_slice(path.as_os_str().as_bytes());
        }
        cwd
    };
    let mut resolved: Vec<Vec<u8>> = Vec::new();
    let mut pending: Vec<Vec<u8>> = split(&abs).into_iter().rev().collect();
    let mut links = 0;
    while let Some(part) = pending.pop() {
        match part.as_slice() {
            b"" | b"." => continue,
            b".." => {
                resolved.pop();
                continue;
            }
            _ => {}
        }
        resolved.push(part);
        let current = join(&resolved);
        let Ok(meta) = std::fs::symlink_metadata(&current) else { continue };
        if !meta.file_type().is_symlink() {
            continue;
        }
        links += 1;
        if links > 40 {
            // a loop: Python keeps the unresolved remainder; stop resolving
            continue;
        }
        let Ok(target) = std::fs::read_link(&current) else { continue };
        resolved.pop();
        let target = target.into_os_string().into_vec();
        if target.first() == Some(&b'/') {
            resolved.clear();
        }
        for p in split(&target).into_iter().rev() {
            pending.push(p);
        }
    }
    join(&resolved)
}

fn split(bytes: &[u8]) -> Vec<Vec<u8>> {
    bytes.split(|b| *b == b'/').map(|s| s.to_vec()).collect()
}

fn join(parts: &[Vec<u8>]) -> PathBuf {
    let mut out = Vec::new();
    for p in parts {
        out.push(b'/');
        out.extend_from_slice(p);
    }
    if out.is_empty() {
        out.push(b'/');
    }
    PathBuf::from(OsString::from_vec(out))
}

/// `os.path.join(a, b)` for a relative `b`.
pub fn pjoin(a: &Path, b: &str) -> PathBuf {
    let mut s = a.as_os_str().as_bytes().to_vec();
    if !s.is_empty() && s.last() != Some(&b'/') {
        s.push(b'/');
    }
    s.extend_from_slice(b.as_bytes());
    PathBuf::from(OsString::from_vec(s))
}

/// Bytes decoded like Python's `errors="replace"` UTF-8 decoding.
pub fn decode_replace(bytes: &[u8]) -> String {
    String::from_utf8_lossy(bytes).into_owned()
}

pub fn env_or(name: &str, default: &str) -> OsString {
    std::env::var_os(name).unwrap_or_else(|| OsString::from(default))
}

pub fn os(s: &str) -> &OsStr {
    OsStr::new(s)
}

/// `str(path)` as Python prints it: UTF-8 text, with undecodable bytes (surrogateescape) shown
/// as `\udcXX` (stderr's backslashreplace).
pub fn py_str(s: &OsStr) -> String {
    let mut out = String::new();
    for chunk in s.as_bytes().utf8_chunks() {
        out.push_str(chunk.valid());
        for b in chunk.invalid() {
            out.push_str(&format!("\\udc{b:02x}"));
        }
    }
    out
}

fn printable(c: char) -> bool {
    let u = c as u32;
    !(u < 0x20
        || (0x7f..=0xa0).contains(&u)
        || u == 0xad
        || (0x2000..=0x200f).contains(&u)
        || (0x2028..=0x202f).contains(&u)
        || (0x205f..=0x2064).contains(&u)
        || u == 0x1680
        || u == 0x3000
        || u == 0xfeff
        || (0xe000..=0xf8ff).contains(&u)
        || (0xfff9..=0xfffb).contains(&u))
}

/// `repr(str)` for text that may carry surrogateescape bytes (paths).
pub fn py_repr(s: &OsStr) -> String {
    let mut chars: Vec<Result<char, u8>> = Vec::new();
    for chunk in s.as_bytes().utf8_chunks() {
        chars.extend(chunk.valid().chars().map(Ok));
        chars.extend(chunk.invalid().iter().map(|b| Err(*b)));
    }
    let has_single = chars.contains(&Ok('\''));
    let has_double = chars.contains(&Ok('"'));
    let quote = if has_single && !has_double { '"' } else { '\'' };
    let mut out = String::new();
    out.push(quote);
    for c in chars {
        match c {
            Err(b) => out.push_str(&format!("\\udc{b:02x}")),
            Ok(c) if c == quote || c == '\\' => {
                out.push('\\');
                out.push(c);
            }
            Ok('\n') => out.push_str("\\n"),
            Ok('\r') => out.push_str("\\r"),
            Ok('\t') => out.push_str("\\t"),
            Ok(c) if printable(c) => out.push(c),
            Ok(c) if (c as u32) < 0x100 => out.push_str(&format!("\\x{:02x}", c as u32)),
            Ok(c) if (c as u32) < 0x10000 => out.push_str(&format!("\\u{:04x}", c as u32)),
            Ok(c) => out.push_str(&format!("\\U{:08x}", c as u32)),
        }
    }
    out.push(quote);
    out
}

/// glibc's strerror text (the guest's Python links glibc; this binary links musl, whose texts differ).
pub fn strerror(errno: i32) -> String {
    let known = match errno {
        libc::EPERM => "Operation not permitted",
        libc::ENOENT => "No such file or directory",
        libc::ESRCH => "No such process",
        libc::EINTR => "Interrupted system call",
        libc::EIO => "Input/output error",
        libc::ENXIO => "No such device or address",
        libc::E2BIG => "Argument list too long",
        libc::ENOEXEC => "Exec format error",
        libc::EBADF => "Bad file descriptor",
        libc::ECHILD => "No child processes",
        libc::EAGAIN => "Resource temporarily unavailable",
        libc::ENOMEM => "Cannot allocate memory",
        libc::EACCES => "Permission denied",
        libc::EFAULT => "Bad address",
        libc::EBUSY => "Device or resource busy",
        libc::EEXIST => "File exists",
        libc::EXDEV => "Invalid cross-device link",
        libc::ENODEV => "No such device",
        libc::ENOTDIR => "Not a directory",
        libc::EISDIR => "Is a directory",
        libc::EINVAL => "Invalid argument",
        libc::ENFILE => "Too many open files in system",
        libc::EMFILE => "Too many open files",
        libc::ETXTBSY => "Text file busy",
        libc::EFBIG => "File too large",
        libc::ENOSPC => "No space left on device",
        libc::ESPIPE => "Illegal seek",
        libc::EROFS => "Read-only file system",
        libc::EMLINK => "Too many links",
        libc::EPIPE => "Broken pipe",
        libc::ENAMETOOLONG => "File name too long",
        libc::ENOSYS => "Function not implemented",
        libc::ENOTEMPTY => "Directory not empty",
        libc::ELOOP => "Too many levels of symbolic links",
        libc::EOPNOTSUPP => "Operation not supported",
        libc::ETIMEDOUT => "Connection timed out",
        libc::ECONNREFUSED => "Connection refused",
        libc::EDQUOT => "Disk quota exceeded",
        _ => "",
    };
    if !known.is_empty() {
        return known.to_string();
    }
    // SAFETY: strerror returns a pointer to a NUL-terminated static or thread-local message.
    unsafe { std::ffi::CStr::from_ptr(libc::strerror(errno)) }.to_string_lossy().into_owned()
}

/// `str(OSError)`: `[Errno N] text: 'file'` (or `-> 'file2'`), or just the text without an errno.
pub fn oserror(err: &std::io::Error, file: Option<&Path>, file2: Option<&Path>) -> String {
    let Some(code) = err.raw_os_error() else { return err.to_string() };
    let mut s = format!("[Errno {code}] {}", strerror(code));
    if let Some(f) = file {
        s.push_str(": ");
        s.push_str(&py_repr(f.as_os_str()));
        if let Some(f2) = file2 {
            s.push_str(" -> ");
            s.push_str(&py_repr(f2.as_os_str()));
        }
    }
    s
}

/// `sys.exit(message)`: the message on stderr, status 1.
pub fn exit_message(message: &str) -> i32 {
    use std::io::Write;
    let mut err = std::io::stderr().lock();
    let _ = writeln!(err, "{message}");
    1
}

/// Write `data` to a new file like `os.open(path, O_WRONLY|O_CREAT|O_TRUNC|extra, mode)`.
pub fn write_new(path: &Path, data: &[u8], mode: u32, extra_flags: i32) -> std::io::Result<()> {
    use std::io::Write;
    use std::os::unix::fs::OpenOptionsExt;
    let mut f = std::fs::OpenOptions::new().write(true).create(true).truncate(true).mode(mode).custom_flags(extra_flags).open(path)?;
    f.write_all(data)
}

/// `Path.mkdir(parents=True, exist_ok=True, mode=mode)`: parents get 0o777 (umask applies).
pub fn mkdir_parents(path: &Path, mode: u32) -> std::io::Result<()> {
    use std::os::unix::fs::DirBuilderExt;
    match std::fs::DirBuilder::new().mode(mode).create(path) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            match path.parent() {
                Some(parent) if parent != path => mkdir_parents(parent, 0o777)?,
                _ => return Err(e),
            }
            match std::fs::DirBuilder::new().mode(mode).create(path) {
                Ok(()) => Ok(()),
                Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists && path.is_dir() => Ok(()),
                Err(e) => Err(e),
            }
        }
        Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists && path.is_dir() => Ok(()),
        Err(e) => Err(e),
    }
}

/// `pathlib.PurePosixPath(s)` normalisation: repeated slashes and `.` parts dropped; a leading
/// `//` (exactly two) is kept; an empty result is `.`.
pub fn pathlib(s: &OsStr) -> PathBuf {
    let b = s.as_bytes();
    let lead: &[u8] = if b.starts_with(b"//") && !b.starts_with(b"///") {
        b"//"
    } else if b.starts_with(b"/") {
        b"/"
    } else {
        b""
    };
    let parts: Vec<&[u8]> = b.split(|c| *c == b'/').filter(|p| !p.is_empty() && *p != b".").collect();
    let mut out = lead.to_vec();
    out.extend_from_slice(&parts.join(&b'/'));
    if out.is_empty() {
        out.push(b'.');
    }
    PathBuf::from(OsString::from_vec(out))
}

/// `PurePath.with_name(path.name + suffix)`; Err is Python's ValueError text for an empty name.
pub fn with_name_suffix(path: &Path, suffix: &str) -> Result<PathBuf, String> {
    let b = path.as_os_str().as_bytes();
    let name_start = b.iter().rposition(|c| *c == b'/').map_or(0, |i| i + 1);
    let name = &b[name_start..];
    if name.is_empty() || name == b"." {
        return Err(format!("PosixPath({}) has an empty name", py_repr(path.as_os_str())));
    }
    let mut out = b.to_vec();
    out.extend_from_slice(suffix.as_bytes());
    Ok(PathBuf::from(OsString::from_vec(out)))
}

/// Text as Python's text-mode `open()` (UTF-8, universal newlines) reads it.
pub fn read_text(path: &Path) -> Result<String, ReadError> {
    let bytes = std::fs::read(path).map_err(|e| ReadError::Os(oserror(&e, Some(path), None), e.kind()))?;
    let text = crate::pyjson::decode_utf8(&bytes).map_err(ReadError::Decode)?;
    Ok(text.replace("\r\n", "\n").replace('\r', "\n"))
}

#[derive(Debug)]
pub enum ReadError {
    /// `str(OSError)` and its kind (NotFound is FileNotFoundError).
    Os(String, std::io::ErrorKind),
    /// `str(UnicodeDecodeError)` (a ValueError).
    Decode(String),
}

/// An uncaught Python exception: CPython prints a traceback ending in `Class: message` and exits 1.
/// The Rust port prints the same last line (the frames are not reproduced).
pub fn traceback(tool: &str, class: &str, message: &str) -> i32 {
    let last = if message.is_empty() { class.to_string() } else { format!("{class}: {message}") };
    exit_message(&format!("Traceback (most recent call last):\n  File \"/usr/local/bin/{tool}\" (fmd-tools)\n{last}"))
}

/// The Python OSError subclass for an errno.
pub fn oserror_class(err: &std::io::Error) -> &'static str {
    match err.raw_os_error() {
        Some(libc::ENOENT) => "FileNotFoundError",
        Some(libc::EEXIST) => "FileExistsError",
        Some(libc::ENOTDIR) => "NotADirectoryError",
        Some(libc::EISDIR) => "IsADirectoryError",
        Some(libc::EACCES | libc::EPERM) => "PermissionError",
        Some(libc::EINTR) => "InterruptedError",
        Some(libc::ECHILD) => "ChildProcessError",
        Some(libc::EAGAIN) => "BlockingIOError",
        Some(libc::EPIPE) => "BrokenPipeError",
        Some(libc::ETIMEDOUT) => "TimeoutError",
        Some(libc::ECONNREFUSED) => "ConnectionRefusedError",
        Some(libc::ESRCH) => "ProcessLookupError",
        _ => "OSError",
    }
}

/// `os.path.dirname` on bytes.
pub fn dirname(p: &[u8]) -> &[u8] {
    let i = p.iter().rposition(|c| *c == b'/').map_or(0, |i| i + 1);
    let head = &p[..i];
    if !head.is_empty() && head.iter().any(|c| *c != b'/') {
        let mut end = head.len();
        while end > 0 && head[end - 1] == b'/' {
            end -= 1;
        }
        &head[..end]
    } else {
        head
    }
}

/// `os.path.basename` on bytes.
pub fn basename(p: &[u8]) -> &[u8] {
    let i = p.iter().rposition(|c| *c == b'/').map_or(0, |i| i + 1);
    &p[i..]
}

/// `os.path.join(a, b)` on bytes.
pub fn join_bytes(a: &[u8], b: &[u8]) -> Vec<u8> {
    if b.first() == Some(&b'/') {
        return b.to_vec();
    }
    let mut s = a.to_vec();
    if !s.is_empty() && s.last() != Some(&b'/') {
        s.push(b'/');
    }
    s.extend_from_slice(b);
    s
}

pub fn bpath(b: &[u8]) -> &Path {
    Path::new(OsStr::from_bytes(b))
}

/// `os.makedirs(name, mode=0o777, exist_ok=True)`
pub fn makedirs(name: &[u8]) -> std::io::Result<()> {
    let (mut head, mut tail) = (dirname(name), basename(name));
    if tail.is_empty() {
        let h = head;
        head = dirname(h);
        tail = basename(h);
    }
    if !head.is_empty() && !tail.is_empty() && std::fs::metadata(bpath(head)).is_err() {
        match makedirs(head) {
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {}
            Err(e) => return Err(e),
            Ok(()) => {}
        }
        if tail == b"." {
            return Ok(());
        }
    }
    match std::fs::create_dir(bpath(name)) {
        Ok(()) => Ok(()),
        Err(e) => {
            if std::fs::metadata(bpath(name)).is_ok_and(|m| m.is_dir()) {
                Ok(())
            } else {
                Err(e)
            }
        }
    }
}

/// `os.path.commonpath([a, b]) == a` for absolute paths.
pub fn inside(root: &[u8], path: &[u8]) -> bool {
    let parts = |p: &[u8]| -> Vec<Vec<u8>> { p.split(|c| *c == b'/').filter(|s| !s.is_empty() && *s != b".").map(|s| s.to_vec()).collect() };
    let (r, p) = (parts(root), parts(path));
    let common = r.iter().zip(p.iter()).take_while(|(a, b)| a == b).count();
    let mut prefix = b"/".to_vec();
    prefix.extend_from_slice(&r[..common].join(&b'/'));
    prefix == root
}

/// `str.splitlines()`
pub fn splitlines(s: &str) -> Vec<&str> {
    let mut out = Vec::new();
    let mut start = 0;
    let mut it = s.char_indices().peekable();
    while let Some((i, c)) = it.next() {
        if matches!(c, '\n' | '\r' | '\u{b}' | '\u{c}' | '\u{1c}' | '\u{1d}' | '\u{1e}' | '\u{85}' | '\u{2028}' | '\u{2029}') {
            out.push(&s[start..i]);
            let mut end = i + c.len_utf8();
            if c == '\r' {
                if let Some(&(_, '\n')) = it.peek() {
                    it.next();
                    end += 1;
                }
            }
            start = end;
        }
    }
    if start < s.len() {
        out.push(&s[start..]);
    }
    out
}

/// `calendar.timegm((y, mo, d, h, mi, s, ...))`; Err is datetime's ValueError text.
pub fn timegm(y: i64, mo: i64, d: i64, h: i64, mi: i64, s: i64) -> Result<i64, String> {
    if !(1..=12).contains(&mo) {
        return Err("month must be in 1..12".into());
    }
    // days from civil (Howard Hinnant) for the 1st of the month
    let (yy, m) = if mo <= 2 { (y - 1, mo + 9) } else { (y, mo - 3) };
    let era = yy.div_euclid(400);
    let yoe = yy - era * 400;
    let doy = (153 * m + 2) / 5;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    let days = era * 146097 + doe - 719468 + d - 1;
    Ok(days * 86400 + h * 3600 + mi * 60 + s)
}

/// `dict(os.environ)`: environment in order, first occurrence of a name wins.
pub fn environ() -> Vec<(OsString, OsString)> {
    let mut out: Vec<(OsString, OsString)> = Vec::new();
    for (k, v) in std::env::vars_os() {
        if !out.iter().any(|(e, _)| *e == k) {
            out.push((k, v));
        }
    }
    out
}

/// `env[k] = v` on an ordered environment.
pub fn env_set(env: &mut Vec<(OsString, OsString)>, k: &OsStr, v: &OsStr) {
    match env.iter_mut().find(|(e, _)| e == k) {
        Some(slot) => slot.1 = v.to_os_string(),
        None => env.push((k.to_os_string(), v.to_os_string())),
    }
}

fn cstring(b: &[u8]) -> Result<std::ffi::CString, (&'static str, String)> {
    std::ffi::CString::new(b.to_vec()).map_err(|_| ("ValueError", "embedded null byte".to_string()))
}

/// `os.execv` / `os.execve`: only returns on failure, as (Python class, `str(error)`).
pub fn exec(path: &[u8], argv: &[OsString], env: Option<&[(OsString, OsString)]>) -> (&'static str, String) {
    let run = || -> Result<std::io::Error, (&'static str, String)> {
        let p = cstring(path)?;
        let a: Vec<std::ffi::CString> = argv.iter().map(|s| cstring(s.as_bytes())).collect::<Result<_, _>>()?;
        if a.is_empty() {
            return Err(("ValueError", "execv() arg 2 must not be empty".into()));
        }
        let mut ap: Vec<*const libc::c_char> = a.iter().map(|c| c.as_ptr()).collect();
        ap.push(std::ptr::null());
        match env {
            None => {
                // SAFETY: NUL-terminated argument vector of live CStrings.
                unsafe { libc::execv(p.as_ptr(), ap.as_ptr()) };
            }
            Some(env) => {
                let e: Vec<std::ffi::CString> = env
                    .iter()
                    .map(|(k, v)| {
                        let mut s = k.as_bytes().to_vec();
                        s.push(b'=');
                        s.extend_from_slice(v.as_bytes());
                        cstring(&s)
                    })
                    .collect::<Result<_, _>>()?;
                let mut ep: Vec<*const libc::c_char> = e.iter().map(|c| c.as_ptr()).collect();
                ep.push(std::ptr::null());
                // SAFETY: NUL-terminated vectors of live CStrings.
                unsafe { libc::execve(p.as_ptr(), ap.as_ptr(), ep.as_ptr()) };
            }
        }
        Ok(std::io::Error::last_os_error())
    };
    match run() {
        Ok(e) => (oserror_class(&e), oserror(&e, None, None)),
        Err(v) => v,
    }
}

/// `repr(bytes)`
pub fn py_repr_bytes(b: &[u8]) -> String {
    let quote = if b.contains(&b'\'') && !b.contains(&b'"') { '"' } else { '\'' };
    let mut out = format!("b{quote}");
    for &c in b {
        match c {
            b'\\' => out.push_str("\\\\"),
            b'\n' => out.push_str("\\n"),
            b'\r' => out.push_str("\\r"),
            b'\t' => out.push_str("\\t"),
            c if c as char == quote => {
                out.push('\\');
                out.push(c as char);
            }
            0x20..=0x7e => out.push(c as char),
            c => out.push_str(&format!("\\x{c:02x}")),
        }
    }
    out.push(quote);
    out
}

/// `os.execvpe(file, argv, env)` (PATH from `env`, else `/bin:/usr/bin`); only returns on failure.
pub fn execvpe(file: &[u8], argv: &[OsString], env: &[(OsString, OsString)]) -> (&'static str, String) {
    if file.contains(&b'/') {
        // os.execve(path, ...) names the file (as str) in its error
        let (class, msg) = exec(file, argv, Some(env));
        let msg = if msg.starts_with("[Errno") { format!("{msg}: {}", py_repr(OsStr::from_bytes(file))) } else { msg };
        return (class, msg);
    }
    let path = env.iter().find(|(k, _)| k.as_bytes() == b"PATH").map(|(_, v)| v.as_bytes().to_vec()).unwrap_or_else(|| b"/bin:/usr/bin".to_vec());
    let mut saved: Option<(&'static str, String)> = None;
    let mut last: Option<(&'static str, String)> = None;
    for dir in path.split(|c| *c == b':') {
        let full = join_bytes(dir, file);
        let (class, msg) = exec(&full, argv, Some(env));
        let msg = if msg.starts_with("[Errno") { format!("{msg}: {}", py_repr_bytes(&full)) } else { msg };
        if class == "FileNotFoundError" || class == "NotADirectoryError" {
            last = Some((class, msg));
        } else {
            if saved.is_none() {
                saved = Some((class, msg.clone()));
            }
            last = Some((class, msg));
        }
    }
    saved.or(last).unwrap_or(("FileNotFoundError", "[Errno 2] No such file or directory".into()))
}

/// `str.strip()` (Python's whitespace: Unicode White_Space plus \x1c-\x1f).
pub fn py_strip(s: &str) -> &str {
    s.trim_matches(crate::pyunicode::isspace)
}

/// `os.path.normpath` on bytes.
pub fn normpath(p: &[u8]) -> Vec<u8> {
    if p.is_empty() {
        return b".".to_vec();
    }
    let initial = if p.starts_with(b"//") && !p.starts_with(b"///") {
        2
    } else if p.starts_with(b"/") {
        1
    } else {
        0
    };
    let mut comps: Vec<&[u8]> = Vec::new();
    for c in p.split(|x| *x == b'/') {
        if c.is_empty() || c == b"." {
            continue;
        }
        if c != b".." || (initial == 0 && comps.is_empty()) || comps.last() == Some(&&b".."[..]) {
            comps.push(c);
        } else if !comps.is_empty() {
            comps.pop();
        }
    }
    let mut out = vec![b'/'; initial];
    out.extend_from_slice(&comps.join(&b'/'));
    if out.is_empty() {
        out.push(b'.');
    }
    out
}

/// `os.path.abspath`
pub fn abspath(p: &[u8]) -> Vec<u8> {
    if p.first() == Some(&b'/') {
        return normpath(p);
    }
    let cwd = std::env::current_dir().map(|c| c.into_os_string().into_vec()).unwrap_or_default();
    normpath(&join_bytes(&cwd, p))
}

/// The tool's own file as the Python original saw it (`__file__` / `sys.argv[0]`): the shim that
/// started us (FMD_SHIM), else this executable.
pub fn self_path() -> Vec<u8> {
    match std::env::var_os("FMD_SHIM") {
        Some(s) if !s.is_empty() => s.into_vec(),
        _ => std::env::current_exe().map(|p| p.into_os_string().into_vec()).unwrap_or_default(),
    }
}

/// CPython's PEP 538 locale coercion, which every original Python helper performed at start-up and
/// passed on to its children: with no LC_ALL and a C/POSIX (or unset) LC_CTYPE, the environment
/// gains LC_CTYPE=C.UTF-8. PYTHONCOERCECLOCALE=0 turns it off, as it does for CPython.
pub fn coerce_c_locale() {
    let get = |k: &str| std::env::var_os(k).filter(|v| !v.is_empty());
    if get("LC_ALL").is_some() || std::env::var_os("PYTHONCOERCECLOCALE").is_some_and(|v| v == "0") {
        return;
    }
    let effective = get("LC_CTYPE").or_else(|| get("LANG"));
    // glibc falls back to "C" for a locale that is not installed, and CPython then coerces too
    if effective.is_none_or(|v| v == "C" || v == "POSIX" || !glibc_locale_available(&v.to_string_lossy())) {
        std::env::set_var("LC_CTYPE", "C.UTF-8");
    }
}

/// Whether glibc's setlocale would accept `name` (as installed under /usr/lib/locale).
pub fn glibc_locale_available(name: &str) -> bool {
    if name.starts_with("C.") && matches!(name[2..].to_ascii_lowercase().replace('-', "").as_str(), "utf8") {
        return true; // built into glibc >= 2.35
    }
    if name.contains('/') {
        return Path::new(name).is_dir();
    }
    if Path::new("/usr/lib/locale").join(name).is_dir() {
        return true;
    }
    // normalised codeset, as stored in locale-archive: en_US.UTF-8 -> en_US.utf8
    let normal = match name.split_once('.') {
        Some((lang, rest)) => {
            let (codeset, modifier) = match rest.split_once('@') {
                Some((c, m)) => (c, format!("@{m}")),
                None => (rest, String::new()),
            };
            let cs: String = codeset.chars().filter(|c| c.is_ascii_alphanumeric()).map(|c| c.to_ascii_lowercase()).collect();
            format!("{lang}.{cs}{modifier}")
        }
        None => name.to_string(),
    };
    if Path::new("/usr/lib/locale").join(&normal).is_dir() {
        return true;
    }
    let Ok(archive) = std::fs::read("/usr/lib/locale/locale-archive") else { return false };
    let needle: Vec<u8> = [normal.as_bytes(), b"\0"].concat();
    archive.windows(needle.len()).any(|w| w == needle.as_slice())
}

/// `PurePosixPath(a) / b` as text: an absolute `b` replaces `a`; the result is normalised.
pub fn pathlib_join(a: &[u8], b: &[u8]) -> Vec<u8> {
    let joined = if b.first() == Some(&b'/') { b.to_vec() } else { [a, b"/", b].concat() };
    pathlib(OsStr::from_bytes(&joined)).into_os_string().into_vec()
}

/// `int(text)` (base 10, surrounding whitespace and single underscores allowed); None is ValueError.
pub fn py_int(text: &str) -> Option<i128> {
    let t = py_strip(text);
    let (neg, digits) = match t.as_bytes().first() {
        Some(b'-') => (true, &t[1..]),
        Some(b'+') => (false, &t[1..]),
        _ => (false, t),
    };
    if digits.is_empty() || digits.starts_with('_') || digits.ends_with('_') || digits.contains("__") {
        return None;
    }
    let mut v: i128 = 0;
    for c in digits.chars() {
        if c == '_' {
            continue;
        }
        let d = c.to_digit(10).or_else(|| unicode_digit(c))? as i128;
        v = v.saturating_mul(10).saturating_add(d);
    }
    Some(if neg { -v } else { v })
}

/// Decimal digits of other scripts that `int()` accepts (Nd).
fn unicode_digit(c: char) -> Option<u32> {
    crate::pyunicode::decimal(c)
}

/// `str.isdigit()`
pub fn py_isdigit(s: &str) -> bool {
    !s.is_empty() && s.chars().all(crate::pyunicode::isdigit)
}

/// `open(path, encoding="utf-8", errors="replace").read()` (universal newlines).
pub fn read_text_replace(path: &Path) -> std::io::Result<String> {
    let raw = std::fs::read(path)?;
    Ok(decode_replace(&raw).replace("\r\n", "\n").replace('\r', "\n"))
}

/// `open(path, encoding="utf-8").read()` (strict); Err(None) is an OSError, Err(Some) a decode error.
pub fn read_text_strict(path: &Path) -> Result<String, Option<String>> {
    let raw = std::fs::read(path).map_err(|_| None)?;
    let text = crate::pyjson::decode_utf8(&raw).map_err(Some)?;
    Ok(text.replace("\r\n", "\n").replace('\r', "\n"))
}

/// Writing `prefix` + os-decoded `bytes` (surrogateescape) to a UTF-8 text file: Python's
/// UnicodeEncodeError message when `bytes` is not valid UTF-8. `prefix_chars` is the number of
/// characters written before `bytes` in the same `write()` string.
pub fn py_utf8_encode_error(prefix_chars: usize, bytes: &[u8]) -> Option<String> {
    let e = std::str::from_utf8(bytes).err()?;
    let pos = e.valid_up_to();
    let start = prefix_chars + std::str::from_utf8(&bytes[..pos]).map_or(0, |s| s.chars().count());
    let first = bytes[pos];
    // consecutive undecodable bytes (each one surrogate character) form one error range
    let mut run = 0;
    let mut p = pos;
    while let Err(e) = std::str::from_utf8(&bytes[p..]) {
        if e.valid_up_to() != 0 {
            break;
        }
        let n = e.error_len().unwrap_or(bytes.len() - p);
        run += n;
        p += n;
    }
    Some(if run == 1 {
        format!("'utf-8' codec can't encode character '\\udc{first:02x}' in position {start}: surrogates not allowed")
    } else {
        format!("'utf-8' codec can't encode characters in position {start}-{}: surrogates not allowed", start + run - 1)
    })
}

/// `int(text)` with Python's ValueError messages (bad literal, or the 4300-digit limit).
pub fn py_int_checked(text: &OsStr) -> Result<i128, String> {
    let s = text.to_string_lossy();
    let bad = || format!("invalid literal for int() with base 10: {}", py_repr(text));
    if std::str::from_utf8(text.as_bytes()).is_err() {
        return Err(bad());
    }
    let v = py_int(&s).ok_or_else(bad)?;
    let digits = py_strip(&s).chars().filter(|c| crate::pyunicode::decimal(*c).is_some()).count();
    if digits > 4300 {
        return Err(format!("Exceeds the limit (4300 digits) for integer string conversion: value has {digits} digits; use sys.set_int_max_str_digits() to increase the limit"));
    }
    Ok(v)
}

/// pathlib `Path.mkdir(parents=True, exist_ok=True)`; on failure the error and the path it names.
pub fn pathlib_mkdir(path: &Path) -> Result<(), (std::io::Error, PathBuf)> {
    match std::fs::create_dir(path) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            match path.parent().map(|p| if p.as_os_str().is_empty() { Path::new(".") } else { p }) {
                Some(parent) if parent != path => pathlib_mkdir(parent)?,
                _ => return Err((e, path.to_path_buf())),
            }
            match std::fs::create_dir(path) {
                Ok(()) => Ok(()),
                Err(_) if path.is_dir() => Ok(()),
                Err(e) => Err((e, path.to_path_buf())),
            }
        }
        Err(_) if path.is_dir() => Ok(()),
        Err(e) => Err((e, path.to_path_buf())),
    }
}

/// pathlib `exists()` / `is_dir()`: false for ENOENT, ENOTDIR, EBADF, ELOOP; other errors raise.
pub fn pathlib_stat(path: &Path) -> std::io::Result<Option<std::fs::Metadata>> {
    match std::fs::metadata(path) {
        Ok(m) => Ok(Some(m)),
        Err(e) if matches!(e.raw_os_error(), Some(libc::ENOENT | libc::ENOTDIR | libc::EBADF | libc::ELOOP)) => Ok(None),
        Err(e) => Err(e),
    }
}

/// `tempfile.mkstemp(prefix=prefix, dir=dir)`: the open file and its (absolute) path.
pub fn mkstemp(dir: &Path, prefix: &str) -> Result<(std::fs::File, PathBuf), (std::io::Error, PathBuf)> {
    use std::os::unix::fs::OpenOptionsExt;
    const CHARS: &[u8] = b"abcdefghijklmnopqrstuvwxyz0123456789_";
    let dir = bpath(&abspath(dir.as_os_str().as_bytes())).to_path_buf();
    let mut seed = [0u8; 8];
    for _ in 0..10000 {
        // SAFETY: getrandom writes at most len bytes into the buffer.
        unsafe { libc::getrandom(seed.as_mut_ptr().cast(), seed.len(), 0) };
        let name: String = seed.iter().map(|b| CHARS[*b as usize % CHARS.len()] as char).collect();
        let file = dir.join(format!("{prefix}{name}"));
        match std::fs::OpenOptions::new().read(true).write(true).create_new(true).mode(0o600).custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC).open(&file) {
            Ok(f) => return Ok((f, file)),
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
            Err(e) => return Err((e, file)),
        }
    }
    Err((std::io::Error::from_raw_os_error(libc::EEXIST), dir))
}
