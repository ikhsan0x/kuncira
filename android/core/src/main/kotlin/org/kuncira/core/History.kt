package org.kuncira.core

import kotlinx.serialization.Serializable

@Serializable
enum class Status { PENDING, SUCCESS, FAILED }

@Serializable
enum class Direction { IN, OUT, SELF }

@Serializable
data class HistoryItem(
    val hash: String, val networkId: String, val direction: Direction, val other: String, val asset: String, val symbol: String, val decimals: Int,
    val amount: String, val time: Long, val status: Status, val fee: String? = null, val expires: Long? = null, val memo: String? = null,
) {
    val key: String get() = "$networkId $hash ${asset.lowercase()} $direction"
}

enum class HistoryProblem { KEY, PLAN, LIMIT, OFFLINE }
data class HistoryPage(val items: List<HistoryItem>, val hidden: Int = 0, val problem: HistoryProblem? = null)

/** Joins what this device sent with what a server knows, newest first. */
fun mergeHistory(sent: List<HistoryItem>, fetched: List<HistoryItem>): List<HistoryItem> {
    val all = fetched.associateBy { it.key }.toMutableMap()
    for (i in sent) if (i.status != Status.PENDING || i.key !in all) all[i.key] = i
    return all.values.sortedByDescending { it.time }
}
