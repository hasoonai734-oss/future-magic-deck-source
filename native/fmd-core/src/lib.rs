//! Future Magic Deck core (Test 18): Steam text parsers and screen-reader text cleaning in Rust,
//! called from Kotlin over JNI. Pure functions on UTF-16; the JNI layer is in [`jni_api`].
// No unsafe code anywhere except the exported JNI symbols (#[no_mangle] counts as unsafe_code).
#![deny(unsafe_code)]
#![cfg_attr(not(test), deny(clippy::unwrap_used, clippy::expect_used))]

pub mod binfmt;
pub mod decide;
pub mod focus;
#[allow(unsafe_code)]
pub mod jni_api;
pub mod prefetch;
pub mod proto;
pub mod text;
pub mod vdf;

/// Bumped whenever a function's contract changes; Kotlin refuses a library with another version.
pub const ABI_VERSION: i32 = 3;
