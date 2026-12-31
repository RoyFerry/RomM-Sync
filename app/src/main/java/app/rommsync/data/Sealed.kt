package app.rommsync.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts text with a key Android's Keystore keeps, which never leaves this device: a copy of the app's files is no use elsewhere. */
object Sealed {
    private const val STORE = "AndroidKeyStore"
    private const val KEY = "rommsync"
    private const val IV = 12

    @Synchronized private fun key(make: Boolean): SecretKey? {
        (KeyStore.getInstance(STORE).apply { load(null) }.getKey(KEY, null) as? SecretKey)?.let { return it }
        if (!make) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply {
            init(
                KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build(),
            )
        }.generateKey()
    }

    fun seal(text: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(make = true)) }
        val sealed = Base64.getEncoder().encodeToString(c.iv + c.doFinal(text.toByteArray()))
        // Some Keystores make what they can't read again.
        check(open(sealed) == text) { "The Keystore can't be relied on" }
        return sealed
    }

    /** Null if it can't be: sealed on another device, or its key is gone. */
    fun open(sealed: String): String? = runCatching {
        val b = Base64.getDecoder().decode(sealed)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(make = false)!!, GCMParameterSpec(128, b, 0, IV)) }
        String(c.doFinal(b, IV, b.size - IV))
    }.getOrNull()
}
