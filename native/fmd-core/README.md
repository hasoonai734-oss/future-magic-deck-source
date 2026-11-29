# fmd-core

Future Magic Deck's Rust core (Test 18): Steam VDF/ACF/toolmanifest text parsers, the installdir traversal
guard, the Steam client download progress parse, and screen-reader text cleaning. Kotlin calls it through
`com.droiddeck.launcher.core.FmdCore` and falls back to its own implementation when the library is missing.

```sh
. /workspace/fmd/rust/env.sh                     # CARGO_HOME/RUSTUP_HOME under /workspace/fmd/rust
cargo test --release                              # unit + proptest (PROPTEST_CASES=1000000 for a long run)
cargo clippy --all-targets --release -- -D warnings
cargo audit && cargo deny check
MIRIFLAGS=-Zmiri-disable-isolation PROPTEST_CASES=40 cargo +nightly miri test
cargo +nightly fuzz run -O focus <corpus> -- -max_total_time=900
cargo ndk --target arm64-v8a --platform 26 -o out build --release   # Gradle: :app:buildFmdCore
```
