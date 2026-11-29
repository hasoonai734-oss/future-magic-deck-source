//! droiddeck-ime: a minimal Wayland input-method client (zwp_input_method_v1) that reports text
//! field focus to the launcher through $DD_IME_DIR (or $DD_LAUNCH_DIR/agent)/ime.json.
use crate::common::{join_bytes, makedirs, oserror, oserror_class, traceback, bpath, write_new};
use std::ffi::OsString;
use std::io::Write;
use std::os::fd::{AsRawFd, FromRawFd};
use std::os::unix::ffi::{OsStrExt, OsStringExt};
use std::os::unix::net::UnixStream;
use std::time::{Duration, Instant};

const TOOL: &str = "droiddeck-ime";
const DISPLAY_ID: u32 = 1;
const REGISTRY_ID: u32 = 2;
const METHOD_ID: u32 = 3;
const SETTLE: Duration = Duration::from_millis(150);

/// An uncaught Python exception (class, message).
type PyErr = (&'static str, String);

fn struct_error(n: usize) -> PyErr {
    ("struct.error", format!("unpack_from requires a buffer of at least {n} bytes"))
}

fn u32_at(p: &[u8], off: usize) -> Result<u32, PyErr> {
    p.get(off..off + 4).map(|b| u32::from_le_bytes(b.try_into().expect("4"))).ok_or_else(|| struct_error(off + 4))
}

fn wl_string(value: &str) -> Vec<u8> {
    let mut data = value.as_bytes().to_vec();
    data.push(0);
    let mut out = (data.len() as u32).to_le_bytes().to_vec();
    let pad = (4 - data.len() % 4) % 4;
    out.extend_from_slice(&data);
    out.extend(std::iter::repeat_n(0u8, pad));
    out
}

/// (text, next offset)
fn read_string(payload: &[u8], offset: usize) -> Result<(String, usize), PyErr> {
    let length = u32_at(payload, offset)? as usize;
    let start = offset + 4;
    let end = (start + length).saturating_sub(1);
    let text = if end > start { String::from_utf8_lossy(&payload[start.min(payload.len())..end.min(payload.len())]).into_owned() } else { String::new() };
    Ok((text, start + length + (4 - length % 4) % 4))
}

struct Connection {
    sock: UnixStream,
    buffer: Vec<u8>,
}

enum Recv {
    Messages(Vec<(u32, u32, Vec<u8>)>),
    /// EOFError or ConnectionError: the compositor went away.
    Closed,
}

impl Connection {
    fn send(&mut self, obj: u32, opcode: u32, payload: &[u8]) -> Result<(), PyErr> {
        let mut msg = obj.to_le_bytes().to_vec();
        msg.extend_from_slice(&((((8 + payload.len()) as u32) << 16) | opcode).to_le_bytes());
        msg.extend_from_slice(payload);
        self.sock.write_all(&msg).map_err(|e| (oserror_class(&e), oserror(&e, None, None)))
    }

    fn messages(&mut self, timeout: Option<Duration>) -> Result<Recv, PyErr> {
        let mut pfd = libc::pollfd { fd: self.sock.as_raw_fd(), events: libc::POLLIN, revents: 0 };
        let ms = timeout.map_or(-1, |t| t.as_micros().div_ceil(1000).min(i32::MAX as u128) as i32);
        // SAFETY: one valid pollfd.
        let n = unsafe { libc::poll(&mut pfd, 1, ms) };
        if n < 0 {
            let e = std::io::Error::last_os_error();
            if e.kind() == std::io::ErrorKind::Interrupted {
                return Ok(Recv::Messages(Vec::new()));
            }
            return Err((oserror_class(&e), oserror(&e, None, None)));
        }
        if n == 0 {
            return Ok(Recv::Messages(Vec::new()));
        }
        let mut data = vec![0u8; 65536];
        let mut cmsg = [0u64; 16]; // CMSG_SPACE(16 * 4), aligned
        let mut iov = libc::iovec { iov_base: data.as_mut_ptr().cast(), iov_len: data.len() };
        // SAFETY: zeroed msghdr is a valid initial value; pointers reference live buffers.
        let mut msg: libc::msghdr = unsafe { std::mem::zeroed() };
        msg.msg_iov = &mut iov;
        msg.msg_iovlen = 1;
        msg.msg_control = cmsg.as_mut_ptr().cast();
        msg.msg_controllen = std::mem::size_of_val(&cmsg) as _;
        // SAFETY: msg describes valid buffers for the duration of the call.
        let got = unsafe { libc::recvmsg(self.sock.as_raw_fd(), &mut msg, libc::MSG_CMSG_CLOEXEC) };
        if got < 0 {
            let e = std::io::Error::last_os_error();
            return match e.raw_os_error() {
                Some(libc::EPIPE | libc::ECONNRESET | libc::ECONNABORTED | libc::ECONNREFUSED | libc::ESHUTDOWN) => Ok(Recv::Closed),
                _ => Err((oserror_class(&e), oserror(&e, None, None))),
            };
        }
        close_passed_fds(&msg);
        if got == 0 {
            return Ok(Recv::Closed);
        }
        self.buffer.extend_from_slice(&data[..got as usize]);
        let mut out = Vec::new();
        while self.buffer.len() >= 8 {
            let obj = u32_at(&self.buffer, 0)?;
            let word = u32_at(&self.buffer, 4)?;
            let size = (word >> 16) as usize;
            if size < 8 || self.buffer.len() < size {
                break;
            }
            out.push((obj, word & 0xFFFF, self.buffer[8..size].to_vec()));
            self.buffer.drain(..size);
        }
        Ok(Recv::Messages(out))
    }
}

/// Descriptors the compositor passed are not used (CPython leaves them open; closing is harmless).
fn close_passed_fds(msg: &libc::msghdr) {
    // SAFETY: walking the control buffer recvmsg filled, with the libc CMSG helpers.
    unsafe {
        let mut c = libc::CMSG_FIRSTHDR(msg);
        while !c.is_null() {
            if (*c).cmsg_level == libc::SOL_SOCKET && (*c).cmsg_type == libc::SCM_RIGHTS {
                let data = libc::CMSG_DATA(c) as *const i32;
                let count = ((*c).cmsg_len as usize - libc::CMSG_LEN(0) as usize) / 4;
                for i in 0..count {
                    libc::close(std::ptr::read_unaligned(data.add(i)));
                }
            }
            c = libc::CMSG_NXTHDR(msg, c);
        }
    }
}

struct Report {
    directory: Vec<u8>,
    seq: u64,
    sent: Option<(bool, u32)>,
}

impl Report {
    fn write(&mut self, field: bool, hint: u32, purpose: u32) -> Result<(), PyErr> {
        let state = (field, purpose);
        if Some(state) == self.sent || self.directory.is_empty() {
            return Ok(());
        }
        self.sent = Some(state);
        self.seq += 1;
        let dir = self.directory.clone();
        makedirs(&dir).map_err(|e| (oserror_class(&e), oserror(&e, Some(bpath(&dir)), None)))?;
        let target = join_bytes(&dir, b"ime.json");
        let mut temp = target.clone();
        temp.extend_from_slice(b".tmp");
        let body = format!("{{\"textField\": {field}, \"hint\": {hint}, \"purpose\": {purpose}, \"seq\": {}}}", self.seq);
        write_new(bpath(&temp), body.as_bytes(), 0o600, 0).map_err(|e| (oserror_class(&e), oserror(&e, Some(bpath(&temp)), None)))?;
        std::fs::rename(bpath(&temp), bpath(&target)).map_err(|e| (oserror_class(&e), oserror(&e, Some(bpath(&temp)), Some(bpath(&target)))))?;
        let _ = writeln!(std::io::stderr(), "droiddeck-ime: text field {}", if field { "focused" } else { "left" });
        Ok(())
    }
}

fn connect() -> Result<UnixStream, PyErr> {
    let fd = std::env::var_os("WAYLAND_SOCKET").unwrap_or_default();
    std::env::remove_var("WAYLAND_SOCKET");
    let b = fd.as_bytes();
    if !b.is_empty() && b.iter().all(u8::is_ascii_digit) {
        let n: i32 = std::str::from_utf8(b).ok().and_then(|s| s.parse().ok()).ok_or(("OverflowError", "fd is greater than maximum".to_string()))?;
        // SAFETY: the compositor handed this descriptor to us (WAYLAND_SOCKET); we own it now.
        return Ok(unsafe { UnixStream::from_raw_fd(n) });
    }
    let runtime = std::env::var_os("XDG_RUNTIME_DIR").ok_or(("KeyError", "'XDG_RUNTIME_DIR'".to_string()))?;
    let display = std::env::var_os("WAYLAND_DISPLAY").unwrap_or_else(|| "wayland-0".into());
    let path = join_bytes(runtime.as_bytes(), display.as_bytes());
    UnixStream::connect(bpath(&path)).map_err(|e| (oserror_class(&e), oserror(&e, None, None)))
}

fn run() -> Result<i32, PyErr> {
    let launch = std::env::var_os("DD_LAUNCH_DIR").unwrap_or_default().into_vec();
    let ime_dir = std::env::var_os("DD_IME_DIR").unwrap_or_default().into_vec();
    let directory = if !ime_dir.is_empty() {
        ime_dir
    } else if !launch.is_empty() {
        join_bytes(&launch, b"agent")
    } else {
        Vec::new()
    };
    let mut report = Report { directory, seq: 0, sent: None };
    let mut conn = Connection { sock: connect()?, buffer: Vec::new() };
    conn.send(DISPLAY_ID, 1, &REGISTRY_ID.to_le_bytes())?;
    let mut contexts: Vec<(u32, [u32; 2])> = Vec::new();
    let mut current: Option<u32> = None;
    let mut pending: Option<Instant> = None;
    loop {
        let timeout = pending.map(|p| p.saturating_duration_since(Instant::now()));
        let batch = match conn.messages(timeout)? {
            Recv::Closed => {
                report.write(false, 0, 0)?;
                return Ok(0);
            }
            Recv::Messages(b) => b,
        };
        for (obj, opcode, payload) in batch {
            if obj == DISPLAY_ID && opcode == 0 {
                let code = u32_at(&payload, 4)?;
                let (message, _) = read_string(&payload, 8)?;
                let _ = writeln!(std::io::stderr(), "droiddeck-ime: protocol error {code}: {message}");
                report.write(false, 0, 0)?;
                return Ok(1);
            }
            if obj == REGISTRY_ID && opcode == 0 {
                let name = u32_at(&payload, 0)?;
                let (interface, offset) = read_string(&payload, 4)?;
                let version = u32_at(&payload, offset)?;
                if interface == "zwp_input_method_v1" {
                    let mut p = name.to_le_bytes().to_vec();
                    p.extend(wl_string(&interface));
                    p.extend_from_slice(&version.min(1).to_le_bytes());
                    p.extend_from_slice(&METHOD_ID.to_le_bytes());
                    conn.send(REGISTRY_ID, 0, &p)?;
                }
            } else if obj == METHOD_ID && opcode == 0 {
                let context = u32_at(&payload, 0)?;
                match contexts.iter_mut().find(|(c, _)| *c == context) {
                    Some(slot) => slot.1 = [0, 0],
                    None => contexts.push((context, [0, 0])),
                }
                current = Some(context);
                pending = None;
                report.write(true, 0, 0)?;
            } else if obj == METHOD_ID && opcode == 1 {
                let context = u32_at(&payload, 0)?;
                contexts.retain(|(c, _)| *c != context);
                conn.send(context, 0, &[])?;
                if Some(context) == current {
                    current = None;
                    pending = Some(Instant::now() + SETTLE);
                }
            } else if contexts.iter().any(|(c, _)| *c == obj) && opcode == 2 {
                let hint = u32_at(&payload, 0)?;
                let purpose = u32_at(&payload, 4)?;
                if let Some(slot) = contexts.iter_mut().find(|(c, _)| *c == obj) {
                    slot.1 = [hint, purpose];
                }
                if Some(obj) == current {
                    report.write(true, hint, purpose)?;
                }
            }
        }
        if let Some(p) = pending {
            if Instant::now() >= p {
                pending = None;
                if current.is_none() {
                    report.write(false, 0, 0)?;
                }
            }
        }
    }
}

pub fn main(_argv: Vec<OsString>) -> i32 {
    match run() {
        Ok(code) => code,
        Err((class, message)) => traceback(TOOL, class, &message),
    }
}
