# Keepick for Android

Native Android 12+ app that opens one KeePass `.kdbx` file **read-only**. It is part of the
[fork sudiplun/keepick](https://github.com/sudiplun/keepick), which keeps the original
[OmaKeePick for Omarchy](https://github.com/mirecad/omakeepick) plugin and daemon. The design,
status and open items are in [ANDROID.md](ANDROID.md).

The app is a Jetpack Compose UI over [`../core`](../core), a Rust crate that parses and
searches the database. The database and every secret stay in Rust memory. The app has no
`INTERNET` permission and does not ask for storage permission.

## What it does

- Pick a `.kdbx` file with the system file picker. The app keeps a read-only URI permission.
- Unlock with the master password and an optional key file.
- Fuzzy search over title, username, URL, group path, tags and notes. An empty query shows
  used entries first, then every other entry.
- Show an entry's fields, reveal a value for 10 seconds, and copy username, password, URL,
  notes, TOTP or a custom field.
- Copy uses the sensitive clipboard hint and clears the clipboard after 15 seconds by default.
- Lock on demand, on screen off, when the app leaves the screen, and after an idle timeout.
- Optional fingerprint unlock: the master password is sealed with an Android Keystore key that
  needs a biometric check for every use and is dropped when a new finger is enrolled.
- No network, no analytics, no backup.

## Requirements

- JDK 17 or newer (the build was tested with JDK 21).
- Android SDK with platform 37.1, build tools 37.0.0, NDK `28.2.13676358`.
- Rust with the Android targets:

  ```sh
  rustup target add aarch64-linux-android x86_64-linux-android
  cargo install cargo-ndk
  ```

- `ANDROID_HOME` or `ANDROID_SDK_ROOT` set, or `sdk.dir` in `android/local.properties`.
  `ANDROID_NDK_HOME` is optional; the build falls back to `$ANDROID_HOME/ndk/28.2.13676358`.

## Build

```sh
cd android
./gradlew assembleDebug
```

The build runs three Rust tasks before the Kotlin compile:

| Task | What it does |
|---|---|
| `cargoHostBuild` | builds the core for this machine, for the binding generator |
| `generateUniffiBindings` | writes the Kotlin bindings into `app/build/generated/uniffi` |
| `cargoNdkBuild` | builds `libomakeepick_core.so` for `arm64-v8a` and `x86_64` into `app/build/rustJniLibs` |

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. The application id is
`com.sudiplun.keepick`.

Install it on a connected device or emulator with:

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

To build on a remote machine over SSH with Mutagen, run `./dev android` from the repository
root. See [../docs/BUILD_MUTAGEN.md](../docs/BUILD_MUTAGEN.md).

A debug build leaves `FLAG_SECURE` off so the UI can be checked with `adb screencap`. A
release build always sets `FLAG_SECURE`, which blocks screenshots and the recents preview.

## Settings

Settings are stored with DataStore and hold no secrets:

| Setting | Default | Meaning |
|---|---|---|
| Idle lock | 5 minutes | lock after this many minutes without use (0 = never) |
| Background lock | right away | off, right away, or after n seconds when the app leaves the screen |
| Clipboard clear | 15 seconds | clear a copied value after this long (0 = never) |
| Fingerprint unlock | off | seal the master password for biometric unlock |
| Theme | System | System, Light or Dark |

## Security notes

- The manifest requests only `USE_BIOMETRIC` (for the optional fingerprint unlock). There is
  no `INTERNET` permission and no storage permission.
- The database is opened read-only through `ContentResolver.openFileDescriptor(uri, "r")`.
- `allowBackup="false"` and `dataExtractionRules` exclude everything from backup.
- Decrypted data lives in Rust memory only. No secret is written to DataStore, logs,
  notifications, intents or `SavedStateHandle`.
- Kotlin strings cannot be wiped. The password field holds a `String` until the GC frees it;
  Rust buffers are wiped with `zeroize`.
- The clipboard is shared with other apps. A keyboard history or a clipboard manager that
  ignores the sensitive hint may keep a copy.
- A rooted device or a debugger can read process memory while the vault is unlocked.
- Memory limits on Android are lower than on the desktop: database file 64 MiB, decrypted
  entries 16 MiB, Argon2 memory 256 MiB, AES-KDF rounds 2^28.
- See [ANDROID.md](ANDROID.md#security-rules) for the full security rules and accepted limits.

## Sign a release

Make the key once, in this directory:

```sh
keytool -genkeypair -v \
  -keystore keepick-release.jks \
  -alias keepick \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -storetype PKCS12
```

`key.properties` in this directory gives the build the key and its passwords. It is not in
git, and neither is `*.jks`. `key.properties.example` shows the fields. Without a usable
`key.properties` a release build is unsigned. Then:

```sh
./gradlew assembleRelease bundleRelease
```

The APK is at `app/build/outputs/apk/release/`, the AAB at `app/build/outputs/bundle/release/`.

## CI and CD

- `.github/workflows/android-ci.yml` runs the core tests (`cargo fmt`, `clippy`, `test`) and
  builds the debug APK.
- `.github/workflows/android-release.yml` builds the signed APK and AAB on an `android-v*`
  tag and attaches them to a GitHub release. It needs the secrets `RELEASE_KEYSTORE_BASE64`,
  `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`.
  `base64 -w0 keepick-release.jks` gives the keystore value. The tag sets the app version and
  the file names, for example `Keepick-android-release-v0.1.0.apk`. A manual run needs
  `release_tag` and builds that existing tag again.

The desktop plugin and daemon have their own workflows, `ci.yml` and `release.yml`, and are
unchanged by the Android app.

## Test the Rust core

```sh
cd ../core
cargo test
cargo fmt --check
cargo clippy --all-targets
```

The fixtures are shared with the desktop daemon: `../daemon/tests/fixtures/password.kdbx`
(password `test-password`). The core is also used by the daemon by path dependency; a bug
fixed in one place is fixed in both.

## What is not here yet

- No tablet two-pane layout, no Autofill service.
- No unit tests for the view model yet.
- Picker, unlock, search, copy and fingerprint flows still need a full manual check on a
  device (see [ANDROID.md](ANDROID.md#open-items)).
