package app.contri.protocol

/**
 * Wire records of protocol v1 (port of src/types.ts). Seqs are per-pair,
 * per-creator counters starting at 1. Proposals (entry, edit, delete) need the
 * other person's accept/reject before they count.
 */
object Kind {
    /** The other person owes me. */
    const val THEY_OWE = 0
    /** I owe the other person. */
    const val I_OWE = 1
    /** I paid the other person back. */
    const val I_PAID = 2
    /** The other person paid me back. */
    const val THEY_PAID = 3

    fun flip(kind: Int): Int = when (kind) {
        THEY_OWE -> I_OWE
        I_OWE -> THEY_OWE
        I_PAID -> THEY_PAID
        THEY_PAID -> I_PAID
        else -> throw ProtocolException("bad kind $kind")
    }
}

object RejectReason {
    const val OTHER = 0
    const val WRONG_AMOUNT = 1
    const val NOT_MINE = 2
    const val DUPLICATE = 3
    const val ALREADY_SETTLED = 4
}

object RecordType {
    const val PAIR = 0
    const val ENTRY = 1
    const val EDIT = 2
    const val DELETE = 3
    const val ACK = 4
    const val REJECT = 5
    const val SYNC = 6
    const val RESEND = 7
    const val GROUP = 8
    // 9..11 reserved (message rejected); 12..15 length-prefixed extensions (skipped)
}

sealed interface WireRecord

sealed interface Proposal : WireRecord {
    val seq: Int
}

class PairRec(val pub: ByteArray, val name: String) : WireRecord {
    override fun equals(other: Any?) = other is PairRec && pub.contentEquals(other.pub) && name == other.name
    override fun hashCode() = pub.contentHashCode() * 31 + name.hashCode()
    override fun toString() = "PairRec(pub=${pub.toHex()}, name=$name)"
}

data class EntryRec(
    override val seq: Int,
    val kind: Int,
    /** Days before the message's day. */
    val dayDelta: Int,
    /** Minor units (paise). */
    val amount: Long,
    val total: Long? = null,
    /** ISO code; null = INR. */
    val currency: String? = null,
    val group: Int? = null,
    val desc: String,
) : Proposal

data class EditRec(
    override val seq: Int,
    /** true: the target entry was created by the sender of this edit. */
    val targetBySender: Boolean,
    val targetSeq: Int,
    val kind: Int? = null,
    val dayDelta: Int? = null,
    val amount: Long? = null,
    val desc: String? = null,
) : Proposal

data class DeleteRec(override val seq: Int, val targetBySender: Boolean, val targetSeq: Int) : Proposal

/** Accepts the receiver's proposals from..from+count-1. */
data class AckRec(val from: Int, val count: Int) : WireRecord

data class RejectRec(val seq: Int, val reason: Int) : WireRecord

data class SyncRec(val sentCount: Int, val recvContig: Int, val hash: Int, val wantDecisions: Boolean) : WireRecord

data class ResendRec(val from: Int, val count: Int) : WireRecord

data class GroupRec(val id: Int, val name: String) : WireRecord

data class ExtRec(val type: Int, val bits: List<Int>) : WireRecord

/** Copy of a proposal with a different seq (used when the ledger assigns seqs). */
fun Proposal.withSeq(seq: Int): Proposal = when (this) {
    is EntryRec -> copy(seq = seq)
    is EditRec -> copy(seq = seq)
    is DeleteRec -> copy(seq = seq)
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

fun String.hexToBytes(): ByteArray = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
