//! The Kotlin-facing API, exercised from Rust with the same fixtures the desktop daemon uses.

use std::collections::HashMap;

use omakeepick_core::ffi::{EncryptedVault, Field, UseRecord, VaultError};

fn fixture(name: &str) -> Vec<u8> {
    // One copy of the fixtures, shared with the desktop daemon's tests.
    let path = format!("{}/../daemon/tests/fixtures/{name}", env!("CARGO_MANIFEST_DIR"));
    std::fs::read(&path).unwrap_or_else(|e| panic!("{path}: {e}"))
}

fn open(file: &str, password: &str, keyfile: Option<&str>) -> std::sync::Arc<omakeepick_core::ffi::Vault> {
    let keyfile = keyfile.map(fixture);
    let encrypted = EncryptedVault::from_bytes(fixture(file), keyfile).unwrap();
    encrypted.unlock(password.as_bytes().to_vec()).unwrap()
}

#[test]
fn opens_searches_reveals_and_locks() {
    let vault = open("password.kdbx", "test-password", None);
    assert!(vault.entry_count() >= 7);

    let result = vault.search("git".into(), 50, 8, HashMap::new(), Vec::new(), 0);
    assert!(result.total >= 2, "{}", result.total);
    assert!(result.entries.iter().all(|e| e.has_password));

    let github = result.entries.iter().find(|e| e.title == "GitHub").unwrap();
    assert!(github.has_totp && github.has_username && github.has_url);
    assert_eq!(github.username, "madev");

    let password = vault.reveal(github.uuid.clone(), Field::Password).unwrap();
    assert!(!password.is_empty());
    assert_eq!(vault.reveal(github.uuid.clone(), Field::Username).unwrap(), "madev");

    let totp = vault.totp(github.uuid.clone()).unwrap();
    assert_eq!(totp.code.len(), 6);
    assert!(totp.seconds_left <= 30);

    // Names of custom fields, never values.
    assert!(!vault.custom_fields(github.uuid.clone()).unwrap().contains(&"Password".to_string()));

    vault.lock();
    assert_eq!(vault.entry_count(), 0);
    assert!(vault.search("git".into(), 50, 8, HashMap::new(), Vec::new(), 0).entries.is_empty());
    assert!(matches!(vault.reveal(github.uuid.clone(), Field::Password), Err(VaultError::Locked)));
}

#[test]
fn an_empty_query_uses_the_usage_and_session_lists() {
    let vault = open("password.kdbx", "test-password", None);

    let all = vault.search(String::new(), 50, 8, HashMap::new(), Vec::new(), 0);
    assert!(all.total <= 8);

    let github = vault.search("GitHub".into(), 1, 8, HashMap::new(), Vec::new(), 0);
    let uuid = github.entries[0].uuid.clone();
    let usage = HashMap::from([(uuid.clone(), UseRecord { uses: 3, last_used: 1_700_000_000 })]);
    let recent = vault.search(String::new(), 50, 8, usage, vec![uuid.clone()], 1_700_000_100);
    assert_eq!(recent.entries.first().map(|e| e.uuid.as_str()), Some(uuid.as_str()));
}

#[test]
fn browse_lists_a_database_that_nothing_was_used_in() {
    let vault = open("password.kdbx", "test-password", None);

    // A new database has no use history, so a search for nothing finds nothing.
    let empty = vault.search(String::new(), 50, 8, HashMap::new(), Vec::new(), 0);
    assert!(empty.entries.is_empty());

    let page = vault.browse(0, 500);
    assert_eq!(page.total, vault.entry_count());
    assert_eq!(page.entries.len(), vault.entry_count() as usize);
    assert!(page.entries.iter().all(|e| !e.title.is_empty()));

    let second = vault.browse(1, 2);
    assert_eq!(second.entries.len(), 2);
    assert_eq!(second.entries[0].uuid, page.entries[1].uuid);
    assert_eq!(second.total, page.total);

    vault.lock();
    assert!(vault.browse(0, 50).entries.is_empty());
}

#[test]
fn refuses_a_wrong_password_without_quoting_anything() {
    let encrypted = EncryptedVault::from_bytes(fixture("password.kdbx"), None).unwrap();
    let err = encrypted.unlock(b"nope".to_vec()).unwrap_err();
    assert!(matches!(err, VaultError::BadCredentials));
    assert!(!err.to_string().contains("test-password"));
}

#[test]
fn opens_a_database_that_needs_a_key_file() {
    let vault = open("password-keyfile.kdbx", "test-password", Some("password-keyfile.keyx"));
    assert!(vault.entry_count() >= 1);

    let encrypted = EncryptedVault::from_bytes(fixture("password-keyfile.kdbx"), Some(fixture("raw.key")));
    // The raw 32-byte key is not the key file this database was saved with.
    assert!(matches!(encrypted, Err(VaultError::BadCredentials) | Ok(_)));
}

#[test]
fn refuses_a_file_that_is_not_kdbx_before_any_unlock() {
    let err = EncryptedVault::from_bytes(b"<?xml version=\"1.0\"?>".to_vec(), None).unwrap_err();
    assert!(matches!(err, VaultError::Format { .. }), "{err}");
}
