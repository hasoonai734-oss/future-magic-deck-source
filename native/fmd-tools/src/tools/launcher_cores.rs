//! droiddeck-launcher-cores FOCUS_JSON: while a game (not the Rockstar launcher) has focus, keep
//! Rockstar's SocialClubHelper threads on the slowest core at nice 19; give them back their
//! previous cores and priority when the launcher comes to the front or on exit.
use crate::common::{decode_replace, pathlib_join, py_int, py_isdigit, traceback};
use crate::pyjson::{loads, py_eq, py_str, Value};
use crate::signals;
use std::collections::BTreeSet;
use std::ffi::OsString;
use std::io::{Read, Write};
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::MetadataExt;
use std::path::Path;
use std::time::{Duration, Instant};

const HELPERS: &[&str] = &["\\rockstar games\\social club\\socialclubhelper.exe"];
const FRONTS: &[&str] = &["\\rockstar games\\social club\\socialclubhelper.exe", "\\rockstar games\\launcher\\launcher.exe"];
const NICE: i32 = 19;
const POLL: Duration = Duration::from_secs(2);
const RESCAN: f64 = 10.0;
const STEAM_CLIENT: i64 = 769;

type Cpus = BTreeSet<usize>;
type State = (Cpus, i32);

fn log(message: &str) {
    let mut out = std::io::stdout().lock();
    let _ = writeln!(out, "droiddeck-launcher-cores: {message}");
    let _ = out.flush();
}

fn bp(b: &[u8]) -> &Path {
    Path::new(std::ffi::OsStr::from_bytes(b))
}

/// The first argv entry of a process, lower-cased with Windows separators.
fn image(proc: &[u8], pid: &str) -> Option<String> {
    let path = pathlib_join(&pathlib_join(proc, pid.as_bytes()), b"cmdline");
    let mut f = std::fs::File::open(bp(&path)).ok()?;
    let mut buf = vec![0u8; 4096];
    let mut n = 0;
    while n < buf.len() {
        match f.read(&mut buf[n..]) {
            Ok(0) => break,
            Ok(k) => n += k,
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => {}
            Err(_) => return None,
        }
    }
    let first = buf[..n].split(|b| *b == 0).next().unwrap_or(&[]);
    Some(decode_replace(first).to_lowercase().replace('/', "\\"))
}

fn is_one_of(path: &Option<String>, suffixes: &[&str]) -> bool {
    path.as_ref().is_some_and(|p| suffixes.iter().any(|s| p.ends_with(s)))
}

fn tasks(proc: &[u8], pid: i64) -> Vec<i64> {
    let dir = pathlib_join(&pathlib_join(proc, pid.to_string().as_bytes()), b"task");
    let Ok(entries) = std::fs::read_dir(bp(&dir)) else { return Vec::new() };
    entries
        .filter_map(|e| e.ok())
        .filter_map(|e| {
            let name = e.file_name().to_string_lossy().into_owned();
            if py_isdigit(&name) { py_int(&name).map(|v| v as i64) } else { None }
        })
        .collect()
}

fn os_err() -> std::io::Error {
    std::io::Error::last_os_error()
}

fn getaffinity(tid: i64) -> std::io::Result<Cpus> {
    // SAFETY: cpu_set_t is plain data; the kernel fills it.
    unsafe {
        let mut set: libc::cpu_set_t = std::mem::zeroed();
        if libc::sched_getaffinity(tid as libc::pid_t, std::mem::size_of::<libc::cpu_set_t>(), &mut set) != 0 {
            return Err(os_err());
        }
        Ok((0..libc::CPU_SETSIZE as usize).filter(|c| libc::CPU_ISSET(*c, &set)).collect())
    }
}

fn setaffinity(tid: i64, cpus: &Cpus) -> std::io::Result<()> {
    // SAFETY: as above.
    unsafe {
        let mut set: libc::cpu_set_t = std::mem::zeroed();
        for &c in cpus {
            if c < libc::CPU_SETSIZE as usize {
                libc::CPU_SET(c, &mut set);
            }
        }
        if libc::sched_setaffinity(tid as libc::pid_t, std::mem::size_of::<libc::cpu_set_t>(), &set) != 0 {
            return Err(os_err());
        }
    }
    Ok(())
}

fn getpriority(tid: i64) -> std::io::Result<i32> {
    // SAFETY: errno is reset first, as getpriority may legitimately return -1.
    unsafe {
        *libc::__errno_location() = 0;
        let v = libc::getpriority(libc::PRIO_PROCESS, tid as libc::id_t);
        if v == -1 && *libc::__errno_location() != 0 {
            return Err(os_err());
        }
        Ok(v)
    }
}

fn setpriority(tid: i64, nice: i32) -> std::io::Result<()> {
    // SAFETY: plain syscall.
    if unsafe { libc::setpriority(libc::PRIO_PROCESS, tid as libc::id_t, nice) } != 0 {
        return Err(os_err());
    }
    Ok(())
}

fn own() -> Cpus {
    getaffinity(0).unwrap_or_default()
}

fn get(tid: i64) -> std::io::Result<State> {
    Ok((getaffinity(tid)?, getpriority(tid)?))
}

fn set(tid: i64, cpus: &Cpus, nice: i32) -> std::io::Result<()> {
    if setaffinity(tid, cpus).is_err() {
        setaffinity(tid, &own())?;
    }
    setpriority(tid, nice)
}

struct Holder {
    proc: Vec<u8>,
    cpufreq: Vec<u8>,
    /// pid -> [(tid, state before we held it)], insertion ordered like the Python dicts
    held: Vec<(i64, Vec<(i64, State)>)>,
    core: Option<usize>,
}

impl Holder {
    fn slow_core(&self) -> usize {
        let top = |cpu: usize| -> i128 {
            let p = pathlib_join(&self.cpufreq, format!("cpu{cpu}/cpufreq/cpuinfo_max_freq").as_bytes());
            std::fs::read(bp(&p)).ok().and_then(|b| std::str::from_utf8(&b).ok().and_then(py_int)).unwrap_or(0)
        };
        let cpus = own();
        let slowest = cpus.iter().map(|c| top(*c)).min().expect("min() arg is an empty sequence");
        *cpus.iter().filter(|c| top(**c) == slowest).max().expect("max")
    }

    fn helpers(&self) -> Vec<i64> {
        let Ok(entries) = std::fs::read_dir(bp(&self.proc)) else { return Vec::new() };
        entries
            .filter_map(|e| e.ok())
            .filter_map(|e| {
                let name = e.file_name().to_string_lossy().into_owned();
                (py_isdigit(&name) && is_one_of(&image(&self.proc, &name), HELPERS)).then(|| py_int(&name).unwrap_or(0) as i64)
            })
            .collect()
    }

    fn first(&self) -> Option<State> {
        let core = self.core?;
        let hold: State = ([core].into(), NICE);
        self.held.iter().flat_map(|(_, before)| before.iter()).find(|(_, s)| *s != hold).map(|(_, s)| s.clone())
    }

    fn hold(&mut self) {
        if self.core.is_none() {
            self.core = Some(self.slow_core());
        }
        let hold: State = ([self.core.expect("core")].into(), NICE);
        for pid in self.helpers() {
            if !self.held.iter().any(|(p, _)| *p == pid) {
                self.held.push((pid, Vec::new()));
            }
            for tid in tasks(&self.proc, pid) {
                let now = match get(tid) {
                    Ok(now) => now,
                    Err(_) => continue,
                };
                if now != hold && set(tid, &hold.0, hold.1).is_err() {
                    continue;
                }
                let first = self.first();
                let before = &mut self.held.iter_mut().find(|(p, _)| *p == pid).expect("held").1;
                if !before.iter().any(|(t, _)| *t == tid) {
                    let state = if now != hold {
                        now
                    } else {
                        before.iter().find(|(t, _)| *t == pid).map(|(_, s)| s.clone()).or(first).unwrap_or(now)
                    };
                    before.push((tid, state));
                }
            }
        }
        let proc = self.proc.clone();
        self.held.retain(|(pid, _)| bp(&pathlib_join(&proc, pid.to_string().as_bytes())).exists());
    }

    fn release(&mut self) {
        let first = self.first();
        for (pid, before) in &self.held {
            let default = before.iter().find(|(t, _)| t == pid).map(|(_, s)| s.clone()).or_else(|| first.clone());
            for tid in tasks(&self.proc, *pid) {
                let state = before.iter().find(|(t, _)| *t == tid).map(|(_, s)| s.clone()).or_else(|| default.clone());
                if let Some((cpus, nice)) = state {
                    let _ = set(tid, &cpus, nice);
                }
            }
        }
        self.held.clear();
    }
}

/// An uncaught exception while reading focus.json (the Python original crashes on these).
struct Crash(&'static str, String);

/// (focusedApp, pid of the focused window); Err(None) is an AttributeError the caller ignores.
fn focused(snapshot: &Value) -> Result<(Value, Value), Option<Crash>> {
    let Value::Object(o) = snapshot else { return Err(None) };
    let window = o.get("focusedWindow").cloned().unwrap_or(Value::Null);
    let app = o.get("focusedApp").cloned().unwrap_or(Value::Null);
    let list = o.get("focusableWindows").cloned().unwrap_or(Value::Null);
    let entries: Vec<Value> = if !list.truthy() {
        Vec::new()
    } else {
        match list {
            Value::Array(a) => a,
            Value::Str(s) => s.chars().map(|c| Value::Str(c.to_string())).collect(),
            Value::Object(d) => d.0.into_iter().map(|(k, _)| Value::Str(k)).collect(),
            other => return Err(Some(Crash("TypeError", format!("'{}' object is not iterable", other.type_name())))),
        }
    };
    for entry in entries {
        let Value::Object(e) = entry else { return Err(None) };
        if py_eq(e.get("window").unwrap_or(&Value::Null), &window) {
            return Ok((app, e.get("pid").cloned().unwrap_or(Value::Null)));
        }
    }
    Ok((app, Value::Null))
}

struct Governor {
    focus_path: Vec<u8>,
    holder: Holder,
    start: Instant,
    seen: Option<i128>,
    app: Value,
    pid: Value,
    scanned: Option<f64>,
    reported: Option<String>,
}

impl Governor {
    fn read_focus(&mut self) -> Result<bool, Crash> {
        let Ok(meta) = std::fs::metadata(bp(&self.focus_path)) else { return Ok(false) };
        let stamp = meta.mtime() as i128 * 1_000_000_000 + meta.mtime_nsec() as i128;
        if Some(stamp) == self.seen {
            return Ok(false);
        }
        let Ok(raw) = std::fs::read(bp(&self.focus_path)) else { return Ok(false) };
        let Ok(text) = crate::pyjson::decode_utf8(&raw) else { return Ok(false) };
        let text = text.replace("\r\n", "\n").replace('\r', "\n");
        let Ok(snapshot) = loads(&text) else { return Ok(false) };
        match focused(&snapshot) {
            Ok((app, pid)) => {
                self.app = app;
                self.pid = pid;
            }
            Err(None) => return Ok(false),
            Err(Some(c)) => return Err(c),
        }
        self.seen = Some(stamp);
        Ok(true)
    }

    fn tick(&mut self) -> Result<(), Crash> {
        let changed = self.read_focus()?;
        if self.pid == Value::Null {
            return Ok(());
        }
        let in_front = is_one_of(&image(&self.holder.proc, &py_str(&self.pid)), FRONTS);
        if in_front {
            if !self.holder.held.is_empty() {
                self.holder.release();
                self.report("released: the launcher has focus");
            }
            return Ok(());
        }
        let idle = [Value::Null, Value::Int("0".into()), Value::Int(STEAM_CLIENT.to_string())].iter().any(|v| py_eq(&self.app, v));
        if idle && self.holder.held.is_empty() {
            return Ok(());
        }
        let now = self.start.elapsed().as_secs_f64();
        if changed || self.scanned.is_none() || now - self.scanned.unwrap_or(0.0) >= RESCAN {
            self.scanned = Some(now);
            self.holder.hold();
            if !self.holder.held.is_empty() {
                let message = format!(
                    "{} SocialClubHelper process(es) on core {} at nice {NICE} while the launcher is hidden",
                    self.holder.held.len(),
                    self.holder.core.map_or("None".to_string(), |c| c.to_string())
                );
                self.report(&message);
            }
        }
        Ok(())
    }

    fn report(&mut self, message: &str) {
        if self.reported.as_deref() != Some(message) {
            self.reported = Some(message.to_string());
            log(message);
        }
    }
}

pub fn main(argv: Vec<OsString>) -> i32 {
    if argv.len() != 2 {
        eprintln!("usage: droiddeck-launcher-cores <agent focus.json>");
        return 2;
    }
    let mut governor = Governor {
        focus_path: argv[1].as_bytes().to_vec(),
        holder: Holder { proc: b"/proc".to_vec(), cpufreq: b"/sys/devices/system/cpu".to_vec(), held: Vec::new(), core: None },
        start: Instant::now(),
        seen: None,
        app: Value::Null,
        pid: Value::Null,
        scanned: None,
        reported: None,
    };
    signals::catch(&[libc::SIGTERM, libc::SIGHUP, libc::SIGINT]);
    loop {
        if let Err(Crash(class, msg)) = governor.tick() {
            return traceback("droiddeck-launcher-cores", class, &msg);
        }
        if signals::any_pending() || !signals::sleep(POLL) {
            governor.holder.release();
            return 0;
        }
    }
}
