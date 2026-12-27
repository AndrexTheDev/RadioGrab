package app.radiograb.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.zip.ZipInputStream

/**
 * Der LAN-Server über den **echten Socket** — nicht nur die reinen Helfer.
 *
 * Warum das wichtig ist: `LanServerTest` prüft Pfadauflösung und `Range`-Parsing, aber nicht, ob
 * Statuszeilen, Header und Bytes tatsächlich so herausgehen, wie ein Browser sie erwartet. Der
 * Server hat keine Android-Abhängigkeiten, also läuft er hier direkt im JVM-Test — inklusive
 * `Range` (sonst springt kein Player) und ZIP-Download.
 */
class LanServerHttpTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: LanServer
    private var port = 0

    @Before
    fun setUp() {
        val root = temp.newFolder("RadioGrab")
        File(root, "tag").mkdirs()
        File(root, "tag").resolve("13-45 Test - Titel.mp3")
            .writeBytes(ByteArray(64) { (it + 1).toByte() })
        File(root, "tag").resolve("13-45 Test - Titel.cue").writeText("TITLE \"x\"")
        port = freePort()
        server = LanServer(root = root, port = port, workDir = File(temp.root, "zip"))
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    /** Rohe HTTP-Anfrage; liefert Statuszeile und Kopfzeilen plus die restlichen Bytes. */
    private fun request(raw: String): Pair<Map<String, String>, ByteArray> {
        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().run {
                write(raw.toByteArray(Charsets.ISO_8859_1))
                flush()
            }
            val input = socket.getInputStream()
            val reader = BufferedReader(InputStreamReader(input, Charsets.ISO_8859_1))
            val statusLine = reader.readLine() ?: error("keine Antwort")
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] =
                    line.substring(idx + 1).trim()
            }
            headers["__status"] = statusLine
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            val body = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(body, read, length - read)
                if (n < 0) break
                read += n
            }
            return headers to body.copyOf(read)
        }
    }

    @Test
    fun `Index listet die Aufnahmen`() {
        val (headers, body) = request("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertTrue(headers.getValue("__status").startsWith("HTTP/1.1 200"))
        assertTrue(headers.getValue("content-type").startsWith("text/html"))
        val html = String(body, Charsets.UTF_8)
        assertTrue("Datei in der Liste", html.contains("13-45%20Test%20-%20Titel.mp3") || html.contains("13-45 Test - Titel.mp3"))
        assertTrue("ZIP-Link", html.contains("/zip"))
    }

    @Test
    fun `Datei wird vollstaendig ausgeliefert`() {
        val path = "/tag/" + "13-45%20Test%20-%20Titel.mp3"
        val (headers, body) = request("GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertTrue(headers.getValue("__status").startsWith("HTTP/1.1 200"))
        assertEquals("audio/mpeg", headers["content-type"])
        assertEquals(64, body.size)
        assertEquals(1, body[0].toInt())
        assertEquals(64, body[63].toInt())
    }

    @Test
    fun `Range-Anfrage liefert 206 mit Content-Range`() {
        val path = "/tag/" + "13-45%20Test%20-%20Titel.mp3"
        val (headers, body) = request(
            "GET $path HTTP/1.1\r\nHost: localhost\r\nRange: bytes=10-13\r\n\r\n",
        )
        assertTrue(headers.getValue("__status").startsWith("HTTP/1.1 206"))
        assertEquals("bytes 10-13/64", headers["content-range"])
        assertEquals(4, body.size)
        assertEquals(11, body[0].toInt()) // Byte 10 der Datei (Werte starten bei 1)
    }

    @Test
    fun `Pfad ausserhalb des Ordners wird abgewiesen`() {
        val (headers, _) = request("GET /../../etc/passwd HTTP/1.1\r\nHost: localhost\r\n\r\n")
        val status = headers.getValue("__status")
        assertTrue("Status war $status", status.contains(" 403 ") || status.contains(" 404 "))
    }

    @Test
    fun `nur GET und HEAD`() {
        val (headers, body) = request("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n")
        assertTrue(headers.getValue("__status").startsWith("HTTP/1.1 405"))
        assertTrue(String(body, Charsets.UTF_8).contains("GET/HEAD"))
    }

    @Test
    fun `HEAD liefert Kopfzeilen ohne Inhalt`() {
        val path = "/tag/" + "13-45%20Test%20-%20Titel.mp3"
        val (headers, body) = request("HEAD $path HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertTrue(headers.getValue("__status").startsWith("HTTP/1.1 200"))
        assertEquals(0, body.size)
    }

    @Test
    fun `ZIP-Download ist ein echtes Archiv`() {
        val (headers, body) = request("GET /zip HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertTrue(headers.getValue("__status").startsWith("HTTP/1.1 200"))
        assertEquals("application/zip", headers["content-type"])
        assertTrue(headers["content-disposition"].orEmpty().contains("attachment"))
        val entries = mutableListOf<String>()
        ZipInputStream(body.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries += entry.name
            }
        }
        assertTrue("Einträge: $entries", entries.contains("tag/13-45 Test - Titel.mp3"))
    }
}
