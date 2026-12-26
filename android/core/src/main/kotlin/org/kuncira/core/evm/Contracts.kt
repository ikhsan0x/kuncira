package org.kuncira.core.evm

import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.kuncira.core.Address
import org.kuncira.core.AssetInfo
import org.kuncira.core.Call
import org.kuncira.core.CallException
import org.kuncira.core.Change
import org.kuncira.core.Effects
import org.kuncira.core.FoundToken
import org.kuncira.core.Given
import org.kuncira.core.Holding
import org.kuncira.core.Permission
import org.kuncira.core.PermitKind
import org.kuncira.core.PreparedCall
import org.kuncira.core.Token
import org.kuncira.core.clean
import org.kuncira.core.imitates
import org.kuncira.core.toUnsigned
import org.kuncira.core.toWord

/** Data that calls a contract. A transfer has its own screen, so it must never come along here as something else. */
internal fun isCall(data: Bytes) = data.array.size >= 4 && !Erc20.isTransfer(data)

/** The call in [unsigned]. It fails for transfers, and for a permission with anything else around it. */
internal fun readCall(unsigned: ByteArray): Call {
    val tx = Transaction.parse(unsigned)
    require(isCall(tx.data)) { "Not a call of a contract" }
    if (Erc20.isApproval(tx.data)) require(Erc20.readApproval(tx.data) != null && tx.value.signum() == 0) { "Unexpected data in the transaction" }
    return Call(tx.to, tx.value, tx.data)
}

/** What ends a permission. */
fun takingBack(kind: PermitKind, asset: Address, spender: Address, id: BigInteger): Call = when (kind) {
    PermitKind.TOKEN, PermitKind.ONCE -> Call(asset, BigInteger.ZERO, Erc20.approve(spender, BigInteger.ZERO))
    PermitKind.PERMIT2 -> Call(PERMIT2, BigInteger.ZERO, Bytes(Abi.selector("approve(address,address,uint160,uint48)") + Abi.word(asset) + Abi.word(spender) + ByteArray(64)))
    PermitKind.ALL -> Call(asset, BigInteger.ZERO, Bytes(Abi.selector("setApprovalForAll(address,bool)") + Abi.word(spender) + ByteArray(32)))
    PermitKind.NFT -> Call(asset, BigInteger.ZERO, Bytes(Abi.selector("approve(address,uint256)") + ByteArray(32) + id.toWord()))
}

/** Builds calls of contracts that an app asks for, tries them out, and reads them back from their bytes. */
internal class Contracts(private val rpc: Rpc, private val balances: Balances) {
    private val network get() = rpc.network

    /** True when every server that answers knows a contract at this address. */
    suspend fun isContract(address: Address): Boolean {
        val answers = rpc.every("eth_getCode", JsonPrimitive(address.text), JsonPrimitive("latest")).mapNotNull { it.getOrNull()?.jsonPrimitive?.contentOrNull }
        if (answers.isEmpty()) throw IOException("The contract could not be read")
        // An account that only points to a contract (EIP-7702) belongs to a person, who can point it anywhere.
        return answers.all { it != "" && it != "0x" && !it.lowercase().startsWith("0xef0100") }
    }

    suspend fun prepare(from: Address, call: Call, native: Holding, custom: List<Token>): PreparedCall {
        require(isCall(call.data)) { "Not a call of a contract" }
        if (call.value > native.balance) throw CallException(CallException.Problem.BALANCE)
        if (native.balance.signum() == 0) throw CallException(CallException.Problem.GAS)
        if (!isContract(call.to)) throw CallException(CallException.Problem.NO_CONTRACT)
        val quote = try { rpc.quote(from, call.to, call.value, call.data) } catch (e: RpcException) {
            throw CallException(if (e.code != 3 && e.message.orEmpty().contains("insufficient funds", true)) CallException.Problem.GAS else CallException.Problem.REJECTED, e)
        }
        if (quote.gas > MOST_GAS) throw CallException(CallException.Problem.REJECTED)
        val unsigned = quote.transaction(network, call.to, call.value, call.data).unsigned()
        val maxFee = quote.gas * quote.maxFeePerGas + rpc.l1Fee(unsigned)
        if (call.value + maxFee > native.balance) throw CallException(CallException.Problem.GAS)
        check(readCall(unsigned) == call && Transaction.parse(unsigned).chainId == network.chainId) { "The transaction does not match the request" }

        val approval = Erc20.readApproval(call.data)
        val look = Watched(
            // The contract itself can be a token as well. Wrapping a coin, for example, gives tokens without the usual log.
            ((network.tokens + custom).map { evmAddress(it.address) } + call.to).distinct().map { Thing(ThingKind.TOKEN, it) },
            listOfNotNull(approval?.let { Place(PermitKind.TOKEN, call.to, it.first) }),
        )
        val (watched, result) = rpc.tryOut(call, from, Price(quote.gas, quote.maxFeePerGas, quote.tip), look)
        return PreparedCall(unsigned, call, maxFee, effects(from, call, approval, watched, result), System.currentTimeMillis() + FRESH)
    }

    private suspend fun effects(from: Address, call: Call, approval: Pair<Address, BigInteger>?, watched: Watched, result: Trial): Effects {
        val measured = (watched.things zip result.things).filter { it.second.signum() != 0 }
        // A collection answers like a token, with how many of its NFTs there are. That says nothing new when the NFTs are shown.
        fun nfts(asset: Address) = measured.filter { (t, _) -> t.kind == ThingKind.NFT && t.asset == asset }.sumOf { it.second }
        val moved = measured.filter { (t, amount) -> t.kind != ThingKind.TOKEN || amount != nfts(t.asset) }
        // What became more, and what was asked for. Taking tokens uses permission up, and some tokens report the rest of it. Permit2 does
        // not, and there even a smaller amount can be allowed for longer.
        fun direct(p: Place) = p.kind == PermitKind.PERMIT2 || (approval != null && p == Place(PermitKind.TOKEN, call.to, approval.first))
        val granted = (watched.permissions zip result.permissions).filter { (p, a) -> a.amount.signum() > 0 && (a.amount >= a.before || direct(p)) }.map { (p, a) -> Permission(p.kind, p.asset, p.spender, a.amount, p.id, a.until) }
        if (granted.map { it.spender }.distinct().any { !isContract(it) }) throw CallException(CallException.Problem.STRANGER)
        // Without this, a permission that nothing shows would look like the end of one.
        if (approval != null && approval.second.signum() > 0 && approval.first.bytes.toUnsigned().signum() > 0 && granted.isEmpty()) throw CallException(CallException.Problem.UNCLEAR)
        val countable = granted.filter { it.kind == PermitKind.TOKEN || it.kind == PermitKind.PERMIT2 }.map { it.asset }.distinct()
        val owned = if (countable.isEmpty()) emptyMap() else countable.zip(rpc.read(countable.map { it to Abi.selector("balanceOf(address)") + Abi.word(from) })).toMap().mapValues { (_, answer) -> answer?.takeIf { it.size >= 32 }?.let { Abi.number(it) } ?: throw IOException("The balance could not be read") }
        val named = coroutineScope {
            (moved.map { (t, _) -> t.asset to (t.kind != ThingKind.TOKEN) } + granted.map { it.asset to (it.kind == PermitKind.NFT || it.kind == PermitKind.ALL) }).distinct()
                .map { async { it to describe(it.first, it.second) } }.awaitAll().toMap()
        }
        // Coins that go along have left for sure. What came back in the trial is another line, because it may stay away the next time.
        val coins = if (call.value.signum() > 0 && result.coin > -call.value) listOf(-call.value, result.coin + call.value) else listOf(result.coin)
        val coin = coins.filter { it.signum() != 0 }.map { Change(Holding.NATIVE, it, network.native.run { AssetInfo(symbol, name, decimals, AssetInfo.Problem.KNOWN) }) }
        return Effects(
            coin.isEmpty() && moved.isEmpty() && result.permissions.all { it.amount == it.before },
            coin + moved.map { (t, amount) -> Change(t.asset.text, amount, named.getValue(t.asset to (t.kind != ThingKind.TOKEN)), t.id) },
            granted.map { Given(it, named.getValue(it.asset to (it.kind == PermitKind.NFT || it.kind == PermitKind.ALL)), owned[it.asset] ?: BigInteger.ZERO) },
        )
    }

    /** What a token or a [collection] of NFTs is called. Names are untrusted text, except those of built-in tokens. */
    private suspend fun describe(asset: Address, collection: Boolean): AssetInfo {
        network.tokens.find { it.address == asset.text }?.let { return AssetInfo(it.symbol, it.name, it.decimals, AssetInfo.Problem.KNOWN) }
        if (!collection) balances.lookup(asset)?.let { (token, warning) ->
            return AssetInfo(token.symbol, token.name, token.decimals, when (warning) { FoundToken.Warning.IMPOSTOR -> AssetInfo.Problem.IMPOSTOR; FoundToken.Warning.UNSUPPORTED -> AssetInfo.Problem.UNSUPPORTED; FoundToken.Warning.KNOWN -> AssetInfo.Problem.KNOWN; FoundToken.Warning.NONE -> AssetInfo.Problem.NONE })
        }
        val (symbol, name) = rpc.read(listOf("symbol()", "name()").map { asset to Abi.selector(it) }).map { answer -> runCatching { Abi.text(answer!!) }.getOrDefault("") }
        val info = AssetInfo(clean(symbol, 12), clean(name, 40), null, AssetInfo.Problem.NONE)
        return info.copy(problem = if (info.symbol.isEmpty() && info.name.isEmpty()) AssetInfo.Problem.NAMELESS else if (imitates(network, info.symbol) || imitates(network, info.name)) AssetInfo.Problem.IMPOSTOR else AssetInfo.Problem.NONE)
    }

    private companion object {
        /** Far above a usual swap, also on rollups, and small enough that the trial has room for its reads. */
        val MOST_GAS: BigInteger = BigInteger.valueOf(10_000_000)
        /** Prices and balances move on, so a trial is trusted only for a minute. */
        const val FRESH = 60_000L
    }
}
