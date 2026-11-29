//! droiddeck-library-perms: makes the user's game files and folders writable in every Steam
//! library, ~/Games and the store roots (Proton games fail to save into read-only files).
use crate::common::{decode_replace, env_or, pjoin, realpath};
use regex::Regex;
use std::ffi::OsString;
use std::os::unix::fs::{MetadataExt, PermissionsExt};
use std::path::{Path, PathBuf};

const S_IRWXU: u32 = 0o700;
const S_IRUSR_IWUSR: u32 = 0o600;

fn libraries(steam: &Path) -> Vec<PathBuf> {
    let mut paths = vec![steam.to_path_buf()];
    if let Ok(bytes) = std::fs::read(pjoin(steam, "steamapps/libraryfolders.vdf")) {
        let text = decode_replace(&bytes);
        let re = Regex::new(r#""path"\s+"([^"]+)""#).expect("regex");
        for c in re.captures_iter(&text) {
            paths.push(PathBuf::from(c[1].replace("\\\\", "\\")));
        }
    }
    let mut seen: Vec<PathBuf> = Vec::new();
    for path in paths {
        let real = realpath(&path);
        if !seen.contains(&real) {
            seen.push(real);
        }
    }
    seen
}

fn roots(home: &Path, steam: &Path, stores: &Path) -> Vec<(PathBuf, bool)> {
    let mut found = Vec::new();
    for library in libraries(steam) {
        for name in ["common", "compatdata"] {
            found.push((pjoin(&pjoin(&library, "steamapps"), name), name == "common"));
        }
    }
    found.push((pjoin(home, "Games"), false));
    if let Ok(entries) = std::fs::read_dir(stores) {
        for entry in entries.flatten() {
            if entry.file_type().map(|t| t.is_dir()).unwrap_or(false) {
                found.push((entry.path(), false));
            }
        }
    }
    found.into_iter().filter(|(p, _)| p.is_dir()).collect()
}

fn fix(path: &Path, meta: &std::fs::Metadata, wanted: u32) -> u64 {
    // SAFETY: geteuid has no preconditions.
    let euid = unsafe { libc::geteuid() };
    let mode = meta.mode();
    if meta.uid() != euid || mode & wanted == wanted {
        return 0;
    }
    match std::fs::set_permissions(path, std::fs::Permissions::from_mode((mode & 0o7777) | wanted)) {
        Ok(()) => 1,
        Err(_) => 0,
    }
}

fn tools_dir(name: &str) -> bool {
    // ^(Proton |Proton$|SteamLinuxRuntime|Steamworks Shared$) with Python's `$` (end, or before a final newline)
    let end = |rest: &str| rest.is_empty() || rest == "\n";
    name.starts_with("Proton ")
        || name.strip_prefix("Proton").is_some_and(end)
        || name.starts_with("SteamLinuxRuntime")
        || name.strip_prefix("Steamworks Shared").is_some_and(end)
}

fn walk(top: &Path, skip_tools: bool) -> u64 {
    let mut fixed = 0;
    let mut stack = vec![(top.to_path_buf(), true)];
    while let Some((directory, first)) = stack.pop() {
        let Ok(read) = std::fs::read_dir(&directory) else { continue };
        let entries: Vec<_> = read.flatten().collect();
        for entry in entries {
            let name = entry.file_name();
            if first && skip_tools && tools_dir(&name.to_string_lossy()) {
                continue;
            }
            let path = entry.path();
            let Ok(meta) = std::fs::symlink_metadata(&path) else { continue };
            if meta.is_dir() {
                fixed += fix(&path, &meta, S_IRWXU);
                stack.push((path, false));
            } else if meta.is_file() {
                fixed += fix(&path, &meta, S_IRUSR_IWUSR);
            }
        }
    }
    fixed
}

pub fn main(_args: Vec<OsString>) -> i32 {
    // SAFETY: nice has no memory preconditions; failure is ignored like the Python script.
    unsafe {
        libc::nice(19);
    }
    let home = PathBuf::from(env_or("HOME", "/root"));
    let steam = pjoin(&home, ".local/share/Steam");
    let stores = PathBuf::from(env_or("DROIDDECK_STORES_ROOT", "/mnt/droiddeck-stores"));
    let mut total = 0;
    for (top, skip_tools) in roots(&home, &steam, &stores) {
        let Ok(meta) = std::fs::metadata(&top) else { continue };
        let fixed = fix(&top, &meta, S_IRWXU) + walk(&top, skip_tools);
        if fixed > 0 {
            println!("droiddeck-library-perms: {}: {} made writable", top.display(), fixed);
        }
        total += fixed;
    }
    println!("droiddeck-library-perms: {total} files and folders made writable");
    0
}

#[cfg(test)]
mod tests {
    use super::tools_dir;

    #[test]
    fn tool_folders_match_like_the_python_regex() {
        for yes in ["Proton 9.0", "Proton", "Proton\n", "SteamLinuxRuntime_sniper", "Steamworks Shared"] {
            assert!(tools_dir(yes), "{yes:?}");
        }
        for no in ["ProtonX", "Proton9", "Steamworks Shared2", "Game", "proton 9"] {
            assert!(!tools_dir(no), "{no:?}");
        }
    }
}
