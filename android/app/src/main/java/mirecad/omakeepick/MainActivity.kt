package mirecad.omakeepick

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
import mirecad.omakeepick.data.BiometricStore
import mirecad.omakeepick.ui.EntrySheet
import mirecad.omakeepick.ui.KeepickTheme
import mirecad.omakeepick.ui.SettingsScreen
import mirecad.omakeepick.ui.UnlockScreen
import mirecad.omakeepick.ui.VaultScreen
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
                viewModel.enrollRequests.collect { password ->
                    val cipher = biometrics.encryptCipher()
                    if (cipher == null) {
                        Log.w(TAG, "enroll: no cipher, the Keystore key is unusable")
                        password.fill(0)
                        viewModel.finishEnroll(null)
                        viewModel.biometricProblem()
                        return@collect
                    }
                    Log.i(TAG, "enroll: asking for a fingerprint")
                    biometricPrompt(
                        title = getString(R.string.biometric_enroll_title),
                        cipher = cipher,
                        onProblem = viewModel::biometricProblem,
                    ) { authed ->
                        val sealed = authed?.let { biometrics.seal(it, password) }
                        password.fill(0)
                        Log.i(TAG, "enroll: sealed=${sealed != null}")
                        viewModel.finishEnroll(sealed)
                    }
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
        super.onStop()
    }

    /** Reads the sealed password, asks for a fingerprint, and unlocks with what it opens. */
    private fun startBiometricUnlock() {
        lifecycleScope.launch {
            val stored = viewModel.sealedCredential()
            if (stored == null) {
                Log.i(TAG, "unlock: no sealed password stored")
                viewModel.clearBiometricCredential()
                viewModel.biometricProblem()
                return@launch
            }
            val open = biometrics.open(stored)
            if (open == null) {
                // The Keystore key is gone, for example after a new finger was enrolled.
                Log.w(TAG, "unlock: the Keystore key or the blob is unusable")
                viewModel.clearBiometricCredential()
                viewModel.biometricProblem()
                return@launch
            }
            val (cipher, sealedBytes) = open
            Log.i(TAG, "unlock: asking for a fingerprint")
            biometricPrompt(
                title = getString(R.string.biometric_unlock_title),
                cipher = cipher,
                onProblem = viewModel::biometricProblem,
            ) { authed ->
                val password = authed?.let { biometrics.unseal(it, sealedBytes) }
                Log.i(TAG, "unlock: opened=${password != null}")
                if (password == null) {
                    viewModel.biometricProblem()
                    return@biometricPrompt
                }
                viewModel.unlockWithBiometric(password)
            }
        }
    }

    private fun biometricPrompt(
        title: String,
        cipher: Cipher,
        onProblem: () -> Unit,
        onResult: (Cipher?) -> Unit,
    ) {
        val prompt = BiometricPrompt(
            this,
            mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onResult(result.cryptoObject?.cipher)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    Log.i(TAG, "biometric error $errorCode: $errString")
                    onResult(null)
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
                onResult(null)
                onProblem()
            }
    }
}

@Composable
private fun KeepickApp(viewModel: VaultViewModel, onBiometricUnlock: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    val databasePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            context.takeReadPermission(uri)
            viewModel.setDatabase(uri)
        }
    }
    val keyfilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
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
