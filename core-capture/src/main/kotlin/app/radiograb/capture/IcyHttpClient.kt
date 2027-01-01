package app.radiograb.capture

import java.io.Closeable
import java.net.URISyntaxException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Minimaler HTTP/ICY-Client für Radioströme — **ohne** OkHttp/ktor.
 *
 * Warum eigener Client? Zwei Gründe aus der Analyse (`docs/03-stream-capture.md`):
 *  * SHOUTcast v1 antwortet mit `ICY 200 OK`; manche HTTP-Stacks (u. a. ExoPlayer-Versionen)
 *    scheitern daran mit `ProtocolException: Unexpected status line`.
 *  * Wir brauchen volle Kontrolle über Zeitlimits, Weiterleitungen, `Icy-MetaData: 1` und über
 *    den Socket, den der Recorder nach dem Kopf unverändert weiterliest (kein Puffer-Verlust).
 *
 * Bewusst klein: HTTP/1.1, `GET`, keine Chunked-Übertragung (Radioströme sind `Connection: close`
 * oder endlos), keine Cookies, kein Proxy. Alles, was ein Live-Stream braucht, nichts darüber
 * hinaus — dadurch vollständig mit lokalen Sockets testbar.
 *
 * ```kotlin
 * IcyHttpClient().open("http://stream.example/jazz").use { conn ->
 *     CaptureEngine(conn.stream, conn.head, station, writerFactory = …).run()
 * }
 * ```
 */
class IcyHttpClient(
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 30_000,
    private val maxRedirects: Int = 5,
    private val extraHeaders: Map<String, String> = emptyMap(),
) {

    /** Offene Verbindung: Antwortkopf plus der Strom, der genau am ersten Audio-Byte steht. */
    class IcyConnection(
        val head: IcyResponseHead,
        val stream: InputStream,
        val url: String,
        private val socket: Socket,
    ) : Closeable {

        /** Schließt den Socket (und damit den Strom). Mehrfachaufruf ist erlaubt. */
        override fun close() {
            closeQuietly(socket)
        }
    }

    /**
     * Öffnet [url] und liefert die Verbindung nach dem Antwortkopf.
     *
     * @param headers zusätzliche Anfrage-Header (überschreiben die Defaults)
     * @throws IcyHttpException bei 4xx/5xx, Weiterleitungsschleifen oder zu vielen Weiterleitungen
     * @throws IOException bei Netz-/TLS-Fehlern
     */
    @Throws(IOException::class)
    fun open(url: String, headers: Map<String, String> = emptyMap()): IcyConnection {
        var current = UrlTools.normalize(url)
        val visited = LinkedHashSet<String>()
        var redirects = 0

        while (true) {
            if (!visited.add(current)) {
                throw IcyHttpException(0, current, "redirect loop at $current")
            }
            val socket = connect(current, headers)
            val head = try {
                IcyResponseHead.readAny(socket.getInputStream())
            } catch (e: IOException) {
                closeQuietly(socket)
                throw IcyHttpException(0, current, "no valid response: ${e.message}", cause = e)
            }

            if (head.statusCode in 200..299) {
                return IcyConnection(head, socket.getInputStream(), current, socket)
            }

            val location = head.header("location")
            closeQuietly(socket)

            if (head.statusCode in REDIRECT_CODES && !location.isNullOrEmpty()) {
                if (++redirects > maxRedirects) {
                    throw IcyHttpException(head.statusCode, current, "more than $maxRedirects redirects")
                }
                current = UrlTools.resolve(current, location)
                continue
            }

            throw IcyHttpException(
                head.statusCode,
                current,
                "server answered ${head.statusCode} (${head.statusLine})",
            )
        }
    }

    private fun connect(url: String, headers: Map<String, String>): Socket {
        val uri = UrlTools.parse(url)
        val host = uri.host ?: throw IcyHttpException(0, url, "URL ohne Host: $url")
        val secure = uri.scheme.equals("https", ignoreCase = true)
        val defaultPort = if (secure) 443 else 80
        val port = if (uri.port > 0) uri.port else defaultPort

        var socket: Socket = Socket()
        try {
            socket.soTimeout = readTimeoutMs
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            if (secure) {
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = factory.createSocket(socket, host, port, true) as SSLSocket
                ssl.soTimeout = readTimeoutMs
                ssl.startHandshake()
                socket = ssl
            }

            val request = buildRequest(uri, host, port, defaultPort, headers)
            val out: OutputStream = socket.getOutputStream()
            out.write(request.toByteArray(Charsets.ISO_8859_1))
            out.flush()
            return socket
        } catch (e: IOException) {
            closeQuietly(socket)
            throw e
        }
    }

    private fun buildRequest(
        uri: URI,
        host: String,
        port: Int,
        defaultPort: Int,
        headers: Map<String, String>,
    ): String {
        val target = buildString {
            append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            uri.rawQuery?.let { append('?').append(it) }
        }
        val merged = LinkedHashMap<String, String>()
        merged["User-Agent"] = userAgent
        merged["Accept"] = "*/*"
        merged["Icy-MetaData"] = "1" // ohne diesen Header liefern viele Sender keine Titel
        merged["Connection"] = "close"
        merged.putAll(extraHeaders)
        merged.putAll(headers)
        return buildString {
            append("GET ").append(target).append(" HTTP/1.1\r\n")
            append("Host: ").append(host)
            if (port != defaultPort) append(':').append(port)
            append("\r\n")
            merged.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
            append("\r\n")
        }
    }

    companion object {
        /** Ehrlicher Namen — Senderbetreiber filtern unbekannte/leere User-Agents gern weg. */
        const val DEFAULT_USER_AGENT = "RadioGrab/0.1 (+https://github.com/AndrexTheDev/RadioGrab)"

        private val REDIRECT_CODES = setOf(300, 301, 302, 303, 305, 307, 308)
    }
}

/** Antwort mit unerwartetem Status (4xx/5xx) oder kaputter Weiterleitung. */
class IcyHttpException(
    val statusCode: Int,
    val url: String,
    message: String,
    /**
     * Ursache, wenn die Ausnahme eine andere umhüllt (z. B. ein abgerissener Socket). Ohne sie
     * bleibt im Fehlerbericht nur der Text — und der sagt selten, *wo* es klemmt.
     */
    cause: Throwable? = null,
) : IOException(message, cause)

/** Der Sender liefert ein Format, das der MP3-Pfad nicht verarbeiten kann (z. B. HLS). */
class UnsupportedStreamException(message: String) : IOException(message)

/** URL-Hilfen — klein gehalten, aber mit den Fällen, die im Radioalltag auftreten. */
internal object UrlTools {

    /** Ergänzt ein fehlendes Schema (`stream.example:8000/jazz` → `http://…`). */
    fun normalize(url: String): String {
        val trimmed = url.trim()
        require(trimmed.isNotEmpty()) { "empty URL" }
        val lower = trimmed.lowercase()
        return when {
            lower.startsWith("http://") || lower.startsWith("https://") -> trimmed
            lower.startsWith("//") -> "http:$trimmed"
            else -> "http://$trimmed"
        }
    }

    @Throws(IOException::class)
    fun parse(url: String): URI {
        val normalized = normalize(url)
        return try {
            URI(normalized)
        } catch (e: URISyntaxException) {
            throw IcyHttpException(0, normalized, "ungültige URL '$url': ${e.message}", cause = e)
        }
    }

    /** Löst eine (auch relative) `Location`-Angabe gegen [baseUrl] auf. */
    fun resolve(baseUrl: String, location: String): String {
        val base = parse(baseUrl)
        return try {
            base.resolve(location.trim()).toString()
        } catch (e: IllegalArgumentException) {
            throw IcyHttpException(0, baseUrl, "ungültige Weiterleitung '$location': ${e.message}", cause = e)
        }
    }
}

internal fun closeQuietly(closeable: Closeable?) {
    try {
        closeable?.close()
    } catch (_: IOException) {
        // bewusst ignoriert: Aufräumen darf nie eine Aufnahme verhindern
    }
}
