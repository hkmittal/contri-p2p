package app.contri

import app.contri.protocol.ContriNode
import app.contri.protocol.EntryRec
import app.contri.protocol.Kind
import app.contri.protocol.Side
import app.contri.protocol.Status
import kotlin.math.abs

/**
 * One entry with a person. Amount is from my point of view: + they owe me, − I owe.
 * Status meaning (decided 2026-12-06, no approvals): ACCEPTED = counted; PENDING on my own
 * entry = counted here but not confirmed by their phone yet; REJECTED = disputed, not counted.
 */
data class Item(
    val peerId: String,
    val peerName: String,
    val seq: Int,
    val mine: Boolean,
    val signedAmount: Long,
    val what: String,
    val status: Status,
    val day: Int,
    val kind: Int = -1, // Kind from my point of view; -1 = unknown (sample data)
    val group: Int? = null,
    val total: Long? = null,
)

data class PersonRow(
    val id: String,
    val name: String,
    val balance: Long,
    val disputed: Int, // entries either side disputes
    val unsynced: Int, // my entries their phone hasn't confirmed yet
    val paired: Boolean,
    val outOfSync: Boolean = false,
    val note: String? = null,
)

data class Dashboard(
    val owedToMe: Long,
    val iOwe: Long,
    val unsyncedNet: Long, // part of the balance their phones haven't confirmed yet
    val disputes: List<Item>,
    val unsynced: List<Item>,
    val people: List<PersonRow>,
    val groups: List<Group>,
    val smsToday: Int,
    val smsLimit: Int,
    val demo: Boolean,
) {
    val net get() = owedToMe - iOwe
}

object Model {
    fun dashboard(): Dashboard = if (Store.demo) demo() else real()

    fun group(id: String): Group? = dashboard().groups.firstOrNull { it.id == id }

    fun person(id: String): Pair<PersonRow?, List<Item>> {
        if (Store.demo) return demoPeople.firstOrNull { it.id == id } to demoItems.filter { it.peerId == id }
        return real().people.firstOrNull { it.id == id } to items(id)
    }

    /** All proposals with this person, newest first. */
    fun items(peer: String): List<Item> {
        val ps = Store.node?.peers?.get(peer) ?: return emptyList()
        val name = Store.label(peer)
        return (ps.ledger.mine.values + ps.ledger.theirs.values).map { p ->
            val r = p.rec
            val mine = p.side == Side.ME
            if (r is EntryRec) {
                val kindForMe = if (mine) r.kind else Kind.flip(r.kind)
                Item(peer, name, p.seq, mine, signed(kindForMe, r.amount), r.desc, p.status, p.day, kindForMe, r.group, r.total)
            } else {
                Item(peer, name, p.seq, mine, 0, "Change to an earlier entry", p.status, p.day)
            }
        }.sortedWith(compareByDescending<Item> { it.day }.thenByDescending { it.seq })
    }

    private fun signed(kindForMe: Int, amount: Long) =
        if (kindForMe == Kind.THEY_OWE || kindForMe == Kind.I_PAID) amount else -amount

    private fun real(): Dashboard {
        val node = Store.node
        val people = Store.peerIds().map { id ->
            val ps = node?.peers?.get(id)
            val st = ps?.ledger?.state()
            val its = items(id)
            // my own new entries count straight away, even before their phone confirms
            val mineUnsynced = its.filter { it.mine && it.status == Status.PENDING && it.kind >= 0 }
            PersonRow(
                id = id,
                name = Store.label(id),
                balance = (st?.balances?.get("INR") ?: 0L) + mineUnsynced.sumOf { it.signedAmount },
                disputed = its.count { it.status == Status.REJECTED },
                unsynced = mineUnsynced.size,
                paired = ps?.keys != null,
            )
        }
        val all = people.flatMap { items(it.id) }
        val unsynced = all.filter { it.mine && it.status == Status.PENDING && it.kind >= 0 }
        return Dashboard(
            owedToMe = people.sumOf { maxOf(it.balance, 0) },
            iOwe = people.sumOf { maxOf(-it.balance, 0) },
            unsyncedNet = unsynced.sumOf { it.signedAmount },
            disputes = all.filter { it.status == Status.REJECTED },
            unsynced = unsynced,
            people = people.sortedByDescending { abs(it.balance) + if (it.disputed > 0) 1_000_000_00 else 0 },
            groups = realGroups(),
            smsToday = Store.smsSentToday(),
            smsLimit = Store.DAILY_SMS_LIMIT,
            demo = false,
        )
    }

    /**
     * Real groups, built from the pairwise ledgers: every entry tagged with the group id.
     * Each pair only knows what's between them, so an expense shows as "who owes whom";
     * in a two-person group an equal split shows as the full bill.
     */
    private fun realGroups(): List<Group> = Store.groups().map { gi ->
        val members = gi.members.filter { it != Store.myNumber }.map { Member(it, Store.label(it)) }
        val expenses = ArrayList<GroupExpense>()
        val settlements = ArrayList<Settlement>()
        for (m in members) for (it in items(m.id).filter { it.group == gi.id && it.kind >= 0 }) {
            val s = kotlin.math.abs(it.signedAmount)
            val disputedBy = if (it.status == Status.REJECTED) (if (it.mine) m.id else Group.ME) else null
            val unsynced = if (it.mine && it.status == Status.PENDING) listOf(m.id) else emptyList()
            when (it.kind) {
                Kind.THEY_OWE, Kind.I_OWE -> {
                    val payer = if (it.kind == Kind.THEY_OWE) Group.ME else m.id
                    val ower = if (it.kind == Kind.THEY_OWE) m.id else Group.ME
                    expenses += if (members.size == 1 && it.total == 2 * s)
                        GroupExpense(it.what, it.total, payer, listOf(Group.ME, m.id), it.day, unsynced, disputedBy)
                    else GroupExpense(it.what, s, payer, listOf(ower), it.day, unsynced, disputedBy)
                }
                Kind.I_PAID -> if (disputedBy == null) settlements += Settlement(Group.ME, m.id, s, it.day)
                Kind.THEY_PAID -> if (disputedBy == null) settlements += Settlement(m.id, Group.ME, s, it.day)
            }
        }
        Group(
            gi.id.toString(), displayName(gi.name), members, expenses,
            invitedBy = if (gi.joined) null else Store.label(gi.invitedBy ?: ""), settlements = settlements,
        )
    }

    /** SMS text is sent in lowercase to save space; show "bada bubu" as "Bada Bubu". */
    fun displayName(n: String) = if (n != n.lowercase()) n else n.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    // ---------- demo data (UI preview only; never touches the ledger or sends SMS) ----------

    private val demoPeople = listOf(
        PersonRow("+910000000001", "Anaya", 145000, 0, 1, true, note = "Synced 2 min ago"),
        PersonRow("+910000000002", "Riya", -81000, 1, 0, true, note = "Synced yesterday"),
        PersonRow("+910000000003", "Kabir", 60000, 0, 1, true, outOfSync = true),
        PersonRow("+910000000004", "Mom", 0, 0, 0, true, note = "Settled up · 3 Dec"),
    )
    private val demoItems = listOf(
        Item("+910000000002", "Riya", 7, false, -6000, "ice cream", Status.ACCEPTED, 339, Kind.I_OWE),
        Item("+910000000001", "Anaya", 4, true, 25000, "dinner", Status.PENDING, 339, Kind.THEY_OWE),
        Item("+910000000003", "Kabir", 5, true, 18000, "movie tickets", Status.PENDING, 338, Kind.THEY_OWE),
        Item("+910000000001", "Anaya", 3, true, 120000, "flight tickets", Status.ACCEPTED, 330),
        Item("+910000000001", "Anaya", 2, false, -2500, "chai", Status.ACCEPTED, 329),
        Item("+910000000002", "Riya", 5, false, -39000, "groceries", Status.REJECTED, 325, Kind.I_OWE),
        Item("+910000000003", "Kabir", 4, true, 50000, "concert tickets", Status.REJECTED, 336, Kind.THEY_OWE),
    )

    private fun demo(): Dashboard {
        val groups = Groups.demoGroups().filter { it.invitedBy == null }
        return demoBase(groups)
    }

    private fun demoBase(joined: List<Group>) = Dashboard(
        // overall = one-to-one balances plus your balance in each group you've joined
        owedToMe = 205000 + joined.sumOf { maxOf(it.myBalance, 0) },
        iOwe = 81000 + joined.sumOf { maxOf(-it.myBalance, 0) },
        unsyncedNet = 43000,
        disputes = demoItems.filter { it.status == Status.REJECTED },
        unsynced = demoItems.filter { it.mine && it.status == Status.PENDING },
        people = demoPeople,
        groups = Groups.demoGroups(),
        smsToday = 8,
        smsLimit = Store.DAILY_SMS_LIMIT,
        demo = true,
    )

    /** "Riya owes you ₹60", "Riya paid you ₹8,040", ... from my point of view, whoever added it. */
    fun theirLine(it: Item): String {
        val amt = rupees(it.signedAmount)
        return when (it.kind) {
            Kind.THEY_OWE -> "${it.peerName} owes you $amt"
            Kind.I_OWE -> "You owe ${it.peerName} $amt"
            Kind.THEY_PAID -> "${it.peerName} paid you $amt"
            Kind.I_PAID -> "You paid ${it.peerName} $amt"
            else -> if (it.signedAmount < 0) "You owe ${it.peerName} $amt" else "${it.peerName} owes you $amt"
        }
    }

    /** Status line for an entry under the no-approval rules. */
    fun statusText(it: Item): String = when {
        it.status == Status.REJECTED && it.mine -> "${it.peerName} disputes this · not counted"
        it.status == Status.REJECTED -> "You disputed this · not counted"
        it.status == Status.PENDING && it.mine -> "Counted · not on ${it.peerName}'s phone yet"
        else -> "Counted"
    }

    fun rupees(minor: Long): String {
        val a = abs(minor)
        val whole = a / 100
        val s = whole.toString().reversed().chunked(3).joinToString(",").reversed()
            .let { if (whole >= 100000) indianGrouping(whole) else it }
        val paise = a % 100
        return "₹" + s + if (paise != 0L) ".${paise.toString().padStart(2, '0')}" else ""
    }

    /** 12,34,567 style. */
    private fun indianGrouping(n: Long): String {
        val str = n.toString()
        val last3 = str.takeLast(3)
        val rest = str.dropLast(3).reversed().chunked(2).joinToString(",").reversed()
        return "$rest,$last3"
    }

    fun initials(name: String) = name.split(' ', '+').filter { it.isNotBlank() }.take(2)
        .joinToString("") { it.first().uppercase() }.ifEmpty { "?" }

    fun dayLabel(day: Int): String {
        val today = app.contri.protocol.Codec.dayNumber(System.currentTimeMillis())
        return when (today - day) {
            0 -> "today"
            1 -> "yesterday"
            in 2..6 -> "${today - day} days ago"
            else -> java.text.SimpleDateFormat("d MMM", java.util.Locale.US)
                .format(java.util.Date(1_767_225_600_000L + day * 86_400_000L))
        }
    }

    @Suppress("unused")
    fun formatProtocol(minor: Long) = ContriNode.formatAmount(minor)
}
