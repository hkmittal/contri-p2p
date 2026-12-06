package app.contri

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

/** Incoming SMS, delivered even while the app is closed. Non-Contri SMS are ignored. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        // A broadcast can carry several SMS; join the parts of each sender in order.
        parts.groupBy { it.originatingAddress ?: "" }.forEach { (addr, msgs) ->
            val body = msgs.joinToString("") { it.messageBody ?: "" }
            if (!body.contains("#C")) return@forEach
            Store.receiveSms(addr, body, Store.smsKey(addr, msgs.first().timestampMillis, body), auto = true)
        }
    }
}

/** Result of each sendTextMessage, shown in the activity log. */
class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val to = intent.getStringExtra("to") ?: "?"
        val ok = resultCode == Activity.RESULT_OK
        Store.log(if (ok) "✓ SIM accepted SMS to ${Store.label(to)}" else "✗ SMS to ${Store.label(to)} failed (code $resultCode)")
        Store.changed()
    }
}

/**
 * Field-test hook: sends a raw SMS so carrier filtering can be probed with controlled text.
 * Guarded by the DUMP permission, so only adb shell (or the system) can trigger it:
 *   adb shell am broadcast -n app.contri/.DebugSendReceiver --es to +91XXXXXXXXXX --es text 'hello'
 */
class DebugSendReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // --ei external N: add SMS sent outside the app today to the daily counter.
        intent.getIntExtra("external", 0).takeIf { it > 0 }?.let { Store.addExternalSent(it); return }
        // --ez demo true|false: switch the sample-data preview.
        if (intent.hasExtra("demo")) { Store.setDemo(intent.getBooleanExtra("demo", false)); return }
        intent.getStringExtra("cards")?.let { Store.setCardStyle(it); return }
        intent.getStringExtra("year")?.let { Store.setFinancialYear(it != "cy"); return }
        // Field-test drivers for the real code paths (adb only). --ez hold true batches into the next send.
        val hold = intent.getBooleanExtra("hold", false)
        intent.getStringExtra("add")?.let {
            Store.addEntry(it, intent.getIntExtra("kind", 0), intent.getLongExtra("amount", 0), intent.getStringExtra("desc") ?: "", send = !hold)
            return
        }
        intent.getStringExtra("decide")?.let {
            Store.decide(it, intent.getIntExtra("seq", 0), intent.getBooleanExtra("accept", true), send = !hold)
            return
        }
        intent.getStringExtra("quiettest")?.let { Store.debugProbe(it); return }
        intent.getStringExtra("dataconv")?.let { t ->
            val b = DataSms.toBytes(t)
            Store.log("DATA convert test: ${t.length} chars -> ${b?.size ?: "not convertible"} bytes, round trip " + (b?.let { DataSms.toText(it) == t.substring(t.lastIndexOf("#C")).trim() } ?: false))
            return
        }
        if (intent.hasExtra("drop")) Store.dropNext = intent.getIntExtra("drop", 0)
        if (intent.getBooleanExtra("send", false)) { Store.sendNow(); return }
        val to = intent.getStringExtra("to") ?: return
        val text = intent.getStringExtra("text") ?: return
        Store.debugSend(to, text)
    }
}
