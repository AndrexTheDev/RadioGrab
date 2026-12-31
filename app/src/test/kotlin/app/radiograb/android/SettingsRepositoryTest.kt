package app.radiograb.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.radiograb.capture.SplitMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.ZoneId

/**
 * Einstellungen auf der JVM (Ebene **L1**, `docs/12`).
 *
 * Warum das zählt: Diese Werte entscheiden, **wie geschnitten wird** und ob Daten das Gerät
 * verlassen (Cover-Suche, LAN-Code). Ein kaputter Schlüssel oder ein fehlender Klemmer fällt sonst
 * erst als „warum ist meine Aufnahme 180 Minuten lang?“ beim Nutzer auf.
 */
@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun standardwerte_sind_die_dokumentierten() {
        val s = SettingsRepository(context).load()

        assertEquals(SplitMode.METADATA_AND_SILENCE, s.splitMode)
        assertTrue("Sendungen als eine Datei", s.detectShows)
        assertTrue("Nachlauf abtrennen", s.splitShowTail)
        assertTrue("Stations-API an", s.useStationApi)
        assertTrue("Cover einbetten", s.embedCover)
        assertEquals(15, s.fixedIntervalMinutes)
        assertEquals(0, s.silencePrepadMs)
        assertEquals(0, s.silencePostpadMs)
        assertTrue("Export in den Musikordner an", s.exportToMediaStore)
        assertFalse("SAF-Export ohne Ordner aus", s.exportToSaf)
        assertFalse("langer Aufnahmejob nur auf Wunsch", s.longCapture)
        assertFalse("Cover-Suche verlässt das Gerät — standardmäßig aus", s.useCoverLookup)
        assertEquals("LAN offen, solange kein Code gesetzt ist", "", s.lanToken)
    }

    @Test
    fun aenderung_ueberlebt_eine_neue_instanz_und_steht_im_state() {
        val repo = SettingsRepository(context)
        repo.update { it.copy(detectShows = false, longCapture = true, lanToken = "1234567890abcdef") }

        // Der laufende Zustand (Grundlage der Oberfläche) …
        assertEquals(false, repo.state.value.detectShows)
        assertEquals(true, repo.state.value.longCapture)

        // … und die nächste Instanz nach einem App-Neustart.
        val neu = SettingsRepository(context).load()
        assertFalse(neu.detectShows)
        assertTrue(neu.longCapture)
        assertEquals("1234567890abcdef", neu.lanToken)
    }

    @Test
    fun werte_werden_auf_den_erlaubten_bereich_geklemmt() {
        SettingsRepository(context).update {
            it.copy(fixedIntervalMinutes = 9_999, silencePrepadMs = -500, silencePostpadMs = 9_999)
        }

        val s = SettingsRepository(context).load()
        assertEquals("Intervall höchstens 180 min", 180, s.fixedIntervalMinutes)
        assertEquals("Vorlauf nicht negativ", 0, s.silencePrepadMs)
        assertEquals("Nachlauf höchstens 2 s", 2_000, s.silencePostpadMs)
    }

    @Test
    fun unbekannter_schnittmodus_faellt_auf_den_standard_zurueck() {
        // So sähe es aus, wenn eine neuere Version einen Modus schreibt und der Nutzer zurückgeht:
        // Die App darf davon nicht beim Start sterben (`SplitMode.valueOf` würde werfen).
        context.getSharedPreferences("radiograb_settings", Context.MODE_PRIVATE)
            .edit().putString("split_mode", "GIBT_ES_NICHT").commit()

        assertEquals(SplitMode.METADATA_AND_SILENCE, SettingsRepository(context).load().splitMode)
    }

    @Test
    fun einstellungen_werden_zur_schnittregel() {
        val repo = SettingsRepository(context)
        repo.update {
            it.copy(
                fixedIntervalMinutes = 30,
                silencePrepadMs = 250,
                silencePostpadMs = 750,
                detectShows = false,
            )
        }

        val policy = repo.toPolicy(ZoneId.of("Europe/Zurich"))
        assertEquals(30 * 60_000L, policy.fixedIntervalMs)
        assertEquals(250L, policy.silencePrepadMs)
        assertEquals(750L, policy.silencePostpadMs)
        assertFalse(policy.detectShows)
        assertEquals(ZoneId.of("Europe/Zurich"), policy.zone)
    }
}
