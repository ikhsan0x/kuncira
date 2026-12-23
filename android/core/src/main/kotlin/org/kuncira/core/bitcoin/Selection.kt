package org.kuncira.core.bitcoin

/** The coins to spend, and what remains. All numbers are satoshi. */
internal class Selection<T>(val inputs: List<T>, val amount: Long, val fee: Long, val change: Long) {
    companion object {
        // Weights in quarters of a virtual byte. An input has the largest signature that can occur.
        private const val FRAME = 42L
        private const val INPUT = 272L
        private const val OUTPUT = 36L
        private const val CHANGE_SCRIPT = 22
        private const val MAX_INPUTS = 100

        private fun fee(inputs: Int, scripts: List<Int>, rate: Long): Long = ((FRAME + INPUT * inputs + scripts.sumOf { OUTPUT + it * 4 }) * rate + 3999) / 4000

        /** The least that an address can be sent. Coins of the newer kinds, whose scripts have 22 or 34 bytes, take less room to spend. */
        fun dust(coin: Coin, script: ByteArray): Long = (9 + script.size + if (script.size == 22 || script.size == 34) 67 else 148) * coin.dust

        /** Null when the coins do not cover the amount and the fee. A null [target] spends everything. The [rate] is in thousandths of a satoshi for each virtual byte, so that all numbers are whole. */
        fun <T> choose(coin: Coin, coins: List<T>, value: (T) -> Long, target: Long?, scriptSize: Int, rate: Long): Selection<T>? {
            val cost = INPUT * rate / 4000
            val useful = coins.filter { value(it) >= coin.smallest && value(it) > cost }.sortedByDescending(value).take(MAX_INPUTS)
            if (target == null) {
                val (total, fee) = useful.sumOf(value) to fee(useful.size, listOf(scriptSize), rate)
                return if (useful.isNotEmpty() && total > fee) Selection(useful, total - fee, fee, 0) else null
            }
            fun List<T>.covers() = sumOf(value) >= target + fee(size, listOf(scriptSize), rate)
            // One coin that is just large enough tells others the least. Otherwise take the largest ones first.
            val inputs = useful.lastOrNull { listOf(it).covers() }?.let(::listOf) ?: (1..useful.size).map { useful.take(it) }.firstOrNull { it.covers() } ?: return null
            val total = inputs.sumOf(value)
            val fee = fee(inputs.size, listOf(scriptSize, CHANGE_SCRIPT), rate)
            val change = total - target - fee
            // Change that is not worth spending later is left to the miners.
            return if (change >= coin.smallest && change > cost) Selection(inputs, target, fee, change) else Selection(inputs, target, total - target, 0)
        }
    }
}
