package org.kuncira.core

import kotlinx.serialization.Serializable

@Serializable
enum class Status { PENDING, SUCCESS, FAILED }

@Serializable
enum class Direction { IN, OUT, SELF }

/** What an app asked for, when it was no transfer. */
@Serializable
enum class Act { CALL, APPROVE, REVOKE }

/** With an [act], [other] is the contract, or who got the permission. */
@Serializable
data class HistoryItem(
    val hash: String, val networkId: String, val direction: Direction, val other: String, val asset: String, val symbol: String, val decimals: Int,
    val amount: String, val time: Long, val status: Status, val fee: String? = null, val expires: Long? = null, val memo: String? = null,
    /** False until a server has taken the transaction, or knows it. It may still have arrived. */
    val accepted: Boolean = true,
    /** When a transfer like this one is usually recorded. */
    val expected: Long? = null,
    val act: Act? = null,
) {
    val key: String get() = "$networkId $hash ${asset.lowercase()} $direction"
}

enum class HistoryProblem { KEY, PLAN, LIMIT, OFFLINE }
data class HistoryPage(val items: List<HistoryItem>, val hidden: Int = 0, val problem: HistoryProblem? = null)

/** Joins what this device sent with what a server knows, newest first. */
fun mergeHistory(sent: List<HistoryItem>, fetched: List<HistoryItem>): List<HistoryItem> {
    val all = fetched.associateBy { it.key }.toMutableMap()
    for (i in sent) {
        val known = all[i.key]
        // While both wait, only this device knows when it was sent. A server never knows what an app asked for.
        all[i.key] = if (known == null || i.status != Status.PENDING) i else if (known.status == Status.PENDING) known.copy(time = i.time, expected = i.expected, act = i.act) else if (i.act != null) i.copy(status = known.status, fee = known.fee) else known
    }
    return all.values.sortedByDescending { it.time }
}
