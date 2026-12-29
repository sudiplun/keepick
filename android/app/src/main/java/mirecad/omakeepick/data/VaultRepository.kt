package mirecad.omakeepick.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.omakeepick_core.EncryptedVault

/** Opens one database from the system file picker. Read-only: there is no write path here. */
class VaultRepository(private val context: Context) {
    /**
     * Reads the database (and key file) first, then runs the key derivation with the password.
     * The file descriptors come from `openFileDescriptor(uri, "r")` and are owned by Rust
     * after `detachFd`, which closes them when the read ends.
     */
    suspend fun open(database: Uri, keyfile: Uri?, password: CharArray): VaultPort {
        // The Kotlin String from the text field cannot be wiped. This byte copy can.
        val bytes = password.concatToString().toByteArray(Charsets.UTF_8)
        try {
            return openBytes(database, keyfile, bytes)
        } finally {
            bytes.fill(0)
        }
    }

    /** For a password that is already bytes, as the fingerprint unlock gives it. */
    suspend fun openBytes(database: Uri, keyfile: Uri?, password: ByteArray): VaultPort =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val databasePfd = resolver.openFileDescriptor(database, "r")
                ?: throw java.io.FileNotFoundException("Cannot open the database")
            var keyfilePfd = null as android.os.ParcelFileDescriptor?
            try {
                keyfilePfd = keyfile?.let { resolver.openFileDescriptor(it, "r") }
                val encrypted = EncryptedVault.fromFileDescriptors(
                    databaseFd = databasePfd.detachFd(),
                    keyfileFd = keyfilePfd?.detachFd(),
                )
                CoreVaultPort(encrypted.unlock(password))
            } finally {
                // After detachFd the descriptor is -1 and close() does nothing; if an earlier
                // step failed, this closes the stream.
                runCatching { databasePfd.close() }
                runCatching { keyfilePfd?.close() }
            }
        }

    /** The name the file provider shows; the real path is not available with the file picker. */
    suspend fun displayName(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }
}
