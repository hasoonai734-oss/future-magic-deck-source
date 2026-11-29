//! systemd-run (the guest's /usr/local/bin/systemd-run): `--user` units cannot run without a user
//! systemd, so run the command directly (foreground for --scope/--wait/--pipe/--pty, otherwise
//! detached); everything else goes to the real /usr/bin/systemd-run.
use crate::common::{env_set, environ, exec, execvpe, traceback};
use std::ffi::{OsStr, OsString};
use std::os::unix::ffi::OsStrExt;

const TOOL: &str = "droiddeck-systemd-run";
const REAL: &str = "/usr/bin/systemd-run";
const VALUED: &[&str] = &[
    "-u", "--unit", "-p", "--property", "--description", "--slice", "-E", "--setenv", "--working-directory", "--uid", "--gid",
    "--nice", "-H", "--host", "-M", "--machine", "--on-active", "--on-boot", "--on-startup", "--on-unit-active",
    "--on-unit-inactive", "--on-calendar", "--path-property", "--socket-property", "--timer-property", "--service-type",
    "--shell", "--slice-inherit",
];

fn exec_real(args: &[OsString]) -> i32 {
    let mut argv = vec![OsString::from(REAL)];
    argv.extend_from_slice(args);
    let (class, msg) = exec(REAL.as_bytes(), &argv, None);
    traceback(TOOL, class, &msg)
}

fn partition(b: &[u8]) -> (&[u8], &[u8]) {
    match b.iter().position(|c| *c == b'=') {
        Some(i) => (&b[..i], &b[i + 1..]),
        None => (b, b""),
    }
}

pub fn main(argv: Vec<OsString>) -> i32 {
    let args = &argv[1..];
    if !args.iter().any(|a| a == "--user") {
        return exec_real(args);
    }
    let mut env = environ();
    let mut cwd: Option<Vec<u8>> = None;
    let mut foreground = false;
    let mut i = 0;
    while i < args.len() {
        let a = args[i].as_bytes();
        if a == b"--" {
            i += 1;
            break;
        }
        if !a.starts_with(b"-") {
            break;
        }
        let (name, inline) = partition(a);
        let name_s = std::str::from_utf8(name).unwrap_or("");
        let valued = VALUED.contains(&name_s);
        let value: &[u8] = if !inline.is_empty() {
            inline
        } else if valued && i + 1 < args.len() {
            args[i + 1].as_bytes()
        } else {
            b""
        };
        if (name == b"-E" || name == b"--setenv") && value.contains(&b'=') {
            let (k, v) = partition(value);
            env_set(&mut env, OsStr::from_bytes(k), OsStr::from_bytes(v));
        } else if name == b"--working-directory" {
            cwd = Some(value.to_vec());
        } else if matches!(name, b"--scope" | b"--wait" | b"-W" | b"--pipe" | b"-P" | b"-t" | b"--pty") {
            foreground = true;
        }
        i += if !inline.is_empty() || !valued { 1 } else { 2 };
    }
    let command = &args[i.min(args.len())..];
    if command.is_empty() {
        return exec_real(args);
    }
    if let Some(dir) = cwd.filter(|d| !d.is_empty()) {
        if let Err(e) = std::env::set_current_dir(OsStr::from_bytes(&dir)) {
            return traceback(TOOL, crate::common::oserror_class(&e), &crate::common::oserror(&e, Some(std::path::Path::new(OsStr::from_bytes(&dir))), None));
        }
    }
    if foreground {
        let (class, msg) = execvpe(command[0].as_bytes(), command, &env);
        return traceback(TOOL, class, &msg);
    }
    // SAFETY: single-threaded here; the child only calls async-signal-safe functions before exec.
    let pid = unsafe { libc::fork() };
    if pid < 0 {
        let e = std::io::Error::last_os_error();
        return traceback(TOOL, crate::common::oserror_class(&e), &crate::common::oserror(&e, None, None));
    }
    if pid == 0 {
        // SAFETY: plain syscalls in the forked child.
        unsafe {
            libc::setsid();
            let null = libc::open(c"/dev/null".as_ptr(), libc::O_RDWR | libc::O_CLOEXEC);
            if null >= 0 {
                libc::dup2(null, 0);
            }
        }
        execvpe(command[0].as_bytes(), command, &env);
        // SAFETY: leave the child without running the parent's exit handlers.
        unsafe { libc::_exit(127) };
    }
    0
}
