package dev.tyler.mailbox.data

import java.io.IOException
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where the one key lives. Either call can fail as the phone's Keystore does, checked or not. */
interface SecretKeys {
    fun existing(): SecretKey?
    fun create(): SecretKey
}

/** Seals app passwords for storage: a new 12-byte IV, then the AES-GCM text and its tag. */
class SecretStore(private val keys: SecretKeys) {

    class Unavailable(cause: Exception) : Exception("the key store is not available", cause)

    fun seal(text: String): ByteArray {
        val plain = text.toByteArray()
        try {
            return try {
                encrypted(plain, keys.existing() ?: keys.create())
            } catch (e: InvalidKeyException) {
                // The key is there and will never work again, so what it sealed is lost already. A new one takes its place.
                encrypted(plain, keys.create())
            } catch (e: UnrecoverableKeyException) {
                encrypted(plain, keys.create())
            }
        } catch (e: GeneralSecurityException) {
            throw Unavailable(e)
        } catch (e: ProviderException) {
            throw Unavailable(e)
        } catch (e: IOException) {
            throw Unavailable(e)
        } finally {
            plain.fill(0)
        }
    }

    private fun encrypted(plain: ByteArray, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher.iv + cipher.doFinal(plain)
    }

    /** Null when the key is gone or did not make [sealed]: the password has to be given again. */
    fun open(sealed: ByteArray): String? {
        if (sealed.size < IV_BYTES + TAG_BYTES) return null
        return try {
            val key = keys.existing() ?: return null
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, sealed, 0, IV_BYTES))
            val plain = cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
            String(plain).also { plain.fill(0) }
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: ProviderException) {
            null
        } catch (e: IOException) {
            null
        }
    }

    private companion object {
        const val AES_GCM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
    }
}
