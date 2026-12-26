package org.kuncira.core

import java.math.BigInteger
import org.kuncira.core.evm.Bytes

/** A call of a contract, on networks where apps can ask for one. */
data class Call(val to: Address, val value: BigInteger, val data: Bytes)

/** What a token or a collection of NFTs is called. Names are untrusted text, unless it is [KNOWN][Problem.KNOWN]. A null [decimals] is for things that are counted one by one. */
data class AssetInfo(val symbol: String, val name: String, val decimals: Int?, val problem: Problem) {
    enum class Problem { NONE, KNOWN, IMPOSTOR, UNSUPPORTED, NAMELESS }
}

/** What the account has more or less of afterwards. [asset] is a contract or [Holding.NATIVE], and an [id] means one certain NFT. */
data class Change(val asset: String, val amount: BigInteger, val info: AssetInfo, val id: BigInteger? = null)

enum class PermitKind {
    /** An amount of a token. */
    TOKEN,
    /** One NFT. */
    NFT,
    /** Everything of a collection. */
    ALL,
    /** An amount of a token, through a contract that many apps share. */
    PERMIT2,
    /** An amount of a token that can be taken once, by whoever hands in the signature. */
    ONCE,
}
/** Somebody may take something from then on. [until] is in seconds, for permissions that end by themselves. */
data class Permission(val kind: PermitKind, val asset: Address, val spender: Address, val amount: BigInteger, val id: BigInteger? = null, val until: Long? = null)
/** A permission with what it is about. [balance] is what the account has of it now, and [usable] is until when a signature can be handed in, in seconds. */
data class Given(val permission: Permission, val info: AssetInfo, val balance: BigInteger, val usable: Long? = null)

/** What a trial measured. It is [quiet] when nothing changed that could be measured. */
data class Effects(val quiet: Boolean, val changes: List<Change>, val permissions: List<Given>)
/** [stale] is this device's time after which the trial is too old. */
class PreparedCall(val unsigned: ByteArray, val call: Call, val maxFee: BigInteger, val effects: Effects, val stale: Long)

/** Why a call cannot be approved. */
class CallException(val problem: Problem, cause: Throwable? = null) : Exception(problem.name, cause) {
    enum class Problem {
        /** It would fail. */
        REJECTED,
        /** No server can try it out. */
        UNTRIED,
        /** The trials disagree. */
        DIFFERS,
        NO_CONTRACT,
        /** It gives permission to a person instead of a contract. */
        STRANGER,
        /** It does something that cannot be shown. */
        UNCLEAR, BALANCE, GAS, EXPIRED,
    }
}
