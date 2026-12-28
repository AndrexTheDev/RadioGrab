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

    private lateinit var root: File
    private lateinit var server: LanServer
    private var port = 0

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(context.cacheDir, "lan-test-${System.nanoTime()}").apply { mkdirs() }
        File(root, "tag").mkdirs()
        File(root, "tag/12-00 Test - Titel.mp3").writeBytes(ByteArray(32) { (it + 1).toByte() })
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
        val (code, body) = get("/tag/12-00%20Test%20-%20Titel.mp3")
        assertEquals(200, code)
        assertTrue("Bytes kommen an", body.isNotEmpty())
    }

    @Test
    fun pfad_ausserhalb_wird_abgewiesen() {
        val (code, _) = get("/../../etc/hosts")
        assertTrue("Status war $code", code == 403 || code == 404)
    }
}
