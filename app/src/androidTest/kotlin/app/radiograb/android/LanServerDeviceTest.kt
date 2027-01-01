package app.radiograb.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

/**
 * LAN-Server auf einem echten Android-Gerät (`docs/07` § 5).
 *
 * Der JVM-Test (`LanServerHttpTest`) prüft dieselben Antworten ohne Android. Warum dann noch einer?
 * Weil auf dem Gerät andere Dinge gelten: Netzwerk-Berechtigungen, die App-Sandbox als Wurzel und
 * die Frage, ob ein Server-Socket im App-Prozess überhaupt erreichbar ist. Das ist genau der Teil,
 * den „funktioniert bei mir“ gern übersieht.
 *
 * Läuft **nicht** in der CI (kein Emulator), wird dort aber kompiliert.
 */
@RunWith(AndroidJUnit4::class)
class LanServerDeviceTest {

    /** Ein echter Tagesordner (ISO-Datum) — nur daraus baut `DayExport` Manifest, M3U und ZIP. */
    private val TAG = "2026-12-26"

    private lateinit var root: File
    private lateinit var server: LanServer
    private var port = 0

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(context.cacheDir, "lan-test-${System.nanoTime()}").apply { mkdirs() }
        // Der Tagesordner heißt wie ein Datum — `/day/<tag>.m3u` und `/zip/<tag>` parsen ihn.
        File(root, TAG).mkdirs()
        File(root, "$TAG/12-00 Test - Titel.mp3").writeBytes(ByteArray(32) { (it + 1).toByte() })
        port = ServerSocket(0).use { it.localPort }
        server = LanServer(root = root, port = port, workDir = File(root, "zip"))
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
        root.deleteRecursively()
    }

    private fun get(path: String): Pair<Int, String> {
        val connection = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        connection.requestMethod = "GET"
        val code = connection.responseCode
        val body = (if (code < 400) connection.inputStream else connection.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        connection.disconnect()
        return code to body
    }

    @Test
    fun liste_ist_abrufbar() {
        val (code, body) = get("/")
        assertEquals(200, code)
        assertTrue("Datei in der Liste", body.contains("12-00"))
    }

    @Test
    fun datei_wird_ausgeliefert() {
        val (code, body) = get("/$TAG/12-00%20Test%20-%20Titel.mp3")
        assertEquals(200, code)
        assertTrue("Bytes kommen an", body.isNotEmpty())
    }

    @Test
    fun pfad_ausserhalb_wird_abgewiesen() {
        val (code, _) = get("/../../etc/hosts")
        assertTrue("Status war $code", code == 403 || code == 404)
    }

    // ---------------------------------------------------------------- Tagesauslieferung (G10)

    @Test
    fun manifest_ist_json_und_zaehlt_den_tag() {
        val (code, body) = get("/manifest.json")
        assertEquals(200, code)
        // Bewusst nur Tageszahlen, keine Dateinamen: Das Manifest ist für Programme gedacht, die
        // „was gibt es?“ fragen, nicht für Namenslisten (die stehen in der M3U).
        assertTrue("kein JSON-Objekt: ${body.take(80)}", body.trimStart().startsWith("{\"days\":["))
        assertTrue("Tag fehlt: $body", body.contains(TAG))
        assertTrue("Dateizahl fehlt: $body", body.contains("\"files\":1"))
        assertTrue("Summe fehlt: $body", body.contains("\"total\":"))
    }

    @Test
    fun tagesliste_ist_eine_abspielbare_m3u() {
        val (code, body) = get("/day/$TAG.m3u")
        assertEquals(200, code)
        assertTrue("M3U-Kopf fehlt: ${body.take(40)}", body.startsWith("#EXTM3U"))
        assertTrue("Datei fehlt in der Liste", body.contains("12-00"))
    }

    @Test
    fun zip_liefert_ein_archiv_mit_der_datei() {
        val (code, bytes) = getBytes("/zip/$TAG")
        assertEquals(200, code)
        assertTrue("kein ZIP-Kopf", bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())
        val alsText = String(bytes, Charsets.ISO_8859_1)
        assertTrue("Dateiname fehlt im Archiv", alsText.contains("12-00"))
    }

    // ---------------------------------------------------------------- Zugriffsschutz (G9)

    @Test
    fun ohne_code_kein_zugriff_auch_auf_vorhandene_dateien() {
        val geschuetztPort = ServerSocket(0).use { it.localPort }
        val geschuetzt = LanServer(
            root = root,
            port = geschuetztPort,
            workDir = File(root, "zip-geschuetzt"),
            token = "geheim",
        )
        geschuetzt.start()
        try {
            val basis = "http://127.0.0.1:$geschuetztPort"

            // Ohne Code: 401 — und zwar bevor der Pfad aufgelöst wird, sonst verrät die Antwort,
            // welche Dateien es gibt.
            val (ohne, _) = request("$basis/$TAG/12-00%20Test%20-%20Titel.mp3")
            assertEquals(401, ohne)

            // Mit Code in der Adresse: die Datei kommt.
            val (mit, _) = request("$basis/$TAG/12-00%20Test%20-%20Titel.mp3?t=geheim")
            assertEquals(200, mit)

            // Falscher Code hilft nicht.
            val (falsch, _) = request("$basis/?t=raten")
            assertEquals(401, falsch)
        } finally {
            geschuetzt.stop()
        }
    }

    /** Wie [get], aber für Binärdaten (ZIP) und beliebige Basis-Adressen. */
    private fun getBytes(path: String): Pair<Int, ByteArray> {
        val connection = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 10_000
        val code = connection.responseCode
        val bytes = (if (code < 400) connection.inputStream else connection.errorStream)
            ?.use { it.readBytes() } ?: ByteArray(0)
        connection.disconnect()
        return code to bytes
    }

    private fun request(url: String): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        val code = connection.responseCode
        (if (code < 400) connection.inputStream else connection.errorStream)
            ?.use { it.readBytes() }
        connection.disconnect()
        return code to ""
    }
}
