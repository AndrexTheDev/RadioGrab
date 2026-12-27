package app.radiograb.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * „Needs review“: Wann ist eine Aufnahme in der Liste nicht brauchbar beschriftet?
 *
 * Die Regel ist absichtlich streng auf **fehlende** Angaben beschränkt — ein Fehlalarm schickt den
 * Nutzer in 200 Dateien, die in Ordnung sind.
 */
class ReviewHeuristicTest {

    @Test
    fun `ohne Tag ist immer zu pruefen`() {
        assertTrue(ReviewHeuristic.assess(null, station = "Radio Beispiel"))
    }

    @Test
    fun `leerer Titel ist zu pruefen`() {
        assertTrue(ReviewHeuristic.assess(TrackTags.Tags(artist = "Miles Davis"), station = null))
    }

    @Test
    fun `Titel gleich Sendername ist zu pruefen`() {
        val tags = TrackTags.Tags(title = "Radio Beispiel", station = "Radio Beispiel")
        assertTrue(ReviewHeuristic.assess(tags, station = "Radio Beispiel"))
    }

    @Test
    fun `weder Kuenstler noch Sender ist zu pruefen`() {
        assertTrue(ReviewHeuristic.assess(TrackTags.Tags(title = "Irgendwas"), station = null))
    }

    @Test
    fun `normaler Titel mit Kuenstler ist in Ordnung`() {
        val tags = TrackTags.Tags(title = "So What", artist = "Miles Davis", station = "Radio Beispiel")
        assertFalse(ReviewHeuristic.assess(tags, station = "Radio Beispiel"))
    }

    @Test
    fun `Sender ohne Titelangaben ist kein Fehler`() {
        // Feste Intervallteilung: Titel = Zeitfenster, kein Künstler, aber der Sender ist bekannt.
        val tags = TrackTags.Tags(title = "13:45–14:00", station = "Radio Beispiel")
        assertFalse(ReviewHeuristic.assess(tags, station = "Radio Beispiel"))
    }
}
