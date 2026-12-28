package app.radiograb.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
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
    private lateinit var root: File
    private var port = 0

    @Before
    fun setUp() {
        root = temp.newFolder("RadioGrab")
        File(root, "tag").mkdirs()
        File(root, "tag").resolve("13-45 Test - Titel.mp3")
            .writeBytes(ByteArray(64) { (it + 1).toByte() })
        File(root, "tag").resolve("13-45 Test - Titel.cue").writeText("TITLE \"x\"")
        // Ein Tagesordner für ZIP-je-Tag, M3U und Manifest.
        File(root, "2026-12-26").mkdirs()
        File(root, "2026-12-26").resolve("20-00 Test - Show.mp3").writeBytes(ByteArray(16) { 7 })
        port = freePort()
        server = LanServer(root = root, port = port, workDir = File(temp.root, "zip"))
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    /**
     * Rohe HTTP-Anfrage; liefert Kopfzeilen (inklusive `__status`) und die Nutzdaten.
     *
     * Bewusst **byteweise** statt über einen `BufferedReader`: Der puffert voraus und würde die
     * ersten Bytes der Nutzdaten verschlucken. Der Server schließt die Verbindung nach jeder
     * Antwort (`Connection: close`), deshalb liest man bis EOF und trennt dann am Leerzeilen-Ende.
     */
    private fun request(raw: String, toPort: Int = port): Pair<Map<String, String>, ByteArray> {
        Socket(InetAddress.getLoopbackAddress(), toPort).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().run {
                write(raw.toByteArray(Charsets.ISO_8859_1))
                flush()
            }
            val all = socket.getInputStream().readBytes()
            val separator = findHeaderEnd(all)
            val head = String(all, 0, separator.first, Charsets.ISO_8859_1)
            val body = all.copyOfRange(separator.second, all.size)
            val lines = head.split("\r\n")
            val headers = LinkedHashMap<String, String>()
            headers["__status"] = lines.firstOrNull().orEmpty()
            lines.drop(1).forEach { line ->
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] =
                        line.substring(idx + 1).trim()
                }
            }
            return headers to body
        }
    }

    /** Index des doppelten Zeilenumbruchs: (letztes Kopf-Byte, erstes Nutzdaten-Byte). */
    private fun findHeaderEnd(bytes: ByteArray): Pair<Int, Int> {
        for (i in 0 until bytes.size - 3) {
            if (bytes[i] == '\r'.code.toByte() && bytes[i + 1] == '\n'.code.toByte() &&
                bytes[i + 2] == '\r'.code.toByte() && bytes[i + 3] == '\n'.code.toByte()
            ) {
                return i to (i + 4)
            }
        }
        return bytes.size to bytes.size
    }

    @Test
    fun `ZIP je Tag enthaelt nur diesen Tag`() {
        val (headers, body) = request("GET /zip/2026-12-26 HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertTrue(headers.getValue("__status").startsWith("HTTP/1.1 200"))
        assertTrue(
            "Dateiname je Tag: ${headers["content-disposition"]}",
            headers["content-disposition"].orEmpty().contains("RadioGrab-2026-12-26.zip"),
        )
        val entries = mutableListOf<String>()
        ZipInputStream(body.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries += entry.name
            }
        }
        assertEquals(listOf("2026-12-26/20-00 Test - Show.mp3"), entries)
    }

    @Test
    fun `unbekannter Tag ist 404, nicht ein leeres Archiv`() {
        val (zip, _) = request("GET /zip/2026-01-01 HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertTrue(zip.getValue("__status").startsWith("HTTP/1.1 404"))
        val (m3u, _) = request("GET /day/2026-01-01.m3u HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertTrue(m3u.getValue("__status").startsWith("HTTP/1.1 404"))
    }

    @Test
    fun `M3U je Tag mit absoluten Adressen`() {
        val (headers, body) = request("GET /day/2026-12-26.m3u HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertTrue(headers.getValue("__status").startsWith("HTTP/1.1 200"))
        assertTrue("Typ: ${headers["content-type"]}", headers["content-type"].orEmpty().startsWith("audio/x-mpegurl"))
        val text = String(body, Charsets.UTF_8)
        assertTrue("#EXTM3U fehlt: $text", text.startsWith("#EXTM3U"))
        assertTrue("Adresse absolut: $text", text.contains("http://"))
        assertTrue("Datei in der Liste: $text", text.contains("20-00%20Test%20-%20Show.mp3"))
    }

    @Test
    fun `Manifest und Tagesuebersicht auf der Startseite`() {
        val (headers, body) = request("GET /manifest.json HTTP/1.1\r\nHost: localhost\r\n\r\n")
        assertTrue(headers.getValue("__status").startsWith("HTTP/1.1 200"))
        assertTrue(headers.getValue("content-type").startsWith("application/json"))
        val json = String(body, Charsets.UTF_8)
        assertTrue("Tag im Manifest: $json", json.contains("\"date\":\"2026-12-26\""))

        val (_, indexBody) = request("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n")
        val html = String(indexBody, Charsets.UTF_8)
        assertTrue("Tagesliste: $html", html.contains("Nach Tag"))
        assertTrue("ZIP-Link je Tag", html.contains("/zip/2026-12-26"))
        assertTrue("M3U-Link je Tag", html.contains("/day/2026-12-26.m3u"))
    }

    @Test
    fun `Zugriffsschutz verlangt den Code, in der Adresse oder als Kopfzeile`() {
        // Zweiter Server mit Code, gleicher Aufnahmeordner, eigener Port.
        val guardedPort = freePort()
        val guarded = LanServer(
            root = root,
            port = guardedPort,
            workDir = File(temp.root, "zip-guarded"),
            token = "geheim",
        )
        guarded.start()
        try {
            val file = "/tag/" + "13-45%20Test%20-%20Titel.mp3"
            val (denied, deniedBody) = request("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n", guardedPort)
            assertTrue(denied.getValue("__status").startsWith("HTTP/1.1 401"))
            assertTrue(
                "Hinweis statt Inhalt",
                String(deniedBody, Charsets.UTF_8).contains("Zugriffsschutz"),
            )
            // Ohne Code verrät der Server auch nicht, ob eine Datei existiert.
            val (fileDenied, _) = request("GET $file HTTP/1.1\r\nHost: localhost\r\n\r\n", guardedPort)
            assertTrue(fileDenied.getValue("__status").startsWith("HTTP/1.1 401"))

            val (wrong, _) = request("GET /?t=falsch HTTP/1.1\r\nHost: localhost\r\n\r\n", guardedPort)
            assertTrue(wrong.getValue("__status").startsWith("HTTP/1.1 401"))

            val (ok, body) = request("GET /?t=geheim HTTP/1.1\r\nHost: localhost\r\n\r\n", guardedPort)
            assertTrue(ok.getValue("__status").startsWith("HTTP/1.1 200"))
            val html = String(body, Charsets.UTF_8)
            assertTrue("Links tragen den Code mit: $html", html.contains("?t=geheim"))

            // Kopfzeile statt Adresse — für Player, die keine Query mitschicken.
            val (headered, _) = request(
                "GET /zip HTTP/1.1\r\nHost: localhost\r\nX-RadioGrab-Token: geheim\r\n\r\n",
                guardedPort,
            )
            assertTrue(headered.getValue("__status").startsWith("HTTP/1.1 200"))

            val (fileOk, fileBody) = request("GET $file?t=geheim HTTP/1.1\r\nHost: localhost\r\n\r\n", guardedPort)
            assertTrue(fileOk.getValue("__status").startsWith("HTTP/1.1 200"))
            assertEquals(64, fileBody.size)
        } finally {
            guarded.stop()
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
