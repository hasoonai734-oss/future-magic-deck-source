//! droiddeck-gpu-window: runs a program inside gamescope's nested X server on the desktop and
//! advertises a compositing manager first (so GTK draws client-side decorations), keeping that X
//! connection open for the program's lifetime. Without an X display it simply execs the program.
use std::ffi::{CString, OsString};
use std::os::unix::ffi::OsStrExt;
use std::sync::atomic::{AtomicI32, Ordering};
use x11rb::connection::Connection;
use x11rb::protocol::xproto::{AtomEnum, ConnectionExt, CreateWindowAux, PropMode, WindowClass};
use x11rb::rust_connection::RustConnection;
use x11rb::wrapper::ConnectionExt as _;

fn advertise_compositing() -> Result<RustConnection, Box<dyn std::error::Error>> {
    let (conn, screen_num) = RustConnection::connect(None)?;
    let root = conn.setup().roots.get(screen_num).ok_or("no screen")?.root;
    let atom = |name: &str| -> Result<u32, Box<dyn std::error::Error>> {
        Ok(conn.intern_atom(false, name.as_bytes())?.reply()?.atom)
    };
    let manager = atom(&format!("_NET_WM_CM_S{screen_num}"))?;
    if conn.get_selection_owner(manager)?.reply()?.owner == 0 {
        let owner = conn.generate_id()?;
        // XCreateSimpleWindow(display, root, 0, 0, 1, 1, border 0, border pixel 0, background 0)
        conn.create_window(0, owner, root, 0, 0, 1, 1, 0, WindowClass::COPY_FROM_PARENT, 0,
            &CreateWindowAux::new().background_pixel(0).border_pixel(0))?;
        conn.set_selection_owner(owner, manager, 0u32)?;
    }
    let extents = atom("_GTK_FRAME_EXTENTS")?;
    let supported = atom("_NET_SUPPORTED")?;
    // PropModeAppend (2), format 32, one ATOM
    conn.change_property32(PropMode::APPEND, root, supported, AtomEnum::ATOM, &[extents])?;
    conn.get_input_focus()?.reply()?; // XSync
    Ok(conn)
}

static CHILD: AtomicI32 = AtomicI32::new(0);

extern "C" fn forward(sig: libc::c_int) {
    let pid = CHILD.load(Ordering::SeqCst);
    if pid > 0 {
        // SAFETY: kill is async-signal-safe.
        unsafe {
            libc::kill(pid, sig);
        }
    }
}

fn exec(program: &[OsString]) -> i32 {
    let c: Vec<CString> = program.iter().map(|a| CString::new(a.as_bytes()).unwrap_or_default()).collect();
    let mut ptrs: Vec<*const libc::c_char> = c.iter().map(|a| a.as_ptr()).collect();
    ptrs.push(std::ptr::null());
    // SAFETY: ptrs is a NULL-terminated array of valid C strings that outlive the call.
    unsafe {
        libc::execvp(ptrs[0], ptrs.as_ptr());
    }
    let err = std::io::Error::last_os_error();
    eprintln!("droiddeck-gpu-window: {}: {err}", program[0].to_string_lossy());
    1
}

pub fn main(args: Vec<OsString>) -> i32 {
    if args.len() < 2 {
        eprintln!("usage: droiddeck-gpu-window <program> [args...]");
        return 1;
    }
    if let Some(wsi) = std::env::var_os("DD_GPU_CHILD_WSI") {
        std::env::remove_var("DD_GPU_CHILD_WSI");
        if wsi.is_empty() {
            std::env::remove_var("MESA_VK_WSI_DEBUG");
        } else {
            std::env::set_var("MESA_VK_WSI_DEBUG", wsi);
        }
        std::env::set_var("SDL_VIDEODRIVER", "x11");
    }
    if std::env::var_os("GTK_CSD").is_none() {
        std::env::set_var("GTK_CSD", "1");
    }
    let program = &args[1..];
    let _connection = match advertise_compositing() {
        Ok(conn) => conn,
        Err(_) => return exec(program),
    };
    let mut child = match std::process::Command::new(&program[0]).args(&program[1..]).spawn() {
        Ok(child) => child,
        Err(err) => {
            eprintln!("droiddeck-gpu-window: {}: {err}", program[0].to_string_lossy());
            return 1;
        }
    };
    CHILD.store(child.id() as i32, Ordering::SeqCst);
    for sig in [libc::SIGTERM, libc::SIGINT, libc::SIGHUP] {
        // SAFETY: installing an async-signal-safe handler.
        unsafe {
            libc::signal(sig, forward as extern "C" fn(libc::c_int) as libc::sighandler_t);
        }
    }
    let status = loop {
        match child.wait() {
            Ok(status) => break status,
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(_) => return 1,
        }
    };
    use std::os::unix::process::ExitStatusExt;
    match (status.code(), status.signal()) {
        (Some(code), _) => code,
        (None, Some(sig)) => 128 + sig,
        _ => 1,
    }
}
