package org.kuncira.core.ton

import java.math.BigInteger
import java.nio.ByteBuffer
import java.util.Base64
import kotlinx.serialization.Serializable
import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.kuncira.core.Address
import org.kuncira.core.Holding
import org.kuncira.core.Signed
import org.kuncira.core.Transfer
import org.kuncira.core.ed25519Public
import org.kuncira.core.hexToBytes
import org.kuncira.core.json

/** The common wallet contract, version 4 revision 2, which every new account brings along with its first transfer. */
private val CODE: Cell = readBag(Base64.getDecoder().decode(
    "te6cckECFAEAAtQAART/APSkE/S88sgLAQIBIAIPAgFIAwYC5tAB0NMDIXGwkl8E4CLXScEgkl8E4ALTHyGCEHBsdWe9IoIQZHN0cr2wkl8F4AP6QDAg+kQByMoHy//J0O1E0IEBQNch9AQwXIEBCPQKb6Exs5Jf" +
    "B+AF0z/IJYIQcGx1Z7qSODDjDQOCEGRzdHK6kl8G4w0EBQB4AfoA9AQw+CdvIjBQCqEhvvLgUIIQcGx1Z4MesXCAGFAEywUmzxZY+gIZ9ADLaRfLH1Jgyz8gyYBA+wAGAIpQBIEBCPRZMO1E0IEBQNcgyAHPFvQA" +
    "ye1UAXKwjiOCEGRzdHKDHrFwgBhQBcsFUAPPFiP6AhPLassfyz/JgED7AJJfA+ICASAHDgIBIAgNAgFYCQoAPbKd+1E0IEBQNch9AQwAsjKB8v/ydABgQEI9ApvoTGACASALDAAZrc52omhAIGuQ64X/wAAZrx32" +
    "omhAEGuQ64WPwAARuMl+1E0NcLH4AFm9JCtvaiaECAoGuQ+gIYRw1AgIR6STfSmRDOaQPp/5g3gSgBt4EBSJhxWfMYQE+PKDCNcYINMf0x/THwL4I7vyZO1E0NMf0x/T//QE0VFDuvKhUVG68qIF+QFUEGT5EPKj" +
    "+AAkpMjLH1JAyx9SMMv/UhD0AMntVPgPAdMHIcAAn2xRkyDXSpbTB9QC+wDoMOAhwAHjACHAAuMAAcADkTDjDQOkyMsfEssfy/8QERITAG7SB/oA1NQi+QAFyMoHFcv/ydB3dIAYyMsFywIizxZQBfoCFMtrEszM" +
    "yXP7AMhAFIEBCPRR8qcCAHCBAQjXGPoA0z/IVCBHgQEI9FHyp4IQbm90ZXB0gBjIywXLAlAGzxZQBPoCFMtqEssfyz/Jc/sAAgBsgQEI1xj6ANM/MFIkgQEI9Fnyp4IQZHN0cnB0gBjIywXLAlAFzxZQA/oCE8tq" +
    "yx8Syz/Jc/sAAAr0AMntVAj45Sg=",
))
/** TON that goes along with a token, to pay for the way. What is left comes back. */
internal val ATTACHED: BigInteger = BigInteger.valueOf(50_000_000)
/** The least that makes the recipient's wallet hear about a token, with its memo. */
private val NOTICE: BigInteger = BigInteger.ONE
/** So that a memo fits into one cell. */
internal const val MEMO_BYTES = 120

internal object Op {
    const val TRANSFER = 0x0f8a7ea5L
    const val ARRIVE = 0x178d4519L
    const val NOTICE = 0x7362d09cL
    const val REST = 0xd53276dbL
}

/** What a contract is made of decides its address. */
private fun contract(code: Cell, data: Cell) = cell { bits("00110").ref(code).ref(data) }
private fun TonNet.firstState(key: ByteArray) = contract(CODE, cell { uint(0, 32).uint(walletId, 32).bytes(key).bits("0") })
internal fun TonNet.accountOfKey(key: ByteArray): String = "0:" + firstState(key).name

/**
 * How the accounts of one token are made: the order of their data, and the hash and depth of their code. With it, this device finds
 * the token account of any owner by itself, so a server cannot point to another one.
 */
internal class Program(private val text: String) {
    private val parts = requireNotNull(Regex("(classic|status):([0-9a-f]{64}):(\\d{1,3})").matchEntire(text)) { "Unknown token program" }.groupValues
    private val status = parts[1] == "status"
    val code: String get() = parts[2]

    fun account(owner: String, master: String): String {
        val known = Cell("", known = code.hexToBytes() to parts[3].toInt())
        return "0:" + contract(known, cell { bits(if (status) "0000" else "").coins(BigInteger.ZERO).address(owner).address(master); if (!status) ref(known) }).name
    }
    /** Reads the balance from the data of a token account. Null when the data belongs to something else. */
    fun balance(data: Cell, owner: String, master: String): BigInteger? = CellReader(data).run {
        if (status) bits(4)
        val balance = coins()
        balance.takeIf { address() == owner && address() == master }
    }
    override fun toString() = text

    companion object {
        /** Finds the program that gives the same account as the token's own answer. Other kinds of tokens are not supported. */
        fun find(master: String, code: Cell, owner: String, account: String): Program? =
            listOf("classic", "status").map { Program("$it:${code.name}:${code.depth}") }.find { it.account(owner, master) == account }
    }
}

private fun comment(text: String) = cell { uint(0, 32).bytes(text.encodeToByteArray()) }
private fun readComment(c: Cell): String {
    val r = CellReader(c)
    require(r.num(32) == 0L && r.left % 8 == 0 && r.left > 0 && c.refs.isEmpty()) { "Unsupported message" }
    return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(r.bytes(r.left / 8))).toString() // fails on broken text
}

/**
 * A transfer of TON or of a token ("jetton"). The contract of the wallet refuses it after [until], in seconds, or when [seqno] was used
 * before. The sender, the form of the recipient's address, and the token that a token account belongs to cannot be read from the
 * message, so they are written next to it. Reading computes them again and compares.
 */
internal data class Order(val transfer: Transfer, val bounce: Boolean, val seqno: Long, val until: Long, val program: String? = null) {
    @Serializable
    private class Token(val address: String, val program: String)
    @Serializable
    private class Plan(val from: String, val to: String, val token: Token?, val message: String)

    /** The part that the wallet signs. */
    fun body(net: TonNet, owner: String): Cell {
        val target = transfer.to.account
        val note = transfer.memo?.let(::comment)
        fun message(account: String, bounce: Boolean, value: BigInteger, body: Cell?) =
            cell { bits(if (bounce) "0110" else "0100").address(null).address(account).coins(value).bits("0").coins(BigInteger.ZERO).coins(BigInteger.ZERO).uint(0, 64).uint(0, 32).bits("0").maybe(body) }
        val inner = if (transfer.asset == Holding.NATIVE) message(target, bounce, transfer.amount, note) else message(
            Program(program.orEmpty()).account(owner, Address(net.family, transfer.asset).account), true, ATTACHED,
            cell { uint(Op.TRANSFER, 32).uint(until, 32).uint(seqno, 32).coins(transfer.amount).address(target).address(owner).bits("0").coins(NOTICE).maybe(note) },
        )
        return cell { uint(net.walletId, 32).uint(until, 32).uint(seqno, 32).uint(0, 8).uint(3, 8).ref(inner) }
    }
    fun unsigned(net: TonNet, owner: String): ByteArray =
        json.encodeToString(Plan(owner, transfer.to.text, program?.let { Token(transfer.asset, it) }, body(net, owner).toBag().plainHex())).encodeToByteArray()

    companion object {
        /** Accepts only messages that this wallet makes itself. */
        fun parse(net: TonNet, owner: String, unsigned: ByteArray): Order {
            val plan = json.decodeFromString<Plan>(unsigned.decodeToString())
            check(plan.from == owner) { "Another account" }
            val outer = CellReader(readBag(plan.message.hexToBytes())).apply { bits(32) }
            val until = outer.num(32)
            val seqno = outer.num(32)
            outer.bits(16)
            val inner = CellReader(outer.ref()).apply { bits(2) }
            val bounce = inner.flag()
            inner.bits(3)
            inner.address()
            var amount = inner.coins()
            inner.bits(1 + 4 + 4 + 64 + 32 + 1)
            var note = inner.maybe()
            if (plan.token != null) CellReader(requireNotNull(note) { "Unsupported transaction" }).run {
                bits(96)
                amount = coins()
                address(); address(); bits(1); coins()
                note = maybe()
            }
            val order = Order(Transfer(Address(net.family, plan.to), plan.token?.address ?: Holding.NATIVE, amount, note?.let(::readComment)), bounce, seqno, until, plan.token?.program)
            require(amount.signum() > 0 && order.unsigned(net, owner).contentEquals(unsigned)) { "Unsupported transaction" }
            return order
        }

        fun sign(net: TonNet, owner: String, unsigned: ByteArray, secret: ByteArray): Signed {
            val order = parse(net, owner, unsigned)
            val body = order.body(net, owner)
            val key = ed25519Public(secret)
            check(net.accountOfKey(key) == owner) { "Another account" }
            val signature = ByteArray(64).also { Ed25519.sign(secret, 0, body.hash, 0, 32, it, 0) }
            check(Ed25519.verify(signature, 0, key, 0, body.hash, 0, 32)) { "The signature is wrong" }
            val signed = cell { bytes(signature).cell(body) }
            return Signed(Base64.getEncoder().encodeToString(external(owner, signed, if (order.seqno == 0L) net.firstState(key) else null).toBag()), id(owner, signed))
        }

        private fun external(account: String, body: Cell, state: Cell?) = cell { bits("1000").address(account).coins(BigInteger.ZERO).bits(if (state == null) "0" else "11"); if (state != null) ref(state); bits("1").ref(body) }
        /** The ID of a transfer, which explorers understand too. It leaves out the contract that the first transfer brings along. */
        fun id(account: String, body: Cell): String = external(account, body, null).name
    }
}
