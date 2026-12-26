package org.kuncira.core.evm

import java.math.BigInteger
import org.kuncira.core.Address
import org.kuncira.core.AddressCheck
import org.kuncira.core.Chain
import org.kuncira.core.ChainKind
import org.kuncira.core.Details
import org.kuncira.core.Feed
import org.kuncira.core.FoundToken
import org.kuncira.core.Holding
import org.kuncira.core.Http
import org.kuncira.core.Network
import org.kuncira.core.Outcome
import org.kuncira.core.Prepared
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

    override fun sign(seed: ByteArray, account: Int, from: Address, unsigned: ByteArray): Signed {
        readTransfer(unsigned)
        val signed = hdNode(seed, PATH).key(account).use { key ->
            check(evmAddressOf(key.publicKey) == from) { "Another account" }
            Transaction.parse(unsigned).signed(key.sign(keccak256(unsigned)))
        }
        return Signed(signed.toHex(), keccak256(signed).toHex())
    }

    override fun open(network: Network, url: String?, http: Http): Chain = EvmChain(Rpc(network, url, http))
}

private class EvmChain(private val rpc: Rpc) : Chain {
    private val balances = Balances(rpc)
    private val transfers = Transfers(rpc)

    override suspend fun check() { rpc.call("eth_chainId") }
    override suspend fun holdings(owner: Address, custom: List<Token>): List<Holding> = balances.read(owner, custom)
    override suspend fun lookup(contract: Address): FoundToken? = balances.lookup(contract)
    override suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?, options: SendOptions): Prepared = transfers.prepare(from, to, holding, native, amount)
    override suspend fun broadcast(signed: Signed) = transfers.broadcast(signed.text)
    override suspend fun outcome(hash: String, time: Long, expires: Long?, owner: Address?): Outcome = transfers.outcome(hash, time)
    override suspend fun details(hash: String, time: Long, owner: Address): Details? = transfers.details(hash)
    override suspend fun prices(feeds: List<Feed>): List<BigInteger?> = balances.prices(feeds)
}
