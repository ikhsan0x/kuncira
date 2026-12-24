package org.kuncira.core

import fr.acinq.bitcoin.MnemonicCode
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters

/** The password manager answered, but no wallet can be made from its answer. */
class PasskeyException(val problem: Problem) : Exception(problem.name) {
    enum class Problem {
        /** It keeps the passkey, but gives no secret for it (the PRF extension of WebAuthn). */
        NO_SECRET,
        /** The passkey stays on this device, so it would be no backup. */
        DEVICE_ONLY,
        /** Reading the passkey again gave another wallet. */
        CHANGED,
        /** Anything that a correct answer never contains. */
        BROKEN,
    }
}

/** Where a passkey is kept, as the password manager says. */
enum class Backup { CLOUD, PENDING, DEVICE }

/**
 * Makes a wallet from a passkey. See docs/threat-model.md, "A wallet from a passkey".
 * The secret comes from the password manager, the handle from this device. The web app does exactly the same.
 */
class Passkey private constructor(private val secret: ByteArray, val handle: ByteArray, val backup: Backup) {
    /** HKDF-SHA256 of RFC 5869. Each use has its own name, so that one key says nothing about another. */
    fun derive(name: String, length: Int): ByteArray = HKDFBytesGenerator(SHA256Digest()).run {
        init(HKDFParameters(secret, handle, name.encodeToByteArray()))
        ByteArray(length).also { generateBytes(it, 0, length) }
    }

    fun phrase(): List<String> {
        val entropy = derive("kuncira/1/phrase", 16)
        try { return MnemonicCode.toMnemonics(entropy) } finally { entropy.fill(0) }
    }

    fun erase() = secret.fill(0)

    companion object {
        const val PRF_INPUT = "kuncira/1/wallet"
        const val HANDLE_SIZE = 64
        private const val SECRET_SIZE = 32

        fun newHandle(): ByteArray = Entropy.bytes(HANDLE_SIZE)

        fun of(secret: ByteArray, handle: ByteArray, backup: Backup = Backup.CLOUD): Passkey {
            if (secret.size != SECRET_SIZE || secret.all { it == secret[0] }) throw PasskeyException(PasskeyException.Problem.NO_SECRET)
            if (handle.size != HANDLE_SIZE || handle.all { it == handle[0] }) throw PasskeyException(PasskeyException.Problem.BROKEN)
            return Passkey(secret, handle, backup)
        }

        /** The question for a new passkey, in the JSON form of WebAuthn. */
        fun createRequest(site: String, name: String, handle: ByteArray): String = buildJsonObject {
            putJsonObject("rp") { put("id", site); put("name", "Kuncira") }
            putJsonObject("user") { put("id", handle.base64()); put("name", name); put("displayName", name) }
            put("challenge", Entropy.bytes(32).base64())
            putJsonArray("pubKeyCredParams") { for (algorithm in listOf(-7, -257)) addJsonObject { put("type", "public-key"); put("alg", algorithm) } }
            putJsonObject("authenticatorSelection") {
                put("authenticatorAttachment", "platform")
                put("residentKey", "required")
                put("requireResidentKey", true)
                put("userVerification", "required")
            }
            put("attestation", "none")
            put("extensions", prf())
        }.toString()

        /** The question for an existing passkey. The user chooses one when there are several. */
        fun getRequest(site: String, id: String? = null): String = buildJsonObject {
            put("rpId", site)
            put("challenge", Entropy.bytes(32).base64())
            put("userVerification", "required")
            putJsonArray("allowCredentials") { if (id != null) addJsonObject { put("type", "public-key"); put("id", id) } }
            put("extensions", prf())
        }.toString()

        private fun prf() = buildJsonObject { putJsonObject("prf") { putJsonObject("eval") { put("first", PRF_INPUT.encodeToByteArray().base64()) } } }

        /** The name of the new passkey, and its secret when the password manager already gives it. */
        fun readCreated(answer: String): Pair<String, ByteArray?> = reading {
            val all = Json.parseToJsonElement(answer) as JsonObject
            all.text("id") to all.secret()
        }

        /** [handle] is the one of a passkey that was just made. Some password managers leave it out when they are asked for one passkey. */
        fun read(answer: String, site: String, handle: ByteArray? = null): Passkey = reading {
            val all = Json.parseToJsonElement(answer) as JsonObject
            val response = all.getValue("response") as JsonObject
            val backup = backup(response.text("authenticatorData").bytes(), site)
            val named = (response["userHandle"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content?.bytes()
            if (named != null && handle != null && !named.contentEquals(handle)) throw PasskeyException(PasskeyException.Problem.CHANGED)
            of(all.secret() ?: throw PasskeyException(PasskeyException.Problem.NO_SECRET), named ?: handle ?: throw PasskeyException(PasskeyException.Problem.BROKEN), backup)
        }

        internal fun backup(data: ByteArray, site: String): Backup {
            fun broken(): Nothing = throw PasskeyException(PasskeyException.Problem.BROKEN)
            if (data.size < 37 || !data.copyOf(32).contentEquals(MessageDigest.getInstance("SHA-256").digest(site.encodeToByteArray()))) broken()
            fun has(bit: Int) = data[32].toInt() shr bit and 1 == 1
            val (present, checked, movable, saved) = listOf(has(0), has(2), has(3), has(4))
            if (!present || !checked || saved && !movable) broken()
            return if (saved) Backup.CLOUD else if (movable) Backup.PENDING else Backup.DEVICE
        }

        private fun <T> reading(work: () -> T): T = try { work() } catch (e: PasskeyException) { throw e } catch (_: RuntimeException) { throw PasskeyException(PasskeyException.Problem.BROKEN) }
        private fun JsonObject.text(key: String) = (getValue(key) as JsonPrimitive).also { require(it.isString) }.content
        private fun JsonObject.secret(): ByteArray? {
            val results = ((this["clientExtensionResults"] as? JsonObject)?.get("prf") as? JsonObject)?.get("results") as? JsonObject
            return (results?.get("first") as? JsonPrimitive)?.takeIf { it.isString }?.content?.bytes()
        }
        private fun ByteArray.base64() = Base64.getUrlEncoder().withoutPadding().encodeToString(this)
        private fun String.bytes() = Base64.getUrlDecoder().decode(trimEnd('='))
    }
}
