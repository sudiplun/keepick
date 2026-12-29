package mirecad.omakeepick

import mirecad.omakeepick.data.VaultPort

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * The one unlocked vault of this process, if any. Search results and revealed values live in
 * the UI state, never here. Locking drops the Rust object, which wipes it.
 */
object VaultSession {
    @Volatile
    private var vault: VaultPort? = null

    private val _locked = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when the vault was locked by something other than the view model. */
    val locked: SharedFlow<Unit> = _locked

    fun install(port: VaultPort) {
        vault = port
    }

    fun current(): VaultPort? = vault

    /** Returns true if a vault was open and is now locked. */
    fun lock(): Boolean {
        val open = vault ?: return false
        vault = null
        runCatching { open.lock() }
        _locked.tryEmit(Unit)
        return true
    }
}
