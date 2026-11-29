//! fmd-tools: Future Magic Deck guest helpers ported from Python (Test 22).
//!
//! One static multi-call binary. `fmd-tools <tool> [args...]`, or call it through a link or copy
//! named after the tool. Each tool keeps the exact behaviour of the Python script it replaces; the
//! Python original stays in /usr/local/lib/fmd-py as a fallback (see the shims in usr/local/bin).

use fmd_tools::tools;

use std::ffi::OsString;
use std::path::Path;

fn main() {
    fmd_tools::common::coerce_c_locale();
    let mut args: Vec<OsString> = std::env::args_os().collect();
    let invoked = args
        .first()
        .and_then(|a| Path::new(a).file_name().map(|n| n.to_string_lossy().into_owned()))
        .unwrap_or_default();
    let name = if tools::find(&invoked).is_some() {
        invoked
    } else {
        if args.len() < 2 {
            usage();
        }
        let tool = args.remove(1).to_string_lossy().into_owned();
        if tool == "--list" {
            for (name, _) in tools::TOOLS {
                println!("{name}");
            }
            std::process::exit(0);
        }
        tool
    };
    let Some(run) = tools::find(&name) else { usage() };
    // args[0] becomes the tool name, as the Python script saw its own path in sys.argv[0].
    args[0] = OsString::from(&name);
    std::process::exit(run(args));
}

fn usage() -> ! {
    eprintln!("usage: fmd-tools <tool> [args...]   (fmd-tools --list)");
    std::process::exit(2);
}
