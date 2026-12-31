# Remote build workflow with Mutagen

Use this workflow when the laptop should remain the source of truth for code and the remote
machine should handle checks and builds. Mutagen syncs local changes over SSH; Git is not pushed
and GitHub Actions is not involved. The direct local build steps are in
[android/README.md](../android/README.md) and [README.md](../README.md).

## Setup

Install Mutagen and OpenSSH on the laptop. Add an SSH alias for the remote machine to the local
SSH config.

Create the ignored local Mutagen config for that alias:

```bash
./dev host your-ssh-alias
```

A new cloud machine needs 20 GB of disk, 8 GB of RAM, SSH key access and passwordless `sudo`.
Install the build tools on it:

```bash
./dev provision
```

Provisioning installs JDK 21, the Android SDK with platform 37.1, build tools 37.0.0 and NDK
`28.2.13676358`, Rust with the Android targets, and `cargo-ndk`.

Copy the release signing files, which are never synced, if you want signed release builds:

```bash
ssh your-ssh-alias mkdir -p keepick-dev/android
scp android/key.properties android/keepick-release.jks your-ssh-alias:keepick-dev/android/
```

Start the sync session once and check its status:

```bash
./dev setup
./dev status
```

To move to another machine, run `./dev host <new-alias>`, then `./dev provision` and
`./dev setup`. `./dev host` stops the sync and keeps the files on the old machine.

## Build commands

Run these from the repository root:

```bash
./dev android
./dev android release
./dev android all
./dev core
./dev daemon
./dev all
```

`./dev android` builds the debug APK. `./dev android release` builds the release APK and AAB.
`./dev android all` builds both variants. `./dev core` runs `cargo fmt --check`, Clippy with
warnings as errors, and `cargo test` in `core/`. `./dev daemon` runs the same checks in
`daemon/` and builds `omakeepickd` in release mode. `./dev all` runs the core and daemon checks,
builds the daemon, and builds both Android variants.

Every command flushes source changes to the remote machine before building and copies generated
artifacts back to `build/remote-artifacts/<run-id>/`. If a later build in `./dev all` fails,
artifacts from earlier successful builds are still downloaded.

File names end with the version, for example `Keepick-android-debug-v0.1.0.apk`. The version is
the newest `android-v*` git tag, or `0.1.0` if there is no tag. Set `VERSION_NAME` to use another
one: `VERSION_NAME=0.2.0 ./dev android release`. Set `VERSION_CODE` too if the Android version
code must change.

## Remote machine setup

The remote machine needs JDK 21, the Android SDK with `platforms;android-37.1`,
`build-tools;37.0.0` and NDK `28.2.13676358`, plus Rust with the Android targets and
`cargo-ndk`. `./dev provision` installs whatever is missing and is safe to run again. It accepts
the Android SDK licences, adds 4 GB of swap when the machine has under 12 GB of RAM and no swap,
and keeps an existing Rust toolchain. It supports x86_64 machines with `apt` or `dnf` and needs
root or passwordless `sudo`. It copies no secrets.

Release builds use `android/key.properties` and its keystore if they are present in the remote
project directory. Without them, Gradle builds an unsigned release.

Keep remote-only signing files in the remote project directory. Mutagen excludes `.git`, build
directories, Rust `target` directories, local SDK configuration, signing files, and the local
Mutagen config. Gradle and Cargo caches stay on the remote machine.

## Local APK testing

Install a downloaded debug APK on a connected Android device with:

```bash
adb install -r <path-to-debug-apk>
```

Choose an APK under the artifacts directory printed by `./dev android`.
