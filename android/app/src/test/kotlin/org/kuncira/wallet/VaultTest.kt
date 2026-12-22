package org.kuncira.wallet

import android.app.Application
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kuncira.core.Phrase
import org.kuncira.wallet.vault.Gate
import org.kuncira.wallet.vault.KeyDestroyedException
import org.kuncira.wallet.vault.KeystoreSeedVault
import org.kuncira.wallet.vault.KeystoreStateStore
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Stands in for the phone's keystore, which exists only on a real device. It keeps keys in memory and records how they were asked for. */
class FakeKeystore : Provider("AndroidKeyStore", 1.0, "for tests") {
    init { put("KeyStore.AndroidKeyStore", Store::class.java.name); put("KeyGenerator.AES", Generator::class.java.name) }

    companion object {
        val keys = mutableMapOf<String, SecretKey>()
        val asked = mutableListOf<KeyGenParameterSpec>()
        fun install() { keys.clear(); asked.clear(); Security.removeProvider("AndroidKeyStore"); Security.addProvider(FakeKeystore()) }
    }
    class Generator : KeyGeneratorSpi() {
        private lateinit var spec: KeyGenParameterSpec
        override fun engineInit(random: SecureRandom?) = error("not used")
        override fun engineInit(size: Int, random: SecureRandom?) = error("not used")
        override fun engineInit(params: AlgorithmParameterSpec, random: SecureRandom?) { spec = params as KeyGenParameterSpec; asked += spec }
        override fun engineGenerateKey(): SecretKey {
            if (spec.isStrongBoxBacked) throw StrongBoxUnavailableException()
            return KeyGenerator.getInstance("AES", "SunJCE").apply { init(spec.keySize) }.generateKey().also { keys[spec.keystoreAlias] = it }
        }
    }
    class Store : KeyStoreSpi() {
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        override fun engineGetKey(alias: String, password: CharArray?): Key? = keys[alias]
        override fun engineDeleteEntry(alias: String) { keys -= alias }
        override fun engineContainsAlias(alias: String) = alias in keys
        override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
        override fun engineSize() = keys.size
        override fun engineIsKeyEntry(alias: String) = alias in keys
        override fun engineIsCertificateEntry(alias: String) = false
        override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String): Certificate? = null
        override fun engineGetCreationDate(alias: String): Date? = null
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<out Certificate>?) = error("not used")
        override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<out Certificate>?) = error("not used")
        override fun engineSetCertificateEntry(alias: String, cert: Certificate?) = error("not used")
        override fun engineStore(stream: OutputStream?, password: CharArray?) = error("not used")
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VaultTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val seedFile = File(context.noBackupFilesDir, "seed")
    private val yes = Gate { true }
    private val no = Gate { false }

    @Before fun install() = FakeKeystore.install()
    @After fun remove() = Security.removeProvider("AndroidKeyStore")

    @Test fun keepsTheSeedPhraseBehindTheGate() = runBlocking {
        val phrase = Phrase.create(24)
        val vault = KeystoreSeedVault(context)
        assertFalse(vault.exists())
        assertFalse(vault.save(phrase, no))
        assertFalse(vault.exists())
        assertTrue(vault.save(phrase, yes))
        assertEquals(phrase, KeystoreSeedVault(context).open(yes) { it })
        assertNull(vault.open(no) { it })
        assertThrows(IllegalStateException::class.java) { runBlocking { vault.save(phrase, yes) } } // never replaces a wallet

        val stored = seedFile.readBytes().decodeToString()
        for (word in phrase) assertFalse(word, stored.contains(word))
    }

    @Test fun asksForTheUserOnEveryUseOfTheKey() = runBlocking {
        KeystoreSeedVault(context).save(Phrase.create(12), yes)
        assertEquals(listOf(true, false), FakeKeystore.asked.map { it.isStrongBoxBacked }) // the separate chip first
        for (key in FakeKeystore.asked) {
            assertTrue(key.isUserAuthenticationRequired)
            assertEquals(0, key.userAuthenticationValidityDurationSeconds.coerceAtLeast(0))
            assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL, key.userAuthenticationType)
            assertEquals(256, key.keySize)
            assertEquals(listOf(KeyProperties.BLOCK_MODE_GCM), key.blockModes.toList())
            assertTrue(key.isRandomizedEncryptionRequired)
        }
    }

    @Test fun refusesChangedFilesAndLostKeys() = runBlocking {
        val vault = KeystoreSeedVault(context)
        vault.save(Phrase.create(12), yes)
        val good = seedFile.readBytes()
        for (i in good.indices.filter { it > 0 }) {
            seedFile.writeBytes(good.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() })
            assertThrows("byte $i", GeneralSecurityException::class.java) { runBlocking { vault.open(yes) { it } } }
        }
        seedFile.writeBytes(good)
        FakeKeystore.keys.clear()
        assertThrows(KeyDestroyedException::class.java) { runBlocking { vault.open(yes) { it } } }
        vault.erase()
        assertFalse(vault.exists())
        assertTrue(vault.save(Phrase.create(12), yes))
    }

    @Test fun encryptsTheRestWithAnotherKeyAndAFreshNonce() = runBlocking {
        val store = KeystoreStateStore(context)
        assertNull(store.read())
        val file = File(context.noBackupFilesDir, "state")
        store.write("rahasia".encodeToByteArray())
        val first = file.readBytes()
        store.write("rahasia".encodeToByteArray())
        assertNotEquals(first.toList(), file.readBytes().toList())
        assertFalse(first.decodeToString().contains("rahasia"))
        assertEquals("rahasia", store.read()!!.decodeToString())
        assertFalse(FakeKeystore.asked.last().isUserAuthenticationRequired)
        // The two files cannot stand in for each other, even with the same key.
        KeystoreSeedVault(context).save(Phrase.create(12), yes)
        FakeKeystore.keys["kuncira.state"] = FakeKeystore.keys.getValue("kuncira.seed")
        seedFile.copyTo(file, overwrite = true)
        assertThrows(GeneralSecurityException::class.java) { runBlocking { store.read() } }
        store.erase()
        assertNull(store.read())
    }
}
