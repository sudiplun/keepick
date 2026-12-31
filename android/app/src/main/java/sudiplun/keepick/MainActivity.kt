package sudiplun.keepick

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import sudiplun.keepick.data.BiometricStore
import sudiplun.keepick.ui.EntrySheet
import sudiplun.keepick.ui.KeepickTheme
import sudiplun.keepick.ui.SettingsScreen
import sudiplun.keepick.ui.UnlockScreen
import sudiplun.keepick.ui.VaultScreen
import javax.crypto.Cipher

/** A `FragmentActivity`, because `androidx.biometric` asks for one. */
class MainActivity : FragmentActivity() {
    private val viewModel: VaultViewModel by viewModels()
    private val biometrics = BiometricStore()

    private val TAG = "Keepick"

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) viewModel.lock()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No screenshots and no preview in the recents screen. A debug build leaves this off
        // so that the UI can be checked from adb; a release build always sets it.
        if (BuildConfig.SECURE_WINDOW) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        enableEdgeToEdge()
        setContent {
            KeepickApp(viewModel, onBiometricUnlock = ::startBiometricUnlock)
        }
        // After a typed unlock, seal the password under the fingerprint when asked to.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.enrollRequests.collect(::startEnroll)
            }
        }
        // Back on the screen and locked: ask for the fingerprint without a tap.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.state.collect {
                    if (viewModel.takeFingerprintPrompt()) startBiometricUnlock()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
    }

    override fun onStop() {
        unregisterReceiver(screenOff)
        // A rotation is not a return to the app.
        if (!isChangingConfigurations) viewModel.expectFingerprintPrompt()
        super.onStop()
    }

    /** Asks for a fingerprint and stores the password sealed under it. Wipes [password]. */
    private fun startEnroll(password: ByteArray) {
        val cipher = biometrics.encryptCipher()
        if (cipher == null) {
            Log.w(TAG, "enroll: no cipher, the Keystore key is unusable")
            password.fill(0)
            viewModel.finishEnroll(null)
            viewModel.biometricProblem(getString(R.string.biometric_failed))
            return
        }
        Log.i(TAG, "enroll: asking for a fingerprint")
        biometricPrompt(
            title = getString(R.string.biometric_enroll_title),
            cipher = cipher,
            onStopped = { declined ->
                password.fill(0)
                // Only a "no" turns the switch off. After a lockout or a screen lock the next
                // unlock with the password asks again.
                if (declined) viewModel.finishEnroll(null)
            },
        ) { authed ->
            val sealed = biometrics.seal(authed, password)
            password.fill(0)
            Log.i(TAG, "enroll: sealed=${sealed != null}")
            viewModel.finishEnroll(sealed)
            if (sealed == null) viewModel.biometricProblem(getString(R.string.biometric_failed))
        }
    }

    /** Reads the sealed password, asks for a fingerprint, and unlocks with what it opens. */
    private fun startBiometricUnlock() {
        lifecycleScope.launch {
            val open = viewModel.sealedCredential()?.let(biometrics::open)
            if (open == null) {
                // The Keystore key is gone, for example after a new finger was enrolled.
                Log.w(TAG, "unlock: the Keystore key or the blob is unusable")
                viewModel.dropBiometricCredential()
                viewModel.biometricProblem(getString(R.string.biometric_reset))
                return@launch
            }
            val (cipher, sealedBytes) = open
            Log.i(TAG, "unlock: asking for a fingerprint")
            biometricPrompt(
                title = getString(R.string.biometric_unlock_title),
                cipher = cipher,
            ) { authed ->
                val password = biometrics.unseal(authed, sealedBytes)
                Log.i(TAG, "unlock: opened=${password != null}")
                if (password == null) {
                    viewModel.biometricProblem(getString(R.string.biometric_failed))
                } else {
                    viewModel.unlockWithBiometric(password)
                }
            }
        }
    }

    /**
     * Shows the system prompt. [onStopped] runs when it ends without a fingerprint, with true
     * when the user closed it. Any other reason is shown to the user here.
     */
    private fun biometricPrompt(
        title: String,
        cipher: Cipher,
        onStopped: (declined: Boolean) -> Unit = {},
        onSuccess: (Cipher) -> Unit,
    ) {
        val prompt = BiometricPrompt(
            this,
            mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    // The prompt was given this cipher, so the result always carries it.
                    onSuccess(result.cryptoObject?.cipher ?: cipher)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    Log.i(TAG, "biometric error $errorCode: $errString")
                    val declined = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                    onStopped(declined)
                    // ERROR_CANCELED: the system closed it, for example with the screen.
                    if (!declined && errorCode != BiometricPrompt.ERROR_CANCELED) {
                        viewModel.biometricProblem(errString.toString())
                    }
                }

                override fun onAuthenticationFailed() {
                    Log.i(TAG, "biometric: not recognised")
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setNegativeButtonText(getString(R.string.cancel))
            // Strong only: a CryptoObject cannot ride on a weak biometric.
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        runCatching { prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher)) }
            .onFailure {
                Log.w(TAG, "biometric prompt failed to start", it)
                onStopped(false)
                viewModel.biometricProblem(getString(R.string.biometric_failed))
            }
    }
}

@Composable
private fun KeepickApp(viewModel: VaultViewModel, onBiometricUnlock: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    val databasePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        viewModel.skipFingerprintPrompt()
        if (uri != null) {
            context.takeReadPermission(uri)
            viewModel.setDatabase(uri)
        }
    }
    val keyfilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        viewModel.skipFingerprintPrompt()
        if (uri != null) {
            context.takeReadPermission(uri)
            viewModel.setKeyfile(uri)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbar.showSnackbar(it) }
    }

    BackHandler(enabled = state.settingsOpen) { viewModel.closeSettings() }

    KeepickTheme(mode = state.themeMode) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            contentWindowInsets = WindowInsets.systemBars,
        ) { padding ->
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding),
            ) {
            if (state.settingsOpen) {
                SettingsScreen(
                    state = state,
                    onBack = viewModel::closeSettings,
                    onIdleMinutes = viewModel::setIdleMinutes,
                    onBackgroundLockEnabled = { on ->
                        viewModel.setBackgroundLockSeconds(
                            if (on) state.backgroundLockSeconds.coerceAtLeast(0) else -1,
                        )
                    },
                    onBackgroundSeconds = viewModel::setBackgroundLockSeconds,
                    onBiometricEnabled = viewModel::setBiometricEnabled,
                    onThemeMode = viewModel::setThemeMode,
                    onClipboardSeconds = viewModel::setClipboardSeconds,
                )
            } else if (state.unlocked) {
                VaultScreen(
                    state = state,
                    onQueryChange = viewModel::setQuery,
                    onSelect = viewModel::select,
                    onLock = viewModel::lock,
                    onSettings = viewModel::openSettings,
                )
            } else {
                UnlockScreen(
                    state = state,
                    onPickDatabase = { databasePicker.launch(arrayOf("*/*")) },
                    onPickKeyfile = { keyfilePicker.launch(arrayOf("*/*")) },
                    onClearKeyfile = viewModel::clearKeyfile,
                    onPasswordChange = viewModel::setPassword,
                    onUnlock = viewModel::unlock,
                    onBiometricUnlock = onBiometricUnlock,
                )
            }
            }
        }

        // Inside the theme, or the sheet falls back to the light colours.
        if (state.unlocked && state.selected != null) {
            EntrySheet(
                view = state.selected!!,
                onDismiss = viewModel::closeEntry,
                onReveal = viewModel::reveal,
                onHide = viewModel::hide,
                onCopy = viewModel::copy,
                onRefreshTotp = viewModel::refreshTotp,
            )
        }
    }
}

/** The picker grant is read-only; keep it across restarts. Writing is never requested. */
private fun Context.takeReadPermission(uri: Uri) {
    runCatching {
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
