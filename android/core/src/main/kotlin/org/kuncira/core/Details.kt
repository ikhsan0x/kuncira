package org.kuncira.core

import java.math.BigInteger

/** One thing that a network says about a transaction. [of] is the most that it was allowed to use. */
data class Detail(val name: Name, val value: BigInteger, val of: BigInteger? = null) {
    /** How a value is written: as a plain number, in the network's own coin, in Gwei, or in thousandths of the smallest unit for each virtual byte. */
    enum class Form { NUMBER, COIN, GWEI, RATE }
    enum class Name(val form: Form = Form.NUMBER) {
        /** Where it is recorded. Every network has its own word for that. */
        BLOCK, SLOT, LEDGER, CHECKPOINT, LOGICAL_TIME, CONFIRMATIONS, POSITION,
        /** The number that makes every transaction of an account work only once. */
        NONCE, SEQUENCE, TYPE,
        GAS_USED, GAS_LIMIT, GAS_PRICE(Form.GWEI), BASE_FEE(Form.GWEI), TIP(Form.GWEI), MAX_GAS_PRICE(Form.GWEI), MAX_TIP(Form.GWEI), L1_FEE(Form.COIN),
        ENERGY, BANDWIDTH, ENERGY_FEE(Form.COIN), BANDWIDTH_FEE(Form.COIN), FEE_LIMIT(Form.COIN),
        COMPUTE_UNITS, FEE_RATE(Form.RATE), SIZE, INPUTS, OUTPUTS, LAST_LEDGER,
        GAS_BUDGET(Form.COIN), COMPUTATION(Form.COIN), STORAGE(Form.COIN), REBATE(Form.COIN),
    }
}

/** What a network says about one transaction now. [recorded] is false while it waits, [time] is the moment of its block in milliseconds, and [final] means that the network itself says that nothing can change it any more. */
class Details(val recorded: Boolean, val time: Long?, val list: List<Detail>, val final: Boolean = false) {
    operator fun get(name: Detail.Name): BigInteger? = list.find { it.name == name }?.value
}

/** Collects what is there. A server can leave anything out. */
internal class DetailList {
    val all = mutableListOf<Detail>()
    fun add(name: Detail.Name, value: BigInteger?, of: BigInteger? = null) { if (value != null) all += Detail(name, value, of) }
    fun add(name: Detail.Name, value: Long?) = add(name, value?.let(BigInteger::valueOf))
    /** How many blocks record it, its own one included. A server that is behind the others would give less than one. */
    fun confirmations(newest: BigInteger, at: BigInteger) = add(Detail.Name.CONFIRMATIONS, (newest - at + BigInteger.ONE).max(BigInteger.ONE))
}
