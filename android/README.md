# Keepick for Android

Native Android 12+ app that opens one KeePass `.kdbx` file read-only. The plan is in
[../PLAN.md](../PLAN.md); progress in [../PROGRESS.md](../PROGRESS.md).

The app is a Compose UI over `../core`, a Rust crate that parses and searches the database.
The database and every secret stay in Rust memory. The app has no `INTERNET` permission.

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
git, and neither is `*.jks`. Without a usable `key.properties` a release build is unsigned.
Then:

```sh
./gradlew assembleRelease bundleRelease
```

The APK is at `app/build/outputs/apk/release/`, the AAB at `app/build/outputs/bundle/release/`.

## CI and CD

- `.github/workflows/android-ci.yml` runs the core tests and builds the debug APK.
- `.github/workflows/android-release.yml` builds the signed APK and AAB on an `android-v*`
tag and attaches them to a GitHub release. It needs the secrets `RELEASE_KEYSTORE_BASE64`,
`RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`.
  `base64 -w0 keepick-release.jks` gives the keystore value. For a manual run from a branch,
  provide `release_tag` to attach the builds to that Android release instead of the branch name.

## Test the Rust core

```sh
cd ../core
cargo test
cargo fmt --check
cargo clippy --all-targets
```

The fixtures are shared with the desktop daemon: `daemon/tests/fixtures/password.kdbx`
(password `test-password`).

## What is not here yet

- No tablet two-pane layout, no Autofill service.
- No unit tests for the view model yet.
