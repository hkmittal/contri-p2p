package app.contri

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

/**
 * "Quiet delivery": Contri messages sent as data SMS to a private port. Messaging apps do not
 * show data SMS, so friends don't see raw `#C1...` codes. A data SMS is binary (max 140 bytes),
 * so the base64 text is turned back into bytes first (about 25% smaller).
 *
 * Wire format: byte 0 = kind (1 message, 2 probe, 3 probe answer). A message continues with the
 * version character and the raw bytes of the base64 part of the normal `#C<ver><base64>` text.
 */
object DataSms {
    const val PORT = 5871
    const val MESSAGE: Byte = 1
    const val PROBE: Byte = 2
    const val PROBE_ANSWER: Byte = 3

    private val TAIL = Regex("#C([0-9A-Za-z])([A-Za-z0-9+/]+)\\s*$")

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /**
     * The data form of a Contri SMS text, or null if it doesn't fit. The base64 characters are
     * repacked as plain 6-bit groups (a message can end on a lone character, which a normal base64
     * decoder rejects), so the exact same text always comes back. Layout: kind, version char,
     * character count, packed bits.
     */
    fun toBytes(text: String): ByteArray? {
        val m = TAIL.find(text) ?: return null
        val chars = m.groupValues[2]
        if (chars.length > 255) return null
        val packed = ByteArray((chars.length * 6 + 7) / 8)
        var bit = 0
        for (c in chars) {
            val v = ALPHABET.indexOf(c)
            for (i in 5 downTo 0) {
                if ((v shr i) and 1 == 1) packed[bit / 8] = (packed[bit / 8].toInt() or (0x80 shr (bit % 8))).toByte()
                bit++
            }
        }
        val out = byteArrayOf(MESSAGE, m.groupValues[1][0].code.toByte(), chars.length.toByte()) + packed
        return out.takeIf { it.size <= 140 }
    }

    /** Back to the normal SMS text, so the receiving code path is identical. */
    fun toText(data: ByteArray): String? {
        if (data.size < 3 || data[0] != MESSAGE) return null
        val n = data[2].toInt() and 0xff
        if (data.size - 3 < (n * 6 + 7) / 8) return null
        val sb = StringBuilder("#C").append(data[1].toInt().toChar())
        var bit = 0
        repeat(n) {
            var v = 0
            for (i in 0 until 6) {
                v = (v shl 1) or ((data[3 + bit / 8].toInt() shr (7 - bit % 8)) and 1)
                bit++
            }
            sb.append(ALPHABET[v])
        }
        return sb.toString()
    }
}

/** Incoming data SMS on our port, delivered even while the app is closed. */
class DataSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "android.intent.action.DATA_SMS_RECEIVED") return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        for (m in parts) {
            val data = m.userData ?: continue
            Store.receiveData(m.originatingAddress ?: "", data, m.timestampMillis)
        }
    }
}
