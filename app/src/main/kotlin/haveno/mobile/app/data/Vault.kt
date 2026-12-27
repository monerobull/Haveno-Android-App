package haveno.mobile.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts what the app stores with a key that cannot leave this device. */
class Vault {
    private val alias = "vault"

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun encrypt(plain: ByteArray): ByteArray = Cipher.getInstance(TRANSFORMATION).run {
        init(Cipher.ENCRYPT_MODE, key())
        byteArrayOf(iv.size.toByte()) + iv + doFinal(plain)
    }

    /** Null if the data was changed or the device lost the key, which some do after a system update or a changed screen lock. */
    fun decrypt(sealed: ByteArray): ByteArray? = runCatching {
        val ivSize = sealed[0].toInt()
        Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 1, ivSize))
            doFinal(sealed, 1 + ivSize, sealed.size - 1 - ivSize)
        }
    }.getOrNull()

    private companion object { const val TRANSFORMATION = "AES/GCM/NoPadding" }
}
