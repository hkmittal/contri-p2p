package app.contri.protocol

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.OffsetDateTime

/**
 * Cross-implementation test: every value in test-vectors/v1.json was produced by
 * the TypeScript reference (scripts/vectors.ts). The Kotlin port must match exactly,
 * down to the characters of each SMS.
 */
class VectorsTest {
    private val v: JsonObject = JsonParser.parseString(
        File(System.getProperty("contri.vectors") ?: "../../test-vectors/v1.json").readText(),
    ).asJsonObject

    private fun JsonElement.arr() = asJsonArray.map { it.asJsonArray }
    private fun JsonObject.str(k: String) = get(k).asString
    private fun JsonObject.int(k: String) = get(k).asInt
    private fun JsonObject.long(k: String) = get(k).asLong
    private fun JsonObject.bool(k: String) = get(k).asBoolean
    private fun JsonObject.optInt(k: String) = get(k)?.takeUnless { it.isJsonNull }?.asInt
    private fun JsonObject.optLong(k: String) = get(k)?.takeUnless { it.isJsonNull }?.asLong
    private fun JsonObject.optStr(k: String) = get(k)?.takeUnless { it.isJsonNull }?.asString
    private fun bitString(w: BitWriter) = w.toBits().joinToString("")

    @Test
    fun numbers() {
        for (row in v["lenuint5"].arr()) {
            val w = BitWriter().apply { writeLenUint(row[0].asLong, 5) }
            assertEquals("lenuint ${row[0]}", row[1].asString, bitString(w))
            assertEquals(row[0].asLong, BitReader(w.toBits()).readLenUint(5))
        }
        for (row in v["varuint"].arr()) {
            val w = BitWriter().apply { writeVarUint(row[0].asLong, row[1].asInt) }
            assertEquals("varuint ${row[0]}/${row[1]}", row[2].asString, bitString(w))
            assertEquals(row[0].asLong, BitReader(w.toBits()).readVarUint(row[1].asInt))
        }
    }

    @Test
    fun text() {
        for (e in v["text"].asJsonArray.map { it.asJsonObject }) {
            val w = BitWriter()
            val norm = TextCodec.write(w, e.str("input"))
            assertEquals("normalized ${e.str("input")}", e.str("normalized"), norm)
            assertEquals("bits ${e.str("input")}", e.str("bits"), bitString(w))
            assertEquals(norm, TextCodec.read(BitReader(w.toBits())))
        }
        for (row in v["normalize"].arr()) assertEquals(row[1].asString, TextCodec.normalize(row[0].asString))
        for (row in v["safeText"].arr()) assertEquals(row[1].asString, Gsm7.toSafeText(row[0].asString))
        for (row in v["gsm7"].arr()) {
            val expected = if (row[1].isJsonNull) null else row[1].asInt
            assertEquals("gsm7 ${row[0]}", expected, Gsm7.length(row[0].asString))
        }
    }

    @Test
    fun frozenTables() {
        assertEquals(v["dictionary"].asJsonArray.map { it.asString }, Tables.DICTIONARY_V1)
        assertEquals(v["currencies"].asJsonArray.map { it.asString }, Tables.CURRENCIES_V1)
    }

    @Test
    fun days() {
        for (row in v["resolveDay"].arr()) assertEquals(row[2].asInt, Codec.resolveDay(row[0].asInt, row[1].asInt))
        for (row in v["dayNumber"].arr()) {
            val millis = OffsetDateTime.parse(row[0].asString).toInstant().toEpochMilli()
            assertEquals(row[0].asString, row[1].asInt, Codec.dayNumber(millis))
        }
    }

    @Test
    fun crypto() {
        for (e in v["x25519"].asJsonArray.map { it.asJsonObject }) {
            assertEquals(e.str("pub"), Crypto.identityFromSeed(e.str("seed").hexToBytes()).pub.toHex())
        }
        val k = v["keys"].asJsonObject
        val a = Crypto.identityFromSeed(k.str("aSeed").hexToBytes())
        val b = Crypto.identityFromSeed(k.str("bSeed").hexToBytes())
        val keys = Crypto.deriveKeys(a, b.pub)
        assertEquals(k.str("aSend"), keys.send.toHex())
        assertEquals(k.str("aRecv"), keys.recv.toHex())
        assertEquals(keys.send.toHex(), Crypto.deriveKeys(b, a.pub).recv.toHex())
        for (e in v["mac32"].asJsonArray.map { it.asJsonObject }) {
            assertEquals(e.long("mac"), Crypto.mac32(e.str("key").hexToBytes(), e.str("data").hexToBytes()))
        }
        for (row in v["hash16"].arr()) assertEquals(row[1].asInt, Crypto.hash16(row[0].asString))
    }

    @Test
    fun x25519MatchesRfc7748() {
        val alicePriv = "77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a".hexToBytes()
        val bobPriv = "5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb".hexToBytes()
        val alicePub = X25519.publicKey(alicePriv)
        val bobPub = X25519.publicKey(bobPriv)
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", alicePub.toHex())
        assertEquals("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", bobPub.toHex())
        val shared = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"
        assertEquals(shared, X25519.sharedSecret(alicePriv, bobPub).toHex())
        assertEquals(shared, X25519.sharedSecret(bobPriv, alicePub).toHex())
    }

    private fun record(o: JsonObject): WireRecord = when (o.str("t")) {
        "pair" -> PairRec(o.str("pub").hexToBytes(), o.str("name"))
        "entry" -> EntryRec(
            o.int("seq"), o.int("kind"), o.int("dayDelta"), o.long("amount"),
            o.optLong("total"), o.optStr("currency"), o.optInt("group"), o.str("desc"),
        )
        "edit" -> EditRec(
            o.int("seq"), o.bool("targetBySender"), o.int("targetSeq"),
            o.optInt("kind"), o.optInt("dayDelta"), o.optLong("amount"), o.optStr("desc"),
        )
        "delete" -> DeleteRec(o.int("seq"), o.bool("targetBySender"), o.int("targetSeq"))
        "ack" -> AckRec(o.int("from"), o.int("count"))
        "reject" -> RejectRec(o.int("seq"), o.int("reason"))
        "sync" -> SyncRec(o.int("sentCount"), o.int("recvContig"), o.int("hash"), o.bool("wantDecisions"))
        "resend" -> ResendRec(o.int("from"), o.int("count"))
        "group" -> GroupRec(o.int("id"), o.str("name"))
        "ext" -> ExtRec(o.int("type"), o["bits"].asJsonArray.map { it.asInt })
        else -> error("unknown record ${o.str("t")}")
    }

    @Test
    fun messages() {
        for (m in v["messages"].asJsonArray.map { it.asJsonObject }) {
            val records = m["records"].asJsonArray.map { record(it.asJsonObject) }
            val key = m.str("key").hexToBytes()
            val sms = Codec.encode(Codec.Message(m.bool("keyed"), m.int("day"), records, m.optStr("human")), key)
            assertEquals(m.str("sms"), sms)
            assertTrue(Gsm7.isSafeSms(sms))
            val res = Codec.decode(sms, m.int("day"))
            check(res is Codec.DecodeResult.Ok) { "decode failed: $res" }
            assertEquals(m.bool("keyed"), res.keyed)
            assertEquals(m.int("day"), res.day)
            assertEquals(m["decoded"].asJsonArray.map { record(it.asJsonObject) }, res.records)
            assertTrue("MAC must verify", res.verify(key))
        }
    }

    @Test
    fun engineScenario() {
        val nodes = HashMap<String, ContriNode>()
        var last: List<ContriNode.Outgoing> = emptyList()
        for (op in v["engine"].asJsonArray.map { it.asJsonObject }) {
            val node = nodes[op.str("node")]
            when (op.str("op")) {
                "node" -> nodes[op.str("node")] = ContriNode(
                    id = op.str("id"),
                    name = op.str("name"),
                    identity = Crypto.identityFromSeed(ByteArray(32) { op.int("seed").toByte() }),
                    today = { 337 },
                    autoAccept = op.bool("autoAccept"),
                )
                "addEntry" -> {
                    val e = op["entry"].asJsonObject
                    val seq = node!!.addEntry(
                        nodes.getValue(op.str("peer")).id,
                        ContriNode.NewEntry(
                            kind = e.int("kind"), amount = e.long("amount"), desc = e.str("desc"),
                            dayDelta = e.optInt("dayDelta") ?: 0, total = e.optLong("total"),
                            currency = e.optStr("currency"), group = e.optInt("group"),
                        ),
                    )
                    assertEquals(op.int("result"), seq)
                }
                "decide" -> node!!.decide(
                    nodes.getValue(op.str("peer")).id, op.int("seq"), op.bool("accept"), op.optInt("reason") ?: 0,
                )
                "flush" -> {
                    last = node!!.flush(
                        forceSync = op["forceSync"]?.asBoolean ?: false,
                        budget = op.optInt("budget") ?: Int.MAX_VALUE,
                    )
                    val expected = op["expect"].asJsonArray.map {
                        val o = it.asJsonObject
                        ContriNode.Outgoing(o.str("to"), o.str("text"))
                    }
                    assertEquals("flush ${op.str("node")}", expected, last)
                }
                "deliver" -> {
                    val drop = op["drop"]?.asJsonArray?.map { it.asInt }?.toSet() ?: emptySet()
                    last.forEachIndexed { i, msg ->
                        if (i !in drop) nodes.values.first { it.id == msg.to }.receive(node!!.id, msg.text)
                    }
                }
                "check" -> {
                    val l = node!!.peer(nodes.getValue(op.str("peer")).id).ledger
                    val e = op["expect"].asJsonObject
                    val st = l.state()
                    assertEquals(e.int("hash"), l.hash())
                    assertEquals(e.long("balanceINR"), st.balances["INR"] ?: 0L)
                    assertEquals(e.long("pendingINR"), st.pending["INR"] ?: 0L)
                    assertEquals(e.int("sentCount"), l.sentCount())
                    assertEquals(e.int("recvContig"), l.recvContig())
                }
                else -> error("unknown op ${op.str("op")}")
            }
        }
    }
}
