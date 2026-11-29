//! droiddeck-pace-cores FRAMES: while the focused game holds a steady frame cap (30 fps or more),
//! move its threads off the fastest cores; give them back when frames fall behind (with a growing
//! back-off), when focus leaves the game, or on exit. FRAMES is gamescope's per-frame HUD feed.
use crate::affinity::{self, Cpus};
use crate::common::{pathlib_join, py_int, py_isdigit, py_strip, traceback};
use crate::signals;
use std::collections::BTreeSet;
use std::ffi::OsString;
use std::io::Write;
use std::os::unix::ffi::OsStrExt;
use std::path::Path;
use std::time::{Duration, Instant};

const MAGIC: u32 = 0x4648_4444;
const HEADER: usize = 128;
const POLL: Duration = Duration::from_millis(500);
const SETTLE: f64 = 3.0;
const WINDOW: f64 = 1.0;
const LATE: f64 = 1.5;
const PACED_LATE_SHARE: f64 = 0.02;
const RELEASE_LATE_SHARE: f64 = 0.05;
const SLOWER: f64 = 1.04;
const MAX_INTERVAL: f64 = 1e9 / 30.0;
const SPREAD: f64 = 0.08;
const BACKOFF: f64 = 30.0;
const BACKOFF_MAX: f64 = 600.0;

/// An uncaught Python exception.
#[derive(Debug)]
pub struct Crash(pub &'static str, pub String);

pub trait Log {
    fn log(&mut self, message: &str);
}

pub struct Stdout;
impl Log for Stdout {
    fn log(&mut self, message: &str) {
        let mut out = std::io::stdout().lock();
        let _ = writeln!(out, "droiddeck-pace-cores: {message}");
        let _ = out.flush();
    }
}

fn bp(b: &[u8]) -> &Path {
    Path::new(std::ffi::OsStr::from_bytes(b))
}

pub fn parse_cores(text: &str) -> Option<BTreeSet<usize>> {
    let mut cores = BTreeSet::new();
    for part in py_strip(text).split(',') {
        if part.is_empty() {
            continue;
        }
        let (first, last) = part.split_once('-').unwrap_or((part, ""));
        let a = py_int(first)?;
        let b = py_int(if last.is_empty() { first } else { last })?;
        let mut c = a;
        while c <= b {
            if c >= 0 {
                cores.insert(c as usize);
            }
            c += 1;
        }
    }
    Some(cores)
}

pub fn efficient_cores(cpu: &[u8], own: &Cpus) -> Cpus {
    let online = std::fs::read(bp(&pathlib_join(cpu, b"online")))
        .ok()
        .and_then(|b| String::from_utf8(b).ok())
        .and_then(|t| parse_cores(&t))
        .unwrap_or_else(|| (0..affinity::cpu_count()).collect());
    let online: Cpus = online.intersection(own).copied().collect();
    for name in ["cpu_capacity", "cpufreq/cpuinfo_max_freq"] {
        let mut speed = Vec::new();
        let mut ok = true;
        for core in &online {
            let p = pathlib_join(cpu, format!("cpu{core}/{name}").as_bytes());
            match std::fs::read(bp(&p)).ok().and_then(|b| String::from_utf8(b).ok()).and_then(|t| py_int(&t)) {
                Some(v) => speed.push((*core, v)),
                None => {
                    ok = false;
                    break;
                }
            }
        }
        if !ok {
            continue;
        }
        let top = speed.iter().map(|(_, v)| *v).max().unwrap_or(0);
        return speed.into_iter().filter(|(_, v)| *v < top).map(|(c, _)| c).collect();
    }
    Cpus::new()
}

pub struct Frames {
    path: Vec<u8>,
    count: Option<i128>,
}

impl Frames {
    pub fn new(path: &[u8]) -> Self {
        Frames { path: path.to_vec(), count: None }
    }

    /// (pid, steam in front, new frame intervals)
    pub fn read(&mut self) -> Result<Option<(u32, bool, Vec<u64>)>, Crash> {
        let Ok(data) = std::fs::read(bp(&self.path)) else { return Ok(None) };
        let u32_at = |o: usize| u32::from_le_bytes(data[o..o + 4].try_into().expect("4"));
        if data.len() < HEADER || u32_at(0) != MAGIC {
            return Ok(None);
        }
        let capacity = u32_at(8) as i128;
        let pid = u32_at(12);
        let count = u64::from_le_bytes(data[16..24].try_into().expect("8")) as i128;
        let steam = u32_at(40);
        let last = self.count.unwrap_or(count);
        self.count = Some(count);
        let first = last.max(count - capacity);
        let mut intervals = Vec::new();
        let mut i = first;
        while i < count {
            if capacity == 0 {
                return Err(Crash("ZeroDivisionError", "integer modulo by zero".into()));
            }
            let off = HEADER as i128 + i.rem_euclid(capacity) * 16;
            let off = off as usize;
            if off + 8 > data.len() {
                return Err(Crash("struct.error", format!("unpack_from requires a buffer of at least {} bytes for unpacking 8 bytes at offset {off} (actual buffer size is {})", off + 8, data.len())));
            }
            intervals.push(u64::from_le_bytes(data[off..off + 8].try_into().expect("8")));
            i += 1;
        }
        Ok(Some((pid, steam != 0, intervals)))
    }
}

fn median(values: &[u64]) -> u64 {
    let mut ordered = values.to_vec();
    ordered.sort_unstable();
    ordered[ordered.len() / 2]
}

fn late_share(intervals: &[u64], period: f64) -> Result<f64, Crash> {
    if intervals.is_empty() {
        return Err(Crash("ZeroDivisionError", "division by zero".into()));
    }
    Ok(intervals.iter().filter(|v| **v as f64 > LATE * period).count() as f64 / intervals.len() as f64)
}

/// The interval a cap holds at 30 fps or more; None for a starved or uncapped game.
pub fn paced_interval(intervals: &[u64]) -> Option<u64> {
    if intervals.len() < 2 {
        return None;
    }
    let mut ordered = intervals.to_vec();
    ordered.sort_unstable();
    let n = ordered.len();
    let held = ordered[n / 2];
    let h = held as f64;
    if h > 1.04 * MAX_INTERVAL {
        return None;
    }
    if (ordered[n / 10] as f64) < (1.0 - SPREAD) * h || ordered[n * 9 / 10] as f64 > (1.0 + SPREAD) * h {
        return None;
    }
    if late_share(intervals, h).unwrap_or(0.0) > PACED_LATE_SHARE {
        return None;
    }
    Some(held)
}

pub trait Cores {
    fn get(&mut self, tid: i64) -> std::io::Result<Cpus>;
    fn set(&mut self, tid: i64, cpus: &Cpus) -> std::io::Result<()>;
}

pub struct RealCores;
impl Cores for RealCores {
    fn get(&mut self, tid: i64) -> std::io::Result<Cpus> {
        affinity::get(tid)
    }
    fn set(&mut self, tid: i64, cpus: &Cpus) -> std::io::Result<()> {
        affinity::set(tid, cpus)
    }
}

pub struct Parker<C: Cores> {
    pub efficient: Cpus,
    pub proc: Vec<u8>,
    pub cores: C,
    pub pid: Option<u32>,
    /// tid -> (mask before, mask we parked it on), insertion ordered
    pub before: Vec<(i64, (Cpus, Cpus))>,
    present: Option<BTreeSet<i64>>,
    own: Vec<Cpus>,
}

impl<C: Cores> Parker<C> {
    pub fn new(efficient: Cpus, proc: &[u8], cores: C) -> Self {
        Parker { efficient, proc: proc.to_vec(), cores, pid: None, before: Vec::new(), present: None, own: Vec::new() }
    }

    fn tasks(&self, pid: u32) -> Vec<i64> {
        let dir = pathlib_join(&pathlib_join(&self.proc, pid.to_string().as_bytes()), b"task");
        let Ok(entries) = std::fs::read_dir(bp(&dir)) else { return Vec::new() };
        entries
            .filter_map(|e| e.ok())
            .filter_map(|e| {
                let n = e.file_name().to_string_lossy().into_owned();
                if py_isdigit(&n) { py_int(&n).map(|v| v as i64) } else { None }
            })
            .collect()
    }

    fn before_get(&self, tid: i64) -> Option<&(Cpus, Cpus)> {
        self.before.iter().find(|(t, _)| *t == tid).map(|(_, v)| v)
    }

    fn before_set(&mut self, tid: i64, v: (Cpus, Cpus)) {
        match self.before.iter_mut().find(|(t, _)| *t == tid) {
            Some(slot) => slot.1 = v,
            None => self.before.push((tid, v)),
        }
    }

    pub fn park(&mut self, pid: u32) {
        self.pid = Some(pid);
        let tids = self.tasks(pid);
        if self.present.is_none() {
            self.present = Some(tids.iter().copied().collect());
        }
        let mut masks: Vec<(i64, Cpus)> = Vec::new();
        for &tid in &tids {
            if self.before_get(tid).is_none() {
                if let Ok(m) = self.cores.get(tid) {
                    match masks.iter_mut().find(|(t, _)| *t == tid) {
                        Some(slot) => slot.1 = m,
                        None => masks.push((tid, m)),
                    }
                }
            }
        }
        let present = self.present.clone().unwrap_or_default();
        for (tid, now) in &masks {
            if present.contains(tid) && !self.own.contains(now) {
                self.own.push(now.clone());
            }
        }
        let mut inherited: Vec<(Cpus, Cpus)> = Vec::new();
        for (_, (before, parked)) in &self.before {
            match inherited.iter_mut().find(|(p, _)| p == parked) {
                Some(slot) => slot.1 = slot.1.union(before).copied().collect(),
                None => inherited.push((parked.clone(), before.clone())),
            }
        }
        for (tid, now) in masks {
            let wanted: Cpus = now.intersection(&self.efficient).copied().collect();
            if !wanted.is_empty() && wanted != now {
                if self.cores.set(tid, &wanted).is_err() {
                    continue;
                }
                self.before_set(tid, (now, wanted));
            } else if !present.contains(&tid) && !self.own.contains(&now) {
                if let Some((_, before)) = inherited.iter().find(|(p, _)| *p == now) {
                    let before = before.clone();
                    self.before_set(tid, (before, now));
                }
            }
        }
    }

    pub fn release(&mut self) {
        let before = std::mem::take(&mut self.before);
        for (tid, (b, parked)) in &before {
            if let Ok(now) = self.cores.get(*tid) {
                if now == *parked {
                    let _ = self.cores.set(*tid, b);
                }
            }
        }
        self.pid = None;
        self.present = None;
        self.own.clear();
    }
}

pub struct Governor<C: Cores, L: Log> {
    pub frames: Frames,
    pub parker: Parker<C>,
    pub log: L,
    pid: Option<u32>,
    window: Vec<(f64, u64)>,
    since: f64,
    held: u64,
    blocked: Vec<(u32, (f64, f64))>,
}

fn fmt0(v: f64) -> String {
    format!("{v:.0}")
}

impl<C: Cores, L: Log> Governor<C, L> {
    pub fn new(frames: Frames, parker: Parker<C>, log: L) -> Self {
        Governor { frames, parker, log, pid: None, window: Vec::new(), since: 0.0, held: 0, blocked: Vec::new() }
    }

    pub fn tick(&mut self, now: f64) -> Result<(), Crash> {
        let Some((pid, steam, intervals)) = self.frames.read()? else { return Ok(()) };
        if steam || pid == 0 || Some(pid) != self.pid {
            if self.parker.pid.is_some() {
                self.release(now, "focus left the game", false);
            }
            self.pid = if steam { None } else { Some(pid) };
            self.window.clear();
            self.since = now;
            return Ok(());
        }
        self.window.extend(intervals.iter().map(|v| (now, *v)));
        if self.parker.pid.is_none() && intervals.is_empty() {
            self.window.clear();
            self.since = now;
            return Ok(());
        }
        if self.parker.pid.is_none() {
            self.consider(now)
        } else {
            self.watch(now)
        }
    }

    fn consider(&mut self, now: f64) -> Result<(), Crash> {
        self.window.retain(|(t, _)| *t >= now - SETTLE);
        let pid = self.pid.expect("focused pid");
        let blocked_until = self.blocked.iter().find(|(p, _)| *p == pid).map_or(0.0, |(_, (u, _))| *u);
        if now - self.since < SETTLE || now < blocked_until {
            return Ok(());
        }
        let intervals: Vec<u64> = self.window.iter().map(|(_, v)| *v).collect();
        let total: u128 = intervals.iter().map(|v| *v as u128).sum();
        if (total as f64) < 0.9 * SETTLE * 1e9 {
            return Ok(());
        }
        let Some(held) = paced_interval(&intervals) else { return Ok(()) };
        self.held = held;
        self.parker.park(pid);
        if !self.parker.before.is_empty() {
            self.window.clear();
            self.since = now;
            if held == 0 {
                return Err(Crash("ZeroDivisionError", "float division by zero".into()));
            }
            let message = format!("pid {pid} holds {} fps, {} thread(s) off the fastest cores", fmt0(1e9 / held as f64), self.parker.before.len());
            self.log.log(&message);
        } else {
            self.parker.release();
        }
        Ok(())
    }

    fn watch(&mut self, now: f64) -> Result<(), Crash> {
        let pid = self.pid.expect("focused pid");
        self.parker.park(pid);
        self.window.retain(|(t, _)| *t >= now - WINDOW);
        let intervals: Vec<u64> = self.window.iter().map(|(_, v)| *v).collect();
        if now - self.since < WINDOW {
            return Ok(());
        }
        if self.held == 0 {
            return Err(Crash("ZeroDivisionError", "float division by zero".into()));
        }
        if (intervals.len() as f64) < 0.5 * WINDOW * 1e9 / self.held as f64 {
            self.release(now, "frames stalled", true);
            return Ok(());
        }
        if late_share(&intervals, self.held as f64)? > RELEASE_LATE_SHARE || median(&intervals) as f64 > SLOWER * self.held as f64 {
            self.release(now, "frames fell behind", true);
        }
        Ok(())
    }

    fn release(&mut self, now: f64, why: &str, backoff: bool) {
        let pid = self.parker.pid;
        self.parker.release();
        let shown = pid.map_or("None".to_string(), |p| p.to_string());
        if backoff {
            let key = pid.unwrap_or(0);
            let wait = self.blocked.iter().find(|(p, _)| *p == key).map_or(BACKOFF / 2.0, |(_, (_, w))| *w);
            let wait = (wait * 2.0).min(BACKOFF_MAX);
            match self.blocked.iter_mut().find(|(p, _)| *p == key) {
                Some(slot) => slot.1 = (now + wait, wait),
                None => self.blocked.push((key, (now + wait, wait))),
            }
            self.log.log(&format!("pid {shown} back on every core: {why}; not again for {} s", fmt0(wait)));
        } else {
            self.log.log(&format!("pid {shown} back on every core: {why}"));
        }
        self.window.clear();
        self.since = now;
    }
}

pub fn main(argv: Vec<OsString>) -> i32 {
    if argv.len() != 2 {
        eprintln!("usage: droiddeck-pace-cores <gamescope HUD frames file>");
        return 2;
    }
    let own = affinity::get(0).unwrap_or_default();
    let efficient = efficient_cores(b"/sys/devices/system/cpu", &own);
    if efficient.is_empty() {
        return 0;
    }
    let mut governor = Governor::new(Frames::new(argv[1].as_bytes()), Parker::new(efficient, b"/proc", RealCores), Stdout);
    signals::catch(&[libc::SIGTERM, libc::SIGHUP, libc::SIGINT]);
    let start = Instant::now();
    loop {
        if let Err(Crash(class, msg)) = governor.tick(start.elapsed().as_secs_f64()) {
            return traceback("droiddeck-pace-cores", class, &msg);
        }
        if signals::any_pending() || !signals::sleep(POLL) {
            governor.parker.release();
            return 0;
        }
    }
}

/// The Python suite (tools/tests/test_pace_cores.py) translated case for case.
#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;
    use std::path::PathBuf;

    const VBLANK: f64 = 1e9 / 60.0;
    const CAPACITY: usize = 1024;

    fn all() -> Cpus {
        (0..8).collect()
    }
    fn efficient() -> Cpus {
        (0..6).collect()
    }

    #[derive(Clone, Default)]
    struct FakeCores(std::rc::Rc<std::cell::RefCell<HashMap<i64, Cpus>>>);
    impl Cores for FakeCores {
        fn get(&mut self, tid: i64) -> std::io::Result<Cpus> {
            self.0.borrow().get(&tid).cloned().ok_or_else(|| std::io::Error::from_raw_os_error(libc::ESRCH))
        }
        fn set(&mut self, tid: i64, cpus: &Cpus) -> std::io::Result<()> {
            let mut m = self.0.borrow_mut();
            match m.get_mut(&tid) {
                Some(s) => {
                    *s = cpus.clone();
                    Ok(())
                }
                None => Err(std::io::Error::from_raw_os_error(libc::ESRCH)),
            }
        }
    }

    struct Quiet;
    impl Log for Quiet {
        fn log(&mut self, _: &str) {}
    }

    struct Feed {
        path: PathBuf,
        count: usize,
        data: Vec<u8>,
    }
    impl Feed {
        fn new(path: PathBuf) -> Self {
            let mut data = vec![0u8; 128 + CAPACITY * 16];
            data[0..4].copy_from_slice(&MAGIC.to_le_bytes());
            data[4..8].copy_from_slice(&1u32.to_le_bytes());
            data[8..12].copy_from_slice(&(CAPACITY as u32).to_le_bytes());
            Feed { path, count: 0, data }
        }
        fn focus(&mut self, pid: u32, steam: bool) {
            self.data[12..16].copy_from_slice(&pid.to_le_bytes());
            for (i, v) in [1920u32, 1080, 60000, steam as u32].iter().enumerate() {
                self.data[28 + 4 * i..32 + 4 * i].copy_from_slice(&v.to_le_bytes());
            }
            self.flush();
        }
        fn frames(&mut self, intervals: &[f64]) {
            for v in intervals {
                let off = 128 + (self.count % CAPACITY) * 16;
                self.data[off..off + 8].copy_from_slice(&(*v as u64).to_le_bytes());
                self.data[off + 8..off + 16].fill(0);
                self.count += 1;
            }
            self.data[16..24].copy_from_slice(&(self.count as u64).to_le_bytes());
            self.flush();
        }
        fn flush(&self) {
            std::fs::write(&self.path, &self.data).unwrap();
        }
    }

    const PID: u32 = 400;
    const TIDS: [i64; 3] = [400, 401, 402];

    struct Case {
        _dir: TempDir,
        root: PathBuf,
        cores: FakeCores,
        feed: Feed,
        now: f64,
        gov: Governor<FakeCores, Quiet>,
    }

    struct TempDir(PathBuf);
    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    fn setup(states: &[(i64, Cpus)]) -> Case {
        static N: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
        let root = std::env::temp_dir().join(format!("fmd-pace-{}-{}", std::process::id(), N.fetch_add(1, std::sync::atomic::Ordering::SeqCst)));
        for tid in TIDS {
            std::fs::create_dir_all(root.join(format!("proc/{PID}/task/{tid}"))).unwrap();
        }
        let cores = FakeCores::default();
        for tid in TIDS {
            cores.0.borrow_mut().insert(tid, all());
        }
        for (t, s) in states {
            cores.0.borrow_mut().insert(*t, s.clone());
        }
        let mut feed = Feed::new(root.join("frames"));
        feed.focus(PID, false);
        let proc = root.join("proc").into_os_string().into_encoded_bytes();
        let frames = root.join("frames").into_os_string().into_encoded_bytes();
        let mut gov = Governor::new(Frames::new(&frames), Parker::new(efficient(), &proc, cores.clone()), Quiet);
        gov.tick(0.0).unwrap();
        Case { _dir: TempDir(root.clone()), root, cores, feed, now: 0.0, gov }
    }

    impl Case {
        fn run_for(&mut self, seconds: f64, interval: f64) {
            for _ in 0..(seconds / 0.5) as usize {
                self.now += 0.5;
                let n = (0.5e9 / interval) as usize;
                self.feed.frames(&vec![interval; n]);
                self.gov.tick(self.now).unwrap();
            }
        }
        fn idle_for(&mut self, seconds: f64) {
            for _ in 0..(seconds / 0.5) as usize {
                self.now += 0.5;
                self.gov.tick(self.now).unwrap();
            }
        }
        fn state(&self, tid: i64) -> Cpus {
            self.cores.0.borrow()[&tid].clone()
        }
        fn all_are(&self, cpus: &Cpus) -> bool {
            self.cores.0.borrow().values().all(|c| c == cpus)
        }
        fn task(&self, tid: i64) -> PathBuf {
            self.root.join(format!("proc/{PID}/task/{tid}"))
        }
    }

    fn ints(v: &[f64]) -> Vec<u64> {
        v.iter().map(|x| *x as u64).collect()
    }

    #[test]
    fn a_steady_cap_at_30_fps_or_more_is_paced() {
        assert_eq!(paced_interval(&ints(&[VBLANK; 60])), Some(VBLANK as u64));
        assert_eq!(paced_interval(&ints(&[1e9 / 30.0; 30])), Some((1e9 / 30.0) as u64));
        let jitter: Vec<f64> = (0..60).map(|i| 1e9 / 60.0 * (1.0 + 0.03 * if i % 2 == 0 { 1.0 } else { -1.0 })).collect();
        assert!(paced_interval(&ints(&jitter)).is_some());
    }

    #[test]
    fn under_30_fps_is_not() {
        assert_eq!(paced_interval(&ints(&[1e9 / 24.0; 24])), None);
        assert_eq!(paced_interval(&ints(&[1e9 / 15.0; 15])), None);
    }

    #[test]
    fn a_spread_or_missed_frames_are_not() {
        let mut v = vec![VBLANK; 50];
        v.extend([2.0 * VBLANK; 10]);
        assert_eq!(paced_interval(&ints(&v)), None);
        let spread: Vec<f64> = (0..60).map(|i| VBLANK * (0.8 + 0.4 * (i % 5) as f64 / 4.0)).collect();
        assert_eq!(paced_interval(&ints(&spread)), None);
        assert_eq!(paced_interval(&[]), None);
    }

    #[test]
    fn efficient_cores_below_the_top_capacity() {
        let dir = std::env::temp_dir().join(format!("fmd-eff-{}", std::process::id()));
        let _g = TempDir(dir.clone());
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("online"), "0-7\n").unwrap();
        for core in 0..8 {
            std::fs::create_dir_all(dir.join(format!("cpu{core}"))).unwrap();
            std::fs::write(dir.join(format!("cpu{core}/cpu_capacity")), if core >= 6 { "1024\n" } else { "792\n" }).unwrap();
        }
        let d = dir.clone().into_os_string().into_encoded_bytes();
        assert_eq!(efficient_cores(&d, &all()), efficient());
        assert_eq!(efficient_cores(&d, &[6, 7].into()), Cpus::new());
        let one = std::env::temp_dir().join(format!("fmd-eff1-{}", std::process::id()));
        let _g1 = TempDir(one.clone());
        std::fs::create_dir_all(&one).unwrap();
        std::fs::write(one.join("online"), "0-3\n").unwrap();
        for core in 0..4 {
            std::fs::create_dir_all(one.join(format!("cpu{core}"))).unwrap();
            std::fs::write(one.join(format!("cpu{core}/cpu_capacity")), "1024\n").unwrap();
        }
        assert_eq!(efficient_cores(&one.into_os_string().into_encoded_bytes(), &(0..4).collect()), Cpus::new());
    }

    #[test]
    fn parks_a_game_that_holds_its_pace() {
        let mut c = setup(&[]);
        c.run_for(4.0, VBLANK);
        assert_eq!(c.gov.parker.pid, Some(PID));
        assert!(c.all_are(&efficient()));
    }

    #[test]
    fn releases_when_frames_fall_behind_and_backs_off() {
        let mut c = setup(&[]);
        c.run_for(4.0, VBLANK);
        c.run_for(2.0, 2.0 * VBLANK);
        assert_eq!(c.gov.parker.pid, None);
        assert!(c.all_are(&all()));
        c.run_for(10.0, VBLANK);
        assert_eq!(c.gov.parker.pid, None);
        c.run_for(30.0, VBLANK);
        assert_eq!(c.gov.parker.pid, Some(PID));
    }

    #[test]
    fn struggling_game_stays_on_every_core() {
        let mut c = setup(&[]);
        for _ in 0..20 {
            c.now += 0.5;
            let v: Vec<f64> = (0..20).map(|i| if i % 2 == 0 { VBLANK } else { 2.0 * VBLANK }).collect();
            c.feed.frames(&v);
            c.gov.tick(c.now).unwrap();
        }
        assert_eq!(c.gov.parker.pid, None);
        assert!(c.all_are(&all()));
    }

    #[test]
    fn steam_in_front_releases_without_backoff() {
        let mut c = setup(&[]);
        c.run_for(4.0, VBLANK);
        c.feed.focus(PID, true);
        c.now += 0.5;
        c.gov.tick(c.now).unwrap();
        assert!(c.all_are(&all()));
        c.feed.focus(PID, false);
        c.run_for(4.0, VBLANK);
        assert_eq!(c.gov.parker.pid, Some(PID));
    }

    #[test]
    fn a_mask_the_game_set_itself_is_kept() {
        let mut c = setup(&[]);
        c.run_for(4.0, VBLANK);
        c.cores.0.borrow_mut().insert(401, [7].into());
        c.run_for(2.0, 2.0 * VBLANK);
        assert_eq!(c.state(401), [7].into());
        assert_eq!(c.state(400), all());
    }

    #[test]
    fn thread_born_parked_is_restored() {
        let mut c = setup(&[]);
        c.run_for(4.0, VBLANK);
        std::fs::create_dir(c.task(403)).unwrap();
        c.cores.0.borrow_mut().insert(403, efficient());
        c.run_for(1.0, VBLANK);
        c.run_for(2.0, 2.0 * VBLANK);
        assert_eq!(c.state(403), all());
    }

    #[test]
    fn a_thread_already_on_efficient_cores_keeps_its_mask() {
        let mut c = setup(&[(402, efficient())]);
        c.run_for(4.0, VBLANK);
        c.run_for(1.0, VBLANK);
        c.run_for(2.0, 2.0 * VBLANK);
        assert_eq!(c.state(402), efficient());
        assert_eq!(c.state(400), all());
    }

    #[test]
    fn a_child_of_a_game_pinned_thread_keeps_its_mask() {
        let mut c = setup(&[(402, efficient())]);
        c.run_for(4.0, VBLANK);
        std::fs::create_dir(c.task(404)).unwrap();
        c.cores.0.borrow_mut().insert(404, efficient());
        c.run_for(1.0, VBLANK);
        c.run_for(2.0, 2.0 * VBLANK);
        assert_eq!(c.state(404), efficient());
        assert_eq!(c.state(400), all());
    }

    #[test]
    fn a_child_of_a_game_pinned_thread_that_exited_keeps_its_mask() {
        let mut c = setup(&[(402, efficient())]);
        c.run_for(4.0, VBLANK);
        std::fs::remove_dir(c.task(402)).unwrap();
        c.cores.0.borrow_mut().remove(&402);
        std::fs::create_dir(c.task(404)).unwrap();
        c.cores.0.borrow_mut().insert(404, efficient());
        c.run_for(1.0, VBLANK);
        c.run_for(2.0, 2.0 * VBLANK);
        assert_eq!(c.state(404), efficient());
        assert_eq!(c.state(400), all());
    }

    #[test]
    fn born_parked_thread_gets_every_original_it_could_have_had() {
        let mut e6 = efficient();
        e6.insert(6);
        let mut e7 = efficient();
        e7.insert(7);
        let mut c = setup(&[(400, e6.clone()), (401, e6.clone()), (402, e7.clone())]);
        c.run_for(4.0, VBLANK);
        std::fs::create_dir(c.task(404)).unwrap();
        c.cores.0.borrow_mut().insert(404, efficient());
        c.run_for(1.0, VBLANK);
        c.run_for(2.0, 2.0 * VBLANK);
        assert_eq!(c.state(404), all());
        assert_eq!(c.state(402), e7);
    }

    #[test]
    fn a_stalled_game_is_not_parked_on_old_frames() {
        let mut c = setup(&[]);
        c.run_for(0.5, VBLANK);
        c.idle_for(3.0);
        assert_eq!(c.gov.parker.pid, None);
        c.run_for(2.0, VBLANK);
        assert_eq!(c.gov.parker.pid, None);
    }

    #[test]
    fn a_parked_game_that_stops_presenting_is_released() {
        let mut c = setup(&[]);
        c.run_for(4.0, VBLANK);
        c.run_for(1.0, 1e9);
        c.idle_for(1.0);
        assert_eq!(c.gov.parker.pid, None);
        assert!(c.all_are(&all()));
    }

    #[test]
    fn threads_pinned_to_fast_cores_are_left_alone() {
        let mut c = setup(&[(402, [6, 7].into())]);
        c.run_for(4.0, VBLANK);
        assert_eq!(c.state(402), [6, 7].into());
        assert_eq!(c.state(400), efficient());
    }
}
