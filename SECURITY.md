# Security policy

OmaKeePick and Keepick handle KeePass master passwords and the secrets in your database, so
security reports are very welcome.

This repository ([sudiplun/keepick](https://github.com/sudiplun/keepick)) is a fork of the
original [mirecad/omakeepick](https://github.com/mirecad/omakeepick). The Omarchy plugin and
its daemon come from upstream; this fork adds **Keepick for Android** in
[`android/`](android/README.md) on the shared Rust core in [`core/`](core).

## Reporting a vulnerability

Report it privately through
[GitHub's private vulnerability reporting](https://github.com/sudiplun/keepick/security/advisories/new),
not in a public issue. For a bug in the upstream Omarchy plugin or daemon, you can also report
it at
[mirecad/omakeepick](https://github.com/mirecad/omakeepick/security/advisories/new).
Please include:

- the version (`omakeepickd --version`, or the Keepick version from Android Settings → About),
- what an attacker needs: another local user, a process running as you, physical access…
- steps to reproduce.

The fix ships in a new release, and the advisory is published once that release is out.

## Supported versions

Only the latest release gets fixes. `omarchy plugin update mirecad.omakeepick` installs the
latest Omarchy plugin release. The Android app version is in `android/app/build.gradle.kts`.

## Scope

In scope are `omakeepickd`, the Omarchy shell plugin, the shared `core/` Rust crate and the
Keepick Android app, for example:

- a password, PIN, note or TOTP secret reaching the shell process, Android storage, a command
  line, a log, a notification or a file;
- the socket accepting a connection from another user;
- getting past the quick-unlock PIN without knowing it, or past its three-attempt limit;
- the database staying unlocked after an idle lock, screen lock, suspend, backgrounding, screen
  off or *Close database*;
- the Android app opening the database for writing, requesting network access, or sending a
  secret off the device;
- reading the Android vault from a backup, a screenshot or the recents preview.

Bugs in KeePass or the KDBX format, `wtype`, `wl-clipboard`, Omarchy or Android belong
upstream.
