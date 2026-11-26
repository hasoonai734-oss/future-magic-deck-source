# Visual audit notes (0.1-test7 work in progress)

Env: `source /var/tmp/fmd/test-env.sh` (JAVA_HOME etc). Audit test runs only when `app/build/visual-audit.enabled` exists.
Run: `./gradlew -PskipRust=true :app:testDebugUnitTest --tests '*VisualAuditTest*'` -> `app/build/visual-audit/<config>/{*.png,findings.tsv}`.
Upstream DroidDeck worktree: /var/tmp/fmd/upstream (f397a7d) with same AuditCases/VisualAuditTest (fork cases = empty).

Saved results:
- /workspace/fmd-visual-audit/before-test6  — test6 renders (old metrics; signin dialog not rendered)
- /workspace/fmd-visual-audit/upstream-v1-metrics — upstream renders (old metrics: RTL text-clipped false positives)

Fixes applied (uncommitted, in working tree):
1. Theme.kt paletteColorScheme(): all M3 roles from palette (dialogs used stock purple surfaceContainerHigh, file manager surfaceContainer/outline, banner secondaryContainer; dark on light theme).
2. Icon Blue signal 0xFF3384F2 (accent text 3.5:1 -> 4.7:1).
3. 234 missing Arabic strings + 1 plural translated (values-ar, block at end). Upstream also misses 235.
4. Directional icons AutoMirrored (back arrows, chevrons, sort, volume) in 8 files.
5. Wordmark: "DroidDeck" vector letters -> "Future Magic Deck" text (Wordmark.kt + hud/WordmarkArt.kt, HUD too).
6. Xbox panel hardcoded text DroidDeck -> Future Magic Deck.
7. Battery-saver banner: palette colours + accent border.
8. SteamSignInDialog switch row: weight(1f) instead of fillMaxWidth(0.8f).
9. Screen-reader status row: "Status" label + value (was styled like a setting title). New string sr_status_label (en, ar).
10. In-game menu page tabs: 48dp targets, min 48dp spacing, scale only icon (were 36dp and overlapping in portrait).
11. SheetChips (settings tabs): equal widths only when longest label fits (fold showed "Perform…", "Smart gl…").

Tests added: app/src/test/.../ui/VisualRegressionTest.kt, app/src/testDebug/.../ui/VisualLayoutRegressionTest.kt, VisualAuditTest + cases.
Open: SteamSignInDialog never idles in audit harness (AppNotIdle in setContent) — investigating with ScratchSigninTest.
Not changed (needs Hussain's decision): launcher icon / loading-screen D mark are DroidDeck's logo; DroidDeck boot-movie entries.
- Sign-in dialog: Robolectric harness never idles ANY OutlinedTextField in a dialog at 411dp portrait (stock component too) -> skipped there, rendered on fold/land/handheld.
12. Large font (200%): in-game menu header (STEAM/⋯/stop overlapped, "RB"->"R") and LB/RB bumpers and sheet "Options" lip now cap font scale at 1.3 via CappedFontScale (SessionOverlay.kt).
13. Session-ended actions: FlowRow instead of Row (4 buttons ran off portrait screen; "Try again" -> "Try", Report/Back hidden).
- 16:55 regression tests (VisualRegressionTest 6, VisualLayoutRegressionTest 3) pass. Re-running full audit -> app/build/visual-audit (after).

## 16:5x (Asia/Dubai) status
- After-audit run 2: 0 overlap, 0 touch-target, 0 text-clipped, 0 offscreen; brand=1/config (About GPL attribution only);
  contrast=1 in light configs (bottom-panel-bar preview's black background, same as upstream); untranslated only "Rockstar" and the version line.
- Fix 16: BottomScreenBar reserves only PICKER_MIN_WIDTH (112dp) for the screen picker (label ellipsizes), so narrow bottom screens no longer scroll STEAM/QAM off the edge. Regression test extended (steam + qam fully on screen at 200% font).
- Lint (visual profile tools/lint-visual.xml): 0 Arabic MissingTranslation, 0 RtlHardcoded/HardcodedText/ContentDescription/Overdraw/SmallSp. Remaining are upstream issues in other locales (fi/tr/ro/de/nl format strings, it/fr/pt plurals), Xbox activities' English setText, launcher background PNG shape. Report: /workspace/fmd-visual-audit/lint-results-debug.*
- app/lint.xml also ignores UnrememberedMutableState(+InteractionSource) (same metadata crash).
- Version bumped to 0.1-test7 / 25, about_version strings updated, CHANGES.md entry written.
- Compare PNGs: /workspace/fmd-visual-audit/compare/ ; after renders /workspace/fmd-visual-audit/after-test7/
- Running: full unit suite (/tmp/fulltest.log), then build + sign.

## 17:12 (Asia/Dubai) step 1 done
- Full unit suite finished 16:59: 5291 tests, 4991 run, 300 skipped (VisualAuditTest cases, gated by app/build/visual-audit.enabled), 0 failures, 0 errors.
- Next: build (nohup /var/tmp/fmd/run-build.sh > /tmp/build7.log).

## 17:27 (Asia/Dubai) steps 2-3, 5 done
- Docker socket is not accessible to box user now, so tools/build_local.sh failed at its docker step; built with the same env via
  /var/tmp/fmd/gradle-build7.sh (gradlew assembleDebug -PskipRust=true -PallowStaleRuntime=true; only stale "source" is app/build.gradle = version bump; runtime assets reused from test6 prep).
- check_session_assets OK, runtime_inputs apk check OK (stale-source allowance only), file list identical to test6 APK.
- zipalign + apksigner (build-tools 35.0.0, keystore/testkey.p12): v1/v2/v3 verify OK, signer SHA-256 a40da80a...5dc (same as test6).
- aapt2: com.futuremagic.deck versionCode 25 versionName 0.1-test7, no debuggable attr; about_version = Test 7, ar sr_status_label present.
- /workspace/future-magic-deck-0.1-test7.apk 171246870 bytes, sha256 ea41ad21296c141d77537d95bf3528cee188885dcf326dff8c67aead429bad69
- Deleted /workspace/future-magic-deck-0.1-test6.apk (still on GitHub release v0.1-test6).
- GitHub release v0.1-test7 NOT created by this executor (external publish; /var/tmp/fmd/bin/gh is a shim). Command handed to parent.

## 18:30 (Asia/Dubai) test8 started: dragon logo + Steam language
- Logo source copied to /workspace/fmd-visual-audit/logo/dragon-src.jpg
- Logo places found: mipmap ic_launcher fg/bg (+_light), drawable-nodpi/logo.png, ic_stat_session.xml (D mark),
  hud/DroidDeckMark.kt (HUD + StatsStrips DroidDeckLogo), ui/Throbber.kt LogoThrobber (loading screen D),
  ui/EmptyLibrary.kt Mark (LogoShape slab reveal), input/SteamTouchControls.kt drawMark (MARK_D), steam-startup/droiddeck-startup*.webm boot movies,
  artwork/*.svg, boot-animation-source.
- Steam-language change was requested then CANCELLED (18:28); edits reverted, Steam still follows app language.
- 18:45 done so far: tools/branding/make_logo.py generated mipmaps (fg/bg/_light, legacy ic_launcher.png, ic_launcher_round.png), logo.png,
  artwork/future-magic-deck-{icon-512,feature-graphic,social-preview}.png; ic_stat_session.xml + drawable/ic_launcher_monochrome.xml (dragon+handheld silhouette);
  anydpi-v26 ic_launcher/_round/_light with <monochrome>; manifest roundIcon. Code: ui/BrandLogo.kt (new), hud/DroidDeckMark.kt -> bitmap,
  HUD callers, StatsStrips DroidDeckLogo -> image, Throbber LogoThrobber (logo+ring), EmptyLibrary slab/coin -> logo, SteamTouchControls drawMark -> logo.
  Boot movies re-rendered (artwork/boot-animation-source/render_dragon.py) and renamed future-magic-deck-startup{,-60}.webm (BootMovie ASSETS).
  About: logo image + about_logo_desc (en/ar). Version 0.1-test8/26, about_version Test 8.
- TODO: artwork svgs/README, Xbox Arabic, compile + tests + render, CHANGES, build, sign, release.
- 19:05 compile OK; running LogoRenderTest + regression tests (/tmp/logotest.log)
- 19:25 LogoRenderTest renders OK (app/build/logo-render); fixed HUD test (mark no longer themed), throbber logo 0.66, bat-wing silhouette. Next: rerun focused tests, then full suite.
- 19:17 focused tests fixed; full suite running (/tmp/fulltest8.log)
- 19:20 interrupted; full suite still running (gradle pid alive), SteamLanguage untouched (ar->arabic kept)
- 19:27 full suite: 5314 tests, 5001 run, 313 skipped, 0 failures, 0 errors. Building APK (/tmp/build8.log)
- 19:33 build OK (check_session_assets OK). APK zipaligned, v2/v3 signer a40da80a...5dc (same as test7), aapt2: com.futuremagic.deck 26 / 0.1-test8, no debuggable,
  adaptive icon has monochrome, roundIcon set, about_version Test 8. /workspace/future-magic-deck-0.1-test8.apk 172056414 bytes
  sha256 091a5629651baabd63ffd2ca85cc704c841bfbb532502da894bee7371aefb7a9. Next: commit, release.
- 19:38 committed 1c206ab. GitHub release v0.1-test8 created (futuremagic-apps/future-magic-deck-apk), download URL HTTP 200, content-length 172056414, first MB cmp match.
  Deleted /workspace/future-magic-deck-0.1-test7.apk. DONE.
