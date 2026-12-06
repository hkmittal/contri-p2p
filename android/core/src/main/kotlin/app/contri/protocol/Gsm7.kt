package app.contri.protocol

import java.text.Normalizer

/**
 * GSM 03.38 helpers (port of src/gsm7.ts). One character outside GSM-7 switches
 * the whole SMS to UCS-2 and the limit drops from 160 to 70.
 */
object Gsm7 {
    const val SMS_LIMIT = 160

    private const val BASIC =
        "@£\$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞ\u001bÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?" +
            "¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà"
    private const val EXTENSION = "\u000c^{}\\[~]|€"
    private const val SAFE_TEXT =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789 !\"#%&'()*+,-./:;<=>?"

    /** Number of GSM-7 septets [text] needs, or null if it forces UCS-2. */
    fun length(text: String): Int? {
        var n = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val s = String(Character.toChars(cp))
            n += when {
                cp <= 0xffff && BASIC.contains(s) -> 1
                cp <= 0xffff && EXTENSION.contains(s) -> 2
                else -> return null
            }
        }
        return n
    }

    fun isSafeSms(text: String, limit: Int = SMS_LIMIT): Boolean {
        val len = length(text)
        return len != null && len <= limit
    }

    /** Arbitrary user text -> GSM-7-safe ASCII for the human-readable part. */
    fun toSafeText(input: String): String {
        val replaced = Normalizer.normalize(
            input
                .replace(Regex("₹$JS_WS*"), "Rs")
                .replace(Regex("[‘’‚′`]"), "'")
                .replace(Regex("[“”„″]"), "\"")
                .replace(Regex("[–—−]"), "-")
                .replace("…", "..."),
            Normalizer.Form.NFKD,
        ).replace(Regex("[̀-ͯ]"), "")
        val sb = StringBuilder()
        forEachCodePoint(replaced) { cp ->
            when {
                cp < 0x80 && SAFE_TEXT.indexOf(cp.toChar()) >= 0 -> sb.append(cp.toChar())
                isJsWhitespace(cp) -> sb.append(' ')
            }
        }
        return jsTrim(sb.toString().replace(Regex("$JS_WS+"), " "))
    }
}

// JavaScript's \s, so Kotlin normalizes text exactly like the TypeScript reference.
internal const val JS_WS = "[\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]"
private val JS_WS_REGEX = Regex(JS_WS)

internal fun isJsWhitespace(cp: Int): Boolean =
    cp <= 0xffff && JS_WS_REGEX.matches(cp.toChar().toString())

internal fun jsTrim(s: String): String = s.replace(Regex("^$JS_WS+|$JS_WS+\$"), "")

internal inline fun forEachCodePoint(s: String, action: (Int) -> Unit) {
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        action(cp)
        i += Character.charCount(cp)
    }
}
