//! fmd-tools library: the Rust ports of the Future Magic Deck guest helpers (Test 22) and the
//! Python-compatible helpers they share. The binary in main.rs dispatches to `tools::TOOLS`.
pub mod affinity;
pub mod common;
pub mod pyjson;
pub mod pyunicode;
pub mod pyurl;
pub mod pyzip;
pub mod signals;
pub mod vdf;
pub mod tools;
