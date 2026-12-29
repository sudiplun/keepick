//! Desktop-only part of the vault: reading the files from disk, the file stamp that tells a
//! real change from a spurious event, and the unlocked database with what it takes to reload
//! it. The KDBX parsing, the index and the searchable entries live in `omakeepick-core` and
//! are re-exported here, so `crate::vault::…` keeps working.

pub use omakeepick_core::vault::*;

use std::io::ErrorKind;
use std::path::{Path, PathBuf};

use keepass::Database;
use keepass::db::EntryRef;
use zeroize::Zeroizing;

use crate::quickunlock::QuickBlob;

/// Largest database we read. Real databases are far smaller; without a cap a device node or
/// a sparse file would be read into memory whole.
///
/// Opening a database takes five to seven times its size in memory when its contents do not
/// compress. At this size that is up to 0.9 GiB, which the helper's limit
/// (`opener::HELPER_MEMORY_BYTES`) has room for.
pub const MAX_DATABASE_BYTES: u64 = 128 << 20;
const MAX_KEYFILE_BYTES: u64 = 16 << 20;

/// When the database file was last written and how big it is, as of the moment it was read.
/// Tells a real change from a spurious file event.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Stamp {
    modified: (i64, i64),
    len: u64,
}

impl Stamp {
    pub const BYTES: usize = 24;

    fn of(meta: &std::fs::Metadata) -> Self {
        use std::os::unix::fs::MetadataExt;
        Stamp { modified: (meta.mtime(), meta.mtime_nsec()), len: meta.len() }
    }

    pub fn to_bytes(self) -> [u8; Self::BYTES] {
        let mut out = [0u8; Self::BYTES];
        out[..8].copy_from_slice(&self.modified.0.to_le_bytes());
        out[8..16].copy_from_slice(&self.modified.1.to_le_bytes());
        out[16..].copy_from_slice(&self.len.to_le_bytes());
        out
    }

    pub fn from_bytes(bytes: &[u8; Self::BYTES]) -> Self {
        let field = |at: usize| -> [u8; 8] { bytes[at..at + 8].try_into().expect("8 bytes") };
        Stamp {
            modified: (i64::from_le_bytes(field(0)), i64::from_le_bytes(field(8))),
            len: u64::from_le_bytes(field(16)),
        }
    }
}

/// Reads a regular file of at most `limit` bytes. Anything else (a FIFO, which would block the
/// open forever; a device; a huge file) is refused.
///
/// This can still hang for as long as the file system likes (a network mount that stopped
/// answering), so it must only run where no secret is held: in the `opener` helper, before it
/// is given the credentials, or in the daemon before it has a key.
fn read_file(path: &Path, limit: u64) -> Result<(Zeroizing<Vec<u8>>, Stamp), std::io::Error> {
    use std::io::Read;
    use std::os::unix::fs::OpenOptionsExt;
    let too_large = || std::io::Error::other("the file is too large");
    // O_NONBLOCK makes opening a FIFO return at once; regular files ignore it.
    let file = std::fs::OpenOptions::new().read(true).custom_flags(libc::O_NONBLOCK).open(path)?;
    let meta = file.metadata()?;
    if !meta.is_file() {
        return Err(std::io::Error::other("not a regular file"));
    }
    if meta.len() > limit {
        return Err(too_large());
    }
    let mut data = Zeroizing::new(Vec::with_capacity(meta.len() as usize));
    // The file may grow after fstat: cap the read itself as well.
    (&file).take(limit + 1).read_to_end(&mut data)?;
    if data.len() as u64 > limit {
        return Err(too_large());
    }
    Ok((data, Stamp::of(&meta)))
}

pub fn read_keyfile(path: &Path) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    read_file(path, MAX_KEYFILE_BYTES).map(|(data, _)| data).map_err(|e| match e.kind() {
        ErrorKind::NotFound => VaultError::NotFound(path.to_path_buf()),
        _ => VaultError::Keyfile(e.to_string()),
    })
}

/// Decrypts the database at `path` in this process. The daemon does not: it goes through
/// `opener`. Runs the KDF, so call it from a blocking thread.
pub fn open_database(path: &Path, key: &KeyMaterial) -> Result<Database, VaultError> {
    parse_database(&read_database(path)?.0, key)
}

/// The raw database file and its stamp; `parse_database` decrypts it. Messages never include
/// the path: they can end up in a notification.
pub fn read_database(path: &Path) -> Result<(Zeroizing<Vec<u8>>, Stamp), VaultError> {
    read_file(path, MAX_DATABASE_BYTES).map_err(|e| match e.kind() {
        ErrorKind::NotFound => VaultError::NotFound(path.to_path_buf()),
        _ => VaultError::Io(format!("Cannot read the database file: {e}")),
    })
}

/// An unlocked database plus everything needed to reload it.
pub struct OpenDb {
    pub path: PathBuf,
    pub keyfile: Option<PathBuf>,
    pub key: KeyMaterial,
    pub quick: Option<QuickBlob>,
    pub db: Database,
    pub index: Index,
}

impl OpenDb {
    /// Builds the index as well. The daemon has it built along with taking the database over
    /// and uses [`OpenDb::with_index`].
    pub fn new(
        path: PathBuf,
        keyfile: Option<PathBuf>,
        key: KeyMaterial,
        quick: Option<QuickBlob>,
        db: Database,
    ) -> Self {
        let index = Index::build(&db);
        OpenDb::with_index(path, keyfile, key, quick, db, index)
    }

    pub fn with_index(
        path: PathBuf,
        keyfile: Option<PathBuf>,
        key: KeyMaterial,
        quick: Option<QuickBlob>,
        db: Database,
        index: Index,
    ) -> Self {
        OpenDb { path, keyfile, key, quick, db, index }
    }

    /// `index` is the index of `db`.
    pub fn replace_database(&mut self, db: Database, index: Index) {
        self.db = db;
        self.index = index;
    }

    pub fn indexed(&self, uuid: &str) -> Option<&IndexedEntry> {
        self.index.get(uuid)
    }

    pub fn entry(&self, uuid: &str) -> Option<EntryRef<'_>> {
        self.indexed(uuid).and_then(|e| self.db.entry(e.id))
    }
}
