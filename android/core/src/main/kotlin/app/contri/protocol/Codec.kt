package app.contri.protocol

/**
 * Contri SMS wire format v1 (port of src/codec.ts):
 *
 *   [human-readable text ' ']  '#C'  '1'  BASE64( MAC:32 | HEADER | RECORDS... | zero pad )
 *
 * HEADER: keyed:1, day mod 1024:10, record count varuint(3).
 * See docs/SMS-FORMAT-v1.md.
 */
object Codec {
    const val MARKER = "#C"
    const val VERSION_CHAR = '1'
    private const val DAY_BITS = 10
    private const val DAY_WINDOW = 1 shl DAY_BITS
    private val MESSAGE_RE = Regex("#C([0-9A-Za-z])([A-Za-z0-9+/]+)$JS_WS*\\z")
    private const val DAY_EPOCH_UTC_MILLIS = 1_767_225_600_000L // 2026-01-01T00:00:00Z

    /** Day number since 2026-01-01 in the given timezone offset (default IST). */
    fun dayNumber(epochMillis: Long, tzOffsetMinutes: Int = 330): Int =
        Math.floorDiv(epochMillis + tzOffsetMinutes * 60_000L - DAY_EPOCH_UTC_MILLIS, 86_400_000L).toInt()

    /** Latest day <= today+1 whose low 10 bits are [dayMod]. */
    fun resolveDay(dayMod: Int, today: Int): Int {
        val upper = today + 1
        return upper - Math.floorMod(upper - dayMod, DAY_WINDOW)
    }

    class Message(
        val keyed: Boolean,
        val day: Int,
        val records: List<WireRecord>,
        val human: String? = null,
    )

    sealed interface DecodeResult {
        class Ok(
            val keyed: Boolean,
            val day: Int,
            val records: List<WireRecord>,
            val human: String,
            private val mac: Long,
            private val macInput: ByteArray,
        ) : DecodeResult {
            /** Check the MAC with the chosen key (pairwise or PUBLIC_MAC_KEY). */
            fun verify(key: ByteArray): Boolean = Crypto.mac32(key, macInput) == mac
        }

        data class Err(val reason: String, val detail: String? = null) : DecodeResult
    }

    // ---------- records ----------

    private class SeqContext(var last: Int? = null)

    private fun writeSeq(w: BitWriter, seq: Int, ctx: SeqContext) {
        val last = ctx.last
        if (last != null && seq == last + 1) {
            w.writeBool(true)
        } else {
            w.writeBool(false)
            w.writeLenUint(seq, 5)
        }
        ctx.last = seq
    }

    private fun readSeq(r: BitReader, ctx: SeqContext): Int {
        val seq = if (r.readBool()) {
            (ctx.last ?: throw ProtocolException("implicit seq without a previous proposal")) + 1
        } else {
            r.readLenUint(5).toInt()
        }
        ctx.last = seq
        return seq
    }

    /** Multiples of 100 (whole rupees) are sent divided by 100. */
    private fun writeAmount(w: BitWriter, minor: Long) {
        val whole = minor > 0 && minor % 100 == 0L
        w.writeBool(whole)
        w.writeLenUint(if (whole) minor / 100 else minor, 5)
    }

    private fun readAmount(r: BitReader): Long {
        val whole = r.readBool()
        val v = r.readLenUint(5)
        return if (whole) v * 100 else v
    }

    private fun writeRecord(w: BitWriter, rec: WireRecord, ctx: SeqContext) {
        when (rec) {
            is PairRec -> {
                if (rec.pub.size != 32) throw ProtocolException("pair key must be 32 bytes")
                w.writeBits(RecordType.PAIR, 4)
                w.writeBytes(rec.pub)
                TextCodec.write(w, rec.name)
            }
            is EntryRec -> {
                w.writeBits(RecordType.ENTRY, 4)
                writeSeq(w, rec.seq, ctx)
                w.writeBits(rec.kind, 2)
                w.writeVarUint(rec.dayDelta, 2)
                writeAmount(w, rec.amount)
                val currency = rec.currency?.takeIf { it != "INR" }
                w.writeBool(rec.total != null)
                w.writeBool(currency != null)
                w.writeBool(rec.group != null)
                rec.total?.let { writeAmount(w, it) }
                if (currency != null) {
                    val idx = Tables.CURRENCY_INDEX[currency] ?: throw ProtocolException("currency $currency not in v1 table")
                    w.writeBits(idx, 8)
                }
                rec.group?.let { w.writeLenUint(it, 5) }
                TextCodec.write(w, rec.desc)
            }
            is EditRec -> {
                w.writeBits(RecordType.EDIT, 4)
                writeSeq(w, rec.seq, ctx)
                w.writeBool(rec.targetBySender)
                w.writeLenUint(rec.targetSeq, 5)
                w.writeBool(rec.kind != null)
                w.writeBool(rec.dayDelta != null)
                w.writeBool(rec.amount != null)
                w.writeBool(rec.desc != null)
                rec.kind?.let { w.writeBits(it, 2) }
                rec.dayDelta?.let { w.writeVarUint(it, 2) }
                rec.amount?.let { writeAmount(w, it) }
                rec.desc?.let { TextCodec.write(w, it) }
            }
            is DeleteRec -> {
                w.writeBits(RecordType.DELETE, 4)
                writeSeq(w, rec.seq, ctx)
                w.writeBool(rec.targetBySender)
                w.writeLenUint(rec.targetSeq, 5)
            }
            is AckRec -> {
                if (rec.count < 1) throw ProtocolException("ack count must be >= 1")
                w.writeBits(RecordType.ACK, 4)
                w.writeLenUint(rec.from, 5)
                w.writeLenUint(rec.count - 1, 5)
            }
            is RejectRec -> {
                w.writeBits(RecordType.REJECT, 4)
                w.writeLenUint(rec.seq, 5)
                w.writeBits(rec.reason, 3)
            }
            is SyncRec -> {
                w.writeBits(RecordType.SYNC, 4)
                w.writeLenUint(rec.sentCount, 5)
                w.writeLenUint(rec.recvContig, 5)
                w.writeBits(rec.hash, 16)
                w.writeBool(rec.wantDecisions)
            }
            is ResendRec -> {
                if (rec.count < 1) throw ProtocolException("resend count must be >= 1")
                w.writeBits(RecordType.RESEND, 4)
                w.writeLenUint(rec.from, 5)
                w.writeLenUint(rec.count - 1, 5)
            }
            is GroupRec -> {
                w.writeBits(RecordType.GROUP, 4)
                w.writeLenUint(rec.id, 5)
                TextCodec.write(w, rec.name)
            }
            is ExtRec -> {
                if (rec.type !in 12..15) throw ProtocolException("extension type must be 12..15")
                w.writeBits(rec.type, 4)
                w.writeVarUint(rec.bits.size, 6)
                w.writeAll(rec.bits)
            }
        }
    }

    private fun readRecord(r: BitReader, ctx: SeqContext): WireRecord {
        return when (val type = r.readInt(4)) {
            RecordType.PAIR -> {
                val pub = r.readBytes(32)
                PairRec(pub, TextCodec.read(r))
            }
            RecordType.ENTRY -> {
                val seq = readSeq(r, ctx)
                val kind = r.readInt(2)
                val dayDelta = r.readVarUint(2).toInt()
                val amount = readAmount(r)
                val hasTotal = r.readBool()
                val hasCurrency = r.readBool()
                val hasGroup = r.readBool()
                val total = if (hasTotal) readAmount(r) else null
                val currency = if (hasCurrency) {
                    Tables.CURRENCIES_V1.getOrNull(r.readInt(8)) ?: throw ProtocolException("unknown currency index")
                } else {
                    null
                }
                val group = if (hasGroup) r.readLenUint(5).toInt() else null
                EntryRec(seq, kind, dayDelta, amount, total, currency, group, TextCodec.read(r))
            }
            RecordType.EDIT -> {
                val seq = readSeq(r, ctx)
                val targetBySender = r.readBool()
                val targetSeq = r.readLenUint(5).toInt()
                val hasKind = r.readBool()
                val hasDay = r.readBool()
                val hasAmount = r.readBool()
                val hasDesc = r.readBool()
                EditRec(
                    seq = seq,
                    targetBySender = targetBySender,
                    targetSeq = targetSeq,
                    kind = if (hasKind) r.readInt(2) else null,
                    dayDelta = if (hasDay) r.readVarUint(2).toInt() else null,
                    amount = if (hasAmount) readAmount(r) else null,
                    desc = if (hasDesc) TextCodec.read(r) else null,
                )
            }
            RecordType.DELETE -> {
                val seq = readSeq(r, ctx)
                DeleteRec(seq, r.readBool(), r.readLenUint(5).toInt())
            }
            RecordType.ACK -> AckRec(r.readLenUint(5).toInt(), r.readLenUint(5).toInt() + 1)
            RecordType.REJECT -> RejectRec(r.readLenUint(5).toInt(), r.readInt(3))
            RecordType.SYNC -> SyncRec(
                sentCount = r.readLenUint(5).toInt(),
                recvContig = r.readLenUint(5).toInt(),
                hash = r.readInt(16),
                wantDecisions = r.readBool(),
            )
            RecordType.RESEND -> ResendRec(r.readLenUint(5).toInt(), r.readLenUint(5).toInt() + 1)
            RecordType.GROUP -> {
                val id = r.readLenUint(5).toInt()
                GroupRec(id, TextCodec.read(r))
            }
            else -> {
                if (type < 12) throw ProtocolException("reserved record type $type")
                val len = r.readVarUint(6).toInt()
                ExtRec(type, r.slice(len))
            }
        }
    }

    // ---------- message level ----------

    private fun contentBits(msg: Message): List<Int> {
        val w = BitWriter()
        w.writeBool(msg.keyed)
        w.writeBits(Math.floorMod(msg.day, DAY_WINDOW), DAY_BITS)
        w.writeVarUint(msg.records.size, 3)
        val ctx = SeqContext()
        for (rec in msg.records) writeRecord(w, rec, ctx)
        val bits = w.toBits().toMutableList()
        while ((Crypto.MAC_BITS + bits.size) % 6 != 0) bits.add(0)
        return bits
    }

    private fun macInput(versionChar: Char, content: List<Int>): ByteArray {
        val body = bitsToBytes(content)
        val out = ByteArray(body.size + 3)
        out[0] = versionChar.code.toByte()
        body.copyInto(out, 1)
        out[body.size + 1] = (content.size shr 8).toByte()
        out[body.size + 2] = (content.size and 0xff).toByte()
        return out
    }

    fun encode(msg: Message, key: ByteArray): String {
        val content = contentBits(msg)
        val w = BitWriter()
        w.writeBits(Crypto.mac32(key, macInput(VERSION_CHAR, content)), Crypto.MAC_BITS)
        w.writeAll(content)
        val payload = MARKER + VERSION_CHAR + bitsToB64(w.toBits())
        val human = msg.human?.let { Gsm7.toSafeText(it) }.orEmpty()
        return if (human.isNotEmpty()) "$human $payload" else payload
    }

    fun decode(text: String, today: Int): DecodeResult {
        val m = MESSAGE_RE.find(text) ?: return DecodeResult.Err("not-contri")
        val versionChar = m.groupValues[1][0]
        if (versionChar != VERSION_CHAR) return DecodeResult.Err("unsupported-version", versionChar.toString())
        return try {
            val bits = b64ToBits(m.groupValues[2])
            val r = BitReader(bits)
            val mac = r.readBits(Crypto.MAC_BITS)
            val content = bits.subList(Crypto.MAC_BITS, bits.size).toList()
            val cr = BitReader(content)
            val keyed = cr.readBool()
            val day = resolveDay(cr.readInt(DAY_BITS), today)
            val count = cr.readVarUint(3).toInt()
            val ctx = SeqContext()
            val records = List(count) { readRecord(cr, ctx) }
            if (cr.remaining >= 6) throw ProtocolException("trailing data")
            DecodeResult.Ok(keyed, day, records, jsTrim(text.substring(0, m.range.first)), mac, macInput(versionChar, content))
        } catch (e: ProtocolException) {
            DecodeResult.Err("malformed", e.message)
        }
    }
}
