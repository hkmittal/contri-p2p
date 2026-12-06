package app.contri.protocol

/** Thrown for any malformed or out-of-range protocol data. */
class ProtocolException(message: String) : RuntimeException(message)

/**
 * Bit-level writer. Everything in the SMS payload is one bit stream, so no field
 * wastes padding bits. Port of src/bits.ts.
 */
class BitWriter {
    private val bits = ArrayList<Int>()

    val length: Int get() = bits.size

    fun writeBits(value: Long, count: Int) {
        if (count == 0) {
            if (value != 0L) throw ProtocolException("value $value does not fit in 0 bits")
            return
        }
        if (count > 62 || value < 0 || value >= (1L shl count)) {
            throw ProtocolException("value $value does not fit in $count bits")
        }
        for (i in count - 1 downTo 0) bits.add(((value ushr i) and 1L).toInt())
    }

    fun writeBits(value: Int, count: Int) = writeBits(value.toLong(), count)

    fun writeBool(value: Boolean) {
        bits.add(if (value) 1 else 0)
    }

    /** Little-endian groups of [chunk] data bits, each followed by a continuation bit. */
    fun writeVarUint(value: Long, chunk: Int) {
        if (value < 0) throw ProtocolException("bad varuint $value")
        var rest = value
        do {
            val data = rest and ((1L shl chunk) - 1)
            rest = rest ushr chunk
            writeBits(data, chunk)
            writeBool(rest > 0)
        } while (rest > 0)
    }

    fun writeVarUint(value: Int, chunk: Int) = writeVarUint(value.toLong(), chunk)

    /** [lenBits] bits of bit-length, then the value without its implicit leading 1. */
    fun writeLenUint(value: Long, lenBits: Int) {
        if (value < 0) throw ProtocolException("bad lenuint $value")
        if (value == 0L) {
            writeBits(0, lenBits)
            return
        }
        val len = bitLength(value)
        if (len >= (1 shl lenBits)) throw ProtocolException("value $value too large for lenuint($lenBits)")
        writeBits(len.toLong(), lenBits)
        writeBits(value - (1L shl (len - 1)), len - 1)
    }

    fun writeLenUint(value: Int, lenBits: Int) = writeLenUint(value.toLong(), lenBits)

    fun writeBytes(bytes: ByteArray) {
        for (b in bytes) writeBits((b.toInt() and 0xff).toLong(), 8)
    }

    fun writeAll(other: List<Int>) {
        bits.addAll(other)
    }

    fun toBits(): List<Int> = ArrayList(bits)
}

class BitReader(private val bits: List<Int>) {
    var position = 0
        private set

    val remaining: Int get() = bits.size - position

    fun readBits(count: Int): Long {
        if (count > remaining) throw ProtocolException("read past end of payload")
        var value = 0L
        repeat(count) { value = (value shl 1) or bits[position++].toLong() }
        return value
    }

    fun readInt(count: Int): Int = readBits(count).toInt()

    fun readBool(): Boolean = readBits(1) == 1L

    fun readVarUint(chunk: Int): Long {
        var value = 0L
        var shift = 0
        while (true) {
            value = value or (readBits(chunk) shl shift)
            shift += chunk
            if (!readBool()) return value
            if (shift > 52) throw ProtocolException("varuint too long")
        }
    }

    fun readLenUint(lenBits: Int): Long {
        val len = readBits(lenBits).toInt()
        if (len == 0) return 0
        return (1L shl (len - 1)) + readBits(len - 1)
    }

    fun readBytes(n: Int): ByteArray = ByteArray(n) { readBits(8).toByte() }

    fun slice(count: Int): List<Int> {
        if (count > remaining) throw ProtocolException("slice past end of payload")
        val out = bits.subList(position, position + count).toList()
        position += count
        return out
    }
}

fun bitLength(value: Long): Int = 64 - java.lang.Long.numberOfLeadingZeros(value)

/** Pack bits into bytes (MSB first), zero-padding the last byte. */
fun bitsToBytes(bits: List<Int>): ByteArray {
    val out = ByteArray((bits.size + 7) / 8)
    bits.forEachIndexed { i, b ->
        if (b != 0) out[i shr 3] = (out[i shr 3].toInt() or (0x80 ushr (i and 7))).toByte()
    }
    return out
}

// ---------- base64 over a bit stream (port of src/base64.ts) ----------

const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

fun bitsToB64(bits: List<Int>): String {
    val sb = StringBuilder()
    var i = 0
    while (i < bits.size) {
        var v = 0
        for (j in 0 until 6) v = v * 2 + (bits.getOrNull(i + j) ?: 0)
        sb.append(B64_ALPHABET[v])
        i += 6
    }
    return sb.toString()
}

fun b64ToBits(text: String): List<Int> {
    val out = ArrayList<Int>(text.length * 6)
    for (c in text) {
        val v = B64_ALPHABET.indexOf(c)
        if (v < 0) throw ProtocolException("not a base64 character: $c")
        for (j in 5 downTo 0) out.add((v shr j) and 1)
    }
    return out
}
