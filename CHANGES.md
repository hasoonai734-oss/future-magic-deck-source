# Future Magic Deck — Changes

Future Magic Deck is a local, accessibility-first fork of **DroidDeck** (GPL-3.0,
https://github.com/Droid-Deck/DroidDeck). It is built so a blind user running a
screen reader (e.g. Jieshuo on Android, Orca inside the Linux session) can operate
the launcher and reach Steam Gaming Mode without sighted help. The screen reader is
treated as a first-class part of the product, not an add-on.

This fork is GPL-3.0 like upstream. See `LICENSE` and `NOTICE`. The app is
published as "Future Magic Deck" by Future Magic (id `com.futuremagic.deck`). The Kotlin package namespace was left as
`com.droiddeck.launcher` to avoid a large mechanical rename.

Imported from DroidDeck upstream commit
`9db80cebd9607fe359b38f5b3ac83aa5420789e8` (+ MaliBridge `64a3f22`).

---

---

---

---

## Future Magic Deck 0.1 Test 21 (versionName `0.1-test21`, versionCode 39)

Pre-launch hardening: repeated full test suites, Android lint, fuzzing, release checks, and a new release signing key. The bug log with severities is in `/workspace/fmd/t21/bugs.md`, and the summary is in `/workspace/prelaunch-report.md`.

- **New release key (A20 rotation, approved by Hussain).** Release builds are signed with a fresh Future Magic key (RSA 4096, alias `futuremagicdeck`, signer SHA-256 `a3d4229f…94b1`). It is wired through `gradle/release-signing.gradle`; the key and password live outside the repo. A release build fails if the key is missing, and never falls back to the public test key; `keystore/testkey.p12` now signs debug builds only. `keystore/release-signer.sha256` pins the new signer for the updater. The shortcuts companion is signed with the same key, so ShortcutsRelay still trusts it. This is not a lineage rotation, so old test builds must be uninstalled once.
- **Crash fixes on Android 9–12** (lint NewApi):
  - launching an Android app from Home on Android 9–10 (`Activity.getDisplay`);
  - session network state on Android 9 (`LinkProperties.getMtu`);
  - root processes on Android ≤12 (`OutputStream.nullOutputStream`);
  - XREAL route check on Android 9 (`RouteInfo.hasGateway`);
  - the dev-harness agent call (`ContentResolver.call(String…)`).
- **Licensing.** The GPL-3.0 text, NOTICE (now with a Corresponding Source statement) and the MaliBridge licence ship in the APK under `assets/licenses/`.
- **Redistributables.** A cached redist list with the same mtime as the manifest is reused instead of triggering a full re-search (coarse timestamps).
- **Spanish (Latin America).** Fixed stray backslashes around names in 10 strings.
- **Tests.**
  - The three "flaky" Python tests actually failed whenever the suite was started with nohup or `&` (SIGINT/SIGHUP ignored); they now reset the signal dispositions.
  - Fixed the stale screen-reader test.
  - New `IntentFuzzTest`: random intents and deep links against the exported FrontEndActivity surface.
- **Lint.** `app/lint.xml` turns off the AndroidX Compose library checks, which crash on Kotlin 2.1 metadata, so the core lint can run.

## Future Magic Deck 0.1 Test 20 (versionName `0.1-test20`, versionCode 38)

Tensor G5/G6 (PowerVR) support matched to the real GPUs, and Future Magic Deck naming. Sources: `/workspace/tensor-g5-g6-report.md`.

- **Detection.** Tensor mode now separates Mali Tensor (G1–G4) from PowerVR G5 (DXT-48-1536) and G6 (CXTP-48-1536) using three signals:
  - the SoC model;
  - the GPU renderer string ("PowerVR D-Series DXT…" / "PowerVR C-Series CXTP…");
  - the Vulkan vendor ID 0x1010 with device IDs 0x71061212 / 0x70061042, taken from vulkan.gpuinfo.org reports #51806 and #53788.

  If Build names and the Vulkan GPU disagree, the GPU wins. Codename tokens now match whole words, so "malibu" is never read as "mali". Qualcomm and other vendors are left alone.
- **PowerVR plan.**
  - Records that both GPUs have no BC texture support (textureCompressionBC = false). BC decode in the hybris layer stays on.
  - Cites the missing ray tracing and VK_EXT_mutable_descriptor_type behind `nodxr`.
  - Lists the missing float64, geometry streams and viewport-index features.
  - Flags drivers older than 1.662.3024 (no graphics pipeline library / robustness2). Settings → Device mode shows an Arabic/English notice for them.
  - Raising D3D11 to FL 11_1 is recorded as speculative and is not applied.
  - The Mali and Snapdragon plans are unchanged.
- **Naming.** These user-visible texts now say "Future Magic Deck" instead of DroidDeck:
  - Xbox player texts;
  - boot movie names;
  - Wireless debugging pairing name;
  - Linux shell title;
  - device info and diagnostics headers;
  - Syncthing and compositor messages;
  - clipboard label;
  - the software-restore notifications.

  The GPL attribution ("Based on DroidDeck"), upstream repo/component names (DroidDeck-Proton, DD-Turnip …), file names and IDs, the guest host name and the agent's internal brief are unchanged.
- **Tests.** `TensorPowerVrTest`, `TensorPowerVrProbeTest`.

## Future Magic Deck 0.1 Test 19 (versionName `0.1-test19`, versionCode 37)

Jieshuo fast navigation read numbers like "1-0-0-1-2" instead of names on the Steam launch and session screens.

- **Root cause.** A dump of the real AccessibilityNodeInfo tree showed it. Compose does not put a button's words on
  the button's own node; they sit on child nodes, and Compose also adds an extra role node ("Button") that has no
  name. TalkBack builds a name from the children. Jieshuo's "read the index when a control has no label" reads the
  node's tree position instead. On the "Starting Steam" screen the Cancel (B) control was such a node.
  - Other unnamed stops found by the audit:
    - the session menu's double-tap corner (a node with only a test tag);
    - the full-screen session overlay host (focusable, no name);
    - pad elements with blank names from imported layouts.
- **Fix: `a11y/A11yScrub`.** A forwarding accessibility delegate and node-provider wrapper, installed on every
  activity window (app lifecycle) and on Compose dialogs/popups (FocusGlideHost/FocusGlideWindow). Every node handed
  to a screen reader is cleaned up as follows:
  - Machine codes are removed from name fields.
  - An unnamed control is named from the words it contains (merged Compose semantics, or child views). Its role
    class is carried over. It falls back to its role name ("Button", "Slider", "Progress").
  - Unnamed scroll containers and inactive containers are marked not important.
  - Unnamed inactive leaves (decoration, touch-only zones, Compose's role nodes) are hidden.
  - Announcement and event text that is only a code is dropped.
- **Source fixes:**
  - DrawerCornerTap is a named button with a click action.
  - The session overlay ComposeView is not important (its content still is).
  - Pad element names fall back to the control's name.
  - `A11yCues.announce` ignores codes.
- **Agent:**
  - `steam-focus` reads a focused Steam main menu / Quick Access window first.
  - It drops code-only names and values.
- **Tests:**
  - `JieshuoIndexTest` (Robolectric): walks the real node tree for LoadingOverlay, the drawer corner, Compose
    buttons and plain views. It shows the raw tree had unnamed nodes and the scrubbed tree has none.
  - `tools/tests/test_fmd_test19.py`.

## Future Magic Deck 0.1 Test 18 (versionName `0.1-test18`, versionCode 36)

First Rust in Future Magic Deck: `native/fmd-core` builds `libfmd_core.so` (arm64-v8a, cargo-ndk, 16 KB aligned).

- Ported to Rust: the Steam text parsers (`SteamStorage.parseManifest` / `sizeOnDisk` / `compatMappings` / `compatToolName`,
  `CompatToolPrune.parseRequireToolAppId`), the installdir guard (lexical half of `CompatToolInventory.safeCommonDir`),
  `SteamClientPrefetch.parse` with its clamping, and `SteamFocusLabel.clean` / `isCode`.
- Same java.util.regex meaning, hand-written; UTF-16 in and out over JNI so lengths and lone surrogates match Kotlin.
- `FmdCore` (Kotlin) calls Rust when the library loads; otherwise, or on any failure, the Kotlin code runs (logged once).
  Hidden switch: preference `fmd_core/force_kotlin`, or an empty `fmd-core-kotlin` file in Android/data/com.futuremagic.deck/files.
- Panics are caught at the JNI boundary (`catch_unwind`); no unsafe code besides the exported symbols (`#![deny(unsafe_code)]`).
- Bugs found by the new fuzzing, fixed in both versions: focus text could join two lone surrogates into a new
  (possibly invisible) character; it could end in a space at the 300-character limit. The prefetch parse is now linear.
- Tests: cargo test, proptest, cargo-fuzz targets, miri, `FmdCoreParityTest` (Rust == Kotlin on the test corpora,
  generated and mutated input), `FmdCoreBenchTest` (FMD_BENCH=1). Gradle: `buildFmdCore`, `buildFmdCoreHost`, `-PskipFmdCore=true`.

## Future Magic Deck 0.1 Test 17 (versionName `0.1-test17`, versionCode 35)

Audit 2: a second full review for bugs and security problems, with a deep look at Tensor mode (see audit2-report.md).

- Security (Medium): compat-tool `installdir` from .acf manifests is confined to steamapps/common (`CompatToolInventory.safeCommonDir`); a crafted "../.." could make layer removal delete outside it.
- Security (Low): ShortcutsRelay also requires the companion to be signed with our key, not only named like it.
- Tensor: Turnip is refused as the display driver on Mali/PowerVR at `TurnipDriver.choose()` (`TensorMitigations.guardDisplayDriver`).
- Tensor: Snapdragon codenames match whole words ("sun" no longer matches "samsung"); the build probe is cached.
- Tensor: the thermal game cap is fixed when the session starts (`GamingMode.sessionTensorCap`).
- Tensor: invalid DXVK key `d3d9.maxFeatureLevel` removed; a missing PanVK pair recommends the phone's own driver (`recommendedPair`).
- Bug: `droiddeck-rootfs-prune --root /` pruned nothing.
- Bug: Steam client download progress parse clamps huge numbers.
- Bug: Steam focus text drops LRM/RLM/ZWSP so direction-marked tree indexes are still treated as codes.
- Tests: Audit2Test (fuzz of ProtoMessage, parsePending, prefetch, focus text, installdir), ShortcutsRelayTest foreign key, tools/tests/test_fmd_test17.py.

## Future Magic Deck 0.1 Test 16 (versionName `0.1-test16`, versionCode 34)

On top of Test 15. Two bugs from the tester.

**Jieshuo read "1-0-1-0-2" in Steam.** Big Picture is pixels in one SurfaceView, and the surface (plus the 1×1
`KeyboardHost` IME proxy) had no accessible name, so Jieshuo's "read the index when a control has no label" spoke
their tree position. The surface is now always labelled; while a screen reader is on and Steam's UI has focus,
`SteamFocusReader` polls the guest agent's new `steam-focus` request (Big Picture's `document.activeElement`:
aria-label / labelledby / label / alt / title / text, role, value, checked, selected) and puts the result on the
surface (`SteamFocusLabel`: codes never read, role fallback, unnamed decorative nodes skipped, Arabic kept).
`KeyboardHost` is `IMPORTANT_FOR_ACCESSIBILITY_NO`.

**"Getting ready · 50%" stuck.** First-run "Install recommended" (Test 12) rechecked without `finish(PROTON)`, so
its last report stayed ACTIVE (runtime 20 + layers 30 = 50%, Play disabled). It now finishes the step, and
`Onboarding.recheck` drops any ready step nothing is installing. Stall watchdog: no progress for 3 min shows "Not
moving", names the step and enables Play; a Steam-client prefetch with no progress for 10 min is cancelled (the
session resumes it). The button names the current step and is announced on step changes and every 10%.

Tests: `SteamFocusLabelTest` (10), `OnboardingStallTest` (7), `tools/tests/test_fmd_test16.py` (9).

---

## Future Magic Deck 0.1 Test 15 (versionName `0.1-test15`, versionCode 33)

On top of Test 14. Steam Gaming Mode polish and a full native rebuild from 0.7.11 sources.

**Natives.** gamescope 3.16.29 with every patch in `tools/gamescope/patches`, including 0.7.11's
`0141-nested-mouse-moves-when-touch-is-disabled` (clicks no longer land at (0,0) in games for which Steam picks
the Disabled touch mode). Upstream's pinned `gamescope-3.16.29-1a29c65d` predates that patch, so this build uses
`build-in-arch.sh` on Arch Linux ARM. The x86_64/i386 session libraries are rebuilt in Debian bullseye (glibc 2.31,
like upstream's recipe).

**Gaming Mode review.**
- Reader game gate: gamescope gives Steam's own windows app id 769, and `GAMESCOPE_FOCUSED_APP` is the app
  holding input focus. The gate took 769 for a game, so Orca was paused in Big Picture and in the Quick Access
  menu opened over a game. 769 now reads.
- Unsupported-feature notes: Steam sessions run with `LANG=C.UTF-8`, so the note was always English; the app
  language now comes from `DD_STEAM_LANGUAGE`. Each feature has its own sentence. The Orca D-Bus call has a 2 s
  timeout and runs detached, so a paused Orca no longer holds Steam's helper call for up to 25 s.
- Restart-loop guard: after 3 restarts in 2 minutes it now turns Gaming Mode off for the rest of the session (the
  SteamOS environment and the helper stubs too, not only `-steampal`), says so through the reader, and keeps its
  log to 10 lines.
- A running session keeps the Gaming Mode plan it started with. The guest's environment is fixed at start, so a
  change to the setting or the device mode during a session no longer changes the Tensor caps or Smart thermal.
- Tensor Gaming Mode keeps HDR off on the phone's compositor too (it was only off in gamescope), and the
  in-session HDR switch no longer turns it back on.
- The settings text no longer lists speaker settings, which have no stub.

Tests: `tools/tests/test_gaming_mode_t15.py` (13), `GamingModeSessionTest` (3).

## Future Magic Deck 0.1 Test 14 (versionName `0.1-test14`, versionCode 32)

Recovered 2026-11-29. Test 14 was never published, so it was re-implemented from its release notes, the progress log
and the audit ledger. It is merged onto upstream DroidDeck 0.7.11 (merge commit, history kept).

### Upstream DroidDeck 0.7.11
- Merged with a three-way merge against the imported base (9db80ce); conflicts in build.gradle (FMD version kept),
  GameThreadHints (FMD power saving kept, upstream SocNames.model()) and FrontEndActivity (FMD compat-layer check
  wrapped around upstream's launch coordinator).

### Review of Future Magic additions against 0.7.11
- Compatibility layers: DroidDeck-Bionic is known (offered only with no-proot, never needs sniper); clearer,
  translatable messages (busy, cancelled, not installed, offline, try again).
- Thermal monitoring keeps running in picture-in-picture (stops in onStop, not onPause).
- Tensor probe reads the SoC the way upstream does (SocNames.model()).
- Box64: a missing Box64 never locks a game onto Box64 (back to FEX); stop signals from Steam reach the game and are not
  treated as FEX crashes; the Box64 install checks a sha256 when one is given and is atomic; the staged pack is
  refreshed when an app update ships a new one.

### Audit fixes (see docs in /workspace/audit-full-report.md)
- A01 VR layer extension list allocated once and checked. A02–A04 AAudio sink retries a failed reopen without stalling,
  leaking or dereferencing a missing stream. A05 DirectAudio relay restart cannot respawn after stop.
- A06 battery/background savers wait while a Steam download keeps the session awake (re-checked every minute).
- A07/A08 Steam UI accessibility script: rescans coalesced to one per 150 ms, one shared AudioContext, toast chimes at
  most every 1.5 s and none for toasts already on screen. A09 stop signals are not early failures.
- A10 rootfs prune keeps locale-archive and the localedef sources for en/ar; never follows links out of a deleted folder.
- A11 cleanup log bounded (256 KiB). A12 typed text is never cut inside a surrogate pair. A13 keeping the Steam token is
  opt-in, and "Steam is not running" is said honestly. A14 protobuf length and response size bounds, password bytes
  wiped. A16 files/datastore hidden from the Files app. A18 one cleanup pass at a time. A21 Box64 build stamp.
- A20 (public test signing key) is not changed: that is the owner's decision.

### New: Steam Gaming Mode (Settings → Overview, off by default)
- Off: Steam starts exactly as in Test 13. On: SteamOS Gaming Mode switches (-steampal and the gamescope-session
  environment); Orca, the reader pad and sound cues keep working.
- SteamOS helpers for things a phone does not have (OS/BIOS/dock updates, fan/power limits) do nothing and say once,
  through Orca, "Your phone does not have this feature." Checks stay silent.
- Restart-loop guard: three Steam restarts within two minutes drop Gaming Mode for the rest of the session.
- Tensor mode + Gaming Mode: 60 fps cap, HDR off, Steam UI without GPU compositing, Smart thermal forced on.
  Snapdragon unchanged. Not tested on a Pixel.

### New: Switch to Desktop
- From Steam's power menu (upstream steamos-session-select) or the new Settings button. If the KDE Plasma pack is not
  installed the app asks first and shows the download size.
- Orca runs on the desktop while the app's screen reader switch is on (droiddeck-desktop-reader via Plasma autostart).
- "Return to Gaming Mode" has an Arabic name.

### Second review
- shellcheck (warning level) and pyflakes clean on the Future Magic scripts; reports in /workspace/fmd/static.
- Fixes: Steam config VDF tokenizer no longer overflows the stack on long strings; a cancelled Steam sign-in is not
  reported as a network error; a FEX update failure stamped in the future no longer locks updates out; the screen
  reader ignores a request file that is not a JSON object and survives a damaged Orca settings file; a damaged Box64
  choice file is forgotten instead of crashing the launch (found by the new fuzz test).
- New tests: FmdParserFuzzTest, GamingModeTest, ProtoTest, CompatToolCleanupTest, Box64ComponentTest,
  test_fmd_fuzz.py, test_gaming_mode.py, test_fmd_test14.py, test_aaudio_sink_reopen.py.

## Future Magic Deck 0.1 Test 13 (versionName `0.1-test13`, versionCode 31)

Recovered 2026-11-29 (real sources for TensorMitigations and DeviceMode/DeviceModeProbe; the rest rewritten from the
published Test 13 build).

### Device mode (Settings → Device mode)
- Snapdragon mode (default) keeps the Adreno/Turnip path unchanged. Tensor mode is an opt-in, experimental profile for
  Google Pixel phones; the app only suggests it ("This phone looks like a Tensor device") and never switches by itself.
- Tensor mode: Mesa/DXVK shader caches on and capped (512 MB on 8 GB phones), 2 DXVK compiler threads, VKD3D feature
  level 11_0 (PowerVR) / 11_1 (Mali), single queue, no DXR, PulseAudio 60 ms, game threads on mid+big cores,
  a 60 fps game cap (on top of Power saving / Smart thermal, which keep their saved values), D3D9 single-sample on PowerVR.
- 16 KB memory pages: Tensor mode prefers Box64 (FEX expects 4 KB) unless the player picks FEX.
- Drivers: PanVK/Venus/MaliBridge on Mali, the phone's PowerVR driver on G5/G6; Turnip is never picked, and choosing
  Tensor mode clears a Turnip Android-driver pick.
- Everything goes under the player's own values: per-game and shared environment and DXVK options always win.
- SoC names now include Google Tensor G1–G6.

## Future Magic Deck 0.1 Test 12 (versionName `0.1-test12`, versionCode 30)

Recovered 2026-11-29 (rewritten from the published Test 12/13 builds; real sources for CompatToolPrune,
CompatToolCleanup, CompatToolInventory and CompatLayersState; `steam-compatibility` restored verbatim from Test 12).

### Compatibility layers, chosen by the player (Settings → Storage → Compatibility layers)
- No Proton or Steam Linux Runtime is bundled or fetched silently any more: first run offers "Install recommended"
  (ARM64 Proton + sniper) or "Skip for now"; DroidDeck-Proton is no longer prefetched or auto-installed when missing.
- The manager lists Proton and Steam Linux Runtime versions with size, Default and Recommended tags; Install,
  Remove (not during a session) and Set as default, with progress in a polite live region and spoken results.
- Starting a Steam/added game whose Proton (or the runtime that Proton needs) is missing asks "Install and play" / "Not now".
- `steam-compatibility` downloads only FEX by itself; other layers come from `droiddeck-compat/pending-installs.json`,
  queued by the app and cleared once Steam reports them installed.

### Safe cleanup
- "Remove old Proton & runtimes" keeps the newest numbered Proton, Experimental/Hotfix, ARM64/custom Proton, anything a game
  maps, the default, a running session's tool and the runtime each kept Proton requires (`CompatToolPrune`).
- Optional automatic cleanup when the launcher opens (off by default); Storage → Clean up uses the same rules.

### Also
- Settings → Heat & battery group is now shown in Settings (Test 11 wiring).

## Future Magic Deck 0.1 Test 11 (versionName `0.1-test11`, versionCode 29)

Recovered 2026-11-28 (rewritten from the published Test 11/13 builds; scripts restored verbatim from Test 11).

### Quieter reader, Steam menu sounds
- Pad presses no longer speak button names over Orca; Steam Deck style sounds (move, back, select, Guide, QAM)
  play for the first pad instead (`a11y/PadSoundCues.kt`, `res/raw/nav_*.wav`; Settings → Power & startup, on by default).
- Orca no longer echoes keys or "B button"/"D-pad" names (`droiddeck-screenreader`); Steam's button legends are hidden
  from the reader and Steam UI sounds are enabled (`droiddeck-steam-compat`).

### Heat and battery (Settings → Heat & battery)
- Steam menu frame rate 60 / 30 / off (default 60) while Big Picture is in front.
- Power saving (off): 30 fps cap, no game-thread boost, no low-latency Wi-Fi/input, slower Orca focus polling.
- Smart thermal (off): steps the cap 60 → 45 → 30 above 40 °C (or high thermal headroom), back up below 37 °C,
  announced once. Android's moderate/severe thermal status caps at 60/30.
- Code: `ThermalPolicy`, `SmartThermalController`, `ThermalMonitor`, `ThermalSettings`.

### Controllers
- Bluetooth/USB reconnect keeps the slot with a clean state; a real pad connecting releases every on-screen hold.

### Box64 fallback
- FEX stays primary; a game that fails or dies in its first 12 s is relaunched with Box64 and remembered per game,
  announced once (Arabic/English). Per-game Auto / FEX / Box64 in game settings (`DROIDDECK_EMU`).
  `droiddeck-box64-install` installs Box64 on demand.

### Storage prune
- One-time prune after runtime extract and at session staging (`RootfsPrune.kt`, `droiddeck-rootfs-prune`):
  other locales, docs/man pages, catalogs and eSpeak voices. Orca, speech-dispatcher, eSpeak and fonts stay.

## Future Magic Deck 0.1 Test 10 (versionName `0.1-test10`, versionCode 28)

Recovered 2026-11-28 (rewritten from the published Test 10/13 builds).

### Screen-reader mode for the on-screen pad
- While Jieshuo/TalkBack touch exploration is on, every on-screen control is its own accessibility node:
  double-tap presses (100 ms tap), custom actions Hold / Release, D-pad directions as separate nodes,
  sticks with eight directions, Nudge, Neutral and L3/R3 click, and a Release all action.
- Swipe order: D-pad, face buttons, shoulders/triggers, Steam/Guide, QAM, sticks. Targets are 15% larger.
- The pad is announced once when shown, not on every press, so it does not talk over Orca.
- Finger play is unchanged when no reader is exploring. Hint about Jieshuo Passthrough in On-screen controls.
- Code: `ui/PadA11y.kt`, `InputSurfaceView`, `OnScreenControls`; tests `PadA11yTest`.

## Future Magic Deck 0.1 Test 9 (versionName `0.1-test9`, versionCode 27)

Recovered 2026-11-28 after the build machine lost the working repo: scripts restored verbatim from the
published Test 9 APK, Kotlin rewritten from the published build.

### Arabic in Steam Big Picture
- Arabic text renders in Noto Sans Arabic instead of DejaVu's Arabic / Noto Kufi (`droiddeck-fonts`:
  `64-droiddeck-arabic.conf` takes the Arabic script out of DejaVu at scan, generics prefer Arabic UI faces).
- Orca no longer opens its Preferences window or exits when Steam changes screen-reader settings or asks it to
  stop talking; settings changes restart Orca (`droiddeck-screenreader`).
- Orca's own words follow the voice language; symbols, percent, emoji, Arabic decimals/thousands separators.
- Arabic (and any character with no US-layout key) typed on the phone keyboard reaches Steam text fields:
  `GuestText` batches it to the guest agent's new `type-text` request (insertText into Steam's focused field,
  xdotool fallback).

### Tests
- `GuestTextTest`, `tools/tests/test_fmd_arabic_text.py`.

## Future Magic Deck 0.1 Test 8 (versionName `0.1-test8`, versionCode 26)

Output APK: `future-magic-deck-0.1-test8.apk`. Full, signed (v1+v2+v3), non-debuggable
debug-variant APK, built like Test 7 with the same signing key (installs as an update).

### New logo: the dragon

Future Magic Deck's own logo, approved by the owner, replaces DroidDeck's split-D mark
everywhere it was drawn: a purple dragon with the UAE flag on its chest and wings, holding an
original handheld console (`artwork/future-magic-deck-logo-source.jpg`; every icon is made from
it by `tools/branding/make_logo.py`).

- Launcher icon: new adaptive icon (dragon art inside the safe zone on a navy background), the
  light launcher icon variant, a round icon (`android:roundIcon`), legacy square/round PNGs in
  every density, and a monochrome layer for Android 13+ themed icons.
- Notification icon (`ic_stat_session`, every foreground-service and status notification): a
  white silhouette of the dragon's head, wings and the handheld instead of the D.
- Loading screen: the D throbber is now the dragon logo breathing inside a turning ring (still
  ring when the session ended, no motion when animations are off). Same in the desktop status bar.
- Empty library: the bouncing D coin and its reveal are now the dragon (coin face and badge).
- Performance HUD and stats strips/cards: the D mark is now the logo.
- On-screen Steam touch controls: the Steam button and the menu header show the logo.
- About (Settings): the logo is shown above the version, with a spoken description
  ("Future Magic Deck logo: a purple dragon with the UAE flag…", Arabic too).
- Steam startup (boot) movies: re-rendered with the dragon (30 and 60 fps, same sound) and
  renamed `future-magic-deck-startup*.webm`.
- `drawable-nodpi/logo.png`, README banner, store/feature graphics (`artwork/future-magic-deck-*`);
  the DroidDeck banner/mark SVGs and social preview were removed.
- Only the GPL attribution line in About still names DroidDeck, as the licence requires.

### Arabic

- Xbox sign-in and Xbox cloud player screens: their hardcoded English messages and buttons are
  now string resources with Arabic translations.

### Tests

- New `LogoRenderTest`: draws the loading screen (English and Arabic), failed loading, empty
  library, library, About and the launcher/round/light/notification/monochrome icons, and checks
  the dragon is on screen and the About logo has its description.

---

## Future Magic Deck 0.1 Test 7 (versionName `0.1-test7`, versionCode 25)

Output APK: `future-magic-deck-0.1-test7.apk`. Full, signed (v1+v2+v3), non-debuggable
debug-variant APK, built like Test 6 with the same signing key.

### Visual and UI audit

Every screen and dialog in the preview set (home, library and empty library, stores,
downloads, settings, runtime-missing, loading / loading-failed / slow-USB, the in-game
menu on each page, the docked menu, the bottom-screen bar, and the fork's own Screen
reader, Power & startup, About, battery-saver banner and Steam sign-in screens) was
rendered under Robolectric (native graphics) for: phone portrait and landscape, the
Honor Magic V5 inner and outer screens, a 960x540 handheld, dark and light themes,
English and Arabic (RTL), and font scales 1.3 and 2.0. Each render was checked for
touch targets under 48dp, overlap, clipped or cut-off text, off-screen content, WCAG AA
contrast, untranslated Arabic text and leftover DroidDeck branding. The same audit was
run on upstream DroidDeck for comparison (see `VISUAL_AUDIT_NOTES.md`).

- **Colors follow the theme everywhere.** Dialogs, menus, text fields, the file manager
  and the text editor used stock Material purple (dark even in the light theme) because
  only some Material color roles were set. Every role is now mapped to the palette.
- **Icon Blue accent is readable.** The accent was 3.5-3.8:1 against the dark surfaces;
  it is now above 4.5:1 (WCAG AA).
- **Arabic is complete.** 234 strings upstream never translated (Performance, Options,
  Report a problem, Custom games, Bluetooth controllers, ...) and a plural were added.
- **RTL arrows mirror.** Back arrows, sort, volume and chevron icons now flip in Arabic.
- **Branding.** The home-screen wordmark and the Xbox Cloud panel still said DroidDeck;
  they now say Future Magic Deck. The GPL attribution line in About is kept on purpose.
- **In-game menu tabs.** The page tabs were 36-38dp and overlapped each other on a phone
  in portrait. They are now 48dp and spaced apart.
- **Settings tabs.** On the foldable's inner screen and on landscape/handheld screens the
  tabs were split evenly and cut off ("Perform...", "Smart gl..."). They now only split
  evenly when every label fits, and scroll otherwise.
- **Large fonts (200%).** Fixed-height chrome (the in-game menu header and bumpers, the
  bottom-screen bar, the "Options" lip of the sheet) stops growing at 130% so nothing is
  pushed off screen: STEAM had been pushed off the bottom bar, LB/RB and the menu
  title were cut. The loading screen's "Try again / Report / Back" buttons now wrap
  instead of being hidden, and the Cancel hint is 48dp tall with a glyph that no longer
  clips.
- **Bottom-screen bar.** On a narrow bottom screen the bar reserved 180dp for the
  screen picker and scrolled STEAM and Quick Access off the edge; the picker now
  shrinks (its label ellipsizes) so every button stays on screen.
- **Fork screens.** The battery-saver banner used purple instead of the palette; the
  Screen reader status row was styled like a heading (it now reads "Status" with the
  state below); the Steam sign-in switch rows took only 80% of the width.
- **Lint.** `app/lint.xml` disables the Compose runtime lint detectors that crash on this
  Kotlin metadata version, so the remaining lint checks can run. A visual/i18n lint
  profile is in `tools/lint-visual.xml`; it reports no Arabic or RTL problems.
- Regression tests: `VisualRegressionTest` (palette roles, WCAG AA for every palette,
  Arabic coverage, no DroidDeck in visible strings, RTL icon mirroring, accent contrast)
  and `VisualLayoutRegressionTest` (settings tabs on the foldable and in landscape,
  in-game menu tab size and spacing, bottom bar at 200% font). The full audit harness is
  `VisualAuditTest` (runs only when `app/build/visual-audit.enabled` exists).

Not changed (needs a decision): the launcher icon and loading "D" mark are still the
DroidDeck logo; the boot-movie entries and some exported file names still say DroidDeck;
the Xbox Cloud panel has some English-only text.

---

## Future Magic Deck 0.1 Test 6 (versionName `0.1-test6`, versionCode 24)

### Security

A full security audit was run over the fork (manifest and exported components,
intent/deep-link handling and intent redirection, PendingIntent mutability,
FileProvider paths, the WebView / CEF-CDP path that carries the Steam refresh
token, the local agent IPC channel, archive extraction, download integrity,
command execution, logging of secrets, hardcoded keys, and dependency versions).

- **Hardened the shipped build to be non-debuggable (CWE-489).** The release
  artifact is produced from the `debug` build variant, which defaulted to
  `android:debuggable="true"`. A publicly sideloaded debuggable APK allows
  `run-as` / JDWP inspection of the app sandbox. The `debug` build type now sets
  `debuggable false`. The only in-app use of the debuggable flag is a
  developer-only native-library override (`vkbridge/dev/...`) that is never
  present in a shipped APK, so this does not change runtime behaviour; proot
  still ptraces its own child processes regardless of the flag.

No other exploitable High/Medium issues were found. The audit confirmed existing
defenses are sound: archive extraction rejects path-traversal and symlink escapes
via canonicalized prefix checks (`ArchivePaths.inside`, `GameSaves` restore); the
Steam refresh token is stored only AES-GCM-encrypted under a hardware-backed
Keystore key and the password is wiped from memory on every path and never
logged; the installer-confirmation intent is sanitized to a system component with
URI grants stripped (`SelfInstaller.safeConfirmIntent`); PendingIntents are
immutable except where the platform requires mutability (PackageInstaller status,
USB permission, notification RemoteInput), all with explicit intents; WebView JS
bridges are bound to local app assets with navigation gated; runtime/pack
downloads are verified by SHA-256/512 before use; and a `LogRedactor`/`SecretScrub`
layer scrubs tokens and keys from logs.

Known residual (not changed, needs on-device validation): Steam's CEF remote-
debugging endpoint is bound to a random loopback port inside the guest; on Android
loopback is shared between apps, so this is defense-in-depth (random port + the
in-tree `DD_CDP_GUARD` marker) rather than a hard boundary. Properly constraining
it (peer-UID socket filtering or a network namespace) requires the Linux runtime
and a device to test and was left for a runtime-side change.

## Future Magic Deck 0.1 Test 5 (versionName `0.1-test5`, versionCode 23)

Output APK: `future-magic-deck-0.1-test5.apk`. Full, signed (v1+v2+v3) debug APK, built
locally; not published.

### Screen-reader UX audit (Jieshuo/TalkBack)

Swept the app's screens/dialogs/composables for accessibility defects of the kind static
review had missed. Confirmed the test3/test4 fixes are intact (game surface readable except
in-game; text fields use preserved-selection `TextFieldValue`/non-destructive guards; no
`contentDescription` override on editable fields). Fixes this pass:

- **File properties attribute switches** (Read-only / Hidden / etc.): the `Switch` was an
  operable control with **no accessible name** (the label/description were separate, unmerged
  `Text`s). The row is now `toggleable(role = Role.Switch)` so the screen reader reads the
  label + description + on/off state as one control; the inner `Switch` is decorative.
- **Touch-gesture toggle** (second style): the inner `Switch` had its own `focusGlide()`,
  creating a second, non-operable focus stop beside the real (row-level) switch — a
  double-focus/duplicate announcement. Removed, leaving a single labelled switch.
- **Unlabelled sliders** named via `contentDescription` (they had range/value info by default
  but announced no name): soundtrack playback-speed, each equaliser band, bass, and volume
  (its icon, which had been the only carrier of the name, is now decorative to avoid a double
  announcement); touch-gesture recognition-threshold and the gesture delay sliders.

### Reviewed and intentionally left (with reason)

- **`Glasses.kt` broadcast receiver**: not a leak — it is a process-lifetime singleton
  registered exactly once (guarded by `::handler.isInitialized`) on the application context and
  is meant to live for the whole process (USB attach/detach for AR glasses). No Activity-scoped
  leak; unregistering would break hot-plug detection.
- **Xbox Cloud Gaming settings overlay** (`XboxCloudSettingsPanel`): uses a controller-only
  D-pad focus model (`LocalPanelFocus`), not TalkBack explore-by-touch; its rows aren't merged
  for a screen reader. Left unchanged this pass — reworking its focus model is high-risk and
  this is a niche, controller-first path, not part of the core accessible launcher flow.
- **AlertDialog titles** mostly lack `heading()` semantics: a navigate-by-heading enhancement,
  not a correctness bug; deferred to avoid broad churn.
- **Toast-only feedback** (~170 sites): TalkBack/Jieshuo speak toast text automatically, so it
  is not inaccessible; left as-is.
- **Custom pointer gestures** (page swipe, etc.): run at `PointerEventPass.Final` and only
  consume gestures they own; they do not intercept the accessibility (explore-by-touch) layer,
  so they cannot swallow screen-reader navigation. No change.

### Stability/thermal

No new always-on background work found beyond the test3 background auto-stop (which stops the
whole session when the app is backgrounded). Material3 `Slider`s, custom `ValueSlider`, and the
toggle rows already expose correct range/state/role semantics.

## Future Magic Deck 0.1 Test 4 (versionName `0.1-test4`, versionCode 22)

Output APK: `future-magic-deck-0.1-test4.apk`. Full, signed (v1+v2+v3) debug APK, built
locally; not published.

### Text-field cursor fix (screen-reader character navigation)

With Jieshuo, moving the reading cursor between characters in the Steam sign-in **username**
field (and other text fields) to delete letters made the cursor jump back to the **start** of
the field, so edits were impossible. Root cause: the editable `OutlinedTextField`s carried a
`Modifier.semantics { contentDescription = ... }` override. On an editable node that override
replaces the `EditableText` semantics the screen reader needs, so `ACTION_SET_SELECTION` /
`NEXT`/`PREVIOUS_AT_MOVEMENT_GRANULARITY` had nothing to act on and the accessibility cursor
reset to position 0; the fields also used plain `String` state with an `onValueChange` that
rewrote the text on every keystroke (`it.trim()`), which resets the Compose selection.

Fixes:
- **Steam sign-in dialog** (username, password, Steam Guard code): converted to
  `TextFieldValue` state so the caret/selection is preserved across recompositions; removed the
  `contentDescription` semantics override (the field `label` already provides the accessible
  name without clobbering the editable text); removed the typing-time `.trim()` — the value is
  trimmed only when submitted.
- **Legacy `AdbTextField` (EditText)** — used by the agent key/server, GitHub/Flatpak app
  fields, app-id and folder-rename fields: removed `editText.contentDescription = label`, which
  was overriding the EditText's editable-text node the same way; the field is now labelled via
  its `hint` (`placeholder ?: label`), which screen readers announce without breaking caret
  navigation. (This view already preserved the caret on text updates.)
- **Other Compose fields** (input-profile name, input-name dialog, input element name): moved to
  `TextFieldValue` or to non-destructive input guards (`if (it.length <= N) …` /
  `if (it.all(Char::isDigit)) …`) so validation never rewrites accepted text mid-edit and the
  caret is preserved; trimming of the agent key/server moved from typing time to save time.
- No `clearAndSetSemantics`/`invisibleToUser` is applied to any text field; no `setText` in a
  `TextWatcher` rewrites accepted input (the one remaining `setText` only re-syncs external
  value changes and restores the caret position).

## Future Magic Deck 0.1 Test 3 (versionName `0.1-test3`, versionCode 21)

Output APK: `future-magic-deck-0.1-test3.apk`. Full, signed (v1+v2+v3) debug APK, built
locally; not published.

### Screen-reader regression fix (top priority)

0.1-test2 marked the in-game `SurfaceView` `importantForAccessibility=NO` **unconditionally**
at creation. Because that surface is full-screen and underlies the whole session window
(Steam Big Picture, the loading screen and the app's own overlays), a permanently "ignored"
surface — together with the touch-passthrough delegate — made TalkBack/Jieshuo skip the
window and read nothing when touching the UI. Fix (`SessionActivity`):
- The surface now defaults to `IMPORTANT_FOR_ACCESSIBILITY_AUTO` (readable/explorable) and
  carries no label.
- It is marked `NO` **only while a real game is focused**, driven by the existing gamescope
  focus snapshot (`focusedApp > 0 && != 769`, i.e. not Steam itself), via `setGameSurfaceIgnored()`.
  Steam Big Picture, loading and the app's own menus/dialogs stay fully readable.
- Safety: `setGameSurfaceIgnored()` only ever changes the game `SurfaceView`'s importance —
  never the window, decorView, Compose root, or any view above the surface.

### Stop the session when the app is backgrounded (phone-overheating fix)

Hussain's phone got hot because Big Picture kept running after he left the app. New
background saver (`SessionService`, reusing the screen-off saver infrastructure):
- When the app leaves the foreground (Home, Recents, switching apps) during a running
  session, it is stopped gracefully after a grace delay (stops Steam/gamescope/FEX and the
  Linux runtime, releases the foreground service and wake/Wi-Fi locks). Returning within the
  grace cancels the stop. Driven by the existing `ACTION_ACTIVITY_HIDDEN`/`VISIBLE` signals;
  transient hidden states (PiP, XR panel, a sign-in browser handoff) are excluded.
- Swiping the app from Recents already stopped everything via `onTaskRemoved` (kept;
  still stops unless an intentional PiP/XR panel is retaining the surface).
- Accessible setting (Overview tab, default **ON**): switch *Stop the session when you leave
  the app* with a grace choice — *Immediately / 30 seconds / 1 minute / 5 minutes*
  (`SessionPrefs.backgroundStop` / `backgroundStopGraceSeconds`, default 30 s), shown next to
  the screen-off auto-stop.
- On return the launcher announces (assertive live region) that the last session was stopped
  to save battery (shared with the screen-off saver; the notice text is now generic).

### Controller connect/disconnect announcement

New `input/GamepadAnnouncer`: installed by the launcher and the session, it watches Android's
`InputManager` for game controllers (BT/USB: Xbox, DualSense/DS4, generic) and **speaks the
controller's name through the screen reader when it connects or disconnects** ("<name>
connected" / "<name> disconnected"), so a blind user knows a pad is ready. Controllers already
connected when a screen opens are remembered silently. This is the accessibility layer on top
of DroidDeck's existing controller passthrough, which already provides: the Steam/Guide button
and the Guide+A -> Quick Access Menu chord (`PadState.GUIDE`/`QAM` + `PadBridge` chord logic),
rumble/haptics forwarding (`RumbleComponent`), and controller routing to the guest for Steam
Input (`PadBridge`/`PhysicalInputBindings`, `droiddeck-xbox`). Deeper per-type evdev/uinput
cloning and DualSense gyro were left to DroidDeck's existing input stack (not rebuilt here).

## Future Magic Deck 0.1 Test 2 (versionName `0.1-test2`, versionCode 20)

Display name for this build: **Future Magic Deck 0.1 Test 2**. Previous build is
"Future Magic Deck 0.1 Test" (versionName 0.7.1, versionCode 19). Output APK:
`future-magic-deck-0.1-test2.apk`. Full, signed (v1+v2+v3) debug APK built locally;
not uploaded or published (Hussain does the release).

### Remaining audit findings applied (completes all 13)

Earlier builds applied AUD-1, AUD-3, LIFE-1 and A11Y-1..5. This build applies the
five that were still open, so **all 13 audit findings are now fixed**:

- **AUD-2** — `tools/aaudio-sink/module-aaudio-sink.c`: on resume
  (`sink_set_state_in_io_thread_cb`) a stale/disconnected AAudio stream is now
  reopened (`start_stream` then `reopen_stream`) instead of writing to a dead stream.
- **LIFE-2** — `app/.../audio/PulseAudioComponent.java`: the PulseAudio host is now
  supervised with fast-failure backoff (restart with 250 ms→8 s delay, capped after
  5 rapid failures, then `audio.host_failed` is recorded) instead of staying down
  after a crash.
- **LIFE-3** — `app/.../session/VenusComponent.kt` and
  `app/.../audio/DirectAudioRelayComponent.java`: both long-running helpers are now
  generation-guarded and auto-restart with backoff; the relay also releases its mic
  wait (`micHot=false` + `notifyAll`) on exit so `awaitMicReleased` cannot hang.
- **LIFE-4** — `app/.../session/SessionService.kt`: wake/Wi-Fi locks track an owner
  (`lockOwner`) so a superseded service instance cannot release the live instance's
  locks.
- **RES-1** — child `stdin` is closed in `HostProcess`, and log/output streams are
  closed on exit in `PulseAudioComponent`, `VenusComponent` and
  `DirectAudioRelayComponent` (file-descriptor leak fix).

### Battery saving (main feature)

- **Auto-stop on screen-off** — `SessionService`: when the phone screen turns off
  while a Steam Gaming Mode session is running, the session is shut down gracefully
  after a configurable grace delay (stops Steam/gamescope/FEX and the Linux runtime,
  releasing the foreground service and wake/Wi-Fi locks) so the device isn't kept
  awake. If the screen comes back before the delay elapses, nothing is stopped.
- **Accessible setting** (Overview tab, default **ON**): switch *Save battery when the
  screen turns off* with a grace-delay choice — *Immediately / After 1 / 5 / 10
  minutes*. Controls are a `Role.Switch` and a labelled choice, each announcing its
  state. Stored in `SessionPrefs` (`batterySaver`, `batterySaverGraceMinutes`).
- **Next-open announcement** — if a session was stopped this way, the launcher shows
  an assertive live-region banner ("The last session was stopped to save battery…")
  on next open, then clears the flag.

### Steam startup sound / boot movie

- `droiddeck-session`: in Deck/gamepadui mode the Steam Deck startup movie and its
  sound are enabled via `STEAM_GAMEPADUI_STARTUP_MOVIE` (and
  `STEAM_GAMEPADUI_DISABLE_STARTUP_MOVIE` when off). **No Valve media is bundled** in
  the APK or repo — this only lets Steam play the boot movie it downloads itself,
  routed through the session's existing PulseAudio/AAudio sink.
- Accessible setting *Steam startup sound* (default **ON**); the app passes
  `DD_STEAM_STARTUP_SOUND` to the session (`SessionPrefs.steamStartupSound`).

### Screen reader stays silent in games

Hussain does not want the reader speaking in-game content. For 0.1-test2:

- **Android game surface is ignored by TalkBack/Jieshuo.** `SessionActivity` now marks the
  game `SurfaceView` `importantForAccessibility = NO` (no accessibility node, nothing read)
  and clears its content description. The earlier A11Y-4 label is replaced by pure touch
  passthrough (the API-34+ `setRequestTouchPassthrough` hint is kept), so explore-by-touch
  never swallows input and touches go straight to the game.
- **In-game speech is gated in the Linux session reader.** `droiddeck-screenreader` now polls
  gamescope's focus state (X11 root properties on Xwayland: `GAMESCOPE_FOCUSED_APP`, and the
  overlay/input signals `STEAM_INPUT_FOCUS` / `STEAM_OVERLAY_FOCUSED` / `STEAM_OVERLAY`) every
  ~500 ms and decides whether reading is allowed:
    - Steam Big Picture focused (no game) -> **reads normally**.
    - A game is the focused app and no Steam overlay owns input -> **silenced**: Orca is paused
      (`SIGSTOP`) and speech-dispatcher is flushed, so no game content or focus chatter is spoken.
    - The Steam button opens the main menu / Quick Access overlay over the game -> **resumes**
      (`SIGCONT`), so Orca / Steam ScreenReader0 reads the overlay; closing it silences again.
  Because Big Picture, the overlay and the QAM are one Steam CEF accessibility tree, the gate
  pauses/resumes the Orca *process* rather than tearing down the a11y bus (which would also
  silence the overlay). The app's own Android UI is unaffected and reads normally.
  If gamescope/`xprop` can't be read the gate defaults to "may read", so nothing regresses;
  `FMD_SR_NO_GAME_GATE=1` disables it and `FMD_SR_GATE_POLL_MS` tunes the interval. `xprop`
  (`x11-utils`) was added to the screen-reader setup package list.

### Rebrand to "Future Magic Deck"

- Every user-visible `DroidDeck` string was rebranded to **Future Magic Deck** across
  **all 33 locales** (incl. Arabic): app strings, `input_library`/`input_strings`,
  `shortcuts`, notifications/foreground-service text, Quick Settings, dialogs, toasts,
  content descriptions, and the companion *Future Magic Deck system keys* APK.
- Linux session layer: user-facing `notify-send`/`notify`/`say`/step/echo prompts,
  error messages, the VR overlay name, and the Steam compatibility tool display name
  were rebranded. Internal identifiers were left unchanged on purpose: package/class
  names, GitHub URLs, the `DroidDeck-Proton` build name, `installdir`/prefix paths,
  bookmark markers, `User-Agent` strings and log tags.
- App-owned data folders renamed to match the rebranded path text shown to users:
  screenshots `Pictures/Future Magic Deck`, downloads/reports and debug logs
  `Downloads/Future Magic Deck`, game saves `Downloads/Future Magic Deck/Saves`.
- **One attribution line kept** (GPL-3.0): an **About** group in Settings shows
  "Future Magic Deck 0.1 Test 2" and "Based on DroidDeck, GPL-3.0". `LICENSE` and
  `NOTICE` are unchanged.

### Deeper re-scan for new issues

Scanned the Kotlin app, session scripts, native sinks, D-Bus service, Steam sign-in,
and security surface (exported components, intents, file permissions, credential
handling, crashes, leaks, races, accessibility).

- **Found + fixed:** the power/battery gap (auto-stop above); the Steam boot-movie gap;
  and a latent branding/data-path inconsistency (display strings vs. on-disk folder
  names), fixed by aligning the folder constants.
- **Security review came back clean:** `ShortcutsRelay` is `exported` but enforces the
  caller UID/package and the shortcuts-enabled flag on every binder transaction;
  other sensitive activities/providers/receivers are guarded by `DUMP` /
  `MANAGE_DOCUMENTS` / `BIND_*` permissions or are `exported=false`; Steam sign-in
  wipes the password `CharArray` immediately and persists only Steam's refresh token
  (no plaintext password is logged or stored).
- **Observed, left unfixed (low confidence / unfamiliar path):** `glasses/Glasses.kt`
  registers a `BroadcastReceiver` with no matching `unregisterReceiver`. It appears to
  register once at init on the AR-glasses path and the impact is minor; changing it
  blind risks breaking that hardware flow, so it is flagged for the maintainer rather
  than altered here.


## 1. Android UI accessibility

Goal: every screen and control is labelled and navigable by a screen reader, with
headings, live regions for state changes, logical focus order, and non-visual cues.

- **On-screen controls (A11Y-2 fix).**
  `app/src/main/java/com/droiddeck/launcher/input/OnScreenControls.kt` — the quick
  show/hide toggle (a raw `View`) is now focusable and clickable with a
  `contentDescription` and an exposed click action, and announces its new state when
  toggled, so it is reachable without touch exploration.
  Strings: `a11y_show_touch_controls`, `a11y_hide_touch_controls`.
- **Session loading screen (A11Y-3 fix).**
  `app/src/main/java/com/droiddeck/launcher/ui/SessionLoading.kt` — the title is a
  heading / pane title, the current step text is a polite live region (so each
  loading step is announced), and the progress segments expose
  `progressBarRangeInfo`.
- **In-game surface (A11Y-4 fix).**
  `app/src/main/java/com/droiddeck/launcher/SessionActivity.kt` — the game
  `SurfaceView` has a `contentDescription` (`a11y_game_screen`), and on API 34+ sets
  touch passthrough via `AccessibilityNodeInfo.setRequestTouchPassthrough`
  (reflection-guarded) so the screen reader does not trap game input.
- **Tab / selection state (A11Y-5 fix).**
  `BottomDashboard.kt`, `DualScreenPanel.kt`, `StoresPage.kt`, `ComponentsPage.kt` —
  selected tabs/items now expose the `selected` semantics property so the reader
  announces "selected".
- All newly added controls (below) follow the same rules: labelled fields, heading
  on dialog titles, `Role.Switch` on toggles with state announced, and live regions
  for status/errors.

## 2. Linux speech stack (Orca + speech-dispatcher + eSpeak-NG Arabic)

Provisioning so the Linux guest can actually speak, routed through the app's existing
audio sink.

- **`tools/ubuntu/packages-runtime.txt`** — added `orca`, `speech-dispatcher`,
  `speech-dispatcher-espeak-ng`, `espeak-ng`, `espeak-ng-data`, `at-spi2-core`,
  `gir1.2-atspi-2.0`, `python3-speechd`, `gsettings-desktop-schemas`, `xdotool`
  (list re-sorted `LC_ALL=C`). New runtimes get the speech stack automatically.
- **`tools/linuxfs/overlay/usr/local/bin/droiddeck-screenreader-setup`** (new, bash)
  — `check` / `install` for the speech stack on an existing runtime, using the same
  `droiddeck-root` + apt path other add-ons use. Arabic voice is verified
  (`espeak-ng --voices=ar`).
- Audio is routed through the guest's existing `PULSE_SERVER` (the AAudio/Pulse sink
  the session already sets up); speech-dispatcher is configured with the pulse output
  module (see service below), so TTS comes out of the same path as game audio.

## 3. steamos-manager-compatible ScreenReader D-Bus service

So Steam's Gaming Mode (and our own toggle) can turn the screen reader on/off through
the interface Steam expects.

- **`tools/linuxfs/overlay/usr/local/bin/droiddeck-screenreader`** (new, Python/Gio).
  Implements, on the **session** bus, name `com.steampowered.SteamOSManager1` at
  `/com/steampowered/SteamOSManager1`, the real steamos-manager interfaces
  **`com.steampowered.SteamOSManager1.ScreenReader0`** and **`ScreenReader1`**
  (contract mirrored from the upstream steamos-manager repo): `Enabled` (bool),
  `Rate`, `Pitch`, `Volume` properties, and `TriggerAction` (mapped to Orca key
  chords via `xdotool`). It:
  - starts/stops **Orca** and **speech-dispatcher** as children and supervises them;
  - writes Orca `user-settings.conf` (`general.enableSpeech`,
    `profiles.default.voices.default` rate / average-pitch / gain / family) and a
    `speechd.conf` using the pulse output module, with **eSpeak-NG Arabic
    (`ar`) as the default voice/locale**;
  - also watches a small request file
    `~/.config/futuremagic-deck/screenreader.json` (written by the Android app, see
    §4) and writes back `screenreader-state.json` so Android and Steam-side changes
    stay in sync;
  - enables the AT-SPI a11y bus so Chromium/Steam UI is exposed to the reader.
- **`tools/linuxfs/overlay/usr/local/bin/droiddeck-session`** — patched to launch
  `droiddeck-screenreader` on the session bus **before Steam** (after the session bus
  is up, when `DD_STEAM_UI != desktop`), waiting for the bus name to be owned before
  continuing. This mirrors how the session already launches
  `droiddeck-netmanager`.
- **`tools/tests/test_screenreader.py`** (new) — 4 tests run the service against a
  private session bus with a fake Orca and assert the D-Bus contract, Orca config
  output, and the Android request-file sync. **All 4 pass here.**

## 4. In-app Steam screen-reader toggle (Settings)

A single, clearly-labelled toggle in the app's own Settings so the user can enable
Steam's screen reader before entering Gaming Mode, without opening Big Picture.

- **`app/src/main/java/com/droiddeck/launcher/a11y/SteamScreenReader.kt`** (new) —
  DataStore-backed settings (enabled + optional rate/pitch/volume/locale), persisted
  across launches. `publish()` writes the request JSON atomically into the guest
  config dir; `syncFromGuest()` adopts changes made Steam-side so the toggle reflects
  reality.
- **`app/src/main/java/com/droiddeck/launcher/ui/ScreenReaderSettings.kt`** (new) —
  `ScreenReaderSettingsGroup()`: a `Role.Switch` toggle with its state announced, a
  status live region, and optional rate/pitch/volume sliders for eSpeak-NG Arabic.
- **`app/.../session/SessionService.kt`** — on session start, after staging session
  files, calls `SteamScreenReader.publishForSession(...)` so the chosen state is
  applied as the session comes up; if a session is already running, writing the
  request file applies it live (the service watches the file).
- **`app/.../a11y/A11yCues.kt`** (new) — tone + haptic + spoken cues
  (starting / ready / ended / error / toggle on/off) so state changes are perceivable
  non-visually.
- Wired into the Overview settings tab in `ui/FrontEndSetup.kt`; searchable via
  `ui/SettingsIndex.kt`. Strings added in `values/strings.xml` and
  `values-ar/strings.xml` (`sr_*`).

## 5. Native Steam sign-in from the Android UI (no Big Picture)

An accessible in-app sign-in so the user never has to navigate Big Picture to log in.

- **`app/.../steamauth/SteamAuthApi.kt`** (new) — talks to Steam's
  `IAuthenticationService` web API (`GetPasswordRSAPublicKey`,
  `BeginAuthSessionViaCredentials`, `UpdateAuthSessionWithSteamGuardCode`,
  `PollAuthSessionStatus`). The password is RSA-encrypted
  (`RSA/ECB/PKCS1Padding`) with Steam's public key and **wiped from memory right
  after use**; only Steam's returned **refresh/session tokens** are kept.
- **`app/.../steamauth/Proto.kt`** (new) — minimal protobuf wire writer/reader for
  the protobuf-encoded API calls (verified against a Python reference).
- **`app/.../steamauth/SteamTokenHandoff.kt`** (new) — hands the token to the Linux
  Steam client over the **existing CDP channel** (`AgentGuest.steamEval`) by calling
  `SteamClient.Auth.SetLoginToken(refreshToken, accountName)` +
  `StartSignInFromCache`. This is Steam's own supported token-login path, so **the
  password is never sent to the guest or written to any guest file** — only the token
  is handed over.
- **`app/.../steamauth/SteamCredentialStore.kt`** (new) — optional, opt-in storage of
  the refresh token only, encrypted with an **Android Keystore AES-GCM** key. The
  password is never stored, never logged.
- **`app/.../steamauth/SteamSignInController.kt`** (new) — drives the flow
  (credentials → email code / mobile-authenticator code → "approve in the Steam
  mobile app" waiting state → done), polling for approval. Password held as a
  `CharArray` and zeroed after use.
- **`app/.../ui/SteamSignInDialog.kt`** (new) — accessible dialog: labelled
  username/password/Steam-Guard-code fields, dialog title is a heading, and an
  **assertive live region** announces status and errors. Launched from an action row
  in the Overview settings tab (`ui/FrontEndSetup.kt`).

**Security notes (as required):** the password is only ever held transiently in
memory, RSA-encrypted for the single API call, and wiped; it is never logged, never
persisted, and never passed to the Linux side. Only Steam's refresh/session token is
retained, and only in Keystore-encrypted storage if the user opts in. **No real
account was used to test any of this.**

## 6. Audit fixes applied

From the contribution audit (`/workspace/droiddeck-contrib/...report.md`), the
straightforward/safe fixes were applied:

- **AUD-1 / AUD-3** — `tools/aaudio-sink/module-aaudio-sink.c`: the AAudio sink now
  survives a stream error/disconnect by resyncing latency and reopening the stream
  (10-attempt retry) while keeping the sink alive, instead of dying.
  *(Not compiled here — needs the cross-build toolchain; see build notes.)*
- **LIFE-1** — `app/.../session/SessionService.kt`: `killGuestLeftovers()` is guarded
  by a generation check so a stale stop can't kill a newer session's processes.
- **A11Y-2 / A11Y-3 / A11Y-4 / A11Y-5** — covered in §1.

Identified in the audit but **not applied** (left as next steps to avoid
build-breaking churn across many call sites): AUD-2, LIFE-2, LIFE-3, LIFE-4, RES-1.
These remain documented in the audit report.

---

## What works / was verified here

- `:app:compileDebugKotlin` **compiles cleanly** (all new Kotlin for §1, §4, §5 plus
  the audit fixes), warnings only.
- The D-Bus screen-reader service passes its 4-test suite against a real session bus.
- The Python service and the bash setup script pass syntax checks.
- Android string resources build (aapt) after apostrophe escaping.

## What is untested (cannot be done on this box)

- **No on-device run.** None of the Android UI, the screen-reader toggle, the session
  wiring, or the Steam sign-in flow has been exercised on the Honor Magic V5 (or any
  device/emulator). These need a real device with Jieshuo and a Steam account.
- **Steam sign-in** was not run against any real account (by instruction). The web-API
  protobuf logic is verified only against a local Python reference, not Steam's live
  servers.
- **The native C change** (`module-aaudio-sink.c`) was not compiled — it needs the
  ARM64 cross-build toolchain used by CI.
- The Linux speech stack was not installed/run inside an actual guest rootfs here.

## Build result

A **full signed APK could not be produced on this box**, and this is expected. The
Kotlin/Java/resources all build, but Gradle's `:app:verifyRuntimeInputs` task (a hard
dependency of `packageDebug`) fails with *"Runtime inputs have not been prepared. Run
tools/build_local.sh."* DroidDeck packages large prebuilt native runtime "packs"
(FEX, gamescope, proot, directaudio, PowerVR/hybris, DXVK, the Turnip driver tzst,
store launchers, etc.) that are **not in the source tree**. `tools/build_local.sh`
requires **Docker** (to cross-compile the glibc ARM64 preload libraries), the GitHub
CLI `gh` (to download gamescope/esync release artifacts from CI), plus `go`, `zstd`,
etc. Those CI/release artifacts and the Docker cross-build are not available in this
environment, so the packaging step cannot run. Everything that does not depend on
those binary packs compiles.

**To finish the build** on a proper machine: install Android SDK + JDK 17 + Docker +
`gh` (authenticated), run `git submodule update --init`, then `tools/build_local.sh`
(or prepare runtime inputs and run `./gradlew :app:assembleDebug`).

## Next steps

1. Build on a CI-capable machine (Docker + `gh`) to get a real APK.
2. On-device testing with Jieshuo + Orca, especially focus order and live-region
   announcements, the Steam screen-reader toggle round-trip, and the sign-in flow
   against a real account.
3. Compile and validate the `module-aaudio-sink.c` recovery change on ARM64.
4. Apply the remaining audit items (AUD-2, LIFE-2/3/4, RES-1).
5. Replace the placeholder app name/id if the product name is finalised.
