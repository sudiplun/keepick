# Keepick for Android

Native Android 12+ app that opens one KeePass `.kdbx` file **read-only**, unlocks it with the
master password (and an optional key file), and offers search, view and copy of credentials.
It is part of the fork [sudiplun/keepick](https://github.com/sudiplun/keepick), which keeps the
original [OmaKeePick for Omarchy](https://github.com/mirecad/omakeepick) plugin and daemon. See
the [README](../README.md) for the Omarchy plugin and the shared Rust core, and
[android/README.md](README.md) for build and release steps.

Plan approved 2026-12-29. Last update: 2026-12-31.

## Current state

The shared Rust core exists and passes its tests. The Android app is written and
`./gradlew assembleDebug` succeeds. The APK contains the Rust library for `arm64-v8a` and
`x86_64`, and its only permission is `USE_BIOMETRIC` (plus Android's own
`DYNAMIC_RECEIVER_NOT_EXPORTED` permission).

**It has been installed and started on a phone (vivo 1920, Android 12, arm64-v8a).** The
cold start takes about 1 s, the process stays up and the log shows no errors. A release build
sets `FLAG_SECURE`, so screenshots return 0 bytes and the recents preview is blank. Because
of that, `screencap` and `uiautomator` cannot see the app window, and the picker, unlock,
search and copy flows are still unverified on a device.

The app name is **Keepick** and the application id is `com.sudiplun.keepick`. The Kotlin
namespace is `sudiplun.keepick`.

The desktop plugin and daemon still work: the daemon depends on `core/` by path, and its
tests pass. `manifest.json` and `daemon/Cargo.toml` versions are unchanged (0.1.12).

## 1. Goal

The first version does this:

- Pick a `.kdbx` file with the system file picker. The app gets read access only.
- Unlock with the master password and an optional key file.
- Fuzzy search over title, username, URL, group path, tags and notes.
- View an entry's fields and copy username, password, URL, notes or the current TOTP code.
- Copy values with a clear timer and the "sensitive" clipboard hint.
- Lock the vault on demand, on background, on screen off, and after an idle time.
- Keep decrypted data in memory only. Never write to the file. Never store a secret.

Not in the first version: Autofill, PIN quick unlock, attachments, editing, multiple
databases at once, YubiKey, KeePass 1 `.kdb` files.

### Assumptions (approved 2026-12-29)

| Item            | Choice                                                             |
| --------------- | ------------------------------------------------------------------ |
| Repository      | `android/` folder in this repository, next to `daemon/`            |
| Shared code     | `core/` Rust crate, used by the Android app and the desktop daemon |
| App name        | Keepick                                                            |
| `applicationId` | `com.sudiplun.keepick` (permanent once published)                  |
| Licence         | MIT, same as the plugin                                            |
| Language        | English only in v1; all text in `strings.xml`                      |
| Network         | None. The app has no `INTERNET` permission and no analytics        |
| Android support | `minSdk 31` (Android 12), `targetSdk` 36                           |
| Architectures   | `arm64-v8a`, `x86_64` (emulator). Add `armeabi-v7a` only if needed |

## 2. Why a Rust core

The vault logic already exists and has tests: `core/src/vault.rs` (KDBX open, header checks,
index build, stripping of secrets), `search.rs` (fuzzy ranking), `totp.rs`, `memory.rs`
(wiping). It uses the `keepass` crate, which reads KDBX 3.1 and 4.x with Argon2 and AES-KDF.

The app is a thin Kotlin UI over a small Rust library. The desktop daemon and the Android app
share one implementation of the risky part: parsing and crypto. A bug fixed in one place is
fixed in both. The parser stays in memory-safe Rust.

Rejected alternatives:

- **KeePassDX core (`keepassdx` libs).** Good code, but GPL-3.0. The app would have to change
  licence.
- **KeePassJava2.** KDBX 3.1 only. No Argon2, so no modern databases.
- **A new Kotlin parser.** Duplicates crypto and format code. More risk, two code bases.

### Core boundary

The core never gives Kotlin the whole database. It exposes:

```text
EncryptedVault.fromFileDescriptors(databaseFd: Int, keyfileFd: Int? = null) -> EncryptedVault
                                     // reads both files; closes the descriptors
EncryptedVault.unlock(password: ByteArray) -> Vault
Vault.search(query, limit, recent, usage, session, now) -> SearchResult   // no secrets
Vault.browse(offset, limit) -> SearchPage
Vault.reveal(entryId, field: Field) -> String                 // one value per call
Vault.customFields(entryId) -> List<String>                   // names only
Vault.totp(entryId) -> Totp(code, secondsLeft)
Vault.lock()                                                  // drops and wipes
```

`EncryptedVault.fromBytes` exists for tests. File and KDF limits come from
`core::vault::Limits` (`android()` and `desktop()`).

Rules:

- File reading happens **before** the password is passed in. So no credential ever waits on a
  slow or hanging file provider. This copies the desktop helper's design.
- One secret crosses the Kotlin boundary at a time, only when the user copies or reveals it.
  Search results hold titles, usernames and group paths only.
- `Entry` and `Secret` are plain data. Kotlin drops the reference right after use.
- No `tokio`, no `zbus`, no socket, no auto-type, no clipboard code in the core. The core is
  platform-neutral and is tested on the desktop with the fixtures in `daemon/tests/fixtures`.

Bindings: [UniFFI](https://mozilla.github.io/uniffi-rs/) generates the Kotlin API and the JNI
glue. The `.so` files are built with `cargo-ndk` and packed into the APK.

## 3. Libraries

Versions are pinned in `android/gradle/libs.versions.toml`: AGP 9.5.3, Gradle 9.9.4, Kotlin
2.5.0, Compose BOM 2026.12.00, `compileSdk` 37.1, `targetSdk` 36, `minSdk` 31.

### Android

| Library                            | Use                                           | Why                                                            |
| ---------------------------------- | --------------------------------------------- | -------------------------------------------------------------- |
| Kotlin 2.x + coroutines            | app language, async                           | standard                                                       |
| Jetpack Compose + Material 3       | all UI                                        | current Android UI toolkit, dynamic colour                     |
| `activity-compose`                 | single activity                               | small                                                          |
| `lifecycle-viewmodel-compose`      | screen state                                  | keeps state out of composables                                 |
| `lifecycle-process`                | lock when the app goes to the background      | one small dependency                                           |
| `datastore-preferences`            | settings, last database URI, use counts       | no database, no secrets                                        |
| UniFFI Kotlin bindings (generated) | call the Rust core                            | generated, versioned with the core                             |
| `biometric` 1.4.0 (+ `fragment`)   | fingerprint unlock, optional                  | the platform `BiometricPrompt` is not in this SDK's public API |
| JNA 5.19.1 (`@aar`)                | UniFFI's Kotlin bindings call Rust through it | Android native dispatch in the aar                             |
| `kotlin-test`, `coroutines-test`   | tests                                         | standard                                                       |

Not used on purpose: Room, Navigation Compose, Hilt, Retrofit, OkHttp, Firebase, crash
reporters. The app has two or three screens. Plain state and a `when` block are enough.

### Rust core

`keepass` 0.17 (without its `save_kdbx4` feature, so the core cannot write a database),
`nucleo-matcher`, `base64`, `hmac`, `sha1`, `sha2`, `thiserror`, `zeroize`, plus `uniffi`
0.33. No `tokio`, `zbus`, `notify`, `libc`. Check each dependency's licence (all should be
MIT/Apache-2.0) before the first release.

## 4. Architecture

```
Compose UI  ──  ViewModel  ──  VaultRepository (Kotlin)  ──  UniFFI  ──  core (Rust)
    │              │                  │
    │              │                  └─ ContentResolver: open file descriptor, read-only
    │              └─ SettingsStore (DataStore): URI, settings, use counts (UUIDs only)
    └─ ClipboardManager, FLAG_SECURE, ProcessLifecycleOwner
```

- One activity, one process. No service in v1 (Autofill adds one later).
- The unlocked `Vault` object is held by a process-scoped holder. It is not in `SavedState`
  or on disk. Process death means locked by definition.
- Unlock runs on a Rust thread with coroutine cancellation. A lock or a back press drops the
  result and wipes it when it arrives.
- Search runs in Rust on the index built at unlock. Kotlin shows the returned metadata.

### Memory limits

Android devices have less memory than desktops. The limits are lower than the daemon's:

| Limit                            | Daemon  | Android v1 |
| -------------------------------- | ------- | ---------- |
| Database file                    | 128 MiB | 64 MiB     |
| Decrypted entries                | 32 MiB  | 16 MiB     |
| Argon2 memory in the file header | 1 GiB   | 256 MiB    |
| AES-KDF rounds                   | 2^31    | 2^28       |

A database beyond a limit fails with a clear message. It is never partly opened. The KDF
happens on one Rust thread; the UI shows "Unlocking…" and a progress spinner.

## 5. Security rules

These are hard rules. A change that breaks one needs review.

1. **Read-only.** The file is opened with `ContentResolver.openFileDescriptor(uri, "r")`.
   There is no code that opens an output stream or calls `DocumentFile` write methods. The
   manifest requests no storage permission. The picker grants only
   `FLAG_GRANT_READ_URI_PERMISSION`, persisted with `takePersistableUriPermission`.
2. **In memory only.** Decrypted data lives in Rust memory and in the specific composable that
   shows a revealed value. No decrypted value goes into DataStore, logs, notifications, intents,
   `SavedStateHandle`, or the clipboard history if we can avoid it.
3. **No secrets in logs.** Release builds have no `Log.d` of field values. The core's errors
   never quote database content.
4. **No backup.** `android:allowBackup="false"` plus `dataExtractionRules` that exclude all
   files. `adb backup` is not possible.
5. **No screenshots.** Release builds set `FLAG_SECURE` on the activity: no screenshots, and a
   hidden preview in the recents screen. A debug build leaves it off so the UI can be checked.
6. **Clipboard.** Set `ClipDescription.EXTRA_IS_SENSITIVE` (API 33+ hides the preview; API 31
   has no preview at all). Clear the clipboard with `clearPrimaryClip()` on the timer, on lock
   and on `onStop`. Known limit: Android 10+ stops background clipboard access, so a copy made
   while the app goes to the background can be cleared late.
7. **Locking.** Drop the `Vault`, wipe Rust buffers with `zeroize`, clear the clipboard, clear
   revealed values from the UI. Triggers: manual lock, app to background, screen off, idle
   timeout (default 5 min), process death.
8. **No stored password, no PIN.** The master password is passed as a `ByteArray` and zeroized
   after use. The one exception is opt-in: a user who turns on "Unlock with fingerprint" has
   the master password sealed by an Android Keystore AES key that needs a biometric check for
   every use and is dropped when a new finger is enrolled. The phone stores ciphertext only;
   the vault still stays in memory only. Turning the option off deletes the ciphertext.
9. **Input checks before unlock.** Magic bytes and header are checked before the KDF, and the
   KDF settings are checked against the limits.

Known and accepted limits:

- Kotlin strings cannot be wiped. The Compose password field holds a `String` until the GC
  frees it. Rust buffers are wiped, the JVM heap is not.
- The clipboard is shared with other apps. A keyboard clipboard history or a manager that
  ignores the sensitive hint may keep a copy. The app clears its own value.
- A rooted device or a debugger can read process memory while unlocked.
- `FLAG_SECURE` blocks screenshots and the recents preview. Check this on a device.

## 6. Android integration

- **File picker.** `ActivityResultContracts.OpenDocument` with `type = "*/*"`. Android cannot
  filter by file extension, so accept the file and reject it in the core if the header is
  wrong. Show the chosen file name only, not its full path (SAF hides it).
- **Key file.** Same picker, optional, second field. Read at unlock time only.
- **Permission loss.** A persisted URI can stop working (file deleted, provider removed). Catch
  `SecurityException`/`FileNotFoundException`, forget the URI, ask for the file again.
- **Lifecycle.** `ProcessLifecycleOwner` gives `onStop` when the app leaves the foreground.
  Lock there, at once or after the seconds in the settings. On `onStart`, cancel a pending
  background lock.
- **Screen off.** `ACTION_SCREEN_OFF` receiver, registered while unlocked.
- **No internet.** No permission in the manifest.
- **Locale and accessibility.** All strings in `resources`, `contentDescription` on every icon,
  48 dp touch targets, passwords never read aloud by TalkBack unless the user reveals them.

## 7. UI/UX

Material 3, dynamic colour on Android 12+, System/Light/Dark theme. One activity,
state-driven screens (no navigation library).

### Screens

1. **Unlock**
   - App title and a one-line "Read-only · stays on this device".
   - Database row: file name or "Choose a .kdbx file". Tap = picker. `Change` action if set.
   - Key file row: "None" or the file name. Optional.
   - Password field: masked, show/hide button, autofill not used.
   - `Unlock` button. Disabled while empty. Shows a spinner and "Unlocking…" during the KDF.
   - Inline error under the button, never a dialog.
   - Fingerprint unlock button when a sealed password is stored.
2. **Vault (search)**
   - Top app bar: title, lock button, settings (gear).
   - Search field, focused on open, with a clear button.
   - Before typing: recent entries first, then every other entry, used ones first.
   - List row: title, username, group path, small badges for username/password/TOTP.
   - Empty result: "No entries match". Query kept.
   - Tap a row: open the entry sheet.
3. **Entry sheet** (bottom sheet)
   - Title, username, group path.
   - Field rows: Username, Password, URL, Notes, TOTP, plus custom fields.
   - Each row has a copy icon. Password and notes are masked; a show/hide button with
     "reveal for 10 s" auto-hide. TOTP shows the code and a ring with seconds left.
   - Copy feedback: snackbar "Password copied · clears in 15 s".
   - Back closes the sheet, then the app.
4. **Settings**
   - Idle lock minutes (0 = off), background lock (off / right away / n seconds), clipboard
     clear seconds, recent count, hide passwords by default, theme, fingerprint unlock.
   - "Forget this database" action.
   - About: version, licence, a short security note.

### Design details

- 16 dp screen padding, 12 dp card radius, list rows 72 dp, type scale from Material 3.
- Use colour for state, but never only colour: lock state also has a label.
- Search ignores case and diacritics, like the desktop app, and supports fzf syntax.
- Ranking: entries used since unlock first, then by use count and last use (same rule as the
  daemon). Counts are stored by entry UUID only.
- Secrets that were revealed are hidden again after rotation, because the view state is not
  kept.
- Motion is minimal; no animated secret text.

## 8. Build and test

- `android/` is a normal Gradle project: `settings.gradle.kts`, version catalogue, `app`.
- `core/` is a standalone Cargo crate with its own `Cargo.toml` and tests. `daemon/` uses it by
  path, without a root workspace (keeps `daemon/Cargo.lock` and the release workflows intact).
- Gradle tasks: `cargoHostBuild` (host library), `generateUniffiBindings` (Kotlin bindings),
  `cargoNdkBuild` (`.so` for `arm64-v8a` and `x86_64`). `preBuild` depends on all three.
- Remote builds over SSH with Mutagen use `./dev` (see [../docs/BUILD_MUTAGEN.md](../docs/BUILD_MUTAGEN.md)).
- CI: `.github/workflows/android-ci.yml` runs `cargo fmt --check`, `cargo clippy -D warnings`
  and `cargo test` in `core/`, then builds the debug APK.
- Release: `.github/workflows/android-release.yml` builds the signed APK and AAB on an
  `android-v*` tag.
- Rust tests cover open/search/TOTP limits and wipes. Kotlin unit tests for the ViewModel are
  still to be written.
- Manual check on a real device with a real KeePassXC database before each release, including:
  file picked from Google Drive/AOSP DocumentsUI, screen off while unlocked, app switch,
  wrong password, big Argon2 database, TOTP.

## 9. Status and milestones

Legend: `[x]` done, `[~]` in progress, `[ ]` pending, `[-]` dropped.

### M0 — Plan (done)

- [x] State the goal and the scope of v1.
- [x] Choose the approach: native Compose app over a shared Rust core.
- [x] List the libraries and the rejected alternatives.
- [x] Write the security rules and the Android 12+ constraints.
- [x] Write the UI/UX plan.
- [x] Define the milestones.
- [x] User approved the plan and the assumptions.

### M1 — Shared Rust core (done)

- [x] `core/Cargo.toml` and `core/src/lib.rs`; no `tokio`, `zbus`, `notify`, `libc`.
- [x] `vault.rs`, `search.rs`, `totp.rs` moved to `core/src`; `daemon/src` keeps thin
      re-export modules.
- [x] Desktop-only items stay in `daemon/src/vault.rs`: paths, `Stamp`, `read_file`,
      `read_keyfile`, `read_database`, `open_database`, `OpenDb` with `QuickBlob`.
- [x] `Limits` struct with `desktop()` and `android()` values (64 MiB file, 16 MiB key file,
      2^28 AES rounds, 256 MiB Argon2).
- [x] The `keepass` crate is built without `save_kdbx4`: the core has no write path.
- [x] UniFFI interface in `core/src/ffi.rs` (`EncryptedVault`, `Vault`, `browse`, records,
      errors).
- [x] FFI tests (`core/tests/ffi.rs`) use the daemon's fixtures; one copy of the fixtures.
- [x] `daemon` uses `core` by path; daemon `fmt`, `clippy`, `cargo test` pass.

### M2 — Android project and bindings (done)

- [x] `android/` Gradle project: AGP 9.5.3, Gradle 9.9.4, Kotlin 2.5.0, Compose BOM
      2026.12.00, `minSdk 31`, `targetSdk 36`, `compileSdk 37.1`, version catalogue.
- [x] `cargo-ndk` task `cargoNdkBuild` builds `arm64-v8a` and `x86_64` `.so` files.
- [x] UniFFI Kotlin bindings are generated in the build (`generateUniffiBindings`), not
      checked in.
- [x] `assembleDebug` succeeds; the APK contains `libomakeepick_core.so` and
      `libjnidispatch.so` for both ABIs.
- [x] App starts on a phone (vivo 1920, Android 12, arm64-v8a).

### M3 — File picker and unlock (done, needs device check)

- [x] `OpenDocument` picker for the database and the optional key file (`*/*`; the KDBX
      header is checked in Rust).
- [x] `takePersistableUriPermission` with the read flag only; URIs in DataStore.
- [x] Two-step unlock: `openFileDescriptor` → `fromFileDescriptors` → `unlock(password)`.
- [x] Password becomes a `ByteArray`, zeroized after the call. The Kotlin `String` from the
      text field cannot be wiped (documented limit).
- [x] Inline errors for bad credentials, bad format, too large, lost file permission.
- [ ] Manual test with KeePassXC databases: password only, key file only, both, wrong
      password, bad format, oversized file.

### M4 — Search, entry, copy, TOTP (done, needs device check)

- [x] Fuzzy search with the desktop ranking and fzf syntax; recents from use counts and the
      current session.
- [x] Entry bottom sheet: title, group, username, password, URL, notes, TOTP, custom field
      names. Secrets masked until shown; a shown value hides after 10 s.
- [x] Copy username, password, URL, notes, TOTP or a custom field. `EXTRA_IS_SENSITIVE` hint;
      the clipboard clears after 15 s (default).
- [x] TOTP code with a live countdown and a refresh at the period end.
- [x] Empty states for "no recents", "no matches" and "this database has no entries".
- [x] The list shows every entry when the search box is empty, used ones first (fixes an empty
      screen on a database nothing was used in).
- [x] Fingerprint unlock: opt-in setting seals the master password with an Android Keystore key
      that needs a biometric check for every use, and Android drops the key when a new finger
      is enrolled.
- [ ] Fingerprint unlock flow on a device (the test phone has fingerprints enrolled; the flow
      is not tapped through yet).
- [ ] A Kotlin unit test for the ViewModel with a fake `VaultPort`.

### M5 — Locking and hardening (done, needs device check)

- [x] Lock on demand (top bar), on `ProcessLifecycleOwner` `onStop`, on `ACTION_SCREEN_OFF`,
      and after 5 minutes idle.
- [x] `FLAG_SECURE` on the window in release builds; `allowBackup=false` and
      `dataExtractionRules` that exclude everything.
- [x] No `INTERNET` permission; no logs of secrets; no secrets in DataStore or `SavedState`.
- [x] Drop the Rust `Vault` on lock, which drops the database and the index.
- [ ] Verify on a device: recents preview is blank, screenshots fail, clipboard clears.
- [ ] Check `ActivityManager.getMemoryClass()` before the KDF.

### M6 — Settings and polish (done)

- [x] Settings are stored (idle minutes, background lock, clipboard seconds, recent count,
      theme) and used.
- [x] Settings screen (gear icon in the vault top bar), back closes it.
- [x] Background lock moved from the `Application` to the view model, so it reads the
      setting: `-1` never, `0` at once, `n` after n seconds. `App.kt` is gone.
- [x] "Unlock with fingerprint" switch in the settings: on asks for the fingerprint at the
      next password unlock and seals the password; off deletes the sealed password.
      Cancelling the prompt turns the switch off again.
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

Autofill design sketch: `AutofillService` with inline suggestions. Datasets only while the
vault is unlocked; matching by the entry URL's host against the foreground app's package
name, learned from saved matches. Do not add `onSaveRequest`. No network lookup of package
names. Fill a username/password pair into the focused fields. PIN/biometric auth per fill is a
`Dataset` authentication with `FLAG_SECURE` UI.

## 10. Decisions log

| Date       | Decision                                                            | Why                                                        |
| ---------- | ------------------------------------------------------------------- | ---------------------------------------------------------- |
| 2026-12-29 | `android/` + standalone `core/` crate; no root Cargo workspace      | keeps `daemon/Cargo.lock` and the release workflows intact |
| 2026-12-29 | UniFFI 0.33, Kotlin bindings generated by the build                 | no generated code in git                                   |
| 2026-12-29 | `keepass` without `save_kdbx4`                                      | the app cannot write the database                          |
| 2026-12-29 | `Limits::android()` in the core, `Limits::desktop()` for the daemon | one parser, two budgets                                    |
| 2026-12-29 | JNA as `@aar`                                                       | the plain jar has no Android native dispatch               |
| 2026-12-29 | AGP 9.5.3 built-in Kotlin, no `org.jetbrains.kotlin.android`        | AGP 9 default                                              |
| 2026-12-29 | `compileSdk 37.1`                                                   | Compose 1.13 requires at least 37.1                        |

## 11. Verification log

| Check                                                    | Result                                                                                                              |
| -------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------- |
| `cargo test` in `core/`                                  | 32 unit tests pass; 6 FFI tests pass                                                                                |
| `cargo fmt --check` in `core/`                           | clean                                                                                                               |
| `cargo clippy --all-targets` in `core/`                  | clean                                                                                                               |
| `cargo test` in `daemon/`                                | all pass (26 + 1 + 24 + 1 + 16, 1 ignored)                                                                          |
| `cargo fmt --check`, `clippy` in `daemon/`               | clean                                                                                                               |
| `cargo ndk -t arm64-v8a -t x86_64 build --release`       | both `.so` files built                                                                                              |
| `./gradlew assembleDebug`                                | BUILD SUCCESSFUL                                                                                                    |
| APK contents                                             | `lib/{arm64-v8a,x86_64}/libomakeepick_core.so` and `libjnidispatch.so`                                              |
| APK permissions                                          | `USE_BIOMETRIC` + `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` only; no `INTERNET`                                    |
| `testss.kdbx` (`hello`), password `12345678` + key file  | opens, `entry_count = 1`; `browse` lists `hello`                                                                    |
| Fingerprint switch on the device                         | on is saved (`biometric_enabled`), the next password unlock shows the system prompt, cancelling sets it back to off |
| Release signing (`assembleRelease` with a temporary key) | BUILD SUCCESSFUL; `apksigner verify` shows the V2 signer                                                            |
| Android workflows                                        | `android-ci.yml` and `android-release.yml` parse as YAML                                                            |
| Settings and lock timers on the device                   | set to 20 s; 5 s away stayed unlocked, 25 s away locked                                                             |
| Entry sheet icons on the device                          | eye and copy icons shown for username, password, URL                                                                |
| Run on a device                                          | installed and started on vivo 1920, Android 12, arm64-v8a (2026-12-29); cold start 949 ms, no crash in the log      |
| `FLAG_SECURE` on the device                              | confirmed: `screencap` returns 0 bytes while the app window is in front                                             |
| App label on the device                                  | `Keepick`; application id `com.sudiplun.keepick`                                                                    |
| Picker, unlock, search, copy on the device               | **not done**: `FLAG_SECURE` blocks screenshots and UI dumps, so the UI cannot be driven from adb                    |

## 12. Open items

1. Run the app on an API 31+ device or emulator. Check: pick a KeePassXC database, unlock,
   search, reveal, copy, TOTP, lock, background, screen off, revoke the URI permission.
2. Tap through on the phone: pick `testss.kdbx`, unlock with `12345678` and the `testss` key
   file, check that `hello` is in the list, then try "Unlock with fingerprint".
3. Add a ViewModel unit test with a fake `VaultPort`.
4. Check `ActivityManager.getMemoryClass()` before the KDF on low-RAM devices.
5. Finish M7: signed AAB, licence check of the Rust dependencies, `android/README.md` review,
   real-device test.
6. Start M8 (Autofill) only after a separate plan.
