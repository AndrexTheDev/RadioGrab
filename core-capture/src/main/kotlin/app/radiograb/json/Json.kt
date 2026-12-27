package app.radiograb.json

/**
 * Winziger, strenger JSON-Parser — bewusst ohne Fremdbibliothek.
 *
 * Warum selbst: Der JVM-Kern hat keine Abhängigkeiten (kein Gson/Moshi/kotlinx.serialization), und
 * für die paar Antworten (Senderkatalog, Stations-APIs in `docs/05` § 9) reicht ein Parser, der
 * genau das kann, was JSON kann — inklusive `\uXXXX`-Escapes und Surrogatpaaren. Er wird von
 * denselben Tests abgedeckt wie der Rest des Kerns und ist damit auch auf Android nutzbar, ohne
 * dass eine weitere Bibliothek durch den R8-Mix muss.
 *
 * Bewusst **nicht** enthalten: Streaming-Parsing (Antworten sind klein), `BigDecimal`-Genauigkeit
 * (Double genügt für Bitraten/IDs) und Kommentare (JSON hat keine).
 */
sealed class JsonValue {

    data class Obj(val fields: Map<String, JsonValue>) : JsonValue()
    data class Arr(val items: List<JsonValue>) : JsonValue()
    data class Str(val value: String) : JsonValue()
    data class Num(val value: Double, val raw: String) : JsonValue()
    data class Bool(val value: Boolean) : JsonValue()
    object Null : JsonValue()

    /** Feldzugriff mit Typprüfung — `null`, wenn das Feld fehlt oder einen anderen Typ hat. */
    fun field(name: String): JsonValue? = (this as? Obj)?.fields?.get(name)

    fun string(name: String): String? = (field(name) as? Str)?.value

    fun int(name: String): Int? = (field(name) as? Num)?.value?.toInt()

    fun bool(name: String): Boolean? = when (val v = field(name)) {
        is Bool -> v.value
        is Num -> v.value != 0.0
        is Str -> v.value == "true" || v.value == "1"
        else -> null
    }

    fun array(name: String): List<JsonValue>? = (field(name) as? Arr)?.items

    fun objectOrNull(name: String): Obj? = field(name) as? Obj

    fun asString(): String? = (this as? Str)?.value

    fun asArray(): List<JsonValue>? = (this as? Arr)?.items

    fun asObject(): Map<String, JsonValue>? = (this as? Obj)?.fields
}

class JsonException(message: String, val offset: Int) : RuntimeException("$message (offset $offset)")

object Json {

    /** Parst [text] vollständig; überstehende Zeichen sind ein Fehler. */
    fun parse(text: String): JsonValue {
        val parser = Parser(text)
        parser.skipWhitespace()
        val value = parser.readValue()
        parser.skipWhitespace()
        if (!parser.atEnd) throw JsonException("trailing characters", parser.pos)
        return value
    }

    /** Wie [parse], aber `null` statt Ausnahme — für „Antwort war kein JSON“. */
    fun parseOrNull(text: String): JsonValue? = try {
        parse(text)
    } catch (_: JsonException) {
        null
    }

    private class Parser(private val text: String) {

        var pos = 0
            private set

        val atEnd: Boolean get() = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos].let { it == ' ' || it == '\t' || it == '\n' || it == '\r' }) pos++
        }

        fun readValue(): JsonValue {
            if (atEnd) throw JsonException("unexpected end of input", pos)
            return when (val c = text[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> JsonValue.Str(readString())
                't' -> readLiteral("true", JsonValue.Bool(true))
                'f' -> readLiteral("false", JsonValue.Bool(false))
                'n' -> readLiteral("null", JsonValue.Null)
                else -> if (c == '-' || c.isDigit()) readNumber() else throw JsonException("unexpected '$c'", pos)
            }
        }

        private fun readObject(): JsonValue.Obj {
            pos++ // {
            val fields = LinkedHashMap<String, JsonValue>()
            skipWhitespace()
            if (!atEnd && text[pos] == '}') {
                pos++
                return JsonValue.Obj(fields)
            }
            while (true) {
                skipWhitespace()
                if (atEnd || text[pos] != '"') throw JsonException("expected object key", pos)
                val key = readString()
                skipWhitespace()
                if (atEnd || text[pos] != ':') throw JsonException("expected ':'", pos)
                pos++
                skipWhitespace()
                fields[key] = readValue()
                skipWhitespace()
                if (atEnd) throw JsonException("unterminated object", pos)
                when (text[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(fields)
                    }
                    else -> throw JsonException("expected ',' or '}'", pos)
                }
            }
        }

        private fun readArray(): JsonValue.Arr {
            pos++ // [
            val items = ArrayList<JsonValue>()
            skipWhitespace()
            if (!atEnd && text[pos] == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                skipWhitespace()
                items += readValue()
                skipWhitespace()
                if (atEnd) throw JsonException("unterminated array", pos)
                when (text[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> throw JsonException("expected ',' or ']'", pos)
                }
            }
        }

        private fun readString(): String {
            pos++ // "
            val out = StringBuilder()
            while (true) {
                if (atEnd) throw JsonException("unterminated string", pos)
                when (val c = text[pos]) {
                    '"' -> {
                        pos++
                        return out.toString()
                    }
                    '\\' -> {
                        pos++
                        if (atEnd) throw JsonException("unterminated escape", pos)
                        when (val e = text[pos]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                out.append(readUnicodeEscape())
                                continue // pos steht schon richtig
                            }
                            else -> throw JsonException("invalid escape '\\$e'", pos)
                        }
                        pos++
                    }
                    else -> {
                        if (c.code < 0x20) throw JsonException("control character in string", pos)
                        out.append(c)
                        pos++
                    }
                }
            }
        }

        /** Liest `XXXX` nach `\u`. Surrogatpaare werden zusammengesetzt, wenn sie gültig sind. */
        private fun readUnicodeEscape(): String {
            if (atEnd || text[pos] != 'u') throw JsonException("expected 'u' after backslash", pos)
            pos++
            val first = readHex4()
            if (first in 0xD800..0xDBFF && pos + 1 < text.length &&
                text[pos] == '\\' && text[pos + 1] == 'u'
            ) {
                val save = pos
                pos += 2 // \u
                val second = readHex4()
                if (second in 0xDC00..0xDFFF) {
                    val cp = 0x10000 + ((first - 0xD800) shl 10) + (second - 0xDC00)
                    return String(Character.toChars(cp))
                }
                pos = save // kein gültiges Paar: das zweite Escape bleibt dem Aufrufer
            }
            return first.toChar().toString()
        }

        private fun readHex4(): Int {
            if (pos + 4 > text.length) throw JsonException("truncated unicode escape", pos)
            var value = 0
            repeat(4) {
                val c = text[pos]
                val digit = when (c) {
                    in '0'..'9' -> c - '0'
                    in 'a'..'f' -> c - 'a' + 10
                    in 'A'..'F' -> c - 'A' + 10
                    else -> throw JsonException("invalid hex digit '$c'", pos)
                }
                value = value * 16 + digit
                pos++
            }
            return value
        }

        private fun readNumber(): JsonValue.Num {
            val start = pos
            if (!atEnd && text[pos] == '-') pos++
            while (!atEnd && text[pos].isDigit()) pos++
            if (!atEnd && text[pos] == '.') {
                pos++
                if (atEnd || !text[pos].isDigit()) throw JsonException("digit expected after '.'", pos)
                while (!atEnd && text[pos].isDigit()) pos++
            }
            if (!atEnd && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (!atEnd && (text[pos] == '+' || text[pos] == '-')) pos++
                if (atEnd || !text[pos].isDigit()) throw JsonException("digit expected in exponent", pos)
                while (!atEnd && text[pos].isDigit()) pos++
            }
            val raw = text.substring(start, pos)
            val value = raw.toDoubleOrNull() ?: throw JsonException("invalid number '$raw'", start)
            return JsonValue.Num(value, raw)
        }

        private fun readLiteral(word: String, value: JsonValue): JsonValue {
            if (!text.startsWith(word, pos)) throw JsonException("expected '$word'", pos)
            pos += word.length
            return value
        }
    }
}
