//! fmd-tools library: the Rust ports of the Future Magic Deck guest helpers (Test 22) and the
//! Python-compatible helpers they share. The binary in main.rs dispatches to `tools::TOOLS`.
pub mod common;
pub mod pyjson;
pub mod pyurl;
pub mod pyzip;
pub mod tools;
