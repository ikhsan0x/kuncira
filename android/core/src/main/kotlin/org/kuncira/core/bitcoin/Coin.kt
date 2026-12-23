package org.kuncira.core.bitcoin

import fr.acinq.bitcoin.Base58Check
import fr.acinq.bitcoin.Bech32
import fr.acinq.bitcoin.DeterministicWallet.ExtendedPublicKey
import fr.acinq.secp256k1.Secp256k1
import java.util.concurrent.ConcurrentHashMap
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.AddressCheck.Problem
import org.kuncira.core.Family
import org.kuncira.core.Speed

/** What differs between Bitcoin and the networks that work like it. [type] is the number in the path of the keys: m/84'/type'/account', or m/44'/type'/account'/0/0 when an account is one address. */
internal class Coin(
    val family: Family, val label: String, val start: String, val type: Int, val hrp: String, val pubKeyHash: Int, val scriptHash: Int,
    /** The name in payment links. */
    val scheme: String = "bitcoin",
    /** The usual minutes from one block to the next. */
    val minutes: Double = 10.0,
    /** For each speed: the number of blocks to aim for, and the least fee in thousandths of the smallest unit for each virtual byte. */
    val speeds: Map<Speed, Pair<Int, Long>> = mapOf(Speed.SLOW to (144 to 200L), Speed.NORMAL to (6 to 500L), Speed.FAST to (2 to 1000L)),
    /** Above any fee that was ever needed, in the same unit. A server that asks for more is broken or dishonest. */
    val most: Long = 3_000_000,
    /** Nodes do not pass on outputs that are smaller than this for each byte that it takes to make and spend them. */
    val dust: Long = 3,
    /** The least that can be sent, where that does not depend on the address. */
    val least: Long? = null,
    /** Anything smaller is not worth its fee, and is often sent only to follow an account. It must not be below the limit for change. */
    val smallest: Long = 1000,
    /** An account is a single address of the oldest kind, and its transactions have no witnesses. */
    val legacy: Boolean = false,
) {
    val starts: List<String> = start.split(", ")
    /** Weights in quarters of a virtual byte: of a transaction, of an input with the largest signature that can occur, and of the change. */
    val frame = if (legacy) 40L else 42
    val input = if (legacy) 592L else 272
    val back = if (legacy) 136L else 124
}
internal val BITCOIN = Coin(Family.BITCOIN, "Bitcoin", "bc1, 1, 3", 0, "bc", 0x00, 0x05)
internal val TESTNET = Coin(Family.BITCOIN_TESTNET, "Bitcoin Testnet", "tb1, m, n, 2", 1, "tb", 0x6f, 0xc4)
/** Older Litecoin addresses can also begin with 3, exactly like those of Bitcoin. They are refused, because nobody could tell which of the two is meant. */
internal val LITECOIN = Coin(
    Family.LITECOIN, "Litecoin", "ltc1, L, M", 2, "ltc", 0x30, 0x32, "litecoin",
    minutes = 2.5, speeds = mapOf(Speed.SLOW to (24 to 1000L), Speed.NORMAL to (6 to 1500L), Speed.FAST to (2 to 2500L)), dust = 30, smallest = 3000,
)

/** A thousand bytes cost at least 0.01 DOGE, as Dogecoin Core recommends. Outputs below that sum would need a higher fee. */
private fun doge(family: Family, label: String, start: String, type: Int, pubKeyHash: Int, scriptHash: Int) = Coin(
    family, label, start, type, "", pubKeyHash, scriptHash, "dogecoin",
    minutes = 1.0, speeds = mapOf(Speed.SLOW to (20 to 1_000_000L), Speed.NORMAL to (5 to 2_000_000L), Speed.FAST to (2 to 5_000_000L)), most = 500_000_000, dust = 0, least = 1_000_000, smallest = 10_000_000, legacy = true,
)
internal val DOGECOIN = doge(Family.DOGECOIN, "Dogecoin", "D, A, 9", 3, 0x1e, 0x16)
internal val DOGECOIN_TESTNET = doge(Family.DOGECOIN_TESTNET, "Dogecoin Testnet", "n, 2", 1, 0x71, 0xc4)

/** Receiving addresses are on branch 0, and change comes back on branch 1. */
internal data class Spot(val branch: Int, val index: Int)

/** The scripts that belong to an account. */
internal fun Coin.script(owner: Address, spot: Spot): ByteArray =
    if (!legacy) Account.of(this, owner).script(spot) else { check(spot == Spot(0, 0)) { "Another account" }; checkNotNull(scriptOf(owner.text)) }

/** An account is its extended public key, which finds every address and can spend nothing. */
internal class Account private constructor(private val coin: Coin, text: String) {
    private val branches = ExtendedPublicKey.decode(text).second.let { node -> List(2) { node.derivePublicKey(it.toLong()) } }
    private val scripts = ConcurrentHashMap<Spot, ByteArray>()
    private val addresses = ConcurrentHashMap<String, Int>()
    @Volatile private var listed = 0

    fun publicKey(spot: Spot): ByteArray = branches[spot.branch].derivePublicKey(spot.index.toLong()).publicKey.value.toByteArray()
    fun script(spot: Spot): ByteArray = scripts.getOrPut(spot) { byteArrayOf(0, 20) + branches[spot.branch].derivePublicKey(spot.index.toLong()).publicKey.hash160() }
    fun address(spot: Spot): String = checkNotNull(coin.addressOf(script(spot)))
    /** Whether an address is among the first [count] of either branch. */
    fun owns(address: String, count: Int): Boolean {
        if (listed < count) synchronized(this) { for (i in listed until count) for (branch in 0..1) addresses[address(Spot(branch, i))] = i; listed = maxOf(listed, count) }
        return (addresses[address] ?: return false) < count
    }

    companion object {
        private val known = ConcurrentHashMap<String, Account>()
        fun of(coin: Coin, owner: Address): Account = known.getOrPut("${coin.family} ${owner.text}") { Account(coin, owner.text) }
        /** Forgets the public keys of a wallet that was locked. */
        fun forget() = known.clear()
    }
}

private const val BASE58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

/** The output script of an address, or null when this is no address of the coin. Newer kinds are refused until the wallet knows what they mean. */
internal fun Coin.scriptOf(text: String): ByteArray? = runCatching {
    if (hrp.isNotEmpty() && text.startsWith("${hrp}1")) {
        val (prefix, words, encoding) = Bech32.decode(text, false)
        val (version, program) = words[0] to Bech32.five2eight(words, 1)
        val fits = if (version.toInt() == 0) program.size in setOf(20, 32) && encoding == Bech32.Encoding.Bech32 else version.toInt() == 1 && program.size == 32 && encoding == Bech32.Encoding.Bech32m
        // A Taproot address is itself a key. One that is no point of the curve could never be spent.
        if (version.toInt() == 1) Secp256k1.pubkeyParse(byteArrayOf(2) + program)
        if (prefix != hrp || !fits) null else byteArrayOf(if (version.toInt() == 0) 0 else 0x51, program.size.toByte()) + program
    } else {
        val (prefix, hash) = Base58Check.decode(text)
        when {
            hash.size != 20 -> null
            prefix.toInt() and 255 == pubKeyHash -> byteArrayOf(0x76, 0xa9.toByte(), 20) + hash + byteArrayOf(0x88.toByte(), 0xac.toByte())
            prefix.toInt() and 255 == scriptHash -> byteArrayOf(0xa9.toByte(), 20) + hash + byteArrayOf(0x87.toByte())
            else -> null
        }
    }
}.getOrNull()

internal fun Coin.addressOf(script: ByteArray): String? {
    val b = script.map { it.toInt() and 255 }
    return when {
        script.size in setOf(22, 34) && b[0] == 0 && b[1] == script.size - 2 -> Bech32.encodeWitnessAddress(hrp, 0, script.copyOfRange(2, script.size))
        script.size == 34 && b[0] == 0x51 && b[1] == 32 -> Bech32.encodeWitnessAddress(hrp, 1, script.copyOfRange(2, 34))
        script.size == 25 && b.take(3) == listOf(0x76, 0xa9, 20) && b.takeLast(2) == listOf(0x88, 0xac) -> Base58Check.encode(pubKeyHash.toByte(), script.copyOfRange(3, 23))
        script.size == 23 && b.take(2) == listOf(0xa9, 20) && b[22] == 0x87 -> Base58Check.encode(scriptHash.toByte(), script.copyOfRange(2, 22))
        else -> null
    }
}

internal fun Coin.check(input: String): AddressCheck {
    var text = input.trim()
    val modern = hrp.isNotEmpty() && text.lowercase().startsWith("${hrp}1")
    // Codes often hold these addresses in capitals, because that makes the code smaller. A mix is always a mistake.
    if (modern && text == text.uppercase()) text = text.lowercase()
    val starts = starts.any { text.startsWith(it) }
    val clean = text.all { if (modern) it in '0'..'9' || it in 'a'..'z' else it in BASE58 }
    return when {
        !modern && !starts -> AddressCheck.Invalid(Problem.PREFIX)
        !clean -> AddressCheck.Invalid(Problem.CHARACTER)
        text.length < (if (modern) hrp.length + 40 else 26) -> AddressCheck.Invalid(Problem.LENGTH)
        scriptOf(text)?.let(::addressOf) == text -> AddressCheck.Valid(Address(family, text))
        else -> AddressCheck.Invalid(Problem.CHECKSUM)
    }
}
