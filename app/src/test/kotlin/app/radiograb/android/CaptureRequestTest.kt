package app.radiograb.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.radiograb.capture.StationRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Ebene **L1** (`docs/12`): die gemerkte Aufnahme-Anfrage für den user-initiated Job.
 *
 * Das ist der Weg, auf dem ein **Zeitplan** ab Android 14 ohne die 6-h-Grenze aufnimmt (G3/G6):
 * Der Alarm merkt die Absicht auf der Platte, das System startet den Job später — und zwischen
 * beiden Vorgängen kann der Prozess sterben. Geht die Anfrage verloren, startet nichts; bleibt sie
 * liegen, nimmt die App **zweimal** auf.
 */
@RunWith(RobolectricTestRunner::class)
class CaptureRequestTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val sender = StationRef(
        uuid = "drs3",
        name = "DRS 3",
        streamUrl = "https://example.invalid/drs3.mp3",
    )

    @Test
    fun ohne_anfrage_gibt_es_nichts_zu_starten() {
        assertNull(CaptureRequest.take(context))
    }

    @Test
    fun die_anfrage_traegt_sender_zeitbudget_und_zeitplan() {
        CaptureRequest.save(context, sender, stopAfterMs = 90 * 60_000L, scheduleLabel = "Mo–Fr 07:30, 1 h 30 min")

        val pending = CaptureRequest.take(context)
        assertEquals(sender, pending?.station)
        assertEquals(90 * 60_000L, pending?.stopAfterMs)
        assertEquals("Mo–Fr 07:30, 1 h 30 min", pending?.scheduleLabel)
    }

    @Test
    fun eine_anfrage_startet_genau_einmal() {
        CaptureRequest.save(context, sender, stopAfterMs = 0L)

        // Der Job nimmt sie — danach darf ein zweiter Start nicht noch einmal aufnehmen.
        assertEquals("DRS 3", CaptureRequest.take(context)?.station?.name)
        assertNull("zweites `take` muss leer sein", CaptureRequest.take(context))
    }

    @Test
    fun ein_abgelehnter_job_laesst_sich_zuruecknehmen() {
        CaptureRequest.save(context, sender, stopAfterMs = 0L)
        CaptureRequest.clear(context)

        assertNull(CaptureRequest.take(context))
    }

    @Test
    fun ein_fehlender_name_faellt_auf_die_adresse_zurueck() {
        // So könnte es nach einem Formatwechsel oder einem halb geschriebenen Eintrag aussehen:
        // lieber mit der Adresse als Sender starten als gar nicht.
        context.getSharedPreferences("radiograb_pending_capture", Context.MODE_PRIVATE)
            .edit()
            .putString("url", "https://example.invalid/nur-url.mp3")
            .commit()

        val pending = CaptureRequest.take(context)
        assertEquals("https://example.invalid/nur-url.mp3", pending?.station?.streamUrl)
        assertEquals("https://example.invalid/nur-url.mp3", pending?.station?.name)
    }
}
