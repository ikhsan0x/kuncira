package org.kuncira.core

import java.math.BigInteger
import org.kuncira.core.evm.Evm

/** A coin on a network, with what the user has of it. A null [token] means the network's own coin. */
data class Holding(val network: Network, val token: Token?, val balance: BigInteger, val price: BigInteger?) {
    val symbol: String get() = token?.symbol ?: network.native.symbol
    val name: String get() = token?.name ?: network.native.name
    val decimals: Int get() = token?.decimals ?: network.native.decimals
    val asset: String get() = token?.address ?: NATIVE
    val id: String get() = "${network.id}/$asset"
    /** Test coins have no value, whatever a price feed says. */
    fun cents(amount: BigInteger = balance): BigInteger? = if (price == null || network.testnet) null else Amount.toCents(amount, decimals, price)
    companion object { const val NATIVE = "native" }
}

data class FoundToken(val token: Token, val warning: Warning) {
    enum class Warning { NONE, KNOWN, IMPOSTOR }
}

class TransferException(val problem: Problem) : Exception(problem.name) {
    enum class Problem { TOKEN_CONTRACT, AMOUNT, BALANCE, GAS, REJECTED }
}

/** What a transaction does, read from its bytes. The confirmation screen shows only this. */
data class Transfer(val to: Address, val asset: String, val amount: BigInteger)

/** [maxFee] is in the smallest unit of the network's own coin. */
class Prepared(val unsigned: ByteArray, val transfer: Transfer, val maxFee: BigInteger)

/** [text] is what the network's server accepts, and [hash] is the transaction's ID. */
class Signed(val text: String, val hash: String)

sealed interface Outcome {
    data object Pending : Outcome
    data class Done(val success: Boolean, val fee: BigInteger) : Outcome
}

/** The network answered, and will certainly not carry out this transaction. After any other error it may still arrive. */
class RefusedException(message: String) : Exception(message)

/** One network, through its servers. */
interface Chain {
    /** Fails unless the server answers for this network. */
    suspend fun check()
    /** The network's own coin first, then every token. It fails rather than show a balance that was not read. */
    suspend fun holdings(owner: Address, custom: List<Token>): List<Holding>
    /** Reads a token contract the user pasted. Names are untrusted text. */
    suspend fun lookup(contract: Address): FoundToken?
    /** Builds a transfer on this device, and reads it back from its bytes. A null [amount] sends everything. */
    suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?): Prepared
    /** Throws [RefusedException] when the transaction can never arrive. */
    suspend fun broadcast(signed: Signed)
    suspend fun outcome(hash: String): Outcome
}

/** What is the same on every network of one family. Only [open] leads to a server. */
interface ChainKind {
    fun check(text: String): AddressCheck
    /** A QR code can hold a bare address or a payment link. Anything beyond the address is ignored. */
    fun scan(text: String): AddressCheck
    /** The addresses of the first [count] accounts. */
    fun addresses(seed: ByteArray, count: Int): List<Address>
    /** Signs exactly [unsigned], and only if it is a transfer that this wallet makes itself, from the address [from]. */
    fun sign(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed
    fun open(network: Network, url: String?, http: Http): Chain
}

val Family.kind: ChainKind get() = when (this) {
    Family.EVM -> Evm
}
fun Network.check(text: String): AddressCheck = family.kind.check(text)
fun Network.scan(text: String): AddressCheck = family.kind.scan(text)
/** A custom server is used alone, for privacy. */
fun Network.open(url: String? = null, http: Http = Http()): Chain = family.kind.open(this, url, http)
