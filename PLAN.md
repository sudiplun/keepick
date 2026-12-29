# Keepick for Android — plan

Status: approved 2026-12-29 (assumptions in §2 confirmed). Implementation has started;
progress is tracked in [PROGRESS.md](PROGRESS.md).
Date: 2026-12-29.

## 1. Goal

A native Android app that opens one KeePass `.kdbx` file **read-only**, unlocks it with the
master password (and an optional key file), and offers search, view and copy of credentials.
Android 12 (API 31) and newer.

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

## 2. Assumptions

These were the decisions to confirm before coding. The user approved them on 2026-12-29;
`applicationId` is set in `android/app/build.gradle.kts`.

| Item | Choice |
|---|---|
| Repository | New `android/` folder in this repository, next to `daemon/` |
| Shared code | New `core/` Rust crate, used by the Android app. The desktop daemon can adopt it later |
| App name | Keepick (package `mirecad.omakeepick`) |
| `applicationId` | `mirecad.omakeepick` (permanent once published) |
| Licence | MIT, same as the plugin |
| Language | English only in v1; all text in `strings.xml` |
| Network | None. The app has no `INTERNET` permission and no analytics |
| Android support | `minSdk 31` (Android 12), `targetSdk` 36 |
| Architectures | `arm64-v8a`, `x86_64` (emulator). Add `armeabi-v7a` only if needed |

## 3. Why a Rust core

The vault logic already exists and has tests: `daemon/src/vault.rs` (KDBX open, header
checks, index build, stripping of secrets), `search.rs` (fuzzy ranking), `totp.rs`,
`memory.rs` (wiping). It uses the `keepass` crate, which reads KDBX 3.1 and 4.x with Argon2
and AES-KDF.

So the app is a thin Kotlin UI over a small Rust library. The desktop daemon and the Android
app then share one implementation of the risky part: parsing and crypto. A bug fixed in one
place is fixed in both. The parser stays in memory-safe Rust.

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

## 4. Libraries

Versions are pinned in `android/gradle/libs.versions.toml` and were current on 2026-12-29:
AGP 9.5.3, Gradle 9.9.4, Kotlin 2.5.0, Compose BOM 2026.12.00, `compileSdk` 37.1,
`targetSdk` 36, `minSdk` 31.

### Android

| Library | Use | Why |
|---|---|---|
| Kotlin 2.x + coroutines | app language, async | standard |
| Jetpack Compose + Material 3 | all UI | current Android UI toolkit, dynamic colour |
| `activity-compose` | single activity | small |
| `lifecycle-viewmodel-compose` | screen state | keeps state out of composables |
| `lifecycle-process` | lock when the app goes to the background | one small dependency |
| `datastore-preferences` | settings, last database URI, use counts | no database, no secrets |
| UniFFI Kotlin bindings (generated) | call the Rust core | generated, versioned with the core |
| `biometric` 1.4.0 (+ `fragment`) | fingerprint unlock, optional | the platform `BiometricPrompt` is not in this SDK's public API |
| JNA 5.19.1 (`@aar`) | UniFFI's Kotlin bindings call Rust through it | Android native dispatch in the aar |
| `kotlin-test`, `coroutines-test` | tests | standard |

Not used on purpose: Room, Navigation Compose, Hilt, Retrofit, OkHttp, Firebase, crash
reporters. The app has two or three screens. Plain state and a `when` block are enough.

### Rust core

`keepass` 0.17 (without its `save_kdbx4` feature, so the core cannot write a database),
`nucleo-matcher`, `base64`, `hmac`, `sha1`, `sha2`, `thiserror`, `zeroize`, plus `uniffi`
0.33. No `tokio`, `zbus`, `notify`, `libc`. Check each dependency's licence (all should be
MIT/Apache-2.0) before the first release.

## 5. Architecture

```
Compose UI  ──  ViewModel  ──  VaultRepository (Kotlin)  ──  UniFFI  ──  core (Rust)
    │              │                  │
    │              │                  └─ ContentResolver: open file descriptor, read-only
    │              └─ SettingsStore (DataStore): URI, settings, use counts (UUIDs only)
    └─ ClipboardManager, FLAG_SECURE, ProcessLifecycleOwner
```

- One activity, one process. No service in v1 (Autofill adds one in M8).
- The unlocked `Vault` object is held by a process-scoped holder. It is not in `SavedState`
  or on disk. Process death means locked by definition.
- Unlock runs on a Rust thread with coroutine cancellation. A lock or a back press drops the
  result and wipes it when it arrives.
- Search runs in Rust on the index built at unlock. Kotlin shows the returned metadata.

### Memory limits

Android devices have less memory than desktops. The limits are lower than the daemon's:

| Limit | Daemon | Android v1 |
|---|---|---|
| Database file | 128 MiB | 64 MiB |
| Decrypted entries | 32 MiB | 16 MiB |
| Argon2 memory in the file header | 1 GiB | 256 MiB |
| AES-KDF rounds | 2^31 | 2^28 |

A database beyond a limit fails with a clear message. It is never partly opened. The KDF
happens on one Rust thread; the UI shows "Unlocking…" and a progress spinner.

## 6. Security rules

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
5. **No screenshots.** `FLAG_SECURE` on the activity: no screenshots, and a hidden preview in
   the recents screen.
6. **Clipboard.** Set `ClipDescription.EXTRA_IS_SENSITIVE` (API 33+ hides the preview; API 31
   has no preview at all). Clear the clipboard with `clearPrimaryClip()` on the timer, on lock
   and on `onStop`. Known limit: Android 10+ stops background clipboard access, so a copy made
   while the app goes to the background can be cleared late. See risks.
7. **Locking.** Drop the `Vault`, wipe Rust buffers with `zeroize`, clear the clipboard, clear
   revealed values from the UI. Triggers: manual lock, app to background, screen off, idle
   timeout (default 5 min), process death.
8. **No stored password, no PIN.** The master password is passed as a `ByteArray` and zeroized
   after use. The one exception is opt-in: a user who ticks "Remember with fingerprint" has
   the master password sealed by an Android Keystore AES key that needs a biometric check for
   every use and is dropped when a new finger is enrolled. The phone stores ciphertext only;
   the vault still stays in memory only. Turning the option off deletes the ciphertext.
9. **Input checks before unlock.** Magic bytes and header are checked before the KDF, and the
   KDF settings are checked against the limits.

Known and accepted limits (document them in the README, not only here):

- Kotlin strings cannot be wiped. The Compose password field holds a `String` until the GC
  frees it. Rust buffers are wiped, the JVM heap is not. Same class of limit as the desktop's
  "parser freed memory is not scrubbed".
- The clipboard is shared with other apps. A keyboard clipboard history or a manager that
  ignores the sensitive hint may keep a copy. The app clears its own value.
- A rooted device or a debugger can read process memory while unlocked.
- `FLAG_SECURE` blocks screenshots and the recents preview. Check this on a device.

## 7. Android integration

- **File picker.** `ActivityResultContracts.OpenDocument` with `type = "*/*"` and
  `EXTRA_MIME_TYPES = ["application/octet-stream", "application/x-keepass2"]`. Android cannot
  filter by file extension, so accept the file and reject it in the core if the header is
  wrong. Show the chosen file name only, not its full path (SAF hides it).
- **Key file.** Same picker, optional, second field. Read at unlock time only.
- **Permission loss.** A persisted URI can stop working (file deleted, provider removed). Catch
  `SecurityException`/`FileNotFoundException`, forget the URI, ask for the file again.
- **Lifecycle.** `ProcessLifecycleOwner` gives `onStop` when the app leaves the foreground.
  Lock there. On `onStart`, show the unlock screen. The Activity is not kept alive with the
  vault unlocked.
- **Screen off.** `ACTION_SCREEN_OFF` receiver, registered while unlocked.
- **No internet.** No permission in the manifest. This is a feature and goes in the README.
- **Locale and accessibility.** All strings in `resources`, `contentDescription` on every icon,
  48 dp touch targets, passwords never read aloud by TalkBack unless the user reveals them.

## 8. UI/UX plan

Material 3, dynamic colour on Android 12+, light and dark following the system. One activity,
state-driven screens (no navigation library).

### Screens

1. **Unlock**
   - App title and a one-line "Read-only · stays on this device".
   - Database row: file name or "Choose a .kdbx file". Tap = picker. `Change` action if set.
   - Key file row: "None" or the file name. Optional.
   - Password field: masked, show/hide button, autofill not used.
   - `Unlock` button. Disabled while empty. Shows a spinner and "Unlocking…" during the KDF.
   - Inline error under the button, never a dialog: "Wrong password or key file",
     "This file is not a supported KeePass database", "This database is too large for this
     device", "Could not read the file".
   - Footnote: "Locked automatically after 5 minutes idle."
2. **Vault (search)**
   - Top app bar: title, lock button, overflow: *Settings*, *Change database*, *Close database*.
   - Search field, focused on open, with a clear button.
   - Before typing: recent entries under a "Recent" header; if none, a short hint.
   - List row: title (bold), username (secondary), group path (tertiary), small badges for
     username/password/TOTP. No masked secret text in the list.
   - Empty result: "No entries match". Query kept.
   - Tap a row: open the entry sheet. Long press: copy password, with a snackbar.
3. **Entry sheet** (bottom sheet, expands to full height on small screens)
   - Title, username, group path.
   - Field rows: Username, Password, URL, Notes, TOTP, plus custom fields.
   - Each row has a copy icon. Password and notes are masked; a show/hide button with
     "reveal for 10 s" auto-hide. TOTP shows the code and a ring with seconds left.
   - Copy feedback: snackbar "Password copied · clears in 15 s". Timer visible while it runs.
   - No back navigation trap: back closes the sheet, then the app.
4. **Settings** (sheet or separate screen)
   - Idle lock minutes (0 = off), clipboard clear seconds, recent count, hide passwords by
     default. Nothing about credentials.
   - "Forget this database" action.
   - About: version, licence, link to the repository, a short security note.

### Flows

- First run: Unlock screen with no file → picker → password → vault.
- Later runs: last file is pre-filled (URI in DataStore). The app never re-unlocks without the
  password.
- Copy: search → tap entry → tap copy → snackbar → return to search. The same entry is on top
  of "Recent" at the next unlock.
- Lock: button, background, screen off, or idle. All land on Unlock. The file stays chosen.

### Design details

- 16 dp screen padding, 12 dp card radius, list rows 72 dp, type scale from Material 3.
- Use colour for state, but never only colour: lock state also has a label.
- Search ignores case and diacritics, like the desktop app. v1 has plain fuzzy search; the fzf
  operators can come later.
- Ranking: entries used since unlock first, then by use count and last use (same rule as the
  daemon). Counts are stored by entry UUID only.
- Tablets and landscape: list and entry sheet side by side above 600 dp width.
- Text is selectable in the entry sheet? No for secrets by default; copy is the action.
- Motion is minimal; no animated secret text.
- Every screen has a stable state for rotation. Secrets that were revealed are hidden again
  after rotation, because the view state is not kept.

## 9. Build and test

- `android/` is a normal Gradle project: `settings.gradle.kts`, version catalogue, `app`.
- `core/` is a standalone Cargo crate with its own `Cargo.toml` and tests. `daemon/` can add a
  path dependency on it later, without a root workspace (keeps `daemon/Cargo.lock` and the
  release workflows as they are).
- Gradle tasks: `cargoHostBuild` (host library), `generateUniffiBindings` (Kotlin bindings),
  `cargoNdkBuild` (`.so` for `arm64-v8a` and `x86_64`). `preBuild` depends on all three.
  CI caches the Rust target directory.
- CI (new workflow, `android.yml`):
  - `cargo fmt --check`, `cargo clippy -D warnings`, `cargo test` in `core/` (desktop runner).
  - `./gradlew assembleDebug lint testDebugUnitTest` with the NDK installed.
  - One instrumented smoke test on an API 31 and a current emulator: unlock the fixture
    database, search, copy, lock. The fixture is `test-password`, as in `daemon/tests`.
- Kotlin unit tests cover the ViewModel and the repository with a fake core port. Rust tests
  cover open/search/TOTP limits and wipes.
- Manual check on a real device with a real KeePassXC database before each release, including:
  file picked from Google Drive/AOSP DocumentsUI, screen off while unlocked, app switch,
  wrong password, big Argon2 database, TOTP.
- Release: signed AAB, no Play requirement yet. Do not set up signing until asked.

## 10. Milestones

| Milestone | Result | Key risks |
|---|---|---|
| M0 | Plan and progress docs | none |
| M1 | `core/` crate extracted from `daemon/src` with tests passing on the desktop; UniFFI API defined | extraction drags in desktop-only code |
| M2 | Android project builds with the `.so`; the app starts and lists the fixture database | NDK/UniFFI toolchain |
| M3 | Unlock from the system picker, read-only, with URI persistence | provider differences, permission loss |
| M4 | Search list, entry sheet, copy with timer, TOTP | UI scope creep |
| M5 | Locking rules, `FLAG_SECURE`, backup off, clipboard hardening | lifecycle races, clipboard limits |
| M6 | Settings, recents/ranking, error states, empty states | polish only |
| M7 | Release build and README | none |
| M8 | Autofill service (separate plan) | Autofill API complexity, matching quality |

Autofill design (M8, sketch): `AutofillService` with inline suggestions. Datasets only while
the vault is unlocked; matching by the entry URL's host against the foreground app's package
name, learned from saved matches. Do not add `onSaveRequest`. No network lookup of package
names. Fill a username/password pair into the focused fields. PIN/biometric auth per fill is a
`Dataset` authentication with `FLAG_SECURE` UI.

## 11. Risks and open questions

1. **Clipboard clearing in the background is not guaranteed.** Mitigation: clear on `onStop`
   and again on `onStart`, plus a short timer. Document it.
2. **A content provider can hang.** The two-step read keeps the password out of that wait, but
   the read thread cannot always be killed. Mitigation: read with a timeout and drop the result
   on timeout; leave the lock path free.
3. **Argon2 memory on low-RAM devices.** Mitigation: 256 MiB cap and check
   `ActivityManager.getMemoryClass()` before the KDF. Refuse with a clear message.
4. **UniFFI + `cargo-ndk` build complexity** for contributors without the NDK. Mitigation:
   prebuilt `debug` `.so` in CI artifacts, clear README steps, and a `--offline` fake-core
   flavour for UI work.
5. **Licence check of the Rust dependencies** must be done before release.
6. **`applicationId` and app name** must be confirmed before the first published build.
7. **No file-change watching.** The vault reloads on unlock only, plus a manual *Reload*. SAF
   gives no reliable change events. Ask if this is acceptable.
