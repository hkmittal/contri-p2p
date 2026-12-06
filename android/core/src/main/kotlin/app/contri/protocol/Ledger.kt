package app.contri.protocol

/**
 * Pairwise ledger between me and one other person (port of src/ledger.ts).
 * Derived state is rebuilt by replaying accepted proposals in a canonical order,
 * so both phones compute identical balances and hashes.
 */
enum class Side { ME, THEM }

enum class Status { PENDING, ACCEPTED, REJECTED }

class StoredProposal(
    val side: Side,
    val seq: Int,
    val rec: Proposal,
    /** Absolute day of the message that carried it. */
    val day: Int,
    var status: Status = Status.PENDING,
    var reason: Int? = null,
)

data class LedgerEntry(
    val creator: Side,
    val seq: Int,
    var kind: Int,
    var amount: Long,
    val total: Long?,
    val currency: String,
    var day: Int,
    var desc: String,
    val group: Int?,
    var deleted: Boolean = false,
    var edited: Boolean = false,
)

class LedgerState(
    val entries: List<LedgerEntry>,
    /** Per currency, minor units. Positive: the other person owes me. */
    val balances: Map<String, Long>,
    val pending: Map<String, Long>,
)

class PairLedger(val myId: String, val peerId: String) {
    val mine = LinkedHashMap<Int, StoredProposal>()
    val theirs = LinkedHashMap<Int, StoredProposal>()

    init {
        require(myId != peerId) { "cannot pair with yourself" }
    }

    private val iAmA: Boolean get() = myId < peerId

    private fun canon(side: Side): Char = if ((side == Side.ME) == iAmA) 'A' else 'B'

    /** Creates my next proposal; the seq in [rec] is replaced by the assigned one. */
    fun propose(rec: Proposal, day: Int): StoredProposal {
        val seq = mine.size + 1
        val stored = StoredProposal(Side.ME, seq, rec.withSeq(seq), day)
        mine[seq] = stored
        return stored
    }

    /** Stores a received proposal. Returns false if it was a duplicate. */
    fun receive(rec: Proposal, day: Int): Boolean {
        if (theirs.containsKey(rec.seq)) return false
        theirs[rec.seq] = StoredProposal(Side.THEM, rec.seq, rec, day)
        return true
    }

    fun get(side: Side, seq: Int): StoredProposal? = (if (side == Side.ME) mine else theirs)[seq]

    fun setStatus(side: Side, seq: Int, status: Status, reason: Int? = null): Boolean {
        require(status != Status.PENDING)
        val p = get(side, seq) ?: return false
        if (p.status == status) return false
        p.status = status
        p.reason = if (status == Status.REJECTED) reason else null
        return true
    }

    fun sentCount(): Int = mine.size

    fun recvContig(): Int {
        var n = 0
        while (theirs.containsKey(n + 1)) n++
        return n
    }

    fun state(): LedgerState {
        val all = mine.values + theirs.values
        val byKey = LinkedHashMap<String, LedgerEntry>()
        fun key(creator: Side, seq: Int) = "${canon(creator)}$seq"

        for (p in all) {
            val r = p.rec as? EntryRec ?: continue
            if (p.status != Status.ACCEPTED) continue
            byKey[key(p.side, p.seq)] = LedgerEntry(
                creator = p.side, seq = p.seq, kind = r.kind, amount = r.amount, total = r.total,
                currency = r.currency ?: "INR", day = p.day - r.dayDelta, desc = r.desc, group = r.group,
            )
        }

        val changes = all
            .filter { it.status == Status.ACCEPTED && it.rec !is EntryRec }
            .sortedWith(compareBy<StoredProposal> { canon(it.side) }.thenBy { it.seq })
        for (p in changes) {
            val other = if (p.side == Side.ME) Side.THEM else Side.ME
            val (targetBySender, targetSeq) = when (val r = p.rec) {
                is EditRec -> r.targetBySender to r.targetSeq
                is DeleteRec -> r.targetBySender to r.targetSeq
                is EntryRec -> continue
            }
            val target = byKey[key(if (targetBySender) p.side else other, targetSeq)] ?: continue
            if (target.deleted) continue
            when (val r = p.rec) {
                is DeleteRec -> target.deleted = true
                is EditRec -> {
                    // an edit is expressed from its creator's point of view
                    r.kind?.let { target.kind = if (target.creator == p.side) it else Kind.flip(it) }
                    r.amount?.let { target.amount = it }
                    r.dayDelta?.let { target.day = p.day - it }
                    r.desc?.let { target.desc = it }
                    target.edited = true
                }
                is EntryRec -> Unit
            }
        }

        val entries = byKey.values.toList()
        val balances = LinkedHashMap<String, Long>()
        for (e in entries) {
            if (e.deleted) continue
            balances[e.currency] = (balances[e.currency] ?: 0L) + signedForMe(e.creator, e.kind, e.amount)
        }
        val pending = LinkedHashMap<String, Long>()
        for (p in all) {
            val r = p.rec as? EntryRec ?: continue
            if (p.status != Status.PENDING) continue
            val cur = r.currency ?: "INR"
            pending[cur] = (pending[cur] ?: 0L) + signedForMe(p.side, r.kind, r.amount)
        }
        return LedgerState(entries, balances, pending)
    }

    /** 16-bit hash of all decisions and balances; identical on both phones when in sync. */
    fun hash(): Int {
        val decided = (mine.values + theirs.values)
            .filter { it.status != Status.PENDING }
            .map { "${canon(it.side)}${it.seq}${if (it.status == Status.ACCEPTED) '+' else '-'}" }
            .sorted()
        val balances = state().balances.entries
            .filter { it.value != 0L }
            .map { "${it.key}:${if (iAmA) it.value else -it.value}" } // A's point of view
            .sorted()
        return Crypto.hash16("${decided.joinToString(",")}|${balances.joinToString(",")}")
    }

    private companion object {
        /** Positive = the other person owes me. */
        fun signedForMe(creator: Side, kind: Int, amount: Long): Long {
            val creatorFavoured = kind == Kind.THEY_OWE || kind == Kind.I_PAID
            val favoursMe = creatorFavoured == (creator == Side.ME)
            return if (favoursMe) amount else -amount
        }
    }
}
