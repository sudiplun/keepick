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

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. It is not signed for release.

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

- No settings screen, no tablet two-pane layout, no Autofill service.
- No CI workflow. The desktop workflows in `../.github/workflows` are unchanged.
