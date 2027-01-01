package app.radiograb.android

import android.content.Context
import app.radiograb.capture.StationRef
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Ebene **L1** (`docs/12`): der „Prozess-Tod-Marker“ (`SessionMarker`).
 *
 * Er ist die einzige Information, die einen Systemabbruch überlebt. Ist er falsch, sieht der Nutzer
 * entweder **nie** „Fortsetzen?“ nach einem Abbruch (Aufnahme weg, ohne Hinweis) oder bei **jedem**
 * Start eine Karte für eine Sitzung, die längst sauber beendet wurde. Beides fällt auf Hardware nur
 * durch Zufall auf — hier in Millisekunden.
 */
@RunWith(RobolectricTestRunner::class)
class SessionMarkerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val sender = StationRef(
        uuid = "drs3",
        name = "DRS 3",
        streamUrl = "https://example.invalid/drs3.mp3",
    )

    @Test
    fun ohne_marker_gibt_es_nichts_anzubieten() {
        assertNull(SessionMarker.interrupted(context))
    }

    @Test
    fun nach_dem_start_gilt_die_sitzung_als_unterbrochen() {
        val vorher = System.currentTimeMillis()
        SessionMarker.markStarted(context, sender)

        val sitzung = SessionMarker.interrupted(context)
        assertNotNull("nach dem Start muss „Fortsetzen?“ möglich sein", sitzung)
        assertEquals(sender, sitzung!!.station)
        assertTrue(
            "Startzeit muss aus dem Start stammen (${sitzung.startedAtMs})",
            sitzung.startedAtMs in vorher..System.currentTimeMillis(),
        )
    }

    @Test
    fun ein_sauberer_stopp_raeumt_das_angebot_ab() {
        SessionMarker.markStarted(context, sender)
        SessionMarker.markStopped(context)

        assertNull("nach einem normalen Stop darf keine Karte mehr kommen", SessionMarker.interrupted(context))
    }

    @Test
    fun ein_neuer_start_ueberschreibt_den_alten() {
        SessionMarker.markStarted(context, sender)
        val zweiter = sender.copy(uuid = "wdr5", name = "WDR 5", streamUrl = "https://example.invalid/wdr5.mp3")
        SessionMarker.markStarted(context, zweiter)

        assertEquals("WDR 5", SessionMarker.interrupted(context)?.station?.name)
    }

    @Test
    fun ein_kaputter_sender_im_marker_wird_ignoriert() {
        // So sähe es nach einem abgebrochenen Schreibvorgang oder einer Formatänderung aus:
        // lieber nichts anbieten als beim Start an einer Ausnahme sterben.
        context.getSharedPreferences("radiograb_session", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("interrupted", true)
            .putString("station", "{\"kaputt\":")
            .putLong("started_at", 1_234L)
            .commit()

        assertNull(SessionMarker.interrupted(context))
    }

    @Test
    fun der_marker_ueberlebt_eine_neue_instanz_der_app() {
        SessionMarker.markStarted(context, sender)

        // Ein neuer Prozess liest dieselbe Ablage — genau das passiert nach einem System-Kill.
        val zweiterProzess = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("DRS 3", SessionMarker.interrupted(zweiterProzess)?.station?.name)
    }
}
