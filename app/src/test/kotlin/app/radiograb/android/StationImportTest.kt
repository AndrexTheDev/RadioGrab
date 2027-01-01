package app.radiograb.android

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream

/**
 * Ebene **L1** (`docs/12`): Senderlisten-Import über SAF (`StationImport`).
 *
 * Der Import ist die einzige Stelle, an der eine **fremde** Datei den Bestand verändert: BOM,
 * Windows-Zeilenenden, PLS statt M3U, HLS-Manifest, Riesendatei. Was der Parser im Kern nicht kennt,
 * muss hier abgefangen werden — sonst steht der Nutzer nach dem Import vor einer Liste, die er nicht
 * mehr aufräumen kann.
 */
@RunWith(RobolectricTestRunner::class)
class StationImportTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Legt eine „gewählte Datei“ an, die der ContentResolver dann liefert. */
    private fun datei(inhalt: String, name: String = "sender.m3u"): Uri {
        val uri = Uri.parse("content://test/$name")
        shadowOf(context.contentResolver)
            .registerInputStream(uri, ByteArrayInputStream(inhalt.toByteArray(Charsets.UTF_8)))
        return uri
    }

    @Test
    fun m3u_mit_namen_wird_gelesen() {
        val uri = datei(
            """
            #EXTM3U
            #EXTINF:-1,DRS 3
            https://example.invalid/drs3.mp3
            #EXTINF:-1,WDR 5
            https://example.invalid/wdr5.mp3
            """.trimIndent(),
        )

        val ergebnis = StationImport.read(context, uri)
        assertNotNull("Datei ist lesbar, Ergebnis darf nicht null sein", ergebnis)
        assertEquals(2, ergebnis!!.stations.size)
        assertEquals("DRS 3", ergebnis.stations[0].name)
        assertEquals("https://example.invalid/wdr5.mp3", ergebnis.stations[1].streamUrl)
        assertFalse(ergebnis!!.isEmpty)
    }

    @Test
    fun byte_order_mark_wird_entfernt() {
        // Windows-Editoren schreiben das BOM gern vor die erste Zeile — ohne Abstreifen wäre
        // „#EXTM3U“ kein Kommentar mehr und der erste Eintrag kaputt.
        val uri = datei("\uFEFF#EXTM3U\nhttps://example.invalid/a.mp3\n")

        val ergebnis = StationImport.read(context, uri)
        assertEquals(1, ergebnis?.stations?.size)
        assertEquals("https://example.invalid/a.mp3", ergebnis?.stations?.first()?.streamUrl)
    }

    @Test
    fun die_obergrenze_an_sendern_greift() {
        val viele = buildString {
            appendLine("#EXTM3U")
            repeat(50) { appendLine("https://example.invalid/$it.mp3") }
        }
        val uri = datei(viele)

        val ergebnis = StationImport.read(context, uri, limit = 5)
        assertEquals(5, ergebnis?.stations?.size)
        assertTrue("übersprungene Einträge müssen gezählt werden", (ergebnis?.truncated ?: 0) > 0)
    }

    @Test
    fun eine_hls_segmentliste_ist_keine_senderliste() {
        val uri = datei(
            """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXTINF:10,
            https://example.invalid/segment1.ts
            """.trimIndent(),
        )

        val ergebnis = StationImport.read(context, uri)
        assertTrue("HLS-Manifest muss erkannt werden", ergebnis?.hls == true)
        assertTrue("und keine Sender liefern", ergebnis!!.stations.isEmpty())
    }

    @Test
    fun eine_zu_grosse_datei_wird_abgelehnt_statt_geladen() {
        // 512 KB Grenze: Eine versehentlich gewählte Riesendatei darf nicht den Speicher füllen.
        val riesig = "#EXTM3U\n" + "https://example.invalid/x.mp3\n".repeat(30_000)
        val uri = datei(riesig)

        assertNull(StationImport.read(context, uri))
    }

    @Test
    fun eine_unlesbare_datei_liefert_null_statt_einer_ausnahme() {
        // Nichts registriert: `openInputStream` wirft — der Import darf daran nicht scheitern.
        assertNull(StationImport.read(context, Uri.parse("content://test/gibtsnicht.m3u")))
    }
}
