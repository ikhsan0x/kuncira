package org.kuncira.core

import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.PasskeyException.Problem

class PasskeyTest {
    private val file = Json.parseToJsonElement(File(System.getProperty("kuncira.shared"), "test-vectors/passkey.json").readText()).jsonObject
    private val vectors = file.getValue("vectors").jsonArray.map { it.jsonObject }
    private val site = file.text("site")
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun ByteArray.base64() = Base64.getUrlEncoder().withoutPadding().encodeToString(this)
    private fun problem(work: () -> Any) = assertThrows(PasskeyException::class.java) { val unused = work() }.problem

    private val secret = vectors[0].text("secret").hexToBytes()
    private val handle = vectors[0].text("handle").hexToBytes()
    private fun data(backup: String) = file.getValue("authenticatorData").jsonArray.map { it.jsonObject }.first { it.text("backup") == backup }.text("data").hexToBytes()
    private fun answer(secret: ByteArray? = this.secret, handle: ByteArray? = this.handle, data: ByteArray = data("cloud")) =
        """{"id":"abc","rawId":"abc","type":"public-key","response":{"clientDataJSON":"e30","signature":"AA","authenticatorData":"${data.base64()}","userHandle":${handle?.let { "\"${it.base64()}\"" }}},
        "clientExtensionResults":{${secret?.let { "\"prf\":{\"results\":{\"first\":\"${it.base64()}\"}}" }.orEmpty()}}}"""

    @Test fun makesTheSameWalletAsTheWebApp() {
        assertEquals(file.text("prfInput"), Passkey.PRF_INPUT)
        for (v in vectors) {
            val passkey = Passkey.of(v.text("secret").hexToBytes(), v.text("handle").hexToBytes())
            assertEquals(v.text("mnemonic"), passkey.phrase().joinToString(" "))
            assertEquals(v.text("vaultKey"), passkey.derive("kuncira/1/vault", 32).toHex())
            assertEquals("published phrases are refused", Phrase.Problem.PUBLIC, Phrase.check(v.text("mnemonic")).problem)
        }
    }

    @Test fun readsWhereAPasskeyIsKept() {
        for (v in file.getValue("authenticatorData").jsonArray.map { it.jsonObject }) {
            fun read() = Passkey.backup(v.text("data").hexToBytes(), site)
            if (v["backup"] is JsonNull) assertEquals(v.text("why"), Problem.BROKEN, problem { read() }) else assertEquals(v.text("backup"), read().name.lowercase())
        }
    }

    @Test fun readsTheAnswerOfAPasswordManager() {
        val passkey = Passkey.read(answer(), site)
        assertEquals(vectors[0].text("mnemonic"), passkey.phrase().joinToString(" "))
        assertArrayEquals(handle, passkey.handle)
        assertEquals(Backup.CLOUD, passkey.backup)
        assertEquals(Backup.PENDING, Passkey.read(answer(data = data("pending")), site).backup)
        assertEquals("no backup, so no wallet", Problem.DEVICE_ONLY, problem { Passkey.read(answer(data = data("device")), site) })

        assertEquals(Problem.NO_SECRET, problem { Passkey.read(answer(secret = null), site) })
        assertEquals(Problem.NO_SECRET, problem { Passkey.read(answer(secret = ByteArray(32)), site) })
        assertEquals(Problem.NO_SECRET, problem { Passkey.read(answer(secret = secret.copyOf(31)), site) })
        assertEquals(Problem.BROKEN, problem { Passkey.read(answer(handle = null), site) })
        assertEquals(Problem.BROKEN, problem { Passkey.read(answer(handle = handle.copyOf(16)), site) })
        assertEquals(Problem.BROKEN, problem { Passkey.read(answer(), "kuncira.example") })
        for (text in listOf("", "{}", "[]", "null", """{"response":{"authenticatorData":7}}""", """{"response":{"authenticatorData":"%%"}}""")) assertEquals(text, Problem.BROKEN, problem { Passkey.read(text, site) })
    }

    @Test fun readsANewPasskeyTwice() {
        val made = Passkey.readCreated(answer(), handle)
        assertEquals("abc", made.id)
        assertArrayEquals(secret, made.secret)
        val silent = Passkey.readCreated("""{"id":"abc","clientExtensionResults":{"prf":{"enabled":true}}}""", handle)
        assertNull(silent.secret)
        assertEquals(Problem.BROKEN, problem { Passkey.readCreated("{}", handle) })

        for (first in listOf(made, silent)) for (second in listOf(answer(), answer(handle = null))) {
            val passkey = Passkey.read(second, site, first)
            assertArrayEquals(handle, passkey.handle)
            assertEquals(vectors[0].text("mnemonic"), passkey.phrase().joinToString(" "))
        }
        val (otherSecret, otherHandle) = vectors[1].let { it.text("secret").hexToBytes() to it.text("handle").hexToBytes() }
        assertEquals(Problem.CHANGED, problem { Passkey.read(answer(handle = otherHandle), site, made) })
        assertEquals(Problem.CHANGED, problem { Passkey.read(answer(handle = otherHandle), site, silent) })
        assertEquals(Problem.CHANGED, problem { Passkey.read(answer(secret = otherSecret), site, made) })
    }

    @Test fun asksOnlyForPasskeysThatCheckTheUser() {
        val new = Passkey.newHandle()
        assertEquals(64, new.size)
        assertFalse(new.contentEquals(Passkey.newHandle()))
        val create = Json.parseToJsonElement(Passkey.createRequest(site, "Kuncira", new)).jsonObject
        assertEquals(site, create.getValue("rp").jsonObject.text("id"))
        assertEquals(new.base64(), create.getValue("user").jsonObject.text("id"))
        val choice = create.getValue("authenticatorSelection").jsonObject
        assertEquals(listOf("required", "required"), listOf(choice.text("userVerification"), choice.text("residentKey")))
        val get = Json.parseToJsonElement(Passkey.getRequest(site)).jsonObject
        assertEquals("required", get.text("userVerification"))
        assertTrue(get.getValue("allowCredentials").jsonArray.isEmpty())
        assertEquals("abc", Json.parseToJsonElement(Passkey.getRequest(site, "abc")).jsonObject.getValue("allowCredentials").jsonArray.single().jsonObject.text("id"))
        assertNotEquals(create.text("challenge"), get.text("challenge"))
        for (request in listOf(create, get)) {
            val input = request.getValue("extensions").jsonObject.getValue("prf").jsonObject.getValue("eval").jsonObject.text("first")
            assertEquals("kuncira/1/wallet", Base64.getUrlDecoder().decode(input).decodeToString())
        }
    }
}
