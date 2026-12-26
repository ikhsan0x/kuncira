package org.kuncira.core.evm

import java.math.BigInteger
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Call
import org.kuncira.core.Chain
import org.kuncira.core.ChainKind
import org.kuncira.core.ContractChain
import org.kuncira.core.Details
import org.kuncira.core.Feed
import org.kuncira.core.FoundToken
import org.kuncira.core.Holding
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Outcome
import org.kuncira.core.Permission
import org.kuncira.core.Prepared
import org.kuncira.core.PreparedCall
import org.kuncira.core.Secp256k1Key
import org.kuncira.core.SendOptions
import org.kuncira.core.Signed
import org.kuncira.core.Token
import org.kuncira.core.child
import org.kuncira.core.hdNode
import org.kuncira.core.keccak256
import org.kuncira.core.key
import org.kuncira.core.toHex

/** Ethereum and every network that works like it. */
internal object Evm : ChainKind {
    private const val PATH = "m/44'/60'/0'/0"

    override val label = "EVM"
    override val start = "0x"

    override fun check(text: String): AddressCheck = checkEvm(text)

    /** Also reads the address of an EIP-681 link. */
    override fun scan(text: String): AddressCheck =
        checkEvm(text.trim().replace(Regex("^ethereum:(pay-)?", RegexOption.IGNORE_CASE), "").split('@', '/', '?').first())

    override fun addresses(seed: ByteArray, count: Int): List<Address> {
        val parent = hdNode(seed, PATH).extendedPublicKey
        return List(count) { evmAddressOf(parent.child(it)) }
    }

    override fun sign(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed { readTransfer(unsigned); return send(seed, account, from, unsigned) }

    /** Signs a call of a contract. It has a door of its own, so that no screen for a transfer can ever end in one, or the other way round. */
    fun signCall(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed { readCall(unsigned); return send(seed, account, from, unsigned) }

    /**
     * Signs a message, for logging in to an app. It takes the text itself and adds the prefix of EIP-191, which no transaction can
     * begin with. A finished hash is never signed, because nobody could know what it stands for.
     */
    fun signMessage(seed: ByteArray, account: Int, from: Address, message: ByteArray): String =
        signature(seed, account, from, keccak256("\u0019Ethereum Signed Message:\n${message.size}".encodeToByteArray() + message))

    /** Signs structured data (EIP-712) in the one form that the confirmation screen shows. The hash is worked out here. */
    fun signTypedData(seed: ByteArray, account: Int, from: Address, text: String): String {
        val data = TypedData.read(text)
        require(data.text == text) { "The data changed while reading" }
        return signature(seed, account, from, data.hash)
    }

    /** Only for bytes that were read before. */
    private fun send(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed {
        val signed = withKey(seed, account, from) { Transaction.parse(unsigned).signed(it.sign(keccak256(unsigned))) }
        return Signed(signed.toHex(), keccak256(signed).toHex())
    }
    private fun signature(seed: ByteArray, account: Int, from: Address, hash: ByteArray): String = withKey(seed, account, from) { it.sign(hash) }.run { (r + s + byteArrayOf((27 + yParity).toByte())).toHex() }
    private fun <T> withKey(seed: ByteArray, account: Int, from: Address, use: (Secp256k1Key) -> T): T =
        hdNode(seed, PATH).key(account).use { key -> check(evmAddressOf(key.publicKey) == from) { "Another account" }; use(key) }

    override fun open(network: Network, url: String?, http: Http): Chain = EvmChain(Rpc(network, url, http))
}

private class EvmChain(private val rpc: Rpc) : Chain, ContractChain {
    private val balances = Balances(rpc)
    private val calls = Contracts(rpc, balances)
    private val transfers = Transfers(rpc)

    override suspend fun check() { rpc.call("eth_chainId") }
    override suspend fun holdings(owner: Address, custom: List<Token>): List<Holding> = balances.read(owner, custom)
    override suspend fun lookup(contract: Address): FoundToken? = balances.lookup(contract)
    override suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?, options: SendOptions): Prepared = transfers.prepare(from, to, holding, native, amount)
    override suspend fun broadcast(signed: Signed) = transfers.broadcast(signed.text)
    override suspend fun outcome(hash: String, time: Long, expires: Long?, owner: Address?): Outcome = transfers.outcome(hash, time)
    override suspend fun details(hash: String, time: Long, owner: Address): Details? = transfers.details(hash)
    override suspend fun prices(feeds: List<Feed>): List<BigInteger?> = balances.prices(feeds)

    override val contracts: ContractChain get() = this
    override suspend fun prepare(from: Address, call: Call, native: Holding, custom: List<Token>): PreparedCall = calls.prepare(from, call, native, custom)
    override suspend fun permissions(owner: Address, list: List<Permission>): List<BigInteger> = rpc.permissions(owner, list)
    override suspend fun isContract(address: Address): Boolean = calls.isContract(address)
    override suspend fun ask(method: String, params: JsonArray): JsonElement = rpc.call(method, *params.toTypedArray())
}
