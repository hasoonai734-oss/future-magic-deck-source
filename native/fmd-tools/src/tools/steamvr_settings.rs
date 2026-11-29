//! droiddeck-steamvr-settings apply|restore SETTINGS BACKUP: set the SteamVR preferences the
//! frame-only backend needs (async Vulkan on, motion smoothing off) and put the user's values back.
use crate::common::{exit_message, mkdir_parents, oserror, pathlib, py_str, read_text, with_name_suffix, write_new, ReadError};
use crate::pyjson::{dumps, loads, Dump, Object, Value};
use std::ffi::OsString;
use std::io::ErrorKind;
use std::path::Path;

const OVERRIDES: [(&str, bool); 2] = [("enableLinuxVulkanAsync", true), ("motionSmoothing", false)];

/// The Python exception classes this script handles, as their `str()`.
enum Error {
    Os(String),
    Value(String),
}

fn read(path: &Path) -> Result<Object, Error> {
    let text = match read_text(path) {
        Ok(t) => t,
        Err(ReadError::Os(_, ErrorKind::NotFound)) => return Ok(Object::new()),
        Err(ReadError::Os(m, _)) => return Err(Error::Os(m)),
        Err(ReadError::Decode(m)) => return Err(Error::Value(m)),
    };
    let settings = loads(&text).map_err(|e| Error::Value(e.0))?;
    match settings {
        Value::Object(o) if o.get("steamvr").is_none_or(|s| matches!(s, Value::Object(_))) => Ok(o),
        _ => Err(Error::Value("Invalid SteamVR settings object".into())),
    }
}

fn write(path: &Path, value: &Object) -> Result<(), Error> {
    if let Some(parent) = path.parent() {
        let parent = if parent.as_os_str().is_empty() { Path::new(".") } else { parent };
        mkdir_parents(parent, 0o700).map_err(|e| Error::Os(oserror(&e, Some(parent), None)))?;
    }
    let temporary = with_name_suffix(path, ".tmp").map_err(Error::Value)?;
    let mut text = dumps(&Value::Object(value.clone()), &Dump::indent(3));
    text.push('\n');
    write_new(&temporary, text.as_bytes(), 0o600, libc::O_NOFOLLOW).map_err(|e| Error::Os(oserror(&e, Some(&temporary), None)))?;
    std::fs::rename(&temporary, path).map_err(|e| Error::Os(oserror(&e, Some(&temporary), Some(path))))
}

fn saved_preferences(path: &Path) -> Result<Object, Error> {
    let check = || -> Result<Object, Error> {
        let backup = read(path)?;
        let values = match (backup.get("section"), backup.get("values")) {
            (Some(Value::Bool(_)), Some(Value::Object(v))) => v,
            _ => return Err(Error::Value("invalid backup object".into())),
        };
        for (key, _) in OVERRIDES {
            match values.get(key) {
                Some(Value::Array(entry)) if entry.len() == 2 && matches!(entry[0], Value::Bool(_)) => {}
                _ => return Err(Error::Value(format!("invalid saved preference: {key}"))),
            }
        }
        Ok(backup)
    };
    check().map_err(|e| match e {
        Error::Value(_) => Error::Value(format!(
            "Invalid preference backup {}; repair the saved section/values and retry restore. \
             The backup and current preferences have been preserved.",
            py_str(path.as_os_str())
        )),
        other => other,
    })
}

fn update(operation: &str, settings_path: &Path, backup_path: &Path) -> Result<(), Error> {
    let mut settings = read(settings_path)?;
    match operation {
        "apply" => {
            if backup_path.exists() {
                saved_preferences(backup_path)?;
            } else {
                let empty = Object::new();
                let section = settings.get("steamvr").and_then(Value::as_object).unwrap_or(&empty);
                let mut values = Object::new();
                for (key, _) in OVERRIDES {
                    let saved = vec![Value::Bool(section.contains(key)), section.get(key).cloned().unwrap_or(Value::Null)];
                    values.insert(key, Value::Array(saved));
                }
                let mut backup = Object::new();
                backup.insert("section", Value::Bool(settings.contains("steamvr")));
                backup.insert("values", Value::Object(values));
                write(backup_path, &backup)?;
            }
            let section = settings.setdefault("steamvr", Value::Object(Object::new())).as_object_mut().expect("validated");
            for (key, value) in OVERRIDES {
                section.insert(key, Value::Bool(value));
            }
            write(settings_path, &settings)
        }
        "restore" => {
            if !backup_path.exists() {
                return Ok(());
            }
            let backup = saved_preferences(backup_path)?;
            let values = backup.get("values").and_then(Value::as_object).expect("validated");
            let section = settings.setdefault("steamvr", Value::Object(Object::new())).as_object_mut().expect("validated");
            for (key, _) in OVERRIDES {
                let entry = values.get(key).and_then(Value::as_array).expect("validated");
                if entry[0].as_bool() == Some(true) {
                    section.insert(key, entry[1].clone());
                } else {
                    section.remove(key);
                }
            }
            if section.is_empty() && backup.get("section").and_then(Value::as_bool) == Some(false) {
                settings.remove("steamvr");
            }
            write(settings_path, &settings)?;
            std::fs::remove_file(backup_path).map_err(|e| Error::Os(oserror(&e, Some(backup_path), None)))
        }
        _ => Err(Error::Value("Expected apply or restore".into())),
    }
}

pub fn main(argv: Vec<OsString>) -> i32 {
    if argv.len() < 4 {
        return exit_message("Could not update SteamVR settings: list index out of range");
    }
    let operation = py_str(&argv[1]);
    match update(&operation, &pathlib(&argv[2]), &pathlib(&argv[3])) {
        Ok(()) => 0,
        Err(Error::Os(m) | Error::Value(m)) => exit_message(&format!("Could not update SteamVR settings: {m}")),
    }
}
