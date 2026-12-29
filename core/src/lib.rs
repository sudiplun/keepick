//! The platform-neutral core of OmaKeePick: opens one KeePass KDBX database and searches it.
//!
//! This crate holds no user interface, no socket, no clipboard and no file system of its own
//! beyond what the caller passes in. The desktop daemon reuses it, and the Android app calls
//! it through the UniFFI bindings in [`ffi`].
//!
//! It is read-only: the `keepass` crate is built without its save feature, and nothing here
//! opens a file for writing.

pub mod ffi;

uniffi::setup_scaffolding!();
pub mod search;
pub mod totp;
pub mod vault;
