package org.kuncira.wallet.vault

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android destroyed the key, usually because the screen lock was removed. Only the seed phrase helps now. */
class KeyDestroyedException(cause: Throwable?) : Exception(cause)

/** Asks the user for a fingerprint or the screen lock, which allows one use of [Cipher]. False means the user said no. */
fun interface Gate { suspend fun pass(cipher: Cipher): Boolean }

/** Keeps the seed phrase. It is readable only inside [open], and only after the gate was passed. */
interface SeedVault {
    fun exists(): Boolean
    suspend fun save(phrase: List<String>, gate: Gate): Boolean
    suspend fun <T : Any> open(gate: Gate, use: (List<String>) -> T): T?
    fun erase()
}

/** Accounts, history and settings. Readable without the gate, because it holds no keys. */
interface StateStore {
    suspend fun read(): ByteArray?
    suspend fun write(plain: ByteArray)
    fun erase()
}

private const val PROVIDER = "AndroidKeyStore"
private const val MODE = "AES/GCM/NoPadding"

/** One encrypted file: the length of the nonce, the nonce that Keystore chose, and the ciphertext. */
private class SealedFile(file: File, private val context: String) {
    private val file = AtomicFile(file)
    fun exists() = file.baseFile.exists()
    fun erase() = file.delete()
    fun write(cipher: Cipher, plain: ByteArray) {
        cipher.updateAAD(context.encodeToByteArray())
        val data = cipher.doFinal(plain)
        val stream = file.startWrite()
        try {
            stream.write(byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + data)
            file.finishWrite(stream)
        } catch (e: Exception) { file.failWrite(stream); throw e }
    }
    fun nonce(): ByteArray = file.readFully().let { it.copyOfRange(1, 1 + it[0]) }
    fun read(cipher: Cipher): ByteArray {
        val all = file.readFully()
        cipher.updateAAD(context.encodeToByteArray())
        return cipher.doFinal(all, 1 + all[0], all.size - 1 - all[0])
    }
}

private fun secretKey(alias: String): SecretKey? = try {
    KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(alias, null) as SecretKey?
} catch (e: UnrecoverableKeyException) { throw KeyDestroyedException(e) }

private fun deleteKey(alias: String) = KeyStore.getInstance(PROVIDER).run { load(null); deleteEntry(alias) }

/** Uses the separate security chip when the phone has one, and the processor's secure area otherwise. */
private fun createKey(alias: String, configure: KeyGenParameterSpec.Builder.() -> Unit): SecretKey {
    fun make(strongBox: Boolean) = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setIsStrongBoxBacked(strongBox).apply(configure).build())
        generateKey()
    }
    // Phones without the chip report it here. Some with a chip fail in other ways, and the secure area still works there.
    return try { make(true) } catch (_: ProviderException) { make(false) }
}

class KeystoreSeedVault(context: Context) : SeedVault {
    private val file = SealedFile(File(context.noBackupFilesDir, "seed"), "kuncira/1/secret")

    override fun exists() = file.exists()

    override suspend fun save(phrase: List<String>, gate: Gate): Boolean {
        check(!exists()) { "A wallet already exists" }
        val cipher = withContext(Dispatchers.IO) {
            deleteKey(ALIAS)
            val key = createKey(ALIAS) {
                setUserAuthenticationRequired(true)
                // Zero seconds: every single use needs the user.
                setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
            }
            Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key) }
        }
        if (!gate.pass(cipher)) return false
        val plain = phrase.joinToString(" ").encodeToByteArray()
        try { withContext(Dispatchers.IO) { file.write(cipher, plain) } } finally { plain.fill(0) }
        return true
    }

    override suspend fun <T : Any> open(gate: Gate, use: (List<String>) -> T): T? {
        val cipher = withContext(Dispatchers.IO) {
            val key = secretKey(ALIAS) ?: throw KeyDestroyedException(null)
            try { Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, file.nonce())) } } catch (e: KeyPermanentlyInvalidatedException) { throw KeyDestroyedException(e) }
        }
        if (!gate.pass(cipher)) return null
        return withContext(Dispatchers.Default) {
            val plain = file.read(cipher)
            try { use(plain.decodeToString().split(" ")) } finally { plain.fill(0) }
        }
    }

    override fun erase() { file.erase(); deleteKey(ALIAS) }
    private companion object { const val ALIAS = "kuncira.seed" }
}

class KeystoreStateStore(context: Context) : StateStore {
    private val file = SealedFile(File(context.noBackupFilesDir, "state"), "kuncira/1/state")

    override suspend fun read(): ByteArray? = withContext(Dispatchers.IO) {
        val key = secretKey(ALIAS)
        if (key == null || !file.exists()) null else file.read(Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, file.nonce())) })
    }
    override suspend fun write(plain: ByteArray) = withContext(Dispatchers.IO) {
        val key = secretKey(ALIAS) ?: createKey(ALIAS) { }
        file.write(Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key) }, plain)
    }
    override fun erase() { file.erase(); deleteKey(ALIAS) }
    private companion object { const val ALIAS = "kuncira.state" }
}
