package mirecad.omakeepick

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner

/**
 * Locks the vault when the app leaves the foreground. The unlocked database lives only in
 * this process, so there is nothing on disk to lock.
 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val clipboard = SecureClipboard(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStop(owner: LifecycleOwner) {
                    if (VaultSession.lock()) {
                        // Best effort: Android 10+ may refuse a clipboard write from the
                        // background. The value also has a clear timer of its own.
                        clipboard.clear()
                    }
                }
            },
        )
    }
}
