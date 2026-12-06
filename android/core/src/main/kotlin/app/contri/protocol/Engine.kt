package app.contri.protocol

/**
 * Packs records into as few 160-character SMS as possible (port of src/packer.ts).
 * Greedy and order-preserving; the human-readable line only goes on the first SMS.
 */
object Packer {
    class Options(
        val day: Int,
        val keyed: Boolean,
        val key: ByteArray,
        val human: String? = null,
        val limit: Int = Gsm7.SMS_LIMIT,
    )

    fun pack(records: List<WireRecord>, opts: Options): List<String> {
        fun encode(recs: List<WireRecord>, human: String?) = Codec.encode(Codec.Message(opts.keyed, opts.day, recs, human), opts.key)
        fun fits(recs: List<WireRecord>, human: String?) = Gsm7.isSafeSms(encode(recs, human), opts.limit)

        var human = opts.human
        if (human != null && records.isNotEmpty() && !fits(listOf(records[0]), human)) human = null

        val out = ArrayList<String>()
        var current = ArrayList<WireRecord>()
        for (rec in records) {
            val trial = ArrayList(current).apply { add(rec) }
            if (fits(trial, human)) {
                current = trial
                continue
            }
            if (current.isEmpty()) throw ProtocolException("record does not fit in one SMS: $rec")
            out.add(encode(current, human))
            human = null
            current = arrayListOf(rec)
            if (!fits(current, null)) throw ProtocolException("record does not fit in one SMS: $rec")
        }
        if (current.isNotEmpty()) out.add(encode(current, human))
        return out
    }
}

/**
 * One phone (port of src/engine.ts): a ledger per contact, queued records,
 * SMS packing on [flush], and loss repair through piggybacked SYNC records.
 * Platform-independent: the Android layer passes SMS text in and out.
 */
class ContriNode(
    /** Phone number or any stable id; orders the two sides of a pair. */
    val id: String,
    val name: String,
    val identity: Crypto.Identity = Crypto.generateIdentity(),
    private val today: () -> Int,
    var autoAccept: Boolean = false,
) {
    class PeerState(val ledger: PairLedger) {
        var peerPub: ByteArray? = null
        var peerName: String? = null
        var keys: Crypto.DirectionalKeys? = null
        /** They sent me a keyed message, so they have my key: stop sending PAIR. */
        var peerKnowsMe = false
        /** They sent me any valid message: they have the app, skip the human line. */
        var appConfirmed = false
        val outProposals = LinkedHashSet<Int>()
        val outAccept = LinkedHashSet<Int>()
        val outReject = LinkedHashMap<Int, Int>()
        var outResend: ResendRec? = null
        var resendAllDecisions = false
        /** Group announcements (id + name) waiting to go out with the next SMS. */
        val outGroups = LinkedHashMap<Int, GroupRec>()
        var wantDecisionsFromPeer = false
    }

    data class Outgoing(val to: String, val text: String)

    data class NewEntry(
        val kind: Int,
        val amount: Long,
        val desc: String,
        val dayDelta: Int = 0,
        val total: Long? = null,
        val currency: String? = null,
        val group: Int? = null,
    )

    val peers = LinkedHashMap<String, PeerState>()
    var smsSent = 0
        private set
    var smsReceived = 0
        private set
    var smsRejected = 0
        private set

    fun peer(id: String): PeerState = peers.getOrPut(id) { PeerState(PairLedger(this.id, id)) }

    // ---------- local actions ----------

    fun addEntry(peerId: String, e: NewEntry): Int {
        val ps = peer(peerId)
        val rec = EntryRec(
            seq = 0, kind = e.kind, dayDelta = e.dayDelta, amount = e.amount, total = e.total,
            currency = e.currency?.takeIf { it != "INR" }, group = e.group, desc = TextCodec.normalize(e.desc),
        )
        val p = ps.ledger.propose(rec, today())
        ps.outProposals.add(p.seq)
        return p.seq
    }

    fun editEntry(peerId: String, creator: Side, seq: Int, kind: Int? = null, amount: Long? = null, desc: String? = null, dayDelta: Int? = null): Int {
        val ps = peer(peerId)
        val rec = EditRec(0, creator == Side.ME, seq, kind, dayDelta, amount, desc?.let(TextCodec::normalize))
        val p = ps.ledger.propose(rec, today())
        ps.outProposals.add(p.seq)
        return p.seq
    }

    fun deleteEntry(peerId: String, creator: Side, seq: Int): Int {
        val ps = peer(peerId)
        val p = ps.ledger.propose(DeleteRec(0, creator == Side.ME, seq), today())
        ps.outProposals.add(p.seq)
        return p.seq
    }

    /** Tells this person about a group (they see an invite). Rides along with the next SMS. */
    fun announceGroup(peerId: String, id: Int, name: String) {
        peer(peerId).outGroups[id] = GroupRec(id, TextCodec.normalize(name))
    }

    /** Accept or reject one of the other person's proposals. */
    fun decide(peerId: String, seq: Int, accept: Boolean, reason: Int = 0) {
        val ps = peer(peerId)
        if (!ps.ledger.setStatus(Side.THEM, seq, if (accept) Status.ACCEPTED else Status.REJECTED, reason)) return
        if (accept) {
            ps.outAccept.add(seq)
            ps.outReject.remove(seq)
        } else {
            ps.outReject[seq] = reason
            ps.outAccept.remove(seq)
        }
    }

    // ---------- incoming ----------

    /** Apply one received SMS. Returns false if it was not a valid Contri message. */
    fun receive(fromId: String, text: String): Boolean {
        val res = Codec.decode(text, today()) as? Codec.DecodeResult.Ok ?: return false
        val ps = peer(fromId)
        val pair = res.records.firstOrNull { it is PairRec } as PairRec?
        val pairKeys = pair?.let { Crypto.deriveKeys(identity, it.pub) }
        val key = if (res.keyed) pairKeys?.recv ?: ps.keys?.recv else Crypto.PUBLIC_MAC_KEY
        if (key == null || !res.verify(key)) {
            smsRejected++
            return false
        }
        smsReceived++
        if (pair != null) {
            ps.peerPub = pair.pub
            ps.peerName = pair.name
            ps.keys = pairKeys
        }
        if (res.keyed) ps.peerKnowsMe = true
        ps.appConfirmed = true
        for (rec in res.records) apply(ps, rec, res.day)
        return true
    }

    private fun apply(ps: PeerState, rec: WireRecord, day: Int) {
        val l = ps.ledger
        when (rec) {
            is Proposal -> if (l.receive(rec, day) && autoAccept) decide(l.peerId, rec.seq, true)
            is AckRec -> for (s in rec.from until rec.from + rec.count) l.setStatus(Side.ME, s, Status.ACCEPTED)
            is RejectRec -> l.setStatus(Side.ME, rec.seq, Status.REJECTED, rec.reason)
            is ResendRec -> {
                var s = rec.from
                while (s < rec.from + rec.count && s <= l.sentCount()) ps.outProposals.add(s++)
            }
            is SyncRec -> {
                val contig = l.recvContig()
                if (rec.sentCount > contig) ps.outResend = ResendRec(contig + 1, rec.sentCount - contig)
                for (s in rec.recvContig + 1..l.sentCount()) ps.outProposals.add(s)
                if (rec.wantDecisions) ps.resendAllDecisions = true
                val aligned = rec.sentCount == contig && rec.recvContig == l.sentCount()
                val nothingQueued = ps.outAccept.isEmpty() && ps.outReject.isEmpty()
                if (aligned && nothingQueued && rec.hash != l.hash()) {
                    ps.resendAllDecisions = true
                    ps.wantDecisionsFromPeer = true
                }
            }
            is PairRec, is GroupRec, is ExtRec -> Unit
        }
    }

    // ---------- outgoing ----------

    /**
     * Builds the SMS to send now. [budget] caps the number of SMS; contacts that do
     * not fit keep their queue. [forceSync] sends a SYNC to every known contact.
     */
    fun flush(forceSync: Boolean = false, budget: Int = Int.MAX_VALUE): List<Outgoing> {
        val out = ArrayList<Outgoing>()
        var left = budget
        // contacts waiting on my decisions first: they unblock the other side (stable sort)
        val order = peers.entries.sortedByDescending { it.value.outAccept.size + it.value.outReject.size }
        for ((peerId, ps) in order) {
            val msgs = buildFor(ps, forceSync)
            if (msgs.isEmpty() || msgs.size > left) continue
            left -= msgs.size
            clearQueues(ps)
            msgs.forEach { out.add(Outgoing(peerId, it)) }
        }
        smsSent += out.size
        return out
    }

    private fun buildFor(ps: PeerState, forceSync: Boolean): List<String> {
        val l = ps.ledger
        val records = ArrayList<WireRecord>()
        val accepted: List<Int>
        val rejected: List<Pair<Int, Int>>
        if (ps.resendAllDecisions) {
            accepted = l.theirs.values.filter { it.status == Status.ACCEPTED }.map { it.seq }
            rejected = l.theirs.values.filter { it.status == Status.REJECTED }.map { it.seq to (it.reason ?: 0) }
        } else {
            accepted = ps.outAccept.toList()
            rejected = ps.outReject.entries.map { it.key to it.value }
        }
        for ((from, count) in toRanges(accepted)) records.add(AckRec(from, count))
        for ((seq, reason) in rejected.sortedBy { it.first }) records.add(RejectRec(seq, reason))
        ps.outResend?.let { records.add(it) }
        records.addAll(ps.outGroups.values)
        for (seq in ps.outProposals.sorted()) l.get(Side.ME, seq)?.let { records.add(it.rec) }

        if (records.isEmpty() && !forceSync && !ps.wantDecisionsFromPeer) return emptyList()

        records.add(SyncRec(l.sentCount(), l.recvContig(), l.hash(), ps.wantDecisionsFromPeer))
        if (!ps.peerKnowsMe) records.add(0, PairRec(identity.pub, name))

        val firstEntry = records.firstOrNull { it is EntryRec } as EntryRec?
        val human = if (!ps.appConfirmed && firstEntry != null) humanLine(name, firstEntry) else null
        val keys = ps.keys
        return Packer.pack(
            records,
            Packer.Options(today(), keys != null, keys?.send ?: Crypto.PUBLIC_MAC_KEY, human),
        )
    }

    private fun clearQueues(ps: PeerState) {
        ps.outProposals.clear()
        ps.outAccept.clear()
        ps.outReject.clear()
        ps.outResend = null
        ps.outGroups.clear()
        ps.resendAllDecisions = false
        ps.wantDecisionsFromPeer = false
    }

    companion object {
        /** Sorted, deduplicated (from, count) runs. */
        fun toRanges(seqs: Collection<Int>): List<Pair<Int, Int>> {
            val out = ArrayList<IntArray>()
            for (s in seqs.toSortedSet()) {
                val last = out.lastOrNull()
                if (last != null && last[0] + last[1] == s) last[1]++ else out.add(intArrayOf(s, 1))
            }
            return out.map { it[0] to it[1] }
        }

        fun formatAmount(minor: Long, currency: String? = "INR"): String {
            val units = if (minor % 100 == 0L) "${minor / 100}" else "${minor / 100}.${(minor % 100).toString().padStart(2, '0')}"
            return if (currency == null || currency == "INR") "Rs$units" else "$currency $units"
        }

        /** Readable line for people who may not have the app yet. GSM-7-safe ASCII only. */
        fun humanLine(senderName: String, e: EntryRec): String {
            val amt = formatAmount(e.amount, e.currency)
            val what = if (e.desc.isNotEmpty()) " for ${e.desc}" else ""
            return when (e.kind) {
                Kind.THEY_OWE -> "$senderName: you owe $amt$what. Accept in Contri app"
                Kind.I_OWE -> "$senderName: I owe you $amt$what. Contri app"
                Kind.I_PAID -> "$senderName: I paid you $amt. Confirm in Contri app"
                else -> "$senderName: you paid me $amt. Contri app"
            }
        }
    }
}
