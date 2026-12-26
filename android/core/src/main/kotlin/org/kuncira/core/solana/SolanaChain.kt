package org.kuncira.core.solana

import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.kuncira.core.Address
import org.kuncira.core.Chain
import org.kuncira.core.Detail
import org.kuncira.core.DetailList
import org.kuncira.core.Details
import org.kuncira.core.FoundToken
import org.kuncira.core.HistoryPage
import org.kuncira.core.Holding
import org.kuncira.core.Network
import org.kuncira.core.Outcome
import org.kuncira.core.Prepared
import org.kuncira.core.RefusedException
import org.kuncira.core.SendOptions
import org.kuncira.core.Signed
import org.kuncira.core.Token
import org.kuncira.core.Transfer
import org.kuncira.core.TransferException
import org.kuncira.core.TransferException.Problem
import org.kuncira.core.child
import org.kuncira.core.describeToken
import org.kuncira.core.text
import org.kuncira.core.whole

private fun JsonElement?.items(): List<JsonElement> = (this as? JsonArray).orEmpty()
private fun JsonElement?.objects(): List<JsonObject> = items().filterIsInstance<JsonObject>()
private fun JsonElement?.fields(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())
private fun JsonElement.number(): BigInteger = JsonObject(mapOf("n" to this)).whole("n")
private fun texts(list: List<String>) = JsonArray(list.map(::JsonPrimitive))

/** One Solana network through the JSON-RPC interface of its nodes. [rpc] asks the servers one after another, and [each] holds every server on its own. */
internal class SolanaChain(private val network: Network, private val rpc: SolanaRpc, private val each: List<SolanaRpc>) : Chain {
    private class Account(val owner: String, val lamports: BigInteger, val data: ByteArray)
    private fun account(value: JsonElement): Account? = (value as? JsonObject)?.let { Account(it.text("owner").orEmpty(), it.whole("lamports"), fromBase64((it["data"].items().firstOrNull() as? JsonPrimitive)?.content.orEmpty())) }
    private val Token.runner get() = program ?: Programs.TOKEN

    override val renews get() = true
    override suspend fun check() = rpc.ready()

    private suspend fun accounts(addresses: List<String>): List<Account?> {
        val values = rpc.value("getMultipleAccounts", texts(addresses), SolanaRpc.options("encoding" to JsonPrimitive("base64"))).items()
        if (values.size != addresses.size) throw IOException("The answer makes no sense")
        return values.map(::account)
    }
    private suspend fun latest(): Pair<String, Long> = rpc.value("getLatestBlockhash", SolanaRpc.CONFIRMED).fields().let { it.text("blockhash").orEmpty().also(::solanaBytes) to it.whole("lastValidBlockHeight").toLong() }

    /** The amount in a token account, or null when this is not an account of that token and owner. */
    private fun amount(a: Account?, mint: String, owner: Address): BigInteger? {
        if (a == null || a.owner !in setOf(Programs.TOKEN, Programs.TOKEN_2022) || a.data.size < 165) return null
        return if (solanaText(a.data.copyOfRange(0, 32)) == mint && solanaText(a.data.copyOfRange(32, 64)) == owner.text) a.data.copyOfRange(64, 72).fromLittleEndian() else null
    }

    override suspend fun holdings(owner: Address, custom: List<Token>): List<Holding> {
        val tokens = network.tokens + custom
        val found = accounts(listOf(owner.text) + tokens.map { tokenAccount(owner.text, it.address, it.runner) })
        return listOf(Holding(network, null, found[0]?.lamports ?: BigInteger.ZERO, null)) + tokens.mapIndexed { i, t -> Holding(network, t, amount(found[i + 1], t.address, owner) ?: BigInteger.ZERO, null) }
    }

    override suspend fun lookup(contract: Address): FoundToken? {
        val mint = contract.text
        val (coin, details) = rpc.value("getMultipleAccounts", texts(listOf(mint, metadataAccount(mint))), SolanaRpc.options("encoding" to JsonPrimitive("jsonParsed"))).items().map { it.fields() }.also { if (it.size != 2) throw IOException("The answer makes no sense") }
        val parsed = coin.child("data").child("parsed")
        val program = coin.text("owner")
        if (program !in setOf(Programs.TOKEN, Programs.TOKEN_2022) || parsed.text("type") != "mint") return null
        val info = parsed.child("info")
        val extensions = info["extensions"].objects().associate { it.text("extension") to it.child("state") }
        val (name, symbol) = extensions["tokenMetadata"]?.let { it.text("name").orEmpty() to it.text("symbol").orEmpty() } ?: metadata(details)
        val found = describeToken(network, contract, symbol.ifBlank { mint.take(4) }, name, info.whole("decimals").toInt(), program.takeIf { it != Programs.TOKEN }) ?: return null
        val charges = extensions["transferFeeConfig"]?.let { fee -> listOf("newerTransferFee", "olderTransferFee").any { fee.child(it).whole("transferFeeBasisPoints").signum() > 0 } } == true
        val blocked = charges || "nonTransferable" in extensions || extensions["transferHook"]?.text("programId") != null || extensions["defaultAccountState"]?.text("accountState") == "frozen"
        return if (blocked) found.copy(warning = FoundToken.Warning.UNSUPPORTED) else found
    }
    /** Name and symbol from the metadata program: a kind, two keys, and then text with its length in front. */
    private fun metadata(account: JsonObject): Pair<String, String> = runCatching {
        val data = fromBase64((account["data"].items()[0] as JsonPrimitive).content)
        var at = 65
        fun next(): String { val size = data.copyOfRange(at, at + 4).fromLittleEndian().intValueExact(); at += 4 + size; return data.copyOfRange(at - size, at).decodeToString().replace("\u0000", "") }
        next() to next()
    }.getOrDefault("" to "")

    override suspend fun prepare(from: Address, to: Address, holding: Holding, native: Holding, amount: BigInteger?, options: SendOptions): Prepared = coroutineScope {
        fun fail(problem: Problem, least: BigInteger? = null): Nothing = throw TransferException(problem, least)
        val token = holding.token
        if (token != null && to.text == token.address) fail(Problem.TOKEN_CONTRACT)
        val value = amount ?: holding.balance
        if (value.signum() <= 0) fail(Problem.AMOUNT)
        if (value > holding.balance) fail(Problem.BALANCE)
        if (native.balance.signum() == 0) fail(Problem.GAS)

        val into = token?.let { tokenAccount(to.text, it.address, it.runner) }
        val found = async { accounts(listOfNotNull(to.text, into)) }
        val block = async { latest() }
        val fees = async { rpc.call("getRecentPrioritizationFees", texts(listOf(from.text, into ?: to.text))).objects().map { it.whole("prioritizationFee") }.sorted() }
        val least = async { rpc.call("getMinimumBalanceForRentExemption", JsonPrimitive(0)).number() }
        val target = found.await()[0]
        if (target != null && target.owner != Programs.SYSTEM) fail(Problem.CONTRACT)
        // Addresses have no checksum. About half of all typing mistakes give one that no wallet can have.
        if (target == null && !onCurve(to.text)) fail(Problem.INVALID)
        val unitPrice = (fees.await().let { it.getOrNull((it.size * 9) / 10) } ?: BigInteger.ZERO).coerceIn(PRICE_FLOOR, PRICE_CEILING)
        val (blockhash, end) = block.await()
        fun build(amount: BigInteger, units: Long) = SolanaMessage(from, Transfer(to, holding.asset, amount), units, unitPrice, blockhash, token?.decimals, token?.runner).unsigned()

        // A trial run on the server measures the work, and finds tokens that refuse to move.
        val run = into?.let {
            rpc.value("simulateTransaction", JsonPrimitive(SolanaMessage.signed(build(value, MAX_UNITS), ByteArray(64))), SolanaRpc.options(
                "encoding" to JsonPrimitive("base64"), "sigVerify" to JsonPrimitive(false), "replaceRecentBlockhash" to JsonPrimitive(true),
                "accounts" to JsonObject(mapOf("encoding" to JsonPrimitive("base64"), "addresses" to texts(listOf(it)))),
            )).fields()
        }
        val failed = run?.get("err")
        if (failed != null && failed !is JsonNull) fail(when {
            Regex("AccountNotFound|InsufficientFundsFor").containsMatchIn(failed.toString()) -> Problem.GAS
            Regex("\"Custom\":17\\b").containsMatchIn(failed.toString()) -> Problem.FROZEN // the maker of the token froze one of the two accounts
            else -> Problem.REJECTED
        })
        val units = if (run == null) 1000 else (run.whole("unitsConsumed").toLong() * 12 / 10 + 1000).coerceAtMost(MAX_UNITS)
        val quoted = rpc.value("getFeeForMessage", JsonPrimitive(base64(build(value, units))), SolanaRpc.CONFIRMED)
        if (quoted is JsonNull) throw IOException("The fee could not be read")
        // Opening a token account costs a deposit, which stays in that account.
        val deposit = if (into != null && found.await()[1] == null) run!!["accounts"].items().firstOrNull()?.let(::account)?.lamports ?: throw IOException("The deposit could not be read") else BigInteger.ZERO
        val maxFee = quoted.number() + deposit

        val sent = if (token == null && amount == null) holding.balance - maxFee else value
        val left = native.balance - maxFee - if (token == null) sent else BigInteger.ZERO
        if (sent.signum() <= 0 || left.signum() < 0) fail(Problem.GAS)
        // The network removes accounts that hold less than this, so it refuses transfers that would leave one.
        if (left.signum() > 0 && left < least.await()) fail(Problem.MIN_LEFT, least.await())
        if (token == null && (target?.lamports ?: BigInteger.ZERO) + sent < least.await()) fail(Problem.MIN_NEW, least.await())

        val unsigned = build(sent, units)
        val read = SolanaMessage.parse(unsigned)
        check(read.owner == from && read.transfer == Transfer(to, holding.asset, sent)) { "The transaction does not match the request" }
        Prepared(unsigned, read.transfer, maxFee, end, System.currentTimeMillis() + LIFETIME, listOfNotNull(Prepared.Note.UNUSED.takeIf { target == null }, Prepared.Note.TOKEN_ACCOUNT.takeIf { deposit.signum() > 0 }))
    }

    override suspend fun renew(prepared: Prepared): Prepared {
        val (blockhash, end) = latest()
        val before = SolanaMessage.parse(prepared.unsigned)
        val unsigned = before.copy(blockhash = blockhash).unsigned()
        check(SolanaMessage.parse(unsigned).copy(blockhash = before.blockhash).unsigned().contentEquals(prepared.unsigned)) { "The transaction changed" }
        return Prepared(unsigned, prepared.transfer, prepared.maxFee, end, prepared.stale, prepared.notes)
    }

    override suspend fun broadcast(signed: Signed) {
        // Some servers pass on everything without looking, and some fall behind. So all of them get it, and one that took it settles the matter.
        val results = coroutineScope { each.map { server -> async {
            try { server.call("sendTransaction", JsonPrimitive(signed.text), JsonObject(mapOf("encoding" to JsonPrimitive("base64"), "preflightCommitment" to JsonPrimitive("confirmed")))); null }
            catch (e: RefusedException) { e.takeUnless { Regex("AlreadyProcessed|already been processed").containsMatchIn(it.message.orEmpty()) } }
            catch (e: IOException) { e }
        } }.awaitAll() }
        if (null !in results) throw results.find { it !is RefusedException } ?: results.first()!!
    }

    override suspend fun outcome(hash: String, time: Long, expires: Long?, owner: Address?): Outcome {
        // Ask for the height first: whatever happened up to it must then be part of the second answer.
        val height = if (expires != null && System.currentTimeMillis() > time + PATIENCE) rpc.call("getBlockHeight", SolanaRpc.CONFIRMED).number().toLong() else 0
        val status = rpc.value("getSignatureStatuses", texts(listOf(hash)), JsonObject(mapOf("searchTransactionHistory" to JsonPrimitive(true)))).items().firstOrNull().fields()
        if (status.text("confirmationStatus") in setOf("confirmed", "finalized")) {
            val meta = rpc.call("getTransaction", JsonPrimitive(hash), SolanaRpc.options("encoding" to JsonPrimitive("json"), "maxSupportedTransactionVersion" to JsonPrimitive(1))).fields().child("meta")
            if (meta["fee"] == null) return Outcome.Pending // known, but its details are not there yet
            // With a token, everything the sender's SOL lost is a cost: the fee, and the deposit for a new token account.
            val fee = if (meta["postTokenBalances"].items().isEmpty()) meta.whole("fee") else meta["preBalances"].items().first().number() - meta["postBalances"].items().first().number()
            return Outcome.Done(status["err"].let { it == null || it is JsonNull }, fee)
        }
        return if (expires != null && height > expires + 150) Outcome.Done(false, BigInteger.ZERO) else Outcome.Pending
    }

    override suspend fun details(hash: String, time: Long, owner: Address): Details? {
        val status = rpc.value("getSignatureStatuses", texts(listOf(hash)), JsonObject(mapOf("searchTransactionHistory" to JsonPrimitive(true)))).items().firstOrNull() as? JsonObject ?: return null
        val tx = rpc.call("getTransaction", JsonPrimitive(hash), SolanaRpc.options("encoding" to JsonPrimitive("json"), "maxSupportedTransactionVersion" to JsonPrimitive(1))) as? JsonObject ?: return Details(false, null, emptyList())
        val list = DetailList()
        list.add(Detail.Name.SLOT, tx.whole("slot"))
        // The network stops counting after 31, because the transaction is final then.
        if (status["confirmations"].let { it != null && it !is JsonNull }) list.add(Detail.Name.CONFIRMATIONS, status.whole("confirmations"))
        list.add(Detail.Name.COMPUTE_UNITS, tx.child("meta").whole("computeUnitsConsumed").takeIf { it.signum() > 0 })
        return Details(true, tx.whole("blockTime").toLong().times(1000).takeIf { it > 0 }, list.all, final = status.text("confirmationStatus") == "finalized")
    }

    override suspend fun history(owner: Address, custom: List<Token>, stored: (String) -> Boolean): HistoryPage =
        readSolanaHistory(each, network, owner, (network.tokens + custom).associateBy { tokenAccount(owner.text, it.address, it.runner) })

    private companion object {
        /** The review is prepared again after this time, because fees move. The block reference is renewed much more often. */
        const val LIFETIME = 10 * 60_000L
        /** A transaction that never arrived is given up this long after it was sent. The network forgets its block after about half a minute. */
        const val PATIENCE = 3 * 60_000L
        /** Extra pay for each unit of work, in millionths of a lamport. The floor costs next to nothing and helps on a busy network. */
        val PRICE_FLOOR: BigInteger = BigInteger.valueOf(50_000)
        val PRICE_CEILING: BigInteger = BigInteger.valueOf(1_000_000)
        const val MAX_UNITS = 200_000L
    }
}
