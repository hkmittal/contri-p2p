package app.contri

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.contri.protocol.Codec
import app.contri.protocol.ContriNode
import app.contri.protocol.Crypto
import app.contri.protocol.EntryRec
import app.contri.protocol.Kind
import app.contri.protocol.Status
import app.contri.protocol.hexToBytes
import app.contri.protocol.toHex
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * App state. The protocol engine lives in memory; it is rebuilt on start by
 * replaying an append-only operation log (ops.jsonl). Every op stores the day
 * it ran on, so replay is deterministic. Good enough for the field test; Room
 * tables come later (PLAN.md phase 2).
 */
@SuppressLint("StaticFieldLeak")
object Store {
    const val CHANNEL = "proposals"

    /** Hard cap on SMS this app sends per phone per day (field-test rule: 50). */
    const val DAILY_SMS_LIMIT = 50

    fun smsSentToday(): Int = prefs.getInt("sent_" + Codec.dayNumber(System.currentTimeMillis()), 0)
    fun smsLeftToday(): Int = (DAILY_SMS_LIMIT - smsSentToday()).coerceAtLeast(0)

    /** Counts SMS sent outside this app's counter today (e.g. before the counter existed). */
    @Synchronized
    fun addExternalSent(count: Int) {
        val key = "sent_" + Codec.dayNumber(System.currentTimeMillis())
        prefs.edit().putInt(key, prefs.getInt(key, 0) + count).apply()
        log("Counted $count SMS sent outside the app today")
        changed()
    }

    private lateinit var ctx: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var opsFile: File
    private lateinit var activityFile: File

    /** Bumped after every change; the UI recomposes on it. */
    val version = MutableStateFlow(0)

    var node: ContriNode? = null
        private set
    private var replayDay: Int? = null
    val activity = ArrayList<String>()

    fun init(context: Context) {
        ctx = context.applicationContext
        prefs = ctx.getSharedPreferences("contri", Context.MODE_PRIVATE)
        opsFile = File(ctx.filesDir, "ops.jsonl")
        activityFile = File(ctx.filesDir, "activity.txt")
        if (activityFile.exists()) activity.addAll(activityFile.readLines().takeLast(200))
        if (hasProfile()) startNode()
    }

    // ---------- profile and contacts ----------

    fun hasProfile() = prefs.contains("seed")

    /** UI preview with sample data. Never touches the ledger or sends SMS. */
    val demo get() = prefs.getBoolean("demo", false)

    /** Year for stats: April–March financial year (default, Indian FY) or January–December. */
    val financialYear get() = prefs.getBoolean("financialYear", true)
    fun setFinancialYear(on: Boolean) {
        prefs.edit().putBoolean("financialYear", on).apply()
        changed()
    }

    /** Group card style on the dashboard: "stats" (expenses · unsynced · people) or "names". */
    val cardStyle get() = prefs.getString("cardStyle", "stats") ?: "stats"
    fun setCardStyle(style: String) {
        prefs.edit().putString("cardStyle", style).apply()
        changed()
    }
    fun setDemo(on: Boolean) {
        prefs.edit().putBoolean("demo", on).apply()
        changed()
    }
    val myName get() = prefs.getString("name", "") ?: ""
    val myNumber get() = prefs.getString("number", "") ?: ""

    @Synchronized
    fun setupProfile(name: String, number: String) {
        if (hasProfile()) return // ignore double taps: a new seed would break existing pairings
        val seed = ByteArray(32).also(SecureRandom()::nextBytes)
        prefs.edit()
            .putString("name", name.trim())
            .putString("number", normalizeNumber(number))
            .putString("seed", seed.toHex())
            .putLong("setupAt", System.currentTimeMillis())
            .apply()
        startNode()
        log("Profile created for ${myNumber}")
        changed()
    }

    fun contacts(): Map<String, String> {
        val o = JSONObject(prefs.getString("contacts", "{}")!!)
        return o.keys().asSequence().associateWith { o.getString(it) }
    }

    @Synchronized
    fun addContact(number: String, label: String) {
        val o = JSONObject(prefs.getString("contacts", "{}")!!)
        o.put(normalizeNumber(number), label.trim())
        prefs.edit().putString("contacts", o.toString()).apply()
        changed()
    }

    /** Everyone to show: saved contacts plus anyone who has messaged us. */
    fun peerIds(): List<String> {
        val ids = LinkedHashSet<String>(contacts().keys)
        node?.peers?.keys?.let(ids::addAll)
        ids.remove(myNumber)
        return ids.toList()
    }

    fun label(id: String): String = contacts()[id]?.takeIf { it.isNotBlank() }
        ?: node?.peers?.get(id)?.peerName?.takeIf { it.isNotBlank() }?.let(Model::displayName) // SMS names travel in lowercase
        ?: id

    // ---------- groups ----------
    // Kept in prefs: {"<id>": {name, creator, members:[ids], joined, invitedBy}}. Ids are random
    // (1..4095) so groups made on different phones don't clash; GROUP records carry id + name.

    data class GroupInfo(val id: Int, val name: String, val creator: String, val members: List<String>, val joined: Boolean, val invitedBy: String?)

    fun groups(): List<GroupInfo> {
        val o = JSONObject(prefs.getString("groups", "{}")!!)
        return o.keys().asSequence().map { k ->
            val g = o.getJSONObject(k)
            val m = g.getJSONArray("members")
            GroupInfo(
                k.toInt(), g.getString("name"), g.getString("creator"),
                List(m.length()) { m.getString(it) }, g.getBoolean("joined"), g.optString("invitedBy").ifEmpty { null },
            )
        }.toList()
    }

    private fun saveGroup(g: GroupInfo) {
        val o = JSONObject(prefs.getString("groups", "{}")!!)
        o.put(g.id.toString(), JSONObject().put("name", g.name).put("creator", g.creator)
            .put("members", org.json.JSONArray(g.members)).put("joined", g.joined).put("invitedBy", g.invitedBy ?: ""))
        prefs.edit().putString("groups", o.toString()).apply()
    }

    /** Creates a group and sends each member an invite (one SMS each, batched with anything queued). */
    @Synchronized
    fun createGroup(name: String, members: List<String>): Int {
        val n = node ?: return 0
        val taken = groups().map { it.id }.toSet()
        var id: Int
        do { id = 1 + SecureRandom().nextInt(4095) } while (id in taken)
        saveGroup(GroupInfo(id, name.trim(), myNumber, members, joined = true, invitedBy = null))
        for (m in members) {
            n.announceGroup(m, id, name)
            record(JSONObject().put("op", "group").put("peer", m).put("id", id).put("name", name))
        }
        log("Created group “${name.trim()}” with ${members.joinToString { label(it) }}")
        sendQueued(forceSync = false)
        return id
    }

    @Synchronized
    fun joinGroup(id: Int, join: Boolean) {
        val g = groups().firstOrNull { it.id == id } ?: return
        if (join) saveGroup(g.copy(joined = true, invitedBy = null)) else {
            val o = JSONObject(prefs.getString("groups", "{}")!!); o.remove(id.toString())
            prefs.edit().putString("groups", o.toString()).apply()
        }
        log("${if (join) "Joined" else "Declined"} group “${g.name}”")
        changed()
    }

    /**
     * One expense inside a group. Each pair only records what's between them: if I paid,
     * every other person in the split owes me their share; if someone else paid, I owe them mine.
     */
    @Synchronized
    fun addGroupExpense(groupId: Int, payer: String, among: List<String>, total: Long, desc: String) {
        val shares = Groups.split(total, among.size)
        val mineIdx = among.indexOf(Group.ME)
        if (payer == Group.ME) {
            among.forEachIndexed { i, who -> if (who != Group.ME) addEntry(who, Kind.THEY_OWE, shares[i], desc, send = false, group = groupId, total = total) }
        } else if (mineIdx >= 0) {
            addEntry(payer, Kind.I_OWE, shares[mineIdx], desc, send = false, group = groupId, total = total)
        }
        sendQueued(forceSync = false)
    }

    // ---------- actions (each is logged, applied, then flushed to SMS) ----------

    @Synchronized
    fun addEntry(peer: String, kind: Int, amountMinor: Long, desc: String, send: Boolean = true, group: Int? = null, total: Long? = null) {
        val n = node ?: return
        val op = JSONObject().put("op", "add").put("peer", peer).put("kind", kind).put("amount", amountMinor).put("desc", desc)
        group?.let { op.put("group", it) }
        total?.let { op.put("total", it) }
        val seq = n.addEntry(peer, ContriNode.NewEntry(kind = kind, amount = amountMinor, desc = desc, group = group, total = total))
        record(op)
        log("Added #$seq for ${label(peer)}: ${describe(kind, amountMinor, null)} $desc")
        if (send) sendQueued(forceSync = false) else changed()
    }

    @Synchronized
    fun decide(peer: String, seq: Int, accept: Boolean, send: Boolean = true) {
        val n = node ?: return
        n.decide(peer, seq, accept, 0)
        record(JSONObject().put("op", "decide").put("peer", peer).put("seq", seq).put("accept", accept))
        log("${if (accept) "Accepted" else "Rejected"} ${label(peer)}'s #$seq")
        if (send) sendQueued(forceSync = false) else changed()
    }

    @Synchronized
    fun syncAll() = sendQueued(forceSync = true)

    /** Takes one of their entries out of both balances (sends a REJECT). */
    fun dispute(peer: String, seq: Int) = decide(peer, seq, accept = false)

    /** Counts a disputed entry again (sends an ACK). */
    fun undoDispute(peer: String, seq: Int) = decide(peer, seq, accept = true)

    /** Sends whatever is queued (used after several held actions, so they share SMS). */
    @Synchronized
    fun sendNow() = sendQueued(forceSync = false)

    /** Builds the SMS the engine wants to send and hands them to the SIM. */
    private fun sendQueued(forceSync: Boolean) {
        val n = node ?: return
        if (!granted(Manifest.permission.SEND_SMS)) {
            log("Not sent: SMS permission missing (kept in queue)")
            changed()
            return
        }
        val budget = (smsLeftToday() - staggered).coerceAtLeast(0)
        val out = n.flush(forceSync = forceSync, budget = budget)
        // The budget is part of the op so replay clears exactly the same queues.
        record(JSONObject().put("op", "flush").put("force", forceSync).put("budget", budget))
        sendSpaced(out)
        when {
            out.isEmpty() && budget == 0 -> log("Daily SMS limit ($DAILY_SMS_LIMIT) reached: kept in queue until tomorrow")
            out.isEmpty() -> log(if (forceSync) "Nothing to sync" else "Nothing to send (or over today's SMS limit)")
        }
        changed()
    }

    /**
     * Two SMS handed to the carrier in the same instant can lose the second one (seen 6 Dec:
     * 260 ms apart, only the first arrived). The first goes now, the rest follow [SEND_GAP_MS] apart.
     */
    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    @Volatile private var staggered = 0
    private fun sendSpaced(out: List<app.contri.protocol.ContriNode.Outgoing>) {
        out.forEachIndexed { i, m ->
            if (i == 0) { sendSms(m.to, m.text); return@forEachIndexed }
            staggered++
            mainHandler.postDelayed({
                synchronized(this) { staggered--; sendSms(m.to, m.text); changed() }
            }, SEND_GAP_MS * i)
        }
    }
    const val SEND_GAP_MS = 4000L

    // ---------- auto-reply: a SYNC from them shows what they are missing ----------
    private val lastSentTo = HashMap<String, Long>()
    private val autoReplies = HashMap<String, ArrayList<Long>>()
    private val retryScheduled = HashSet<String>()

    /**
     * Every SMS carries a SYNC. If it shows the other phone lacks something of mine (a lost SMS),
     * send it now instead of waiting for my next action. Skipped if I sent them something in
     * the last 30 s (their reply probably crossed it) and capped at 3 a hour per person so two
     * phones that disagree can never ping-pong.
     */
    private fun maybeAutoReply(peer: String) {
        val ps = node?.peers?.get(peer) ?: return
        val missing = ps.outProposals.isNotEmpty() || ps.outResend != null ||
            ps.resendAllDecisions || ps.wantDecisionsFromPeer
        if (!missing) return
        val now = System.currentTimeMillis()
        val sinceSent = now - (lastSentTo[peer] ?: 0L)
        if (sinceSent < 30_000) {
            // their reply may have crossed my last SMS: look again once it's had time to land
            if (retryScheduled.add(peer)) mainHandler.postDelayed({
                synchronized(this) { retryScheduled.remove(peer); maybeAutoReply(peer) }
            }, 30_500 - sinceSent)
            return
        }
        val recent = autoReplies.getOrPut(peer) { ArrayList() }.also { l -> l.removeAll { now - it > 3_600_000 } }
        if (recent.size >= 3) { log("Auto-reply to ${label(peer)} skipped: 3 in the last hour"); return }
        recent.add(now)
        log("${label(peer)}'s phone is missing something: sending it")
        sendQueued(forceSync = false)
    }

    /** Raw SMS for carrier tests; does not touch the ledger. */
    @Synchronized
    fun debugSend(to: String, text: String) {
        if (smsLeftToday() <= 0) {
            log("DEBUG send refused: daily SMS limit ($DAILY_SMS_LIMIT) reached")
            changed()
            return
        }
        log("DEBUG raw send")
        sendSms(normalizeNumber(to), text)
        changed()
    }

    /** Test hook (adb only): the next N SMS are logged but never handed to the SIM, like a carrier loss. */
    @Volatile var dropNext = 0

    private fun sendSms(to: String, text: String) {
        if (dropNext > 0) {
            dropNext--
            log("TEST: pretending this SMS was lost: → ${label(to)} (${text.length} chars)")
            return
        }
        if (quiet && dataOk(to)) DataSms.toBytes(text)?.let { sendData(to, it, "message"); return }
        val sm: SmsManager = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
        if (sm.divideMessage(text).size != 1) {
            log("BUG: message would need 2 SMS, not sent: $text")
            return
        }
        val reqCode = (System.nanoTime() and 0x7fffffff).toInt()
        val sent = PendingIntent.getBroadcast(
            ctx, reqCode,
            Intent(ctx, SmsSentReceiver::class.java).putExtra("to", to).putExtra("len", text.length),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        sm.sendTextMessage(to, null, text, sent, null)
        lastSentTo[to] = System.currentTimeMillis()
        val key = "sent_" + Codec.dayNumber(System.currentTimeMillis())
        prefs.edit().putInt(key, prefs.getInt(key, 0) + 1).apply()
        log("→ ${label(to)} (${text.length} chars): $text")
        maybeProbe(to)
    }

    // ---------- quiet delivery (data SMS, see DataSms) ----------
    // Only used for a person once a probe round trip has worked, so a carrier that blocks data SMS
    // never causes silent loss: those people keep getting normal SMS.

    val quiet get() = prefs.getBoolean("quiet", true)
    fun setQuiet(on: Boolean) {
        prefs.edit().putBoolean("quiet", on).apply()
        changed()
    }

    private fun dataOk(peer: String) = prefs.getStringSet("dataOk", emptySet())!!.contains(peer)

    private fun markDataOk(peer: String) {
        if (dataOk(peer)) return
        prefs.edit().putStringSet("dataOk", prefs.getStringSet("dataOk", emptySet())!! + peer).apply()
        log("Quiet delivery works with ${label(peer)}")
    }

    /** Raw data SMS (kind byte first) to our port on the other phone. Counts toward the daily cap. */
    private fun sendData(to: String, bytes: ByteArray, what: String) {
        if (dropNext > 0) {
            dropNext--
            log("TEST: pretending this data SMS was lost: → ${label(to)} ($what)")
            return
        }
        val sm: SmsManager = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
        val sent = PendingIntent.getBroadcast(
            ctx, (System.nanoTime() and 0x7fffffff).toInt(),
            Intent(ctx, SmsSentReceiver::class.java).putExtra("to", to).putExtra("len", bytes.size),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        sm.sendDataMessage(to, null, DataSms.PORT.toShort(), bytes, sent, null)
        lastSentTo[to] = System.currentTimeMillis()
        val key = "sent_" + Codec.dayNumber(System.currentTimeMillis())
        prefs.edit().putInt(key, prefs.getInt(key, 0) + 1).apply()
        log("→ ${label(to)} (quiet $what, ${bytes.size} bytes)")
    }

    /** After a normal SMS to someone who already uses the app: ask once a day whether quiet delivery works. */
    private fun maybeProbe(to: String) {
        if (!quiet || dataOk(to) || smsLeftToday() < 3) return
        if (node?.peers?.get(to)?.appConfirmed != true) return
        val key = "probeAt_$to"
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(key, 0L) < 86_400_000L) return
        prefs.edit().putLong(key, now).apply()
        staggered++
        mainHandler.postDelayed({
            synchronized(this) { staggered--; sendData(to, byteArrayOf(DataSms.PROBE), "probe"); changed() }
        }, SEND_GAP_MS)
    }

    /** adb test: send a probe to any number (including this phone's own) to check the data SMS path. */
    @Synchronized
    fun debugProbe(to: String) {
        sendData(normalizeNumber(to), byteArrayOf(DataSms.PROBE), "probe (test)")
        changed()
    }

    @Synchronized
    fun receiveData(fromRaw: String, data: ByteArray, timestamp: Long) {
        if (data.isEmpty() || node == null) return
        val from = normalizeNumber(fromRaw)
        when (data[0]) {
            DataSms.MESSAGE -> {
                val text = DataSms.toText(data) ?: return
                markDataOk(from) // they only send this way after a probe round trip worked
                receiveSms(from, text, smsKey(from, timestamp, text), auto = true)
            }
            DataSms.PROBE -> {
                if (from == myNumber) { log("Data SMS from this phone arrived: quiet delivery path works"); changed(); return }
                if (node?.peers?.get(from)?.appConfirmed != true) return // only answer people we already talk to
                log("${label(from)} asks if quiet delivery works: answering")
                sendData(from, byteArrayOf(DataSms.PROBE_ANSWER), "probe answer")
                changed()
            }
            DataSms.PROBE_ANSWER -> if (from != myNumber) { markDataOk(from); changed() }
        }
    }

    // ---------- incoming ----------

    /**
     * One received SMS (parts already joined). [key] identifies it so the inbox
     * rescan and the broadcast receiver never apply the same SMS twice.
     */
    @Synchronized
    fun receiveSms(fromRaw: String, body: String, key: String, auto: Boolean = false): Boolean {
        val n = node ?: return false
        if (!body.contains("#C")) return false
        val seen = prefs.getStringSet("seen", emptySet())!!
        if (key in seen) return false
        prefs.edit().putStringSet("seen", seen + key).apply()

        val from = normalizeNumber(fromRaw)
        val existed = n.peers.containsKey(from)
        val pendingBefore = n.peers[from]?.ledger?.theirs?.keys?.toSet() ?: emptySet()
        val disputedBefore = n.peers[from]?.ledger?.mine?.values?.filter { it.status == Status.REJECTED }?.map { it.seq }?.toSet().orEmpty()
        val ok = n.receive(from, body)
        if (!ok) {
            if (!existed) n.peers.remove(from) // don't keep (or later SYNC) strangers whose SMS failed to verify
            log("✗ ${label(from)}: ignored (not a valid Contri SMS for us)")
            changed()
            return false
        }
        record(JSONObject().put("op", "recv").put("from", from).put("text", body))
        (Codec.decode(body, Codec.dayNumber(System.currentTimeMillis())) as? Codec.DecodeResult.Ok)?.records
            ?.filterIsInstance<app.contri.protocol.GroupRec>()?.forEach { gr ->
                if (groups().none { it.id == gr.id }) {
                    saveGroup(GroupInfo(gr.id, gr.name, from, listOf(from), joined = false, invitedBy = from))
                    log("${label(from)} added you to group “${gr.name}”")
                }
            }
        log("← ${label(from)} (${body.length} chars): $body")
        val fresh = n.peers[from]?.ledger?.theirs?.values?.filter { it.seq !in pendingBefore }.orEmpty()
        if (fresh.isNotEmpty()) notifyProposals(from, fresh)
        val disputedNow = n.peers[from]?.ledger?.mine?.values?.filter { it.status == Status.REJECTED }?.map { it.seq }?.toSet().orEmpty()
        (disputedNow - disputedBefore).takeIf { it.isNotEmpty() }?.let { log("${label(from)} disputed your #${it.joinToString(", #")}") }
        if (auto) maybeAutoReply(from)
        changed()
        return true
    }

    /**
     * A Contri message the user copied from somewhere else (it arrived as an RCS chat,
     * WhatsApp, etc.). Same checks as a real SMS: it must verify with that person's key.
     */
    fun pasteMessage(from: String, text: String): Boolean {
        val body = text.trim()
        val ok = receiveSms(from, body, "paste|${normalizeNumber(from)}|${body.hashCode()}")
        if (ok) log("Imported a pasted message from ${label(normalizeNumber(from))}")
        return ok
    }

    /** Re-reads the SMS inbox for Contri messages (catches anything missed while closed). */
    fun rescanInbox() {
        if (node == null || !granted(Manifest.permission.READ_SMS)) return
        val since = prefs.getLong("setupAt", 0L) - 60_000L
        val rows = ArrayList<Triple<String, String, Long>>()
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE_SENT),
            "${Telephony.Sms.BODY} LIKE ? AND ${Telephony.Sms.DATE} >= ?",
            arrayOf("%#C1%", since.toString()),
            "${Telephony.Sms.DATE} ASC",
        )?.use { c ->
            while (c.moveToNext()) rows.add(Triple(c.getString(0) ?: "", c.getString(1) ?: "", c.getLong(2)))
        }
        var applied = 0
        for ((addr, body, sentAt) in rows) if (receiveSms(addr, body, smsKey(addr, sentAt, body))) applied++
        if (applied > 0) log("Inbox rescan applied $applied SMS")
        changed()
    }

    fun smsKey(addr: String, sentAt: Long, body: String) = "${normalizeNumber(addr)}|$sentAt|${body.hashCode()}"

    // ---------- views ----------

    fun pendingFromThem(peer: String) =
        node?.peers?.get(peer)?.ledger?.theirs?.values?.filter { it.status == Status.PENDING }.orEmpty()

    fun myProposals(peer: String) = node?.peers?.get(peer)?.ledger?.mine?.values?.toList().orEmpty()

    /** Kind as seen by me, for a proposal created by the other side. */
    fun theirKindForMe(kind: Int) = Kind.flip(kind)

    fun describe(kindForMe: Int, amount: Long, currency: String?): String {
        val amt = ContriNode.formatAmount(amount, currency ?: "INR")
        return when (kindForMe) {
            Kind.THEY_OWE -> "owes you $amt"
            Kind.I_OWE -> "you owe $amt"
            Kind.I_PAID -> "you paid back $amt"
            else -> "paid you back $amt"
        }
    }

    // ---------- internals ----------

    private fun startNode() {
        node = ContriNode(
            id = myNumber,
            name = myName,
            identity = Crypto.identityFromSeed(prefs.getString("seed", null)!!.hexToBytes()),
            today = { replayDay ?: Codec.dayNumber(System.currentTimeMillis()) },
            // No approvals (decided 2026-12-06): everything counts on arrival; the other
            // person can dispute an entry later, which takes it out of both balances.
            autoAccept = true,
        )
        replay()
    }

    private fun replay() {
        val n = node ?: return
        if (!opsFile.exists()) return
        for (line in opsFile.readLines()) {
            if (line.isBlank()) continue
            val o = JSONObject(line)
            replayDay = o.getInt("day")
            when (o.getString("op")) {
                "add" -> n.addEntry(
                    o.getString("peer"),
                    ContriNode.NewEntry(
                        o.getInt("kind"), o.getLong("amount"), o.getString("desc"),
                        group = if (o.has("group")) o.getInt("group") else null,
                        total = if (o.has("total")) o.getLong("total") else null,
                    ),
                )
                "group" -> n.announceGroup(o.getString("peer"), o.getInt("id"), o.getString("name"))
                "decide" -> n.decide(o.getString("peer"), o.getInt("seq"), o.getBoolean("accept"), 0)
                "recv" -> n.receive(o.getString("from"), o.getString("text"))
                "flush" -> n.flush(forceSync = o.getBoolean("force"), budget = o.optInt("budget", Int.MAX_VALUE))
            }
        }
        replayDay = null
    }

    private fun record(op: JSONObject) {
        op.put("day", Codec.dayNumber(System.currentTimeMillis()))
        opsFile.appendText(op.toString() + "\n")
    }

    private fun notifyProposals(from: String, fresh: List<app.contri.protocol.StoredProposal>) {
        if (!granted(Manifest.permission.POST_NOTIFICATIONS) && Build.VERSION.SDK_INT >= 33) return
        val text = fresh.joinToString("; ") { p ->
            val r = p.rec
            if (r is EntryRec) describe(theirKindForMe(r.kind), r.amount, r.currency) + (if (r.desc.isNotEmpty()) " for ${r.desc}" else "")
            else "change #${p.seq} to review"
        }
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.notify(
            from.hashCode(),
            NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("${label(from)} added ${fresh.size} entr${if (fresh.size == 1) "y" else "ies"}")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun log(line: String) {
        val stamped = SimpleDateFormat("dd MMM HH:mm:ss", Locale.US).format(Date()) + "  " + line
        activity.add(stamped)
        if (activity.size > 200) activity.removeAt(0)
        activityFile.appendText(stamped + "\n")
    }

    fun changed() {
        version.value = version.value + 1
    }

    /** Indian numbers to +91XXXXXXXXXX; anything else keeps its digits with a leading +. */
    fun normalizeNumber(raw: String): String {
        val d = raw.filter(Char::isDigit)
        return when {
            d.length == 10 -> "+91$d"
            d.length == 11 && d.startsWith("0") -> "+91${d.drop(1)}"
            d.length == 12 && d.startsWith("91") -> "+$d"
            d.isEmpty() -> raw.trim()
            else -> "+$d"
        }
    }
}
