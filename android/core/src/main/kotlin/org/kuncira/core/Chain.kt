package org.kuncira.core

import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import org.kuncira.core.bitcoin.Account
import org.kuncira.core.bitcoin.Bitcoin
import org.kuncira.core.bitcoin.BitcoinTestnet
import org.kuncira.core.bitcoin.Litecoin
import org.kuncira.core.dogecoin.Dogecoin
import org.kuncira.core.dogecoin.DogecoinTestnet
import org.kuncira.core.xrp.Xrp
import org.kuncira.core.xrp.XrpTestnet
import org.kuncira.core.evm.Evm
import org.kuncira.core.solana.Solana
import org.kuncira.core.sui.Sui
import org.kuncira.core.sui.SuiTestnet
import org.kuncira.core.ton.Ton
import org.kuncira.core.ton.TonTestnet
import org.kuncira.core.tron.Tron

/** A coin on a network, with what the user has of it. A null [token] means the network's own coin. [locked] is a part of the balance that the network keeps as long as the account exists. */
data class Holding(val network: Network, val token: Token?, val balance: BigInteger, val price: BigInteger?, val locked: BigInteger? = null) {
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
    /** Unsupported tokens take a part of every transfer, or limit who can move them. */
    enum class Warning { NONE, KNOWN, IMPOSTOR, UNSUPPORTED }
}

/** [least] is the smallest amount that the network allows, for the problems that start with MIN. For RESERVE, it is what the network keeps. */
class TransferException(val problem: Problem, val least: java.math.BigInteger? = null) : Exception(problem.name) {
    enum class Problem { TOKEN_CONTRACT, AMOUNT, BALANCE, GAS, REJECTED, EXPIRED, SELF, CONTRACT, INVALID, FROZEN, WAITING, BUSY, MIN_SEND, MIN_NEW, MIN_LEFT, RESERVE, TAG, REFUSAL }
}

/** What an account is on a network: its address, or on networks like Bitcoin the public key that all its addresses come from. */
typealias Owner = Address

/** How soon a transaction should be carried out, on networks where a higher fee is faster. */
enum class Speed { SLOW, NORMAL, FAST }
/** [pending] are the transactions of this account that still wait, so that their coins are not spent a second time. [memo] is a text for the recipient, on networks that have it. */
class SendOptions(val speed: Speed = Speed.NORMAL, val pending: List<String> = emptyList(), val memo: String = "")

/** What a transaction does, read from its bytes. The confirmation screen shows only this. */
data class Transfer(val to: Address, val asset: String, val amount: BigInteger, val memo: String? = null)

class Prepared(
    val unsigned: ByteArray, val transfer: Transfer,
    /** In the smallest unit of the network's own coin. */
    val maxFee: BigInteger,
    /** When the network stops accepting the transaction, by its own clock: milliseconds on TRON and TON, the number of a block on Solana and the XRP Ledger, and of a day on Sui. */
    val expires: Long? = null,
    /** This device's time after which the review is too old, so that a wrong clock on either side does no harm. */
    val stale: Long? = null,
    val notes: List<Note> = emptyList(),
) {
    /** What the user should know about the recipient. The first three explain why the fee is higher than usual. */
    enum class Note { ACTIVATION, FIRST_TOKEN, TOKEN_ACCOUNT, UNUSED, WAITING, REFUND, MEMO, NEW_ACCOUNT }
}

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
    suspend fun holdings(owner: Owner, custom: List<Token>): List<Holding>
    /** The number of the first address that was never used, for networks where it changes. Known after [holdings]. */
    fun next(owner: Owner): Int? = null
    /** Reads a token contract the user pasted. Names are untrusted text. */
    suspend fun lookup(contract: Address): FoundToken?
    /** Builds a transfer on this device, and reads it back from its bytes. A null [amount] sends everything. */
    suspend fun prepare(from: Owner, to: Address, holding: Holding, native: Holding, amount: BigInteger?, options: SendOptions = SendOptions()): Prepared
    /** True on networks where a transaction is valid for less than a minute, so that [renew] is needed right before signing. */
    val renews: Boolean get() = false
    /** Refers to a newer block. Nothing else changes. */
    suspend fun renew(prepared: Prepared): Prepared = prepared
    /** Throws [RefusedException] when the transaction can never arrive. */
    suspend fun broadcast(signed: Signed)
    /** [time] is when it was sent. With [expires], a transaction that never arrived counts as failed some time after that moment. TON finds a transfer only among those of its [owner]. */
    suspend fun outcome(hash: String, time: Long = System.currentTimeMillis(), expires: Long? = null, owner: Owner? = null): Outcome
    /** What the network says about a transaction, also while it waits. Null when no server knows it. [time] is when it was sent, and TON looks for it among those of its [owner]. */
    suspend fun details(hash: String, time: Long, owner: Owner): Details?
    /** Transfers of this address, for families that need no Etherscan. Some leave out what is [stored] already. */
    suspend fun history(owner: Owner, custom: List<Token>, stored: (String) -> Boolean = { false }): HistoryPage? = null
    /** Reads Chainlink price feeds on this network. A feed without a fresh price gives null. */
    suspend fun prices(feeds: List<Feed>): List<BigInteger?> = feeds.map { null }
    /** Networks where apps can ask for more than transfers. */
    val contracts: ContractChain? get() = null
}

/** What apps need from a network. Every function fails rather than guess. */
interface ContractChain {
    /** Builds a call of a contract, and tries it out on the servers without sending it. Throws [CallException] when it cannot be approved. */
    suspend fun prepare(from: Owner, call: Call, native: Holding, custom: List<Token>): PreparedCall
    /** What these permissions allow now. Zero when they are used up, over or taken back. */
    suspend fun permissions(owner: Owner, list: List<Permission>): List<BigInteger>
    /** True when every server that answers knows a contract at this address. */
    suspend fun isContract(address: Address): Boolean
    /** Passes on a question that only reads. */
    suspend fun ask(method: String, params: JsonArray): JsonElement
}

/** What is the same on every network of one family. Only [open] leads to a server. */
interface ChainKind {
    /** The family's name, and how its addresses begin. */
    val label: String
    val start: String
    fun check(text: String): AddressCheck
    /** A QR code can hold a bare address or a payment link. Anything beyond the address and the memo is ignored. */
    fun scan(text: String): AddressCheck
    /** The contract of a token, where it does not look like an address of an account. */
    fun contract(text: String): AddressCheck = check(text)
    /** The longest memo in bytes, for networks where a transfer can carry one. */
    val memoBytes: Int? get() = null
    /** True when the memo is a number, which exchanges call a destination tag. */
    val tag: Boolean get() = false
    /** Some networks write one address in several ways. */
    fun same(a: Address, b: Address): Boolean = a == b
    /** The choice of speeds, with the minutes that each usually takes. */
    val speeds: Map<Speed, Int> get() = emptyMap()
    /** True when an account has many addresses, and shows a new one after each use. */
    val changes: Boolean get() = false
    /** One address of an account, by its number. */
    fun receive(owner: Owner, index: Int): Address = owner
    /** Whether an address belongs to the account, looking at the first [count] of its addresses. */
    fun owns(owner: Owner, address: Address, count: Int): Boolean = owner == address
    /** What the first [count] accounts are on this network. */
    fun addresses(seed: ByteArray, count: Int): List<Owner>
    /** Signs exactly [unsigned], and only if it is a transfer that this wallet makes itself, from the account [from]. */
    fun sign(seed: ByteArray, account: Int, from: Owner, unsigned: ByteArray): Signed
    fun open(network: Network, url: String?, http: Http): Chain
}

val Family.kind: ChainKind get() = when (this) {
    Family.EVM -> Evm
    Family.TRON -> Tron
    Family.SOLANA -> Solana
    Family.BITCOIN -> Bitcoin
    Family.BITCOIN_TESTNET -> BitcoinTestnet
    Family.LITECOIN -> Litecoin
    Family.DOGECOIN -> Dogecoin
    Family.DOGECOIN_TESTNET -> DogecoinTestnet
    Family.XRP -> Xrp
    Family.XRP_TESTNET -> XrpTestnet
    Family.SUI -> Sui
    Family.SUI_TESTNET -> SuiTestnet
    Family.TON -> Ton
    Family.TON_TESTNET -> TonTestnet
}
/** Networks where apps can connect to this wallet. */
val Network.hasApps: Boolean get() = family == Family.EVM
/** Forgets what is known about the accounts of a wallet that was locked. */
fun forgetAccounts() = Account.forget()
/** The kind of network that an address belongs to, when it is not this one. */
fun Network.otherKind(text: String): ChainKind? = Family.entries.filter { it != family }.map { it.kind }.find { it.check(text) is AddressCheck.Valid }
fun Network.check(text: String): AddressCheck = family.kind.check(text)
fun Network.checkContract(text: String): AddressCheck = family.kind.contract(text)
fun Network.scan(text: String): AddressCheck = family.kind.scan(text)
/** A custom server is used alone, for privacy. */
fun Network.open(url: String? = null, http: Http = Http()): Chain = family.kind.open(this, url, http)

/** Balances with prices. Feeds can live on another network, and a missing price never hides a balance. */
suspend fun Chain.balances(network: Network, owner: Owner, custom: List<Token>, open: (Network) -> Chain): List<Holding> = coroutineScope {
    val away = (listOf(network.native.usdFeed) + network.tokens.map { it.usdFeed }).filterNotNull().filter { it.network != null }.distinct()
    val prices = away.groupBy { it.network }.map { (id, feeds) -> async {
        val home = id?.let(Networks::byId) ?: return@async emptyList()
        try { feeds zip open(home).prices(feeds) } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
    } }
    val holdings = holdings(owner, custom)
    val found = prices.awaitAll().flatten().toMap()
    holdings.map { h -> (if (h.token == null) network.native.usdFeed else h.token.usdFeed)?.takeIf { it.network != null }?.let { h.copy(price = found[it]) } ?: h }
}
