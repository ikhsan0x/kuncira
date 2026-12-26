package org.kuncira.core

import fr.acinq.bitcoin.MnemonicCode
import org.kuncira.core.evm.Evm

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

    // What apps can ask for. Each has a function of its own, so that one can never pass for another.
    fun signCall(phrase: List<String>, account: Int, from: Address, unsigned: ByteArray): Signed = seed(phrase) { Evm.signCall(it, account, from, unsigned) }
    fun signMessage(phrase: List<String>, account: Int, from: Address, message: ByteArray): String = seed(phrase) { Evm.signMessage(it, account, from, message) }
    fun signTypedData(phrase: List<String>, account: Int, from: Address, text: String): String = seed(phrase) { Evm.signTypedData(it, account, from, text) }

    private fun <T> seed(phrase: List<String>, use: (ByteArray) -> T): T {
        val seed = MnemonicCode.toSeed(phrase, "")
        try { return use(seed) } finally { seed.fill(0) }
    }
}
