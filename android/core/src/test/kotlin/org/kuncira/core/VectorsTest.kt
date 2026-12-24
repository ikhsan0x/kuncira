package org.kuncira.core

import fr.acinq.bitcoin.DeterministicWallet
import fr.acinq.bitcoin.KeyPath
import fr.acinq.bitcoin.MnemonicCode
import java.io.File
import java.math.BigInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kuncira.core.evm.Bytes
import org.kuncira.core.evm.Erc20
import org.kuncira.core.evm.Transaction
import org.kuncira.core.evm.checkEvm
import org.kuncira.core.evm.evmAddress
import org.kuncira.core.evm.evmAddressOf
import org.kuncira.core.evm.readTransfer
import org.kuncira.core.tron.checkTron

private fun load(name: String) = Json.parseToJsonElement(File(System.getProperty("kuncira.shared"), "test-vectors/$name.json").readText()).jsonObject
private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
private fun JsonObject.items(key: String) = getValue(key).jsonArray.map { it.jsonObject }.also { check(it.isNotEmpty()) }

/** The same files that the web app is tested against. */
class VectorsTest {
    @Test fun bip39() {
        val file = load("bip39")
        for (v in file.items("vectors")) {
            val words = MnemonicCode.toMnemonics(v.text("entropy").hexToBytes())
            assertEquals(v.text("mnemonic"), words.joinToString(" "))
            assertEquals("0x" + v.text("seed"), MnemonicCode.toSeed(words, file.text("passphrase")).toHex())
            assertEquals(Phrase.Problem.PUBLIC, Phrase.check(v.text("mnemonic")).problem)
        }
        for (v in file.items("invalid")) assertNotNull(v.text("mnemonic"), Phrase.check(v.text("mnemonic")).problem)
    }

    @Test fun bip32() {
        for (v in load("bip32").items("vectors")) {
            val root = DeterministicWallet.generate(v.text("seed").hexToBytes())
            for (c in v.items("chains")) {
                val node = if (c.text("path") == "m") root else root.derivePrivateKey(KeyPath(c.text("path")))
                assertEquals(c.text("xprv"), node.encode(false))
                assertEquals(c.text("xpub"), node.extendedPublicKey.encode(false))
            }
        }
    }

    @Test fun accounts() {
        for (v in load("accounts").items("vectors")) {
            val phrase = v.text("mnemonic").split(" ")
            val all = Keys.addresses(phrase, 10).map { it.getValue(Family.EVM) }
            val node = hdNode(MnemonicCode.toSeed(phrase, ""), "m/44'/60'/0'/0")
            for (a in v.items("accounts")) {
                val index = a.getValue("index").jsonPrimitive.int
                assertEquals(a.text("address"), all[index].text)
                assertEquals(a.text("privateKey"), node.derivePrivateKey(index.toLong()).privateKey.value.toByteArray().toHex())
                node.key(index).use { assertEquals(a.text("address"), evmAddressOf(it.publicKey).text) }
            }
        }
    }

    @Test fun transactions() {
        val file = load("transactions")
        for (v in file.items("vectors")) Secp256k1Key(file.text("privateKey").hexToBytes()).use { key ->
            assertEquals(file.text("from"), evmAddressOf(key.publicKey).text)
            val t = v.getValue("transaction").jsonObject
            val number = { name: String -> BigInteger(t.text(name)) }
            val tx = Transaction(
                t.getValue("chainId").jsonPrimitive.long, t.getValue("nonce").jsonPrimitive.long, number("maxPriorityFeePerGas"), number("maxFeePerGas"),
                number("gas"), evmAddress(t.text("to")), number("value"), Bytes(t.text("data").hexToBytes()),
            )
            val name = v.text("name")
            assertEquals(name, v.text("unsigned"), tx.unsigned().toHex())
            assertEquals(name, v.text("signingHash"), keccak256(tx.unsigned()).toHex())
            val signature = key.sign(keccak256(tx.unsigned()))
            assertEquals(name, v.text("r"), signature.r.toHex())
            assertEquals(name, v.text("s"), signature.s.toHex())
            assertEquals(name, v.getValue("yParity").jsonPrimitive.int, signature.yParity)
            assertEquals(name, v.text("signed"), tx.signed(signature).toHex())
            assertEquals(name, v.text("hash"), keccak256(tx.signed(signature)).toHex())
            assertEquals(name, tx, Transaction.parse(tx.unsigned()))
            if (tx.data != Bytes.EMPTY) { val (to, amount) = Erc20.readTransfer(tx.data)!!; assertEquals(tx.data, Erc20.transfer(to, amount)) }
        }
    }

    @Test fun addresses() {
        val file = load("addresses")
        for (v in file.items("accept")) assertEquals(v.text("address"), checkEvm(v.text("input")).orNull?.text)
        for (v in file.items("reject")) assertTrue(v.text("input"), checkEvm(v.text("input")) is AddressCheck.Invalid)
    }

    @Test fun amounts() {
        val file = load("amounts")
        for (v in file.items("accept")) assertEquals(BigInteger(v.text("units")), Amount.parse(v.text("input"), v.getValue("decimals").jsonPrimitive.int))
        for (v in file.items("reject")) assertNull(v.text("input"), Amount.parse(v.text("input"), v.getValue("decimals").jsonPrimitive.int))
    }

    @Test fun accountKey() {
        for (v in load("account-key").items("vectors")) assertEquals(v.getValue("depths").jsonArray.map { it.jsonPrimitive.int }, (if (v.text("address").startsWith("0x")) evmAddress(v.text("address")) else checkTron(v.text("address")).orNull!!).depths())
    }

    @Test fun refusesAnythingButAPlainTransaction() {
        val good = load("transactions").items("vectors").first().text("unsigned").hexToBytes()
        assertArrayEquals(good, Transaction.parse(good).unsigned())
        val bad = listOf(ByteArray(0), byteArrayOf(2), good.copyOf(good.size - 1), good + 0, byteArrayOf(1) + good.drop(1), good.copyOf().also { it[1] = 0xc1.toByte() })
        for (b in bad) assertThrows(b.toHex(), Exception::class.java) { Transaction.parse(b) }
        for (v in load("transactions").items("refused")) assertThrows(v.text("name"), Exception::class.java) { readTransfer(v.text("unsigned").hexToBytes()) }
    }
}
