package org.kuncira.wallet

import android.content.Context
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.kuncira.core.Entropy

/** A password manager that answers like a real one, in the JSON of WebAuthn. It outlives the app, as the cloud does. */
class TestPasswords : PasswordManager {
    class Entry(val id: String, val name: String, val handle: String, val key: ByteArray = Entropy.bytes(32))

    var available = false
    val entries = mutableListOf<Entry>()
    /** False when the user says no. */
    var answer = true
    /** The bits that say whether a passkey can be backed up, and whether it is. */
    var flags = SAVED
    var givesSecrets = true
    /** Many password managers give the secret only when the passkey is read. */
    var givesSecretsAtOnce = false
    /** Thrown instead of an answer, once. */
    var trouble: Exception? = null
    val asked = mutableListOf<String>()

    override fun available(context: Context) = available

    override suspend fun create(context: Context, question: String): String? {
        val all = ask("create", question) ?: return null
        val user = all.getValue("user").jsonObject
        check(all.getValue("rp").jsonObject.text("id") == BuildConfig.PASSKEY_SITE)
        val entry = Entry(Entropy.bytes(16).base64(), user.text("name"), user.text("id")).also { entries += it }
        return """{"id":"${entry.id}","rawId":"${entry.id}","type":"public-key","response":{"clientDataJSON":"e30","attestationObject":"oA"},"clientExtensionResults":{"prf":{"enabled":$givesSecrets${if (givesSecretsAtOnce) "," + results(entry, all) else ""}}}}"""
    }

    override suspend fun get(context: Context, question: String): String? {
        val all = ask("get", question) ?: return null
        check(all.text("rpId") == BuildConfig.PASSKEY_SITE)
        val wanted = all.getValue("allowCredentials").jsonArray.map { it.jsonObject.text("id") }
        // Without a wish the user takes the newest one.
        val entry = entries.lastOrNull { wanted.isEmpty() || it.id in wanted } ?: throw NoPasskey()
        val data = MessageDigest.getInstance("SHA-256").digest(BuildConfig.PASSKEY_SITE.encodeToByteArray()) + flags.toByte() + ByteArray(4)
        return """{"id":"${entry.id}","rawId":"${entry.id}","type":"public-key","response":{"clientDataJSON":"e30","signature":"AA","authenticatorData":"${data.base64()}","userHandle":"${entry.handle}"},"clientExtensionResults":{${if (givesSecrets) "\"prf\":{" + results(entry, all) + "}" else ""}}}"""
    }

    private fun ask(kind: String, question: String): JsonObject? {
        asked += kind
        trouble?.let { trouble = null; throw it }
        return if (answer) Json.parseToJsonElement(question).jsonObject else null
    }

    /** The PRF extension of WebAuthn: the answer depends on the passkey and on the question, and on nothing else. */
    private fun results(entry: Entry, question: JsonObject): String {
        val input = Base64.getUrlDecoder().decode(question.getValue("extensions").jsonObject.getValue("prf").jsonObject.getValue("eval").jsonObject.text("first"))
        val salt = MessageDigest.getInstance("SHA-256").digest("WebAuthn PRF".encodeToByteArray() + 0 + input)
        val secret = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(entry.key, "HmacSHA256")); doFinal(salt) }
        return "\"results\":{\"first\":\"${secret.base64()}\"}"
    }
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun ByteArray.base64() = Base64.getUrlEncoder().withoutPadding().encodeToString(this)

    companion object {
        const val SAVED = 0x1D
        const val WAITING = 0x0D
        const val ONLY_HERE = 0x05
    }
}
