package org.kuncira.core.dapp

import java.math.BigInteger
import org.kuncira.core.Address
import org.kuncira.core.AssetInfo
import org.kuncira.core.Change
import org.kuncira.core.Given
import org.kuncira.core.PermitKind
import org.kuncira.core.evm.PERMIT2
import org.kuncira.core.evm.TypedData
import org.kuncira.core.evm.UNLIMITED
import org.kuncira.core.evm.Value

// Structured data that gives somebody permission to take tokens. It costs no fee and leaves no trace until it is used, which is why
// thieves like it. It is recognised by its exact definition, because only with that does a token accept the signature.

/** [until] is when the permission itself ends, and [usable] until when the signature can be handed in, both in seconds. A null [until] does not end. */
data class Permit(val kind: PermitKind, val token: Address, val spender: Address, val amount: BigInteger, val until: Long?, val usable: Long)
/** [owner] is whose tokens they are, where the data says it. With [more], it says something besides the permissions. */
internal class Permits(val permits: List<Permit>, val more: Boolean, val owner: Address? = null)

private const val DETAILS = "PermitDetails(address token,uint160 amount,uint48 expiration,uint48 nonce)"
private const val TOKENS = "TokenPermissions(address token,uint256 amount)"
private const val ONCE = "TransferFrom(TokenPermissions permitted,address spender,uint256 nonce,uint256 deadline"
private const val BATCH = "TransferFrom(TokenPermissions[] permitted,address spender,uint256 nonce,uint256 deadline"
/** A date that is so far away that it means never. */
private const val NEVER = 8_640_000_000_000
private val NAMES = listOf("PermitWitness$ONCE,", "PermitBatchWitness$BATCH,")

private fun Value.Struct.number(name: String) = (fields.getValue(name) as Value.Number).number
private fun Value.Struct.address(name: String) = (fields.getValue(name) as Value.Account).address
private fun Value.Struct.time(name: String) = number(name).min(BigInteger.valueOf(NEVER)).toLong()
private fun Value.Struct.list(name: String) = fields.getValue(name).let { if (it is Value.Many) it.items else listOf(it) }.map { it as Value.Struct }

/** Null when the data is something else. */
internal fun readPermits(data: TypedData): Permits? {
    val contract = data.contract ?: return null
    if (data.chainId == null) return null
    val m = data.message
    val type = data.definition()
    if (type == "Permit(address owner,address spender,uint256 value,uint256 nonce,uint256 deadline)")
        return Permits(listOf(Permit(PermitKind.TOKEN, contract, m.address("spender"), m.number("value"), null, m.time("deadline"))), false, m.address("owner"))
    // The form of DAI: all or nothing, and a date of zero never ends.
    if (type == "Permit(address holder,address spender,uint256 nonce,uint256 expiry,bool allowed)")
        return Permits(listOf(Permit(PermitKind.TOKEN, contract, m.address("spender"), if ((m.fields.getValue("allowed") as Value.Flag).on) UNLIMITED else BigInteger.ZERO, null, m.time("expiry").let { if (it == 0L) NEVER else it })), false, m.address("holder"))
    if (contract != PERMIT2) return null
    if (type == "PermitSingle(PermitDetails details,address spender,uint256 sigDeadline)$DETAILS" || type == "PermitBatch(PermitDetails[] details,address spender,uint256 sigDeadline)$DETAILS")
        return Permits(m.list("details").map { Permit(PermitKind.PERMIT2, it.address("token"), m.address("spender"), it.number("amount"), it.time("expiration"), m.time("sigDeadline")) }, false)
    val plain = type == "Permit$ONCE)$TOKENS" || type == "PermitBatch$BATCH)$TOKENS"
    // The same with a part that only the app understands, for example an order.
    val extra = NAMES.any(type::startsWith) && TOKENS in type
    if (!plain && !extra) return null
    return Permits(m.list("permitted").map { Permit(PermitKind.ONCE, it.address("token"), m.address("spender"), it.number("amount"), null, m.time("deadline")) }, extra)
}

/** [quiet] is for a call that changed nothing which could be measured. */
fun risksOf(permissions: List<Given>, changes: List<Change> = emptyList(), quiet: Boolean = false): List<Risk> {
    val amounts = permissions.filter { it.permission.kind != PermitKind.ALL && it.permission.kind != PermitKind.NFT }
    return buildList {
        if (permissions.any { it.permission.kind == PermitKind.ALL }) add(Risk.ALL)
        if (amounts.any { isUnlimited(it.permission.amount) }) add(Risk.UNLIMITED)
        if (amounts.any { !isUnlimited(it.permission.amount) && it.permission.amount > it.balance }) add(Risk.OVER)
        if (changes.any { it.amount.signum() > 0 && it.info.problem == AssetInfo.Problem.IMPOSTOR }) add(Risk.FAKE)
        if (quiet) add(Risk.NOTHING)
    }
}
