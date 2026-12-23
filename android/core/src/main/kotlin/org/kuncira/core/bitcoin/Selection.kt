package org.kuncira.core.bitcoin

/** The coins to spend, and what remains. All numbers are satoshi. */
internal class Selection<T>(val inputs: List<T>, val amount: Long, val fee: Long, val change: Long) {
    companion object {
        /** The weight of an output without its script. */
        private const val OUTPUT = 36L
        private const val MAX_INPUTS = 100

        /** The least that an address can be sent. Coins of the newer kinds, whose scripts have 22 or 34 bytes, take less room to spend. */
        fun dust(coin: Coin, script: ByteArray): Long = coin.least ?: (9 + script.size + if (script.size == 22 || script.size == 34) 67 else 148) * coin.dust

        /** Null when the coins do not cover the amount and the fee. A null [target] spends everything. The [rate] is in thousandths of a satoshi for each virtual byte, so that all numbers are whole. */
        fun <T> choose(coin: Coin, coins: List<T>, value: (T) -> Long, target: Long?, scriptSize: Int, rate: Long): Selection<T>? {
            val pay = OUTPUT + scriptSize * 4
            fun fee(inputs: Int, outputs: Long): Long = ((coin.frame + coin.input * inputs + outputs) * rate + 3999) / 4000
            val cost = coin.input * rate / 4000
            val useful = coins.filter { value(it) >= coin.smallest && value(it) > cost }.sortedByDescending(value).take(MAX_INPUTS)
            if (target == null) {
                val (total, fee) = useful.sumOf(value) to fee(useful.size, pay)
                return if (useful.isNotEmpty() && total > fee) Selection(useful, total - fee, fee, 0) else null
            }
            fun List<T>.covers() = sumOf(value) >= target + fee(size, pay)
            // One coin that is just large enough tells others the least. Otherwise take the largest ones first.
            val inputs = useful.lastOrNull { listOf(it).covers() }?.let(::listOf) ?: (1..useful.size).map { useful.take(it) }.firstOrNull { it.covers() } ?: return null
            val total = inputs.sumOf(value)
            val fee = fee(inputs.size, pay + coin.back)
            val change = total - target - fee
            // Change that is not worth spending later is left to the miners.
            return if (change >= coin.smallest && change > cost) Selection(inputs, target, fee, change) else Selection(inputs, target, total - target, 0)
        }
    }
}
