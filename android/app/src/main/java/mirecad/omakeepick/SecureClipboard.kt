package mirecad.omakeepick

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/**
 * Copies a value with the "sensitive" hint, so Android 13 and newer do not show a preview and
 * keyboards that honour the hint keep it out of their history.
 *
 * A copy made while the app is in the foreground can be cleared. Android 10 and newer refuse
 * clipboard writes from the background, so the clear timer is best effort once the app is gone.
 */
class SecureClipboard(private val context: Context) {
    fun copy(label: String, value: String) {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(label, value)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
        manager.setPrimaryClip(clip)
    }

    fun clear() {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return
        runCatching { manager.clearPrimaryClip() }
    }
}
