package dev.tyler.mailbox.data

import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class SecretStoreTest {

    private class Keys(var key: SecretKey? = null, var failure: Exception? = null) : SecretKeys {
        var made = 0
        override fun existing(): SecretKey? = failure?.let { throw it } ?: key
        override fun create(): SecretKey = KeyGenerator.getInstance("AES").run { init(256); generateKey() }.also { key = it; made += 1 }
    }

    private val password = "not-a-real-password"

    @Test
    fun whatIsSealedCanBeOpened() {
        val keys = Keys()
        val store = SecretStore(keys)
        val sealed = store.seal(password)
        assertEquals(password, store.open(sealed), "the same text")
        assertEquals(12 + password.length + 16, sealed.size, "IV, text and tag")
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("real"), "not readable")
        assertNotEquals(sealed.toList(), store.seal(password).toList(), "a new IV each time")
        assertEquals(1, keys.made, "one key for all")
    }

    @Test
    fun aLostKeyIsNotAnError() {
        val keys = Keys()
        val store = SecretStore(keys)
        val sealed = store.seal(password)
        keys.key = null
        assertNull(store.open(sealed), "no key")
        assertEquals(1, keys.made, "and opening makes none")
        store.seal(password)
        assertNull(store.open(sealed), "another key")
        for (failure in listOf(KeyStoreException("gone"), ProviderException("hardware"))) {
            keys.failure = failure
            assertNull(store.open(sealed), "$failure")
        }
    }

    @Test
    fun aBlobThatIsNotOneIsNotAnError() {
        val store = SecretStore(Keys())
        val sealed = store.seal(password)
        for (size in listOf(0, 1, 11, 12, 27, sealed.size - 1)) assertNull(store.open(sealed.copyOf(size)), "$size bytes")
        for (at in sealed.indices) assertNull(store.open(sealed.copyOf().also { it[at] = (it[at] + 1).toByte() }), "byte $at changed")
    }

    @Test
    fun aPasswordThatCannotBeSealedSaysSo() {
        assertFailsWith<SecretStore.Unavailable>("the caller must not store the account") { SecretStore(Keys(failure = ProviderException("hardware"))).seal(password) }
    }
}
