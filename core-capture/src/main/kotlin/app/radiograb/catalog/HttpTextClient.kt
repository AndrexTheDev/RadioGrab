package app.radiograb.catalog

import app.radiograb.capture.IcyHttpClient
import java.io.IOException
import java.io.InputStream

/**
 * Kleiner Text-Client für JSON-Antworten (Senderkatalog, Stations-APIs).
 *
 * Er benutzt denselben [IcyHttpClient] wie die Aufnahme (Sockets, TLS, Redirects) — nur mit einem
 * anderen Ziel: der Body wird **bis zum Ende** gelesen (mit Grenze), nicht als Strom
 * weitergegeben. `Transfer-Encoding: chunked` wird ausdrücklich unterstützt, weil API-Server
 * (nginx, Cloudflare) sonst je nach Größe mal mit, mal ohne `Content-Length` antworten.
 */
class HttpTextClient(
    private val client: IcyHttpClient = IcyHttpClient(readTimeoutMs = 15_000),
    /** Schutz gegen Riesen-Antworten (Katalog-Seite ist ~50 kB, Stations-APIs sind kleiner). */
    private val maxBytes: Int = 2 * 1024 * 1024,
) {

    @Throws(IOException::class)
    fun getText(url: String, headers: Map<String, String> = emptyMap()): String {
        val merged = LinkedHashMap<String, String>()
        merged["Accept"] = "application/json"
        merged["Connection"] = "close"
        merged.putAll(headers)
        client.open(url, merged).use { connection ->
            val bytes = readBody(connection.head, connection.stream)
            return decode(bytes, connection.head.header("content-type"))
        }
    }

    fun getJson(url: String, headers: Map<String, String> = emptyMap()): app.radiograb.json.JsonValue =
        app.radiograb.json.Json.parse(getText(url, headers))

    /**
     * Binär laden (Cover). Gleiche Leitung wie [getText], aber **ohne** Zeichensatz-Dekodierung —
     * ein JPEG durch `String` zu schicken würde es beschädigen.
     */
    @Throws(IOException::class)
    fun getBytes(url: String, headers: Map<String, String> = emptyMap()): ByteArray {
        val merged = LinkedHashMap<String, String>()
        merged["Accept"] = "*/*"
        merged["Connection"] = "close"
        merged.putAll(headers)
        client.open(url, merged).use { connection ->
            return readBody(connection.head, connection.stream)
        }
    }

    private fun readBody(head: app.radiograb.capture.IcyResponseHead, stream: InputStream): ByteArray {
        val chunked = head.header("transfer-encoding")?.contains("chunked", ignoreCase = true) == true
        return if (chunked) readChunked(stream) else readRaw(stream)
    }

    private fun readRaw(stream: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            if (out.size() > maxBytes) throw IOException("response larger than $maxBytes bytes")
        }
        return out.toByteArray()
    }

    /** Minimaler Chunked-Decoder: Größe in Hex, Daten, CRLF — bis `0\r\n`. */
    private fun readChunked(stream: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(stream) ?: throw IOException("truncated chunk header")
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16)
                ?: throw IOException("invalid chunk size '$sizeLine'")
            if (size == 0) {
                // Trailer bis zur Leerzeile weglesen (kann Zusatz-Header enthalten).
                while (true) {
                    val line = readLine(stream) ?: break
                    if (line.isEmpty()) break
                }
                break
            }
            var remaining = size
            val buffer = ByteArray(minOf(size, 16 * 1024))
            while (remaining > 0) {
                val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
                if (read < 0) throw IOException("truncated chunk body")
                out.write(buffer, 0, read)
                remaining -= read
                if (out.size() > maxBytes) throw IOException("response larger than $maxBytes bytes")
            }
            readLine(stream) // CRLF nach dem Chunk
        }
        return out.toByteArray()
    }

    private fun readLine(stream: InputStream): String? {
        val line = StringBuilder()
        while (true) {
            val b = stream.read()
            if (b < 0) return if (line.isEmpty()) null else line.toString()
            if (b == '\n'.code) {
                if (line.isNotEmpty() && line.last() == '\r') line.setLength(line.length - 1)
                return line.toString()
            }
            line.append(b.toChar())
            if (line.length > 4096) throw IOException("chunk header too long")
        }
    }

    private fun decode(bytes: ByteArray, contentType: String?): String {
        var offset = 0
        // BOM entfernen — manche APIs liefern UTF-8 mit BOM, das würde den Parser stolpern lassen.
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            offset = 3
        }
        val charset = contentType
            ?.split(';')
            ?.firstOrNull { it.trim().startsWith("charset=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.trim()
            ?.trim('"')
            ?.let { runCatching { charset(it) }.getOrNull() }
            ?: Charsets.UTF_8
        return String(bytes, offset, bytes.size - offset, charset)
    }
}

/** Fehler des Katalogs — für das UI unterscheidbar von einem kaputten Stream. */
class CatalogException(message: String, val statusCode: Int = 0, cause: Throwable? = null) :
    IOException(message, cause)
