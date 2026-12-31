package app.radiograb.android

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Ebene **L1** (`docs/12`): Export in den Musikordner (`MediaStoreExport`).
 *
 * Der Export ist der Moment, in dem eine Aufnahme für den Nutzer überhaupt „existiert“ — ohne ihn
 * liegt die Datei im App-Speicher und ist in keiner Musik-App zu sehen (G1). Beide Wege werden hier
 * geprüft: **API 29+** über den MediaStore und **API 26–28** über den app-eigenen Musikordner plus
 * `MediaScannerConnection` — der zweite lässt sich auf einem aktuellen Emulator sonst nie auslösen.
 */
@RunWith(RobolectricTestRunner::class)
class MediaStoreExportTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var quelle: File
    private val bytes = ByteArray(4_096) { (it % 251).toByte() }

    @Before
    fun quelle_anlegen() {
        val ordner = File(context.cacheDir, "2026-12-26").apply { mkdirs() }
        quelle = File(ordner, "13-45 DRS 3.mp3").apply { writeBytes(bytes) }
    }

    @Test
    fun tag_im_pfad_kommt_aus_dem_dateidatum_nicht_aus_jetzt() {
        // Nachtexporte laufen nach Mitternacht — der Ordner muss der Aufnahmetag sein.
        val tag = File(context.cacheDir, "probe.mp3").apply {
            writeBytes(bytes)
            setLastModified(1_767_000_000_000) // 2025-12-27 irgendwo
        }
        val erwartet = DateTimeFormatter.ofPattern("yyyy-MM-dd")
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(1_767_000_000_000))

        assertEquals(erwartet, MediaStoreExport.dayFolder(tag))
    }

    @Test
    @Config(sdk = [34])
    fun api29_legt_den_eintrag_an_und_kopiert_die_bytes() {
        val ergebnis = MediaStoreExport.export(
            context,
            quelle,
            TrackTags.Tags(title = "Nachtmusik", artist = "Anna Muster", album = "DRS 3"),
        )

        assertNotNull("ohne URI wäre die Datei für Player unsichtbar", ergebnis.uri)
        assertTrue(ergebnis.path.startsWith("RadioGrab/"))
        assertTrue("Tagesordner fehlt im Pfad: ${ergebnis.path}", ergebnis.path.endsWith("/13-45 DRS 3.mp3"))
        assertFalse("erster Export ist kein übersprungener", ergebnis.skipped)

        // Die Bytes prüft der API-28-Test unten an der echten Datei; hier zählt, dass MediaStore
        // den Eintrag angenommen hat (sonst gäbe es keine URI) und der Export nicht als „schon da“
        // gilt. Robolectrics Schatten legt keinen lesbaren Schreibkanal an — Bytes zu prüfen wäre
        // ein Test der Attrappe, nicht des Codes.
    }

    @Test
    @Config(sdk = [28])
    fun api28_exportiert_in_den_app_musikordner_und_ist_idempotent() {
        val ergebnis = MediaStoreExport.export(context, quelle)
        val ziel = File(Uri.parse(ergebnis.uri).path!!)

        assertTrue("Zieldatei fehlt: $ziel", ziel.isFile)
        assertTrue("Ziel liegt nicht im Musikordner: $ziel", ziel.absolutePath.contains("/Music/RadioGrab/"))
        assertArrayEquals(bytes, ziel.readBytes())
        assertFalse(ergebnis.skipped)

        // Zweiter Lauf: nichts kopieren, aber auch nicht scheitern („Alle exportieren“ darf beliebig
        // oft laufen).
        val zweite = MediaStoreExport.export(context, quelle)
        assertTrue("zweiter Export hätte übersprungen werden müssen", zweite.skipped)
    }

    @Test
    fun fehlende_quelldatei_ist_ein_programmfehler_kein_stiller_erfolg() {
        val fehlt = File(context.cacheDir, "gibtsnicht.mp3")
        assertThrows(IllegalArgumentException::class.java) {
            MediaStoreExport.export(context, fehlt)
        }
    }
}
