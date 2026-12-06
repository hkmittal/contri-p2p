package app.contri

import kotlin.math.abs
import kotlin.math.min

/**
 * Groups: you accept once (when you join); expenses inside a group count right away.
 * UI model only for now. The wire protocol has GROUP records; membership/auto-accept
 * still has to be added to the engine (see PLAN.md).
 */
data class Member(val id: String, val name: String)

data class GroupExpense(
    val desc: String,
    val amount: Long,
    val paidBy: String, // member id; "me" for you
    val splitAmong: List<String>, // member ids incl. "me"
    val day: Int,
    val unsyncedWith: List<String> = emptyList(), // members whose phone hasn't confirmed it yet
    val disputedBy: String? = null, // a member disputes it: not counted for anyone until sorted out
)

data class Group(
    val id: String,
    val name: String,
    val members: List<Member>, // excluding you
    val expenses: List<GroupExpense>,
    val invitedBy: String? = null, // set while it's an invite you haven't answered
    val settlements: List<Settlement> = emptyList(), // "Kabir paid Riya back ₹X"; kept forever for stats
) {
    fun nameOf(id: String) = if (id == ME) "You" else members.firstOrNull { it.id == id }?.name ?: id
    val size get() = members.size + 1

    /** Net per member incl. "me": + means the group owes them. */
    fun nets(): Map<String, Long> {
        val n = LinkedHashMap<String, Long>()
        (listOf(ME) + members.map { it.id }).forEach { n[it] = 0 }
        for (e in expenses) {
            if (e.disputedBy != null) continue
            n[e.paidBy] = (n[e.paidBy] ?: 0) + e.amount
            val shares = Groups.split(e.amount, e.splitAmong.size)
            e.splitAmong.forEachIndexed { i, who -> n[who] = (n[who] ?: 0) - shares[i] }
        }
        for (t in settlements) {
            n[t.from] = (n[t.from] ?: 0) + t.amount
            n[t.to] = (n[t.to] ?: 0) - t.amount
        }
        return n
    }

    val myBalance get() = nets()[ME] ?: 0L
    val unsynced get() = expenses.count { it.unsyncedWith.isNotEmpty() }

    companion object { const val ME = "me" }
}

/** A payment that settles the group: [from] pays [to]. */
data class Transfer(val from: String, val to: String, val amount: Long)

/** A recorded pay-back inside a group. */
data class Settlement(val from: String, val to: String, val amount: Long, val day: Int)

/** A stats window in protocol day numbers: [start, end). */
data class Period(val key: String, val label: String, val start: Int, val end: Int)

data class GroupStats(
    val spent: Long,
    val expenses: Int,
    val paidBack: Long, // settlements recorded in the period
    val stillOwed: Long, // owed right now, whatever the period
    val topPayer: Pair<String, Long>?, // who put in the most money
    val topSpender: Pair<String, Long>?, // whose shares add up to the most (null when everyone's about equal)
    val evenSpend: Long?, // set when everyone spent about the same: the per-person amount
    val busiestPair: Triple<String, String, Long>?, // most money between two people
    val myShare: Long,
    val myPaid: Long,
    val months: List<Pair<String, Long>>, // spend per month inside the period (year view)
)

object Groups {
    /** Equal split in paise; the leftover paise go to the first people (deterministic). */
    fun split(total: Long, ways: Int): List<Long> {
        if (ways <= 0) return emptyList()
        val base = total / ways
        val extra = (total % ways).toInt()
        return List(ways) { i -> base + if (i < extra) 1 else 0 }
    }

    /** Fewest payments to settle: greedy largest debtor pays largest creditor (stable by id). */
    fun simplify(g: Group): List<Transfer> {
        val debt = g.nets().filterValues { it < 0 }.map { it.key to -it.value }.sortedWith(compareBy({ -it.second }, { it.first })).toMutableList()
        val cred = g.nets().filterValues { it > 0 }.map { it.key to it.value }.sortedWith(compareBy({ -it.second }, { it.first })).toMutableList()
        val out = ArrayList<Transfer>()
        while (debt.isNotEmpty() && cred.isNotEmpty()) {
            val (d, da) = debt[0]; val (c, ca) = cred[0]
            val pay = min(da, ca)
            out.add(Transfer(d, c, pay))
            if (da == pay) debt.removeAt(0) else debt[0] = d to da - pay
            if (ca == pay) cred.removeAt(0) else cred[0] = c to ca - pay
        }
        return out
    }

    // ---------- statistics (kept after a group is settled) ----------

    private val EPOCH: java.time.LocalDate = java.time.LocalDate.of(2026, 1, 1) // protocol day 0
    fun dateOf(day: Int): java.time.LocalDate = EPOCH.plusDays(day.toLong())
    fun dayOf(d: java.time.LocalDate) = java.time.temporal.ChronoUnit.DAYS.between(EPOCH, d).toInt()

    /** This month, this year (April–March financial year or calendar year), all time. */
    fun periods(today: Int, financialYear: Boolean): List<Period> {
        val d = dateOf(today)
        val m0 = d.withDayOfMonth(1)
        val month = Period("month", d.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US) + " " + d.year, dayOf(m0), dayOf(m0.plusMonths(1)))
        val year = if (financialYear) {
            val startYear = if (d.monthValue >= 4) d.year else d.year - 1
            val s = java.time.LocalDate.of(startYear, 4, 1)
            Period("year", "FY ${startYear}–${(startYear + 1) % 100}", dayOf(s), dayOf(s.plusYears(1)))
        } else {
            val s = java.time.LocalDate.of(d.year, 1, 1)
            Period("year", "${d.year}", dayOf(s), dayOf(s.plusYears(1)))
        }
        return listOf(month, year, Period("all", "All time", Int.MIN_VALUE, Int.MAX_VALUE))
    }

    fun stats(g: Group, p: Period, today: Int): GroupStats {
        val ex = g.expenses.filter { it.day >= p.start && it.day < p.end && it.disputedBy == null }
        val paid = HashMap<String, Long>()
        val spent = HashMap<String, Long>()
        val pair = HashMap<Pair<String, String>, Long>()
        var myShare = 0L
        for (e in ex) {
            paid[e.paidBy] = (paid[e.paidBy] ?: 0) + e.amount
            val shares = split(e.amount, e.splitAmong.size)
            e.splitAmong.forEachIndexed { i, who ->
                spent[who] = (spent[who] ?: 0) + shares[i]
                if (who == Group.ME) myShare += shares[i]
                if (who != e.paidBy) {
                    val k = if (who < e.paidBy) who to e.paidBy else e.paidBy to who
                    pair[k] = (pair[k] ?: 0) + shares[i]
                }
            }
        }
        // month bars: only for the year view, up to the current month
        val months = if (p.key != "year") emptyList() else {
            val out = ArrayList<Pair<String, Long>>()
            var m = dateOf(p.start)
            val last = dateOf(minOf(p.end - 1, today)).withDayOfMonth(1)
            while (!m.isAfter(last)) {
                val s = dayOf(m); val e = dayOf(m.plusMonths(1))
                out.add(m.month.getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.US) to ex.filter { it.day in s until e }.sumOf { it.amount })
                m = m.plusMonths(1)
            }
            out
        }
        return GroupStats(
            spent = ex.sumOf { it.amount },
            expenses = ex.size,
            paidBack = g.settlements.filter { it.day >= p.start && it.day < p.end }.sumOf { it.amount },
            stillOwed = g.nets().values.filter { it > 0 }.sum(),
            topPayer = paid.maxByOrNull { it.value }?.toPair(),
            // equal splits make everyone's share nearly the same; then there's no "top" spender
            topSpender = spent.entries.sortedByDescending { it.value }.let { top ->
                if (top.size > 1 && top[0].value - top[1].value < 100 * 100) null else top.firstOrNull()?.toPair()
            },
            evenSpend = spent.values.let { v -> if (v.size > 1 && (v.max() - v.min()) < 100 * 100) v.average().toLong() else null },
            busiestPair = pair.maxByOrNull { it.value }?.let { Triple(it.key.first, it.key.second, it.value) },
            myShare = myShare,
            myPaid = paid[Group.ME] ?: 0,
            months = months,
        )
    }

    // ---------- card text (plain counts and names; no generated text) ----------

    /** "18 expenses · 2 unsynced · 5 people" */
    fun stats(g: Group): String {
        val n = g.expenses.size
        val sync = if (g.unsynced == 0) "all synced" else "${g.unsynced} unsynced"
        return "$n expense${if (n == 1) "" else "s"} · $sync · ${g.size} people"
    }

    /** "Riya, Kabir, Anaya, +2" */
    fun names(g: Group, max: Int = 4): String {
        val n = g.members.map { it.name }
        return if (n.size <= max) n.joinToString(", ") else n.take(max).joinToString(", ") + ", +${n.size - max}"
    }

    // ---------- group pictures: 40 built-in emoji tiles (offline, no image files) ----------

    val PICTURES = listOf(
        "🏖️", "🏔️", "🏠", "✈️", "🚗", "🍕", "🍻", "☕", "🎉", "🎂",
        "🏕️", "🚆", "🛵", "🏨", "🍜", "🥘", "🛒", "💡", "🎬", "🎮",
        "⚽", "🏏", "🎵", "📚", "💼", "🏢", "🎓", "💍", "👶", "🐶",
        "🌴", "🌊", "❄️", "🌄", "🗺️", "🧳", "🎁", "🍰", "🍔", "🥂",
    )
    // sample groups start with fitting pictures; real groups get one from their id
    private val picks = hashMapOf("goa" to 0, "manali" to 1, "flat" to 2, "office" to 38)

    /** Default picture comes from the group id, so every phone shows the same one. */
    fun pictureOf(g: Group): Int = picks[g.id] ?: (abs(g.id.hashCode()) % PICTURES.size)
    fun setPicture(g: Group, index: Int) { picks[g.id] = index }

    fun initials(name: String): String {
        val words = name.split(' ').filter { it.isNotBlank() }
        return when {
            words.size >= 2 -> "${words[0].first()}${words[1].first()}".uppercase()
            else -> name.take(2).uppercase()
        }
    }

    // ---------- demo data ----------

    private val riya = Member("+910000000002", "Riya")
    private val kabir = Member("+910000000003", "Kabir")
    private val anaya = Member("+910000000001", "Anaya")
    private val mohit = Member("+910000000005", "Mohit")
    private val me = Group.ME

    /** Invite state for the sample data, kept in memory. */
    var demoInvite: String? = "manali"

    fun demoGroups(): List<Group> {
        val goa = Group(
            "goa", "Goa trip", listOf(riya, kabir, anaya, mohit),
            listOf(
                GroupExpense("hotel booking", 1800000, riya.id, listOf(me, riya.id, kabir.id, anaya.id, mohit.id), 330),
                GroupExpense("flight tickets", 2400000, me, listOf(me, riya.id, kabir.id, anaya.id, mohit.id), 328),
                GroupExpense("cab to airport", 150000, kabir.id, listOf(me, riya.id, kabir.id, anaya.id, mohit.id), 331),
                GroupExpense("dinner at thalassa", 840000, anaya.id, listOf(me, riya.id, kabir.id, anaya.id, mohit.id), 332),
                GroupExpense("scooter rent", 300000, me, listOf(me, kabir.id), 333, unsyncedWith = listOf(kabir.id)),
                GroupExpense("cab to baga", 60000, mohit.id, listOf(me, riya.id, mohit.id), 334, unsyncedWith = listOf(riya.id)),
                GroupExpense("parasailing", 450000, riya.id, listOf(me, riya.id, kabir.id), 335, disputedBy = kabir.id),
            ),
        )
        val flatHistory = ArrayList<GroupExpense>()
        val flatSettled = ArrayList<Settlement>()
        val all3 = listOf(me, riya.id, kabir.id)
        for (m in 1..11) { // Jan..Nov 2026, each month settled at month end
            val d0 = dayOf(java.time.LocalDate.of(2026, m, 1))
            val month = listOf(
                GroupExpense("rent", 4500000, riya.id, all3, d0 + 2),
                GroupExpense("groceries", 240000L + m * 9000L, me, all3, d0 + 10),
                GroupExpense("electricity bill", 160000L + (m % 5) * 30000L, kabir.id, all3, d0 + 15),
            ) + if (m % 3 == 0) listOf(GroupExpense("house party", 600000, kabir.id, all3, d0 + 20)) else emptyList()
            flatHistory += month
            simplify(Group("tmp", "", listOf(riya, kabir), month)).forEach { flatSettled += Settlement(it.from, it.to, it.amount, d0 + 27) }
        }
        val flat = Group(
            "flat", "Flat 402", listOf(riya, kabir), settlements = flatSettled,
            expenses = flatHistory + listOf(
                GroupExpense("rent december", 4500000, riya.id, listOf(me, riya.id, kabir.id), 335),
                GroupExpense("groceries blinkit", 285000, me, listOf(me, riya.id, kabir.id), 337),
                GroupExpense("electricity bill", 210000, kabir.id, listOf(me, riya.id, kabir.id), 338),
                GroupExpense("wifi", 90000, me, listOf(me, riya.id, kabir.id), 339),
            ),
        )
        val manali = Group(
            "manali", "Manali", listOf(kabir, riya, anaya), emptyList(), invitedBy = kabir.name,
        )
        val office = Group(
            "office", "Office lunch",
            listOf(Member("n", "Neha"), Member("a", "Arjun"), Member("s", "Sam"), Member("p", "Priya"), Member("v", "Vikram")),
            listOf(GroupExpense("lunch at truffles", 360000, "n", listOf(me, "n", "a", "s", "p", "v"), 320), GroupExpense("lunch", 360000, me, listOf(me, "n", "a", "s", "p", "v"), 321)),
        ).let { o -> o.copy(settlements = simplify(o).map { Settlement(it.from, it.to, it.amount, 325) }) }
        return listOfNotNull(
            if (demoInvite == "manali") manali else if (demoInvite == "joined") manali.copy(invitedBy = null) else null,
            goa, flat, office,
        )
    }

    fun rupeesSigned(v: Long) = (if (v > 0) "+" else if (v < 0) "−" else "") + Model.rupees(abs(v))
}
