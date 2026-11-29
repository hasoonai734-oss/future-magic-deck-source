//! droiddeck-root [--check] command [arg ...]: run a command as root through the launcher's root
//! service (abstract Unix socket), passing stdin/stdout/stderr, the environment and the working
//! directory, forwarding signals, and exiting with the command's status.
use crate::common::{environ, py_strip, traceback};
use crate::pyjson::{decode_utf8, quote_os};
use std::ffi::OsString;
use std::io::{Read, Write};
use std::os::fd::AsRawFd;
use std::os::unix::ffi::{OsStrExt, OsStringExt};
use std::os::linux::net::SocketAddrExt;
use std::os::unix::net::{SocketAddr, UnixStream};
use std::sync::atomic::{AtomicBool, Ordering};

const TOOL: &str = "droiddeck-root";
const SOCKET_FILE: &str = "/etc/droiddeck/root-socket";
const FORWARDED: [i32; 6] = [libc::SIGHUP, libc::SIGINT, libc::SIGQUIT, libc::SIGUSR1, libc::SIGUSR2, libc::SIGTERM];

static PENDING: [AtomicBool; 65] = [const { AtomicBool::new(false) }; 65];

extern "C" fn on_signal(signum: i32) {
    if (0..65).contains(&signum) {
        PENDING[signum as usize].store(true, Ordering::SeqCst);
    }
}

fn socket_name() -> Result<Vec<u8>, (&'static str, String)> {
    let mut name = std::env::var_os("DROIDDECK_ROOT_SOCKET").unwrap_or_default().into_vec();
    if name.is_empty() {
        if let Ok(raw) = std::fs::read(SOCKET_FILE) {
            let text = decode_utf8(&raw).map_err(|m| ("UnicodeDecodeError", m))?;
            let text = text.replace("\r\n", "\n").replace('\r', "\n");
            name = py_strip(&text).as_bytes().to_vec();
        }
    }
    if name.is_empty() {
        name = b"com.droiddeck.launcher.root".to_vec();
    }
    Ok(name)
}

/// Send the "S" frame for every signal that arrived (CPython runs its handlers in signal order).
fn forward(sock: &mut UnixStream) {
    for (signum, pending) in PENDING.iter().enumerate().skip(1) {
        if pending.swap(false, Ordering::SeqCst) {
            let payload = signum.to_string();
            let mut frame = b"S".to_vec();
            frame.extend_from_slice(&(payload.len() as i32).to_be_bytes());
            frame.extend_from_slice(payload.as_bytes());
            let _ = write_all_retry(sock, &frame);
        }
    }
}

fn write_all_retry(sock: &mut UnixStream, mut data: &[u8]) -> std::io::Result<()> {
    while !data.is_empty() {
        match sock.write(data) {
            Ok(0) => return Err(std::io::ErrorKind::WriteZero.into()),
            Ok(n) => data = &data[n..],
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => {}
            Err(e) => return Err(e),
        }
    }
    Ok(())
}

/// `read_exact`: None on EOF; signals that interrupt it are forwarded and the read resumes.
fn read_exact(sock: &mut UnixStream, n: i64) -> std::io::Result<Option<Vec<u8>>> {
    let mut data = Vec::new();
    while (data.len() as i64) < n {
        let mut buf = vec![0u8; (n as usize - data.len()).min(1 << 20)];
        match sock.read(&mut buf) {
            Ok(0) => return Ok(None),
            Ok(k) => data.extend_from_slice(&buf[..k]),
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => forward(sock),
            Err(e) => return Err(e),
        }
    }
    Ok(Some(data))
}

/// `int(text)` for the exit status frame.
fn py_int(text: &str) -> Option<i64> {
    let t = py_strip(text);
    let (neg, digits) = match t.as_bytes().first() {
        Some(b'-') => (true, &t[1..]),
        Some(b'+') => (false, &t[1..]),
        _ => (false, t),
    };
    if digits.is_empty() || digits.starts_with('_') || digits.ends_with('_') || digits.contains("__") {
        return None;
    }
    let clean: String = digits.chars().filter(|c| *c != '_').collect();
    if !clean.chars().all(|c| c.is_ascii_digit()) {
        return None;
    }
    let v: i128 = clean.parse().unwrap_or(i128::MAX);
    let v = v.min(i64::MAX as i128) as i64;
    Some(if neg { -v } else { v })
}

fn run(argv: &[OsString]) -> Result<i32, (&'static str, String)> {
    if argv.len() < 2 || argv[1] == "-h" || argv[1] == "--help" {
        eprintln!("usage: droiddeck-root [--check] command [arg ...]");
        return Ok(2);
    }
    let name = socket_name()?;
    let connected = SocketAddr::from_abstract_name(&name).and_then(|addr| UnixStream::connect_addr(&addr));
    let mut sock = match connected {
        Ok(s) => s,
        Err(e) => {
            let msg = crate::common::oserror(&e, None, None);
            eprintln!("droiddeck-root: Future Magic Deck's root service is not reachable: {msg}");
            return Ok(126);
        }
    };
    if argv[1] == "--check" {
        return Ok(0);
    }
    let mut env = environ();
    env.retain(|(k, _)| !matches!(k.as_bytes(), b"LD_PRELOAD" | b"PROOT_FASTPATH" | b"DROIDDECK_ROOT_SOCKET") && !k.as_bytes().starts_with(b"PROOT_"));
    let cwd = std::env::current_dir().map(|p| p.into_os_string().into_vec()).unwrap_or_else(|_| b"/root".to_vec());
    let mut body = String::from("{\"argv\": [");
    for (i, a) in argv[1..].iter().enumerate() {
        if i > 0 {
            body.push_str(", ");
        }
        quote_os(a.as_bytes(), &mut body);
    }
    body.push_str("], \"env\": {");
    for (i, (k, v)) in env.iter().enumerate() {
        if i > 0 {
            body.push_str(", ");
        }
        quote_os(k.as_bytes(), &mut body);
        body.push_str(": ");
        quote_os(v.as_bytes(), &mut body);
    }
    body.push_str("}, \"cwd\": ");
    quote_os(&cwd, &mut body);
    body.push('}');
    let mut head = b"R".to_vec();
    head.extend_from_slice(&(body.len() as i32).to_be_bytes());
    send_with_fds(&sock, &head).map_err(|e| (crate::common::oserror_class(&e), crate::common::oserror(&e, None, None)))?;
    write_all_retry(&mut sock, body.as_bytes()).map_err(|e| (crate::common::oserror_class(&e), crate::common::oserror(&e, None, None)))?;
    // SAFETY: installing plain handlers that only store to atomics; no SA_RESTART, so blocking
    // reads return EINTR and the signal is forwarded from the main loop.
    unsafe {
        for signum in FORWARDED {
            let mut sa: libc::sigaction = std::mem::zeroed();
            sa.sa_sigaction = on_signal as *const () as usize;
            libc::sigemptyset(&mut sa.sa_mask);
            libc::sigaction(signum, &sa, std::ptr::null_mut());
        }
        libc::signal(libc::SIGTSTP, libc::SIG_IGN);
    }
    let mut status: i64 = 1;
    loop {
        forward(&mut sock);
        let head = match read_exact(&mut sock, 5) {
            Ok(Some(h)) => h,
            Ok(None) | Err(_) => break,
        };
        let kind = head[0];
        let n = i32::from_be_bytes([head[1], head[2], head[3], head[4]]) as i64;
        let payload = match read_exact(&mut sock, n) {
            Ok(Some(p)) => p,
            Ok(None) => Vec::new(),
            Err(e) => return Err((crate::common::oserror_class(&e), crate::common::oserror(&e, None, None))),
        };
        if kind == b'E' {
            eprintln!("droiddeck-root: {}", String::from_utf8_lossy(&payload));
        } else if kind == b'X' {
            let text = decode_utf8(&payload).map_err(|m| ("UnicodeDecodeError", m))?;
            let text = if text.is_empty() { "1" } else { text };
            status = py_int(text).ok_or_else(|| ("ValueError", format!("invalid literal for int() with base 10: {}", crate::common::py_repr(std::ffi::OsStr::new(text)))))?;
            break;
        }
    }
    forward(&mut sock);
    Ok((status & 0xFF) as i32)
}

fn send_with_fds(sock: &UnixStream, data: &[u8]) -> std::io::Result<()> {
    let fds: [i32; 3] = [0, 1, 2];
    let mut cmsg = [0u64; 8];
    let mut iov = libc::iovec { iov_base: data.as_ptr() as *mut _, iov_len: data.len() };
    // SAFETY: the msghdr points at live buffers; CMSG helpers lay out one SCM_RIGHTS message.
    unsafe {
        let mut msg: libc::msghdr = std::mem::zeroed();
        msg.msg_iov = &mut iov;
        msg.msg_iovlen = 1;
        msg.msg_control = cmsg.as_mut_ptr().cast();
        msg.msg_controllen = libc::CMSG_SPACE(12) as _;
        let c = libc::CMSG_FIRSTHDR(&msg);
        (*c).cmsg_level = libc::SOL_SOCKET;
        (*c).cmsg_type = libc::SCM_RIGHTS;
        (*c).cmsg_len = libc::CMSG_LEN(12) as _;
        std::ptr::copy_nonoverlapping(fds.as_ptr().cast::<u8>(), libc::CMSG_DATA(c), 12);
        loop {
            let n = libc::sendmsg(sock.as_raw_fd(), &msg, 0);
            if n >= 0 {
                break;
            }
            let e = std::io::Error::last_os_error();
            if e.kind() != std::io::ErrorKind::Interrupted {
                return Err(e);
            }
        }
    }
    Ok(())
}

pub fn main(argv: Vec<OsString>) -> i32 {
    match run(&argv) {
        Ok(code) => code,
        Err((class, msg)) => traceback(TOOL, class, &msg),
    }
}
