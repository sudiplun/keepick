package mirecad.omakeepick.data

import uniffi.omakeepick_core.Field as CoreField
import uniffi.omakeepick_core.UseRecord
import uniffi.omakeepick_core.Vault

/** One search result. Holds no secret. */
data class Entry(
    val uuid: String,
    val title: String,
    val username: String,
    val group: String,
    val hasUsername: Boolean,
    val hasPassword: Boolean,
    val hasUrl: Boolean,
    val hasNotes: Boolean,
    val hasTotp: Boolean,
)

data class SearchPage(val entries: List<Entry>, val total: Int)

data class Totp(val code: String, val secondsLeft: Int)

/** A value the user asked for, one at a time. */
sealed interface SecretField {
    data object Username : SecretField
    data object Password : SecretField
    data object Url : SecretField
    data object Notes : SecretField
    data object Totp : SecretField
    data class Custom(val name: String) : SecretField

    /** The key under which the UI keeps a revealed value, if it may show one at all. */
    val key: String
        get() = when (this) {
            Username -> "username"
            Password -> "password"
            Url -> "url"
            Notes -> "notes"
            Totp -> "totp"
            is Custom -> "custom:$name"
        }
}

/**
 * The boundary between the UI and the Rust core. The real one is [CoreVaultPort]; tests use a
 * fake with the same shape.
 */
interface VaultPort {
    fun entryCount(): Int

    fun search(
        query: String,
        limit: Int,
        recent: Int,
        usage: Map<String, UseCount>,
        session: List<String>,
        now: Long,
    ): SearchPage

    /** Every entry, in title order: what the list shows when the search box is empty. */
    fun browse(from: Int, limit: Int): SearchPage

    fun reveal(uuid: String, field: SecretField): String

    fun totp(uuid: String): Totp

    fun customFields(uuid: String): List<String>

    fun lock()
}

/** Calls the UniFFI-generated object. Every method is synchronous; call it off the main thread. */
class CoreVaultPort(private val vault: Vault) : VaultPort {
    override fun entryCount(): Int = vault.entryCount().toInt()

    override fun search(
        query: String,
        limit: Int,
        recent: Int,
        usage: Map<String, UseCount>,
        session: List<String>,
        now: Long,
    ): SearchPage {
        val coreUsage = usage.mapValues { (_, value) ->
            UseRecord(uses = value.uses.toUInt(), lastUsed = value.lastUsed)
        }
        val page = vault.search(
            query = query,
            limit = limit.toUInt(),
            recent = recent.toUInt(),
            usage = coreUsage,
            session = session,
            now = now,
        )
        return SearchPage(page.entries.map { it.toEntry() }, page.total.toInt())
    }

    private fun uniffi.omakeepick_core.EntryInfo.toEntry() = Entry(
        uuid = uuid,
        title = title,
        username = username,
        group = group,
        hasUsername = hasUsername,
        hasPassword = hasPassword,
        hasUrl = hasUrl,
        hasNotes = hasNotes,
        hasTotp = hasTotp,
    )

    override fun browse(from: Int, limit: Int): SearchPage {
        val page = vault.browse(from.toUInt(), limit.toUInt())
        return SearchPage(page.entries.map { it.toEntry() }, page.total.toInt())
    }

    override fun reveal(uuid: String, field: SecretField): String =
        vault.reveal(uuid, field.toCore())

    override fun totp(uuid: String): Totp {
        val code = vault.totp(uuid)
        return Totp(code.code, code.secondsLeft.toInt())
    }

    override fun customFields(uuid: String): List<String> = vault.customFields(uuid)

    override fun lock() = vault.lock()

    private fun SecretField.toCore(): CoreField = when (this) {
        SecretField.Username -> CoreField.Username
        SecretField.Password -> CoreField.Password
        SecretField.Url -> CoreField.Url
        SecretField.Notes -> CoreField.Notes
        SecretField.Totp -> CoreField.Totp
        is SecretField.Custom -> CoreField.Custom(name)
    }
}
