# Future Magic Deck — Changes

Future Magic Deck is a local, accessibility-first fork of **DroidDeck** (GPL-3.0,
https://github.com/Droid-Deck/DroidDeck). It is built so a blind user running a
screen reader (e.g. Jieshuo on Android, Orca inside the Linux session) can operate
the launcher and reach Steam Gaming Mode without sighted help. The screen reader is
treated as a first-class part of the product, not an add-on.

This fork is GPL-3.0 like upstream. See `LICENSE` and `NOTICE`. The app name
"Future Magic Deck" and id `com.futuremagic.deck` are placeholders and can be
changed before any distribution. The Kotlin package namespace was left as
`com.droiddeck.launcher` to avoid a large mechanical rename.

Imported from DroidDeck upstream commit
`9db80cebd9607fe359b38f5b3ac83aa5420789e8` (+ MaliBridge `64a3f22`).

---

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
