package sudiplun.keepick

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sudiplun.keepick.data.AppSettings
import sudiplun.keepick.data.Entry
import sudiplun.keepick.data.SearchPage
import sudiplun.keepick.data.SecretField
import sudiplun.keepick.data.SettingsStore
import sudiplun.keepick.data.Totp
import sudiplun.keepick.data.VaultPort
import sudiplun.keepick.data.VaultRepository
import uniffi.omakeepick_core.VaultException

data class EntryView(
    val entry: Entry,
    val customFields: List<String> = emptyList(),
    val revealed: Map<String, String> = emptyMap(),
    val totp: Totp? = null,
    val totpError: Boolean = false,
)

data class UiState(
    val databaseUri: String? = null,
    val keyfileUri: String? = null,
    val databaseName: String? = null,
    val hasDatabase: Boolean = false,
    val keyfileName: String? = null,
    val hasKeyfile: Boolean = false,
    val password: String = "",
    val busy: Boolean = false,
    val error: String? = null,
    val unlocked: Boolean = false,
    val entryCount: Int = 0,
    val query: String = "",
    val entries: List<Entry> = emptyList(),
    val total: Int = 0,
    val recents: Boolean = true,
    val selected: EntryView? = null,
    /** A fingerprint sensor is present and a finger is enrolled. */
    val biometricAvailable: Boolean = false,
    /** A sealed password is stored, so the fingerprint can unlock without typing. */
    val hasBiometricCredential: Boolean = false,
    /** The switch in the settings: fingerprint unlock on or off. */
    val biometricEnabled: Boolean = false,
    val settingsOpen: Boolean = false,
    /** `system`, `light` or `dark`. */
    val themeMode: String = "system",
    val idleLockMinutes: Int = 5,
    /** `-1` never, `0` at once, else the number of seconds after leaving the screen. */
    val backgroundLockSeconds: Int = 0,
    val clipboardSeconds: Int = 15,
)

class VaultViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = VaultRepository(application)
    private val settingsStore = SettingsStore(application)
    private val clipboard = SecureClipboard(application)

    private val biometricAvailable: Boolean = runCatching {
        BiometricManager.from(application)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }.onFailure { android.util.Log.w("Keepick", "biometric check failed", it) }
        .getOrDefault(false)
        .also { android.util.Log.i("Keepick", "biometric available=$it") }

    private val _state = MutableStateFlow(UiState(biometricAvailable = biometricAvailable))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    /** Password bytes waiting to be sealed under the fingerprint. The UI wipes them. */
    private val _enrollRequests = MutableSharedFlow<ByteArray>(extraBufferCapacity = 1)
    val enrollRequests: SharedFlow<ByteArray> = _enrollRequests

    private var port: VaultPort? = null
    private var settings = AppSettings()
    /** The master password while the vault is open, so the fingerprint can be set up later.
     *  Wiped on every lock. */
    private var sessionPassword: ByteArray? = null
    private val session = mutableListOf<String>()
    private var lastActivity = SystemClock.elapsedRealtime()
    private var searchJob: Job? = null
    private var idleJob: Job? = null
    private var backgroundJob: Job? = null
    /** When the app left the screen, in `elapsedRealtime`, or null while it is on the screen. */
    private var leftAt: Long? = null
    /** A lock came while the vault was being opened: drop the vault when it arrives. */
    private var discardUnlock = false
    /** The fingerprint prompt opens by itself once each time the app comes to the screen. */
    private var fingerprintPromptDue = true

    /** Locks when the app leaves the screen, at once or after the seconds in the settings. */
    private val appLifecycle = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            backgroundJob?.cancel()
            backgroundJob = null
            val left = leftAt ?: return
            leftAt = null
            if (!_state.value.unlocked && !_state.value.busy) return
            // The timers stand still while the phone sleeps or the app is frozen, so look at
            // the clock too.
            val now = SystemClock.elapsedRealtime()
            val seconds = settings.backgroundLockSeconds
            val awayTooLong = seconds >= 0 && now - left >= seconds * 1_000L
            if (awayTooLong || idleTooLong(now)) lock()
        }

        override fun onStop(owner: LifecycleOwner) {
            leftAt = SystemClock.elapsedRealtime()
            if (!_state.value.unlocked && !_state.value.busy) return
            val seconds = settings.backgroundLockSeconds
            if (seconds < 0) return
            if (seconds == 0) {
                lock()
                return
            }
            backgroundJob?.cancel()
            backgroundJob = viewModelScope.launch {
                delay(seconds * 1_000L)
                lock()
            }
        }
    }
    private var clipboardJob: Job? = null
    private val hideJobs = mutableMapOf<String, Job>()

    init {
        viewModelScope.launch {
            settingsStore.settings.collectLatest { loaded ->
                settings = loaded
                _state.value = _state.value.copy(
                    databaseUri = loaded.databaseUri,
                    keyfileUri = loaded.keyfileUri,
                    hasDatabase = loaded.databaseUri != null,
                    hasKeyfile = loaded.keyfileUri != null,
                    biometricAvailable = biometricAvailable,
                    biometricEnabled = loaded.biometricEnabled,
                    // A stored password is only usable while the switch is on.
                    hasBiometricCredential = loaded.biometricCredential != null && loaded.biometricEnabled,
                    themeMode = loaded.themeMode,
                    idleLockMinutes = loaded.idleLockMinutes,
                    backgroundLockSeconds = loaded.backgroundLockSeconds,
                    clipboardSeconds = loaded.clipboardSeconds,
                )
                if (loaded.databaseUri != null) {
                    val uri = Uri.parse(loaded.databaseUri)
                    val name = repository.displayName(uri)
                    _state.value = _state.value.copy(databaseName = name ?: "database.kdbx")
                }
                if (loaded.keyfileUri != null) {
                    val uri = Uri.parse(loaded.keyfileUri)
                    val name = repository.displayName(uri)
                    _state.value = _state.value.copy(keyfileName = name ?: "keyfile")
                }
                // A password sealed before the switch existed is dropped, not left behind.
                if (loaded.biometricCredential != null && !loaded.biometricEnabled) {
                    settingsStore.setBiometricCredential(null)
                }
            }
        }
        viewModelScope.launch {
            VaultSession.locked.collect { lockedFromOutside() }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(appLifecycle)
    }

    fun setDatabase(uri: Uri) {
        lastActivity = SystemClock.elapsedRealtime()
        viewModelScope.launch {
            settingsStore.setDatabase(uri.toString())
            val name = repository.displayName(uri)
            _state.value = _state.value.copy(
                databaseUri = uri.toString(),
                hasDatabase = true,
                databaseName = name ?: "database.kdbx",
                error = null,
            )
        }
    }

    fun setKeyfile(uri: Uri) {
        viewModelScope.launch {
            settingsStore.setKeyfile(uri.toString())
            val name = repository.displayName(uri)
            _state.value = _state.value.copy(
                keyfileUri = uri.toString(),
                hasKeyfile = true,
                keyfileName = name ?: "keyfile",
                error = null,
            )
        }
    }

    fun clearKeyfile() {
        viewModelScope.launch {
            settingsStore.setKeyfile(null)
            _state.value = _state.value.copy(keyfileUri = null, hasKeyfile = false, keyfileName = null)
        }
    }

    fun setPassword(value: String) {
        _state.value = _state.value.copy(password = value, error = null)
    }

    fun unlock() {
        val current = _state.value
        if (current.busy) return
        val databaseUri = current.databaseUri ?: run {
            _state.value = current.copy(error = getApplication<Application>().getString(R.string.error_no_file))
            return
        }
        if (current.password.isEmpty() && !current.hasKeyfile) {
            _state.value = current.copy(error = getApplication<Application>().getString(R.string.error_no_password))
            return
        }
        val passwordBytes = current.password.toByteArray(Charsets.UTF_8)
        // With the setting on and nothing sealed yet, this unlock also seals the password.
        val remember = current.biometricEnabled && !current.hasBiometricCredential &&
            current.password.isNotEmpty()
        discardUnlock = false
        _state.value = current.copy(busy = true, error = null)
        viewModelScope.launch {
            val result = runCatching {
                repository.openBytes(
                    database = Uri.parse(databaseUri),
                    keyfile = current.keyfileUri?.let(Uri::parse),
                    password = passwordBytes,
                )
            }
            result.fold(
                onSuccess = { opened ->
                    if (discardUnlock) {
                        passwordBytes.fill(0)
                        dropOpened(opened)
                        return@fold
                    }
                    rememberSessionPassword(passwordBytes)
                    if (remember && biometricAvailable) requestEnroll()
                    passwordBytes.fill(0)
                    onVaultOpened(opened, resetPassword = true)
                },
                onFailure = { error ->
                    passwordBytes.fill(0)
                    _state.value = _state.value.copy(busy = false, password = "", error = messageFor(error))
                },
            )
        }
    }

    /** Opens the vault with a password that the fingerprint unlock decrypted. */
    fun unlockWithBiometric(password: ByteArray) {
        val current = _state.value
        val databaseUri = current.databaseUri
        if (current.busy || databaseUri == null) {
            password.fill(0)
            return
        }
        discardUnlock = false
        _state.value = current.copy(busy = true, error = null)
        viewModelScope.launch {
            val result = runCatching {
                repository.openBytes(
                    database = Uri.parse(databaseUri),
                    keyfile = current.keyfileUri?.let(Uri::parse),
                    password = password,
                )
            }
            result.fold(
                onSuccess = { opened ->
                    if (discardUnlock) {
                        password.fill(0)
                        dropOpened(opened)
                        return@fold
                    }
                    rememberSessionPassword(password)
                    password.fill(0)
                    onVaultOpened(opened, resetPassword = false)
                },
                onFailure = { error ->
                    password.fill(0)
                    // The stored password no longer opens the file: drop it.
                    if (error is VaultException.BadCredentials) dropBiometricCredential()
                    _state.value = _state.value.copy(busy = false, error = messageFor(error))
                },
            )
        }
    }

    /** The app was locked during the key derivation, so this vault must not open. */
    private fun dropOpened(opened: VaultPort) {
        runCatching { opened.lock() }
        _state.value = _state.value.copy(busy = false)
    }

    /** The one place that marks the vault as open. */
    private fun onVaultOpened(opened: VaultPort, resetPassword: Boolean) {
        port = opened
        VaultSession.install(opened)
        session.clear()
        _state.value = _state.value.copy(
            busy = false,
            unlocked = true,
            password = if (resetPassword) "" else _state.value.password,
            error = null,
            entryCount = opened.entryCount(),
        )
        lastActivity = SystemClock.elapsedRealtime()
        refresh()
        watchIdle()
    }

    /** The switch in the settings. Turning it off deletes the sealed password. */
    fun setBiometricEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(biometricEnabled = enabled)
        viewModelScope.launch {
            settingsStore.setBiometricEnabled(enabled)
            if (!enabled) {
                settingsStore.setBiometricCredential(null)
                _state.value = _state.value.copy(hasBiometricCredential = false)
            } else if (biometricAvailable && _state.value.unlocked) {
                // Ask for the fingerprint now, not at the next unlock.
                requestEnroll()
            }
        }
    }

    private fun rememberSessionPassword(bytes: ByteArray) {
        sessionPassword?.fill(0)
        sessionPassword = bytes.copyOf()
    }

    private fun clearSessionPassword() {
        sessionPassword?.fill(0)
        sessionPassword = null
    }

    /** Asks the UI for the fingerprint prompt, with a copy of the session password. */
    private fun requestEnroll() {
        val password = sessionPassword ?: return
        val copy = password.copyOf()
        if (!_enrollRequests.tryEmit(copy)) copy.fill(0)
    }

    /** Called by the UI with the sealed password, or with null when sealing did not happen. */
    fun finishEnroll(sealed: String?) {
        viewModelScope.launch {
            settingsStore.setBiometricCredential(sealed)
            if (sealed == null) settingsStore.setBiometricEnabled(false)
            _state.value = _state.value.copy(
                hasBiometricCredential = sealed != null,
                biometricEnabled = if (sealed == null) false else _state.value.biometricEnabled,
            )
        }
    }

    /**
     * Drops a sealed password that no longer works. The switch stays on, so the next unlock
     * with the password sets the fingerprint up again.
     */
    fun dropBiometricCredential() {
        _state.value = _state.value.copy(hasBiometricCredential = false)
        viewModelScope.launch { settingsStore.setBiometricCredential(null) }
    }

    /** Says why the fingerprint did not work, so the user can type the password. */
    fun biometricProblem(message: String) {
        _messages.tryEmit(message)
    }

    /** The app left the screen: the next time it is back, the fingerprint prompt may open. */
    fun expectFingerprintPrompt() {
        fingerprintPromptDue = true
    }

    /** Back from the file picker, which is not a return to the app. */
    fun skipFingerprintPrompt() {
        fingerprintPromptDue = false
    }

    /**
     * True once per return to the app, when it is locked and the fingerprint can open it. A
     * lock while the app is in use does not count, or the Lock button would ask at once.
     */
    fun takeFingerprintPrompt(): Boolean {
        val now = _state.value
        if (now.unlocked) fingerprintPromptDue = false
        if (!fingerprintPromptDue || now.busy) return false
        if (!now.biometricAvailable || !now.hasBiometricCredential) return false
        fingerprintPromptDue = false
        return true
    }

    /** The sealed password, read once when the fingerprint button is used. */
    suspend fun sealedCredential(): String? = settingsStore.settings.first().biometricCredential

    fun setQuery(value: String) {
        lastActivity = SystemClock.elapsedRealtime()
        _state.value = _state.value.copy(query = value)
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(120)
            refresh()
        }
    }

    fun select(entry: Entry) {
        lastActivity = SystemClock.elapsedRealtime()
        _state.value = _state.value.copy(selected = EntryView(entry))
        viewModelScope.launch {
            val open = port ?: return@launch
            val details = runCatching {
                val custom = open.customFields(entry.uuid)
                val totp = if (entry.hasTotp) {
                    runCatching { open.totp(entry.uuid) }.getOrNull()
                } else {
                    null
                }
                custom to totp
            }.getOrNull() ?: return@launch
            val state = _state.value
            val selected = state.selected ?: return@launch
            if (selected.entry.uuid != entry.uuid) return@launch
            _state.value = state.copy(
                selected = selected.copy(
                    customFields = details.first,
                    totp = details.second,
                    totpError = entry.hasTotp && details.second == null,
                ),
            )
        }
    }

    fun closeEntry() {
        hideJobs.values.forEach { it.cancel() }
        hideJobs.clear()
        _state.value = _state.value.copy(selected = null)
    }

    /** Shows one value for a short while. The value stays in the Rust core otherwise. */
    fun reveal(field: SecretField) {
        val selected = _state.value.selected ?: return
        val open = port ?: return
        lastActivity = SystemClock.elapsedRealtime()
        viewModelScope.launch {
            val value = runCatching { open.reveal(selected.entry.uuid, field) }.getOrNull() ?: return@launch
            val key = field.key
            val state = _state.value
            val current = state.selected ?: return@launch
            _state.value = state.copy(selected = current.copy(revealed = current.revealed + (key to value)))
            hideJobs.remove(key)?.cancel()
            hideJobs[key] = viewModelScope.launch {
                delay(10_000)
                val now = _state.value
                val entry = now.selected ?: return@launch
                _state.value = now.copy(selected = entry.copy(revealed = entry.revealed - key))
            }
        }
    }

    fun hide(field: SecretField) {
        hideJobs.remove(field.key)?.cancel()
        val state = _state.value
        val selected = state.selected ?: return
        _state.value = state.copy(selected = selected.copy(revealed = selected.revealed - field.key))
    }

    fun copy(field: SecretField, label: String) {
        val selected = _state.value.selected ?: return
        val open = port ?: return
        val app = getApplication<Application>()
        lastActivity = SystemClock.elapsedRealtime()
        viewModelScope.launch {
            val value = runCatching { open.reveal(selected.entry.uuid, field) }.getOrNull() ?: return@launch
            clipboard.copy(label, value)
            settingsStore.recordUse(selected.entry.uuid)
            synchronized(session) {
                session.remove(selected.entry.uuid)
                session.add(selected.entry.uuid)
            }
            val seconds = settings.clipboardSeconds
            _messages.tryEmit(
                if (seconds > 0) {
                    app.getString(R.string.copied, label, seconds)
                } else {
                    app.getString(R.string.copied_forever, label)
                },
            )
            clipboardJob?.cancel()
            if (seconds > 0) {
                clipboardJob = viewModelScope.launch {
                    delay(seconds * 1_000L)
                    clipboard.clear()
                }
            }
        }
    }

    /** Re-fetches the one-time code when its 30 seconds are nearly over. */
    fun refreshTotp() {
        val selected = _state.value.selected ?: return
        val open = port ?: return
        if (!selected.entry.hasTotp) return
        viewModelScope.launch {
            val totp = runCatching { open.totp(selected.entry.uuid) }.getOrNull() ?: return@launch
            val state = _state.value
            val current = state.selected ?: return@launch
            if (current.entry.uuid != selected.entry.uuid) return@launch
            _state.value = state.copy(selected = current.copy(totp = totp, totpError = false))
        }
    }

    fun lock() {
        idleJob?.cancel()
        idleJob = null
        searchJob?.cancel()
        val open = port
        port = null
        VaultSession.lock()
        open?.let { runCatching { it.lock() } }
        session.clear()
        clearSessionPassword()
        clipboardJob?.cancel()
        clipboard.clear()
        hideJobs.values.forEach { it.cancel() }
        hideJobs.clear()
        // A running key derivation cannot be stopped. It stays busy until it ends, and its
        // vault is then dropped.
        if (_state.value.busy) discardUnlock = true
        _state.value = _state.value.copy(
            unlocked = false,
            settingsOpen = false,
            password = "",
            query = "",
            entries = emptyList(),
            total = 0,
            selected = null,
            entryCount = 0,
        )
    }

    /** Also called when the app goes away; the database URI and names stay. */
    private fun lockedFromOutside() {
        if (!_state.value.unlocked) return
        port = null
        session.clear()
        clearSessionPassword()
        hideJobs.values.forEach { it.cancel() }
        hideJobs.clear()
        _state.value = _state.value.copy(
            unlocked = false,
            settingsOpen = false,
            password = "",
            query = "",
            entries = emptyList(),
            total = 0,
            selected = null,
            entryCount = 0,
        )
    }

    fun forgetDatabase() {
        lock()
        viewModelScope.launch {
            settingsStore.setDatabase(null)
            _state.value = _state.value.copy(
                databaseUri = null,
                keyfileUri = null,
                databaseName = null,
                hasDatabase = false,
                keyfileName = null,
                hasKeyfile = false,
            )
        }
    }

    fun setIdleMinutes(minutes: Int) {
        _state.value = _state.value.copy(idleLockMinutes = minutes.coerceIn(0, 240))
        viewModelScope.launch { settingsStore.setIdleMinutes(minutes) }
    }

    fun setThemeMode(mode: String) {
        _state.value = _state.value.copy(themeMode = mode)
        viewModelScope.launch { settingsStore.setThemeMode(mode) }
    }

    fun setBackgroundLockSeconds(seconds: Int) {
        _state.value = _state.value.copy(backgroundLockSeconds = seconds.coerceIn(-1, 600))
        viewModelScope.launch { settingsStore.setBackgroundLockSeconds(seconds) }
    }

    fun openSettings() {
        lastActivity = SystemClock.elapsedRealtime()
        _state.value = _state.value.copy(settingsOpen = true)
    }

    fun closeSettings() {
        lastActivity = SystemClock.elapsedRealtime()
        _state.value = _state.value.copy(settingsOpen = false)
    }

    fun setClipboardSeconds(seconds: Int) {
        _state.value = _state.value.copy(clipboardSeconds = seconds.coerceIn(0, 600))
        viewModelScope.launch { settingsStore.setClipboardSeconds(seconds) }
    }

    fun setRecentCount(count: Int) {
        viewModelScope.launch { settingsStore.setRecentCount(count) }
    }

    private fun refresh() {
        val state = _state.value
        val open = port ?: return
        viewModelScope.launch {
            val page = withContext(Dispatchers.Default) {
                runCatching {
                    if (state.query.isBlank()) {
                        // Used entries first, then every other entry. A database that nothing
                        // was used in yet would otherwise show an empty list.
                        val recent = open.search(
                            query = "",
                            limit = 50,
                            recent = settings.recentCount,
                            usage = settings.usage,
                            session = synchronized(session) { session.toList() },
                            now = System.currentTimeMillis() / 1000,
                        )
                        val all = open.browse(0, 500)
                        val seen = recent.entries.map { it.uuid }.toSet()
                        SearchPage(
                            entries = recent.entries + all.entries.filter { it.uuid !in seen },
                            total = all.total,
                        )
                    } else {
                        open.search(
                            query = state.query,
                            limit = 50,
                            recent = settings.recentCount,
                            usage = settings.usage,
                            session = synchronized(session) { session.toList() },
                            now = System.currentTimeMillis() / 1000,
                        )
                    }
                }.getOrNull()
            } ?: return@launch
            if (_state.value.query != state.query) return@launch
            _state.value = _state.value.copy(
                entries = page.entries,
                total = page.total,
                recents = state.query.isBlank(),
            )
        }
    }

    private fun watchIdle() {
        idleJob?.cancel()
        idleJob = viewModelScope.launch {
            while (true) {
                delay(5_000)
                if (!_state.value.unlocked) continue
                if (idleTooLong(SystemClock.elapsedRealtime())) {
                    lock()
                    return@launch
                }
            }
        }
    }

    private fun idleTooLong(now: Long): Boolean {
        val minutes = settings.idleLockMinutes
        return minutes > 0 && _state.value.unlocked && now - lastActivity >= minutes * 60_000L
    }

    private fun messageFor(error: Throwable): String {
        val app = getApplication<Application>()
        return when (error) {
            is VaultException.BadCredentials -> app.getString(R.string.error_bad_credentials)
            is VaultException.Format -> app.getString(R.string.error_bad_format)
            is VaultException.TooLarge -> app.getString(R.string.error_too_large)
            is VaultException.Keyfile -> app.getString(R.string.error_keyfile)
            is VaultException.Io -> app.getString(R.string.error_io)
            is SecurityException -> app.getString(R.string.error_io)
            is java.io.FileNotFoundException -> app.getString(R.string.error_io)
            else -> app.getString(R.string.error_generic)
        }
    }

    override fun onCleared() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(appLifecycle)
        backgroundJob?.cancel()
        lock()
        super.onCleared()
    }
}
