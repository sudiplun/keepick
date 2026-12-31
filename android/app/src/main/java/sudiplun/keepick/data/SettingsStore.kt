package sudiplun.keepick.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class UseCount(val uses: Int, val lastUsed: Long)

data class AppSettings(
    val databaseUri: String? = null,
    val keyfileUri: String? = null,
    val idleLockMinutes: Int = 5,
    val clipboardSeconds: Int = 15,
    val recentCount: Int = 8,
    /** `-1` locks never when the app leaves the screen, `0` locks at once, `n` after n seconds. */
    val backgroundLockSeconds: Int = 0,
    val usage: Map<String, UseCount> = emptyMap(),
    /** `system`, `light` or `dark`. */
    val themeMode: String = "system",
    /** The switch in the settings: fingerprint unlock on or off. */
    val biometricEnabled: Boolean = false,
    /** The master password sealed by [BiometricStore], or null when nothing is stored yet. */
    val biometricCredential: String? = null,
)

private val Context.dataStore by preferencesDataStore(name = "omakeepick")

/**
 * The only things this app stores: the last file URIs, a few settings, and per-entry use
 * counts by UUID. No password, no field value, no database content.
 */
class SettingsStore(private val context: Context) {
    private object Keys {
        val DATABASE = stringPreferencesKey("database_uri")
        val KEYFILE = stringPreferencesKey("keyfile_uri")
        val IDLE_MINUTES = intPreferencesKey("idle_minutes")
        val CLIPBOARD_SECONDS = intPreferencesKey("clipboard_seconds")
        val RECENT_COUNT = intPreferencesKey("recent_count")
        val BACKGROUND_SECONDS = intPreferencesKey("background_lock_seconds")
        val USAGE = stringSetPreferencesKey("usage")
        val BIOMETRIC = stringPreferencesKey("biometric_credential")
        val BIOMETRIC_ENABLED = booleanPreferencesKey("biometric_enabled")
        val THEME = stringPreferencesKey("theme_mode")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            databaseUri = prefs[Keys.DATABASE],
            keyfileUri = prefs[Keys.KEYFILE],
            idleLockMinutes = prefs[Keys.IDLE_MINUTES] ?: 5,
            clipboardSeconds = prefs[Keys.CLIPBOARD_SECONDS] ?: 15,
            recentCount = prefs[Keys.RECENT_COUNT] ?: 8,
            backgroundLockSeconds = prefs[Keys.BACKGROUND_SECONDS] ?: 0,
            usage = parseUsage(prefs[Keys.USAGE].orEmpty()),
            themeMode = prefs[Keys.THEME] ?: "system",
            biometricEnabled = prefs[Keys.BIOMETRIC_ENABLED] ?: false,
            biometricCredential = prefs[Keys.BIOMETRIC],
        )
    }

    suspend fun setDatabase(uri: String?) {
        context.dataStore.edit { prefs ->
            if (uri == null) {
                prefs.remove(Keys.DATABASE)
                prefs.remove(Keys.KEYFILE)
                prefs.remove(Keys.BIOMETRIC)
                prefs.remove(Keys.BIOMETRIC_ENABLED)
            } else {
                // The sealed password belongs to the file it opened.
                if (prefs[Keys.DATABASE] != uri) prefs.remove(Keys.BIOMETRIC)
                prefs[Keys.DATABASE] = uri
            }
        }
    }

    suspend fun setKeyfile(uri: String?) {
        context.dataStore.edit { prefs ->
            if (uri == null) prefs.remove(Keys.KEYFILE) else prefs[Keys.KEYFILE] = uri
        }
    }

    suspend fun setThemeMode(mode: String) {
        val clean = if (mode in setOf("system", "light", "dark")) mode else "system"
        context.dataStore.edit { prefs -> prefs[Keys.THEME] = clean }
    }

    suspend fun setBiometricEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.BIOMETRIC_ENABLED] = enabled }
    }

    /** Stores the sealed password, or drops it. The plaintext password is never written. */
    suspend fun setBiometricCredential(value: String?) {
        context.dataStore.edit { prefs ->
            if (value == null) prefs.remove(Keys.BIOMETRIC) else prefs[Keys.BIOMETRIC] = value
        }
    }

    suspend fun setIdleMinutes(minutes: Int) {
        context.dataStore.edit { it[Keys.IDLE_MINUTES] = minutes.coerceIn(0, 240) }
    }

    suspend fun setClipboardSeconds(seconds: Int) {
        context.dataStore.edit { it[Keys.CLIPBOARD_SECONDS] = seconds.coerceIn(0, 600) }
    }

    suspend fun setRecentCount(count: Int) {
        context.dataStore.edit { it[Keys.RECENT_COUNT] = count.coerceIn(0, 50) }
    }

    /** `-1` for never, `0` for at once, else the number of seconds after leaving the screen. */
    suspend fun setBackgroundLockSeconds(seconds: Int) {
        context.dataStore.edit { it[Keys.BACKGROUND_SECONDS] = seconds.coerceIn(-1, 600) }
    }

    /** Counts a use of an entry, by UUID. This is what puts it into "Recent". */
    suspend fun recordUse(uuid: String, now: Long = System.currentTimeMillis() / 1000) {
        context.dataStore.edit { prefs ->
            val usage = parseUsage(prefs[Keys.USAGE].orEmpty()).toMutableMap()
            val previous = usage[uuid]
            usage[uuid] = UseCount((previous?.uses ?: 0) + 1, now)
            prefs[Keys.USAGE] = usage.entries.map { "${it.key} ${it.value.uses} ${it.value.lastUsed}" }.toSet()
        }
    }

    private fun parseUsage(raw: Set<String>): Map<String, UseCount> = buildMap {
        for (line in raw) {
            val parts = line.split(' ')
            if (parts.size != 3) continue
            val uses = parts[1].toIntOrNull() ?: continue
            val lastUsed = parts[2].toLongOrNull() ?: continue
            put(parts[0], UseCount(uses, lastUsed))
        }
    }
}
