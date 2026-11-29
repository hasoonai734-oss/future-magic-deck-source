//! The ported tools. Each entry runs the tool with its argv (argv[0] = tool name) and returns the exit status.
use std::ffi::OsString;

pub mod gpu_window;
pub mod ime;
pub mod library_perms;
pub mod open_url;
pub mod root;
pub mod steam_preapply;
pub mod steamvr_settings;
pub mod systemd_run;

pub type Tool = fn(Vec<OsString>) -> i32;

pub const TOOLS: &[(&str, Tool)] = &[
    ("droiddeck-gpu-window", gpu_window::main),
    ("droiddeck-ime", ime::main),
    ("droiddeck-library-perms", library_perms::main),
    ("droiddeck-open-url", open_url::main),
    ("droiddeck-root", root::main),
    ("droiddeck-steam-preapply", steam_preapply::main),
    ("droiddeck-steamvr-settings", steamvr_settings::main),
    ("droiddeck-systemd-run", systemd_run::main),
];

pub fn find(name: &str) -> Option<Tool> {
    TOOLS.iter().find(|(n, _)| *n == name).map(|(_, t)| *t)
}
