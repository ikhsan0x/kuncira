package org.kuncira.core.ton

import java.math.BigInteger
import java.security.MessageDigest
import org.kuncira.core.hexToBytes
import org.kuncira.core.toHex

private fun ByteArray.toBits(): String = joinToString("") { (it.toInt() and 255).toString(2).padStart(8, '0') }
private fun String.toBytes(): ByteArray = ByteArray(length / 8) { substring(it * 8, it * 8 + 8).toInt(2).toByte() }
/** A part of a byte at the end is marked by one bit, and filled up with zeros. */
private fun padded(bits: String) = if (bits.length % 8 == 0) bits else "${bits}1".padEnd((bits.length / 8 + 1) * 8, '0')
internal fun ByteArray.plainHex(): String = toHex().drop(2)

/**
 * The cells in which TON keeps everything: up to 1023 bits, and up to four references to other cells. An [exotic] cell refers to code
 * that the network keeps in its library. [known] stands for a cell of which only the hash and the depth matter.
 */
internal class Cell(val bits: String, val refs: List<Cell> = emptyList(), val exotic: Boolean = false, known: Pair<ByteArray, Int>? = null) {
    val depth: Int = known?.second ?: refs.maxOfOrNull { it.depth + 1 } ?: 0
    /** Names the cell and everything below it. */
    val hash: ByteArray

    init {
        require(bits.length <= 1023 && refs.size <= 4) { "Too much for one cell" }
        require(!exotic || (bits.length == 264 && refs.isEmpty() && bits.take(8).toInt(2) == LIBRARY)) { "Unsupported cell" }
        require(depth <= 512) { "Too many cells" }
        hash = known?.first ?: MessageDigest.getInstance("SHA-256").run {
            update(head())
            for (r in refs) update(byteArrayOf((r.depth shr 8).toByte(), r.depth.toByte()))
            for (r in refs) update(r.hash)
            digest()
        }
    }
    /** Two bytes that describe the cell, and its own bits. */
    fun head(): ByteArray = byteArrayOf((refs.size + if (exotic) 8 else 0).toByte(), (bits.length / 8 + (bits.length + 7) / 8).toByte()) + padded(bits).toBytes()
    val name: String get() = hash.plainHex()

    private companion object { const val LIBRARY = 2 }
}

internal class CellBuilder {
    private val bits = StringBuilder()
    private val refs = mutableListOf<Cell>()
    fun bits(text: String) = apply { bits.append(text) }
    fun uint(value: BigInteger, size: Int) = apply {
        require(value.signum() >= 0 && value.bitLength() <= size) { "The number does not fit" }
        if (size > 0) bits(value.toString(2).padStart(size, '0'))
    }
    fun uint(value: Long, size: Int) = uint(BigInteger.valueOf(value), size)
    fun bytes(value: ByteArray) = bits(value.toBits())
    /** An amount: its size in bytes, and then the number. */
    fun coins(value: BigInteger) = ((value.bitLength() + 7) / 8).let { uint(it.toLong(), 4).uint(value, it * 8) }
    /** An account is written as `workchain:hash`. Null stands for no address. */
    fun address(account: String?) = if (account == null) bits("00") else account.split(':').let { (chain, hash) -> bits("100").uint(chain.toLong() and 255, 8).bytes(hash.hexToBytes()) }
    fun ref(cell: Cell) = apply { refs += cell }
    fun maybe(cell: Cell?) = if (cell == null) bits("0") else bits("1").ref(cell)
    fun cell(content: Cell) = apply { refs += content.refs; bits(content.bits) }
    fun end() = Cell(bits.toString(), refs.toList())
}
internal fun cell(build: CellBuilder.() -> Unit): Cell = CellBuilder().apply(build).end()

internal class CellReader(private val cell: Cell) {
    private var at = 0
    private var ref = 0
    init { require(!cell.exotic) { "Unsupported cell" } }
    val left: Int get() = cell.bits.length - at
    fun bits(size: Int): String {
        require(size <= left) { "The cell ends too early" }
        return cell.bits.substring(at, at + size).also { at += size }
    }
    fun uint(size: Int): BigInteger = if (size == 0) BigInteger.ZERO else BigInteger(bits(size), 2)
    fun num(size: Int): Long = uint(size).longValueExact()
    fun flag(): Boolean = bits(1) == "1"
    fun bytes(size: Int): ByteArray = bits(size * 8).toBytes()
    fun coins(): BigInteger = uint(num(4).toInt() * 8)
    fun address(): String? {
        val kind = bits(2)
        if (kind == "00") return null
        require(kind == "10" && !flag()) { "Unsupported address" }
        return "${num(8).toByte()}:${bytes(32).plainHex()}"
    }
    fun ref(): Cell = requireNotNull(cell.refs.getOrNull(ref++)) { "The cell ends too early" }
    fun maybe(): Cell? = if (flag()) ref() else null
    /** What was not read yet. */
    fun rest(): Cell = Cell(cell.bits.substring(at), cell.refs.drop(ref))
}

private fun crc32c(data: ByteArray): ByteArray {
    var crc = -1
    for (b in data) { crc = crc xor (b.toInt() and 255); repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0x82f63b78.toInt() else crc ushr 1 } }
    return ByteArray(4) { (crc.inv() ushr (it * 8)).toByte() }
}
private const val MAGIC = 0xb5ee9c72L

/** Writes a cell with everything below it as a "bag of cells", in the order that TON's own library uses. */
internal fun Cell.toBag(): ByteArray {
    val order = ArrayDeque<Cell>()
    val seen = mutableSetOf<String>()
    fun visit(c: Cell) { if (!seen.add(c.name)) return; c.refs.reversed().forEach(::visit); order.addFirst(c) }
    visit(this)
    val place = order.withIndex().associate { (i, c) -> c.name to i }
    fun number(n: Long, size: Int) = ByteArray(size) { (n ushr ((size - 1 - it) * 8)).toByte() }
    val size = if (order.size < 256) 1 else 2
    val cells = order.map { c -> c.refs.fold(c.head()) { all, r -> all + number(place.getValue(r.name).toLong(), size) } }.reduce(ByteArray::plus)
    val width = maxOf(1, (32 - cells.size.countLeadingZeroBits() + 7) / 8)
    // No index, but a checksum.
    val bag = number(MAGIC, 4) + byteArrayOf((0x40 or size).toByte(), width.toByte()) + number(order.size.toLong(), size) + number(1, size) + number(0, size) + number(cells.size.toLong(), width) + number(0, size) + cells
    return bag + crc32c(bag)
}

/** Reads a bag with a single root. */
internal fun readBag(bag: ByteArray): Cell {
    var at = 0
    fun take(n: Int): ByteArray { require(n >= 0 && at + n <= bag.size) { "The data ends too early" }; return bag.copyOfRange(at, at + n).also { at += n } }
    fun number(n: Int): Int = take(n).fold(0L) { sum, b -> require(sum < 1L shl 48) { "The number is too large" }; sum * 256 + (b.toInt() and 255) }.let { require(it <= Int.MAX_VALUE || n == 4) { "The number is too large" }; it.toInt() }
    require(number(4) == MAGIC.toInt()) { "Not a bag of cells" }
    val flags = number(1)
    val size = flags and 7
    val width = number(1)
    require(flags and 0x38 == 0 && size in 1..4 && width in 1..8) { "Unsupported bag of cells" }
    val (count, roots, absent) = List(3) { number(size) }
    val total = number(width)
    require(roots == 1 && absent == 0 && count in 1..10_000) { "Unsupported bag of cells" }
    val root = number(size)
    if (flags and 0x80 != 0) take(count * width)
    val end = at + total
    class Part(val bits: String, val refs: List<Int>, val exotic: Boolean)
    val parts = List(count) { i ->
        val d1 = number(1)
        val d2 = number(1)
        require(d1 and 0xf0 == 0 && d1 and 7 <= 4) { "Unsupported cell" }
        val bits = take((d2 + 1) / 2).toBits().let { if (d2 % 2 == 0) it else it.substringBeforeLast('1') }
        val refs = List(d1 and 7) { number(size) }
        require(refs.all { it in i + 1 until count }) { "The cells are out of order" }
        Part(bits, refs, d1 and 8 != 0)
    }
    require(at == end) { "The data has another length" }
    if (flags and 0x40 != 0) { val sum = crc32c(bag.copyOf(at)); require(take(4).contentEquals(sum)) { "The checksum is wrong" } }
    require(at == bag.size) { "The data has another length" }
    val cells = arrayOfNulls<Cell>(count)
    for (i in count - 1 downTo 0) cells[i] = parts[i].run { Cell(bits, refs.map { cells[it]!! }, exotic) }
    return requireNotNull(cells.getOrNull(root)) { "The data has no root" }
}
