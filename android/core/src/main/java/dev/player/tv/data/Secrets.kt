package dev.player.tv.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts passwords before they're saved, with a key the Android Keystore holds for this app
 * (in the TV's secure hardware where it has some). The key never leaves the Keystore, so a copy
 * of the app's settings file alone doesn't give the passwords away.
 */
object Secrets {
    private const val ALIAS = "player-secrets"
    private const val PREFIX = "enc1:"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
        }.generateKey()
    }

    /** Whether [saved] was written by [encrypt] (rather than saved in the clear before it). */
    fun isSealed(saved: String) = saved.startsWith(PREFIX)

    fun encrypt(text: String): String {
        if (text.isEmpty()) return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.iv + cipher.doFinal(text.toByteArray())
        return PREFIX + Base64.encodeToString(sealed, Base64.NO_WRAP)
    }

    /** The text back; a value saved before encryption comes back as it is. Null if it can't be read. */
    fun decrypt(saved: String): String? {
        if (!saved.startsWith(PREFIX)) return saved
        return runCatching {
            val bytes = Base64.decode(saved.removePrefix(PREFIX), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            String(cipher.doFinal(bytes, 12, bytes.size - 12))
        }.getOrNull()
    }
}
