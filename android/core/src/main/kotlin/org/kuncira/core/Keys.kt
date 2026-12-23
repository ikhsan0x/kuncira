package org.kuncira.core

import fr.acinq.bitcoin.MnemonicCode

/** The addresses of one account, one for each family of networks. Where they change, it is the public key they come from. */
typealias AccountAddresses = Map<Family, Owner>

/** Turns the seed phrase into addresses and signatures. Nothing secret stays in memory after a call. */
object Keys {
    /** No wallet has more accounts. All addresses are found at once, so that adding an account needs no seed phrase. */
    const val MAX_ACCOUNTS = 50

    fun addresses(phrase: List<String>, count: Int = MAX_ACCOUNTS): List<AccountAddresses> = seed(phrase) { seed ->
        val all = Family.entries.associateWith { it.kind.addresses(seed, count) }
        List(count) { i -> all.mapValues { (_, list) -> list[i] } }
    }

    fun sign(phrase: List<String>, account: Int, from: Owner, unsigned: ByteArray): Signed = seed(phrase) { from.family.kind.sign(it, account, from, unsigned) }

    private fun <T> seed(phrase: List<String>, use: (ByteArray) -> T): T {
        val seed = MnemonicCode.toSeed(phrase, "")
        try { return use(seed) } finally { seed.fill(0) }
    }
}
