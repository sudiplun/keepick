# OmaKeePick Android — progress

Working record. The plan is in [PLAN.md](PLAN.md).

Last update: 2026-12-29.

## Current state

The shared Rust core exists and passes its tests. The Android app is written and
`./gradlew assembleDebug` succeeds. The APK contains the Rust library for `arm64-v8a` and
`x86_64`, and its permission list is empty apart from Android's own
`DYNAMIC_RECEIVER_NOT_EXPORTED` permission.

**It has been installed and started on a phone (vivo 1920, Android 12, arm64-v8a).** The
cold start takes about 1 s, the process stays up and the log shows no errors. The screen
cannot be captured: a screenshot returns 0 bytes, so `FLAG_SECURE` is active. Because of
that, `screencap` and `uiautomator` cannot see the app window, and the picker, unlock,
search and copy flows are still unverified.

The app name is **Keepick** and the application id is `com.sudiplun.keepick`. The Kotlin
namespace stayed `mirecad.omakeepick`, so the class names did not move.

The desktop plugin and daemon still work: the daemon now depends on `core/` by path, and its
tests pass. `manifest.json` and `daemon/Cargo.toml` versions are unchanged (0.1.12).

## Status

Legend: `[x]` done, `[~]` in progress, `[ ]` pending, `[-]` dropped.

### M0 — Plan (done)

- [x] State the goal and the scope of v1.
- [x] Choose the approach: native Compose app over a shared Rust core.
- [x] List the libraries and the rejected alternatives.
- [x] Write the security rules and the Android 12+ constraints.
- [x] Write the UI/UX plan.
- [x] Define the milestones.
- [x] User approved the plan and the assumptions in PLAN.md §2 (2026-12-29).

### M1 — Shared Rust core (done)

- [x] `core/Cargo.toml` and `core/src/lib.rs`; no `tokio`, `zbus`, `notify`, `libc`.
- [x] `vault.rs`, `search.rs`, `totp.rs` moved to `core/src`; `daemon/src` keeps thin
      re-export modules.
- [x] Desktop-only items stay in `daemon/src/vault.rs`: paths, `Stamp`, `read_file`,
      `read_keyfile`, `read_database`, `open_database`, `OpenDb` with `QuickBlob`.
- [x] `Limits` struct with `desktop()` and `android()` values (64 MiB file, 16 MiB key file,
      2^28 AES rounds, 256 MiB Argon2).
- [x] The `keepass` crate is built without `save_kdbx4`: the core has no write path.
- [x] UniFFI interface in `core/src/ffi.rs` (`EncryptedVault`, `Vault`, records, errors).
- [x] FFI tests (`core/tests/ffi.rs`) use the daemon's fixtures; one copy of the fixtures.
- [x] `cargo fmt --check`, `clippy --all-targets` and `cargo test` pass in `core/` (31 + 5
      tests).
- [x] `daemon` uses `core` by path; daemon `fmt`, `clippy`, `cargo test` pass.

### M2 — Android project and bindings (done, not run)

- [x] `android/` Gradle project: AGP 9.5.3, Gradle 9.9.4, Kotlin 2.5.0, Compose BOM
      2026.12.00, `minSdk 31`, `targetSdk 36`, `compileSdk 37.1`, version catalogue.
- [x] `cargo-ndk` task `cargoNdkBuild` builds `arm64-v8a` and `x86_64` `.so` files.
- [x] UniFFI Kotlin bindings are generated in the build (`generateUniffiBindings`), not
      checked in.
- [x] `assembleDebug` succeeds; the APK contains `libomakeepick_core.so` and
      `libjnidispatch.so` for both ABIs.
- [ ] App starts on an API 31 emulator (no emulator or device available here).

### M3 — File picker and unlock (done, not run)

- [x] `OpenDocument` picker for the database and the optional key file (`*/*`; the KDBX
      header is checked in Rust).
- [x] `takePersistableUriPermission` with the read flag only; URIs in DataStore.
- [x] Two-step unlock: `openFileDescriptor` → `fromFileDescriptors` → `unlock(password)`.
- [x] Password becomes a `ByteArray`, zeroized after the call. The Kotlin `String` from the
      text field cannot be wiped (documented limit).
- [x] Inline errors for bad credentials, bad format, too large, lost file permission.
- [ ] Manual test with KeePassXC databases: password only, key file only, both, wrong
      password, bad format, oversized file.

### M4 — Search, entry, copy, TOTP (done, not run)

- [x] Fuzzy search with the desktop ranking and fzf syntax; recents from use counts and the
      current session.
- [x] Entry bottom sheet: title, group, username, password, URL, notes, TOTP, custom field
      names. Secrets masked until shown; a shown value hides after 10 s.
- [x] Copy username, password, URL, notes, TOTP or a custom field. `EXTRA_IS_SENSITIVE` hint;
      the clipboard clears after 15 s (default).
- [x] TOTP code with a live countdown and a refresh at the period end.
- [x] Empty states for "no recents", "no matches" and "this database has no entries".
- [x] The list shows every entry when the search box is empty, used ones first. Before this,
      a database that nothing was used in showed no entries at all (`testss.kdbx` with one
      entry `hello` was an empty screen).
- [x] Fingerprint unlock: opt-in "Remember with fingerprint" seals the master password with an
      Android Keystore key that needs a biometric check for every use, and Android drops the
      key when a new finger is enrolled. The phone stores ciphertext only.
- [ ] Fingerprint unlock on a device (the test phone has fingerprints enrolled; the flow is
      not tapped through yet).
- [ ] A Kotlin unit test for the ViewModel with a fake `VaultPort` (test dependencies are
      declared; the fake and the test are not written).

### M5 — Locking and hardening (mostly done, not run)

- [x] Lock on demand (top bar), on `ProcessLifecycleOwner` `onStop`, on `ACTION_SCREEN_OFF`,
      and after 5 minutes idle.
- [x] `FLAG_SECURE` on the window; `allowBackup=false` and `dataExtractionRules` that exclude
      everything.
- [x] No `INTERNET` permission; no logs of secrets; no secrets in DataStore or `SavedState`.
- [x] Drop the Rust `Vault` on lock, which drops the database and the index.
- [ ] Verify on a device: recents preview is blank, screenshots fail, clipboard clears.
- [ ] Check `ActivityManager.getMemoryClass()` before the KDF (risk 3 in PLAN.md).

### M6 — Settings and polish (mostly done)

- [x] Settings are stored (idle minutes, clipboard seconds, recent count) and used.
- [x] Settings screen (gear icon in the vault top bar): idle lock minutes, "lock when the app
      leaves the screen" with off / right away / a number of seconds, clipboard seconds.
      Back closes it.
- [x] The background lock moved from the `Application` to the view model, so it reads the
      setting: `-1` never, `0` at once, `n` after n seconds. `App.kt` is gone.
- [x] "Unlock with fingerprint" switch in the settings: on asks for the fingerprint at the next
      password unlock and seals the password; off deletes the sealed password. Cancelling the
      prompt turns the switch off again. The old per-unlock checkbox is gone.
- [x] Show/hide and copy are icons (eye, crossed eye, copy) with content descriptions, in the
      entry sheet and for the master password field.
- [x] A debug build leaves `FLAG_SECURE` off so the UI can be checked with `adb screencap`;
      a release build always sets it.
- [ ] No tablet two-pane layout (>600 dp); the list and the sheet work at any width.

### M7 — Release readiness (pending, ask first)

- [ ] Signed AAB, release build check, `android/README.md` review, licence check of the Rust
      dependencies, real-device test.

### M8 — Autofill (separate plan, pending)

- [ ] `AutofillService` with inline suggestions; not started, as planned.

## Decisions log

| Date | Decision | Why |
|---|---|---|
| 2026-12-29 | `android/` + standalone `core/` crate; no root Cargo workspace | keeps `daemon/Cargo.lock` and the release workflows intact |
| 2026-12-29 | UniFFI 0.33, Kotlin bindings generated by the build | no generated code in git |
| 2026-12-29 | `keepass` without `save_kdbx4` | the app cannot write the database |
| 2026-12-29 | `Limits::android()` in the core, `Limits::desktop()` for the daemon | one parser, two budgets |
| 2026-12-29 | JNA as `@aar` | the plain jar has no Android native dispatch |
| 2026-12-29 | AGP 9.5.3 built-in Kotlin, no `org.jetbrains.kotlin.android` | AGP 9 default |
| 2026-12-29 | `compileSdk 37.1` | Compose 1.13 requires at least 37.1 |

## Verification log

| Check | Result |
|---|---|
| `cargo test` in `core/` | 31 unit tests pass; 5 FFI tests pass |
| `cargo fmt --check` in `core/` | clean |
| `cargo clippy --all-targets` in `core/` | clean |
| `cargo test` in `daemon/` | all pass (26 + 1 + 24 + 1 + 16, 1 ignored) |
| `cargo fmt --check`, `clippy` in `daemon/` | clean |
| `cargo ndk -t arm64-v8a -t x86_64 build --release` | both `.so` files built |
| `./gradlew assembleDebug` | BUILD SUCCESSFUL |
| APK contents | `lib/{arm64-v8a,x86_64}/libomakeepick_core.so` and `libjnidispatch.so` |
| APK permissions | package + `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` only; no `INTERNET` |
| `cargo test` in `core/` after the browse fix | 32 unit tests pass; 6 FFI tests pass |
| `testss.kdbx` (`hello`), password `12345678` + key file | opens, `entry_count = 1`; empty query gave nothing (old bug), `browse` now lists `hello` |
| `./gradlew assembleDebug` with the browse and fingerprint changes | BUILD SUCCESSFUL |
| Fingerprint switch on the device | on is saved (`biometric_enabled`), the next password unlock shows the system prompt, cancelling sets it back to off |
| Release signing (`assembleRelease` with a temporary key) | BUILD SUCCESSFUL; `apksigner verify` shows the V2 signer |
| Android workflows | `android-ci.yml` and `android-release.yml` parse as YAML |
| Settings and lock timers on the device | set to 20 s; 5 s away stayed unlocked, 25 s away locked |
| Entry sheet icons on the device | eye and copy icons shown for username, password, URL |
| Run on a device/emulator | installed and started on vivo 1920, Android 12, arm64-v8a (2026-12-29); cold start 949 ms, no crash in the log |
| `FLAG_SECURE` on the device | confirmed: `screencap` returns 0 bytes while the app window is in front |
| App label on the device | `Keepick`; application id `com.sudiplun.keepick` |
| Picker, unlock, search, copy on the device | **not done**: `FLAG_SECURE` blocks screenshots and UI dumps, so the UI cannot be driven from adb |

## Limitations and next action

1. Run the app on an API 31+ device or emulator. Check: pick a KeePassXC database, unlock,
   search, reveal, copy, TOTP, lock, background, screen off, revoke the URI permission.
2. Tap through on the phone: pick `testss.kdbx`, unlock with `12345678` and the `testss` key
   file, check that `hello` is in the list, then try "Remember with fingerprint".
3. Add the settings screen (idle minutes, clipboard seconds, recent count, forget database).
4. Add a ViewModel unit test with a fake `VaultPort`.
5. Check memory class before the KDF on low-RAM devices.
6. Add an `android.yml` CI workflow when the team wants it (not added; the existing
   workflows are unchanged).
