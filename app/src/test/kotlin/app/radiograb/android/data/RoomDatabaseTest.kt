package app.radiograb.android.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Ebene **L1** (`docs/12`): Room auf der JVM, ohne Emulator.
 *
 * Diese Tests decken genau das ab, was bei einem Schema-Fehler oder einer falschen `@Query` bricht
 * und was ein Compose-Smoke-Test **nicht** sieht: Der Start blinkt kurz, die Datenbank öffnet, eine
 * Abfrage wirft `IllegalStateException` — im Emulator wäre das nur ein Absturz, hier eine Zeile
 * Fehlermeldung. Vorher war die gesamte Persistenz ungetestet.
 *
 * Bewusst eine In-Memory-Datenbank: kein Aufräumen nötig, und der Test kann nicht an einer alten
 * Datei aus einem früheren Lauf hängen bleiben.
 */
@RunWith(RobolectricTestRunner::class)
class RoomDatabaseTest {

    private lateinit var db: RadioGrabDatabase

    @Before
    fun aufbau() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            RadioGrabDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun abbruch() {
        db.close()
    }

    @Test
    fun aufnahme_wird_gespeichert_und_wieder_gelesen() = runBlocking {
        val entity = RecordingEntity(
            path = "DRS 3/2026-12-24 22:05 DRS 3.mp3",
            station = "DRS 3",
            title = "Nachtmusik",
            sizeBytes = 12_345,
            recordedAtMs = 1_700_000_000_000,
        )
        db.recordings().upsert(entity)

        val geladen = db.recordings().byPath(entity.path)
        assertEquals("DRS 3", geladen?.station)
        assertEquals(12_345L, geladen?.sizeBytes)
        assertEquals(1, db.recordings().all().size)
        // Zweiter Upsert auf denselben Pfad ersetzt, statt zu verdoppeln (Primärschlüssel = Pfad).
        db.recordings().upsert(entity.copy(title = "Nachtmusik (neu)"))
        assertEquals(1, db.recordings().all().size)
        assertEquals("Nachtmusik (neu)", db.recordings().byPath(entity.path)?.title)
    }

    @Test
    fun abspielen_zaehlt_mit_und_position_bleibt_erhalten() = runBlocking {
        val pfad = "WDR 5/2026-12-25 07:30 WDR 5.mp3"
        db.recordings().upsert(RecordingEntity(path = pfad))

        db.recordings().markPlayed(pfad, 1_000)
        db.recordings().markPlayed(pfad, 2_000)
        db.recordings().savePosition(pfad, 90_000, 2_000)

        val zeile = db.recordings().byPath(pfad)
        assertEquals(2, zeile?.playCount)
        assertEquals(2_000L, zeile?.lastPlayedAtMs)
        assertEquals(90_000L, zeile?.positionMs)
    }

    @Test
    fun verschieben_in_die_quarantaene_behaelt_zaehler_und_export() = runBlocking {
        val alt = "DRS 3/aufnahme.mp3"
        val neu = "_quarantine/DRS 3/aufnahme.mp3"
        db.recordings().upsert(
            RecordingEntity(path = alt, playCount = 3, exportedAtMs = 42, positionMs = 5_000),
        )

        db.recordings().movePath(alt, neu)

        assertNull("alter Pfad ist weg", db.recordings().byPath(alt))
        val verschoben = db.recordings().byPath(neu)
        assertEquals(3, verschoben?.playCount)
        assertEquals(42L, verschoben?.exportedAtMs)
        assertEquals(5_000L, verschoben?.positionMs)
    }

    @Test
    fun veraltete_pfade_werden_in_einem_rutsch_geloescht() = runBlocking {
        listOf("a.mp3", "b.mp3", "c.mp3").forEach { db.recordings().upsert(RecordingEntity(path = it)) }

        db.recordings().deletePaths(listOf("a.mp3", "c.mp3"))

        assertEquals(listOf("b.mp3"), db.recordings().all().map { it.path })
    }

    @Test
    fun verlauf_sortiert_neu_nach_alt_und_prunt_auf_die_juengsten() = runBlocking {
        val dao = db.sessions()
        dao.insert(sitzung("DRS 3", start = 100, ende = 200, grund = "Nutzer hat gestoppt"))
        dao.insert(sitzung("WDR 5", start = 300, ende = 400, grund = "Zeitbudget erschöpft"))
        dao.insert(sitzung("DRS 3", start = 500, ende = 600, grund = "stream ended"))

        val verlauf = dao.recent()
        assertEquals(listOf(500L, 300L, 100L), verlauf.map { it.startedAtMs })
        assertEquals(2, dao.forStation("DRS 3").size)

        dao.prune(keep = 2)
        // Behalten werden die beiden jüngsten — der älteste Eintrag fällt weg.
        assertEquals(listOf(500L, 300L), dao.recent().map { it.startedAtMs })
    }

    @Test
    fun datenbank_steht_auf_version_vier() = runBlocking {
        // `sessions.scheduleLabel` und `recordings.positionMs` sind angekommen: Wird die Version
        // erhöht, ohne die Entities mitzuziehen, fällt es hier auf, nicht erst auf dem Gerät.
        assertEquals(4, db.openHelper.readableDatabase.version)
        assertTrue(db.recordings().all().isEmpty())
    }

    private fun sitzung(station: String, start: Long, ende: Long, grund: String) = SessionEntity(
        stationName = station,
        streamUrl = "https://example.invalid/$station",
        startedAtMs = start,
        endedAtMs = ende,
        files = 1,
        bytes = 1_000,
        endReason = grund,
        scheduleLabel = null,
    )
}
