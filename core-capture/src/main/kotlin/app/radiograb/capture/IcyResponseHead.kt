package app.radiograb.capture

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Kopf einer ICY-/SHOUTcast-/Icecast-Antwort.
 *
 * Wichtig: SHOUTcast v1 antwortet mit `ICY 200 OK` — das ist **kein** gültiges HTTP. Genau daran
 * scheitern viele HTTP-Stacks. Dieser Parser akzeptiert beide Formen und ist damit die Grundlage
 * dafür, dass wir keinen fremden HTTP-Client für die Aufnahme brauchen.
 */
class IcyResponseHead private constructor(
    val statusLine: String,
    val statusCode: Int,
    val headers: Map<String, String>,
) {

    val isShoutcastV1: Boolean get() = statusLine.startsWith("ICY", ignoreCase = true)

    /**
     * Metadaten-Intervall in Bytes. `0` bedeutet: dieser Stream liefert **keine** ICY-Metadaten
     * (dann braucht es Stations-APIs, feste Intervalle oder Fingerprinting).
     */
    val metaInt: Int get() = headers["icy-metaint"]?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    val stationName: String? get() = headers["icy-name"]?.trim()?.takeIf { it.isNotEmpty() }

    val genre: String? get() = headers["icy-genre"]?.trim()?.takeIf { it.isNotEmpty() }

    val bitrateKbps: Int? get() = headers["icy-br"]?.trim()?.toIntOrNull()?.takeIf { it > 0 }

    val stationHomepage: String? get() = headers["icy-url"]?.trim()?.takeIf { it.isNotEmpty() }

    val contentType: String? get() = headers["content-type"]?.trim()?.takeIf { it.isNotEmpty() }

    /** `true`, wenn der Strom ADTS-AAC ist (`audio/aacp`, `audio/aac`). */
    val isAac: Boolean
        get() {
            val ct = (contentType ?: "").lowercase()
            return ct.contains("aac") || ct.contains("aacp")
        }

    val isMpegAudio: Boolean
        get() {
            val ct = (contentType ?: "").lowercase()
            return ct.contains("mpeg") || ct.contains("mp3") || ct.contains("audio/")
        }

    fun header(name: String): String? = headers[name.lowercase()]

    override fun toString(): String =
        "IcyResponseHead(status=$statusCode shoutcast=$isShoutcastV1 metaInt=$metaInt " +
            "name=$stationName codec=$contentType)"

    companion object {
        private const val MAX_HEAD_BYTES = 32 * 1024

        /**
         * Liest Statuszeile + Header aus [input]. Der Stream zeigt danach auf das erste Audio-Byte.
         * Wirft [IOException] bei nicht-200-Antworten oder kaputtem Kopf.
         */
        @JvmStatic
        @Throws(IOException::class)
        fun read(input: InputStream): IcyResponseHead {
            val head = readAny(input)
            if (head.statusCode != 200) throw IOException("server answered ${head.statusCode}: ${head.statusLine}")
            return head
        }

        /**
         * Wie [read], akzeptiert aber **jeden** Statuscode (Weiterleitungen, 4xx, 5xx).
         *
         * Der ICY-Client braucht das, weil er 3xx selbst auflösen und 4xx/5xx in eine
         * aussagekräftige Ausnahme mit Code und URL übersetzen will.
         */
        @JvmStatic
        @Throws(IOException::class)
        fun readAny(input: InputStream): IcyResponseHead {
            val statusLine = readLine(input) ?: throw IOException("empty response")
            val trimmed = statusLine.trim()
            val parts = trimmed.split(' ').filter { it.isNotEmpty() }
            if (parts.size < 2) throw IOException("malformed status line: $statusLine")
            val code = parts[1].toIntOrNull() ?: throw IOException("malformed status code: $statusLine")

            val headers = LinkedHashMap<String, String>()
            var bytes = statusLine.length
            while (true) {
                val line = readLine(input) ?: break
                bytes += line.length
                if (bytes > MAX_HEAD_BYTES) throw IOException("response head too large")
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val name = line.substring(0, colon).trim().lowercase()
                    val value = line.substring(colon + 1).trim()
                    headers[name] = value
                }
            }
            return IcyResponseHead(trimmed, code, headers)
        }

        /** Liest bis `\n` (inkl. `\r`-Strip); gibt null am Stream-Ende zurück. */
        private fun readLine(input: InputStream): String? {
            val out = ByteArrayOutputStream(80)
            while (true) {
                val c = input.read()
                if (c < 0) return if (out.size() == 0) null else out.toString("ISO-8859-1")
                if (c == '\n'.code) {
                    val s = out.toString("ISO-8859-1")
                    return if (s.endsWith("\r")) s.dropLast(1) else s
                }
                out.write(c)
                if (out.size() > MAX_HEAD_BYTES) throw IOException("header line too long")
            }
        }
    }
}
