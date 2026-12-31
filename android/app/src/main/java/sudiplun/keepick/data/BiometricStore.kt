package sudiplun.keepick.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The master password, sealed with an AES key that lives in the Android Keystore.
 *
 * The key needs a biometric check for every use ([KeyProperties.AUTH_BIOMETRIC_STRONG]), it
 * never leaves the Keystore, and Android drops it when the enrolled fingers change. The phone
 * therefore stores only ciphertext, and only a fingerprint can open it. Without the biometric
 * check the app is back to the plain password field.
 */
class BiometricStore {
    /**
     * A cipher for the biometric prompt. Every setup makes a new key in place of the old one:
     * a key that Android invalidated keeps its alias, and would fail here forever.
     */
    fun encryptCipher(): Cipher? = runCatching {
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, newKey()) }
    }.getOrNull()

    /**
     * The cipher to ask the biometric prompt for, and the ciphertext to give it back.
     * `null` when the key is gone (for example after a new fingerprint was enrolled).
     */
    fun open(stored: String): Pair<Cipher, ByteArray>? = runCatching {
        val parts = stored.split(':')
        if (parts.size != 2) return null
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val data = Base64.decode(parts[1], Base64.NO_WRAP)
        val key = existingKey() ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher to data
    }.getOrNull()

    /** Runs an authenticated encryption cipher and returns the blob to store. */
    fun seal(cipher: Cipher, plain: ByteArray): String? = runCatching {
        val data = cipher.doFinal(plain)
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val body = Base64.encodeToString(data, Base64.NO_WRAP)
        "$iv:$body"
    }.getOrNull()

    /** Runs an authenticated decryption cipher. The caller wipes the result. */
    fun unseal(cipher: Cipher, data: ByteArray): ByteArray? =
        runCatching { cipher.doFinal(data) }.getOrNull()

    private fun existingKey(): SecretKey? {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (!store.containsAlias(ALIAS)) return null
        return store.getKey(ALIAS, null) as? SecretKey
    }

    private fun newKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                // Per-use strong biometric only: a CryptoObject cannot ride on a weak one.
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                // A new fingerprint must not open what the old ones sealed.
                .setInvalidatedByBiometricEnrollment(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "keepick.master"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
