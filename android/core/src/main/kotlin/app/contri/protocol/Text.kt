package app.contri.protocol

import java.text.Normalizer

/**
 * Compact text codec for descriptions and names (port of src/text.ts).
 * 5-bit symbols: 0 end, 1 space, 2..27 a-z, 28+4b digit/punct, 29+8b dictionary
 * phrase (implicit space after), 30+7b other printable ASCII, 31 reserved.
 */
object TextCodec {
    const val MAX_TEXT = 40

    private const val SYM_END = 0
    private const val SYM_SPACE = 1
    private const val SYM_LETTER0 = 2
    private const val SYM_SMALL = 28
    private const val SYM_DICT = 29
    private const val SYM_RAW = 30
    private const val SMALL_SET = "0123456789.,-/&'"

    fun normalize(input: String): String {
        val ascii = Normalizer.normalize(
            input
                .replace(Regex("₹$JS_WS*"), "rs ")
                .replace(Regex("[‘’`]"), "'")
                .replace(Regex("[–—]"), "-"),
            Normalizer.Form.NFKD,
        ).replace(Regex("[̀-ͯ]"), "").lowercase()
        val sb = StringBuilder()
        forEachCodePoint(ascii) { cp ->
            when {
                cp in 0x21..0x7e -> sb.append(cp.toChar())
                isJsWhitespace(cp) -> sb.append(' ')
            }
        }
        var out = jsTrim(sb.toString().replace(Regex("$JS_WS+"), " "))
        if (out.length > MAX_TEXT) out = jsTrim(out.substring(0, MAX_TEXT))
        return out
    }

    private sealed interface Token
    private data class Dict(val index: Int) : Token
    private data class Literal(val word: String) : Token

    private fun tokenize(text: String): List<Token> {
        val words = if (text.isEmpty()) emptyList() else text.split(" ")
        val tokens = ArrayList<Token>()
        var i = 0
        while (i < words.size) {
            var matched = false
            for (n in minOf(Tables.DICTIONARY_MAX_WORDS, words.size - i) downTo 1) {
                val idx = Tables.DICTIONARY_INDEX[words.subList(i, i + n).joinToString(" ")]
                if (idx != null) {
                    tokens.add(Dict(idx))
                    i += n
                    matched = true
                    break
                }
            }
            if (!matched) tokens.add(Literal(words[i++]))
        }
        return tokens
    }

    /** Writes normalized text; returns the normalized string the receiver will decode. */
    fun write(w: BitWriter, input: String): String {
        val text = normalize(input)
        val tokens = tokenize(text)
        tokens.forEachIndexed { j, tok ->
            if (j > 0 && tokens[j - 1] is Literal) w.writeBits(SYM_SPACE, 5)
            when (tok) {
                is Dict -> {
                    w.writeBits(SYM_DICT, 5)
                    w.writeBits(tok.index, 8)
                }
                is Literal -> for (c in tok.word) {
                    when {
                        c in 'a'..'z' -> w.writeBits(SYM_LETTER0 + (c - 'a'), 5)
                        SMALL_SET.indexOf(c) >= 0 -> {
                            w.writeBits(SYM_SMALL, 5)
                            w.writeBits(SMALL_SET.indexOf(c), 4)
                        }
                        else -> {
                            w.writeBits(SYM_RAW, 5)
                            w.writeBits(c.code, 7)
                        }
                    }
                }
            }
        }
        w.writeBits(SYM_END, 5)
        return text
    }

    fun read(r: BitReader): String {
        val sb = StringBuilder()
        var afterDict = false
        while (true) {
            val sym = r.readInt(5)
            if (sym == SYM_END) return sb.toString()
            if (sym == SYM_SPACE) {
                sb.append(' ')
                afterDict = false
                continue
            }
            if (afterDict) sb.append(' ')
            afterDict = false
            when {
                sym in SYM_LETTER0 until SYM_SMALL -> sb.append('a' + (sym - SYM_LETTER0))
                sym == SYM_SMALL -> sb.append(SMALL_SET.getOrNull(r.readInt(4)) ?: throw ProtocolException("bad small symbol"))
                sym == SYM_DICT -> {
                    sb.append(Tables.DICTIONARY_V1.getOrNull(r.readInt(8)) ?: throw ProtocolException("unknown dictionary index"))
                    afterDict = true
                }
                sym == SYM_RAW -> sb.append(r.readInt(7).toChar())
                else -> throw ProtocolException("reserved text symbol")
            }
            if (sb.length > MAX_TEXT + 20) throw ProtocolException("text too long")
        }
    }
}
