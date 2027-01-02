package app.radiograb.android

import app.radiograb.capture.CaptureEvent
import app.radiograb.capture.CutReason
import app.radiograb.capture.ParsedTitle
import app.radiograb.capture.ShowKind
import app.radiograb.capture.StationRef
import app.radiograb.capture.TrackFlags
import app.radiograb.capture.TrackInfo
import app.radiograb.capture.TrackResult
import app.radiograb.capture.TracklistEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Der gemeinsame Zustand von Dienst und Oberfläche (Ebene **L0/L1**).
 *
 * `CaptureStatus` ist ein Prozess-Singleton: Der Dienst schreibt, die Oberfläche liest. Was hier
 * falsch ankommt, sieht der Nutzer direkt — eine Aufnahme, die läuft und „Bereit“ anzeigt, oder ein
 * Dateizähler, der bei jedem Titel wieder bei null beginnt.
 *
 * Der Zustand lebt bewusst über Tests hinweg (es gibt kein `reset` in der Produktion), deshalb
 * prüfen die Tests **Änderungen** statt absoluter Werte.
 */
class CaptureStatusTest {

    private val station = StationRef(uuid = "uuid", name = "DRS 3", streamUrl = "http://stream.example/drs3")

    private fun parsed() = ParsedTitle("Miles Davis", "So What", null, "Miles Davis - So What", 0.9)

    private fun info(title: String? = "Miles Davis - So What") = TrackInfo(
        index = 0,
        startElapsedMs = 0,
        startEpochMs = 1_766_000_000_000,
        station = station,
        rawTitle = title,
        parsed = if (title == null) null else parsed(),
        openedBy = CutReason.TITLE_CHANGE,
    )

    private fun result(
        bytes: Long = 1_000,
        durationMs: Long = 187_000,
        name: String? = "01.mp3",
    ) = TrackResult(
        info = info(),
        endElapsedMs = durationMs,
        durationMs = durationMs,
        bytes = bytes,
        frameCount = 128,
        flags = TrackFlags.NONE,
        fileName = name,
    )

    @Test
    fun `markStarted zeigt den Sender und den Verbindungsaufbau`() {
        CaptureStatus.markStarted(station)

        val state = CaptureStatus.state.value
        assertTrue("Aufnahme läuft", state.running)
        assertEquals("DRS 3", state.station?.name)
        assertEquals("Verbinde mit DRS 3 …", state.lastMessage)
    }

    @Test
    fun `markStopped beendet die Anzeige`() {
        CaptureStatus.markStarted(station)
        CaptureStatus.markStopped("Beendet: 3 Dateien")

        val state = CaptureStatus.state.value
        assertFalse("keine Aufnahme mehr", state.running)
        assertEquals("Beendet: 3 Dateien", state.lastMessage)
    }

    @Test
    fun `SessionStarted unterscheidet Streams mit und ohne Titel`() {
        CaptureStatus.onEvent(CaptureEvent.SessionStarted(metaInt = 16_000, stationName = station.name))
        assertTrue(
            "metaint > 0 heißt: Titel kommen im Strom",
            CaptureStatus.state.value.lastMessage.contains("Titel im Strom"),
        )

        CaptureStatus.onEvent(CaptureEvent.SessionStarted(metaInt = 0, stationName = station.name))
        assertTrue(
            "ohne metaint wird das ehrlich gesagt",
            CaptureStatus.state.value.lastMessage.contains("ohne Titel"),
        )
    }

    @Test
    fun `TitleChanged setzt Interpret und Titel, ohne den Rest zu verlieren`() {
        CaptureStatus.markStarted(station)
        CaptureStatus.markBackend("Vordergrunddienst")

        CaptureStatus.onEvent(CaptureEvent.TitleChanged(raw = "Miles Davis - So What", parsed = parsed()))

        val state = CaptureStatus.state.value
        assertEquals("Miles Davis", state.artist)
        assertEquals("So What", state.title)
        assertEquals("Sender bleibt stehen", "DRS 3", state.station?.name)
        assertEquals("Herkunft der Aufnahme bleibt stehen", "Vordergrunddienst", state.backend)
    }

    @Test
    fun `TrackFinished zaehlt Dateien und Bytes hoch`() {
        val before = CaptureStatus.state.value

        CaptureStatus.onEvent(CaptureEvent.TrackFinished(result(bytes = 1_500)))
        CaptureStatus.onEvent(CaptureEvent.TrackFinished(result(bytes = 2_500)))

        val after = CaptureStatus.state.value
        assertEquals("zwei Dateien mehr", before.files + 2, after.files)
        assertEquals("Bytes summiert", before.bytes + 4_000, after.bytes)
        assertTrue("Meldung nennt die Datei", after.lastMessage.startsWith("Fertig: 01.mp3"))
    }

    @Test
    fun `ShowDetected und TracklistEntryAdded schreiben eine Meldung`() {
        CaptureStatus.onEvent(
            CaptureEvent.ShowDetected(kind = ShowKind.MIX, confidence = 0.82, signals = listOf("DJ-Set")),
        )
        // Bewusst ohne die Prozentzahl: `"%.2f".format(...)` hängt an der Landeseinstellung
        // („0.82“ oder „0,82“) — der Test soll nicht an der Locale der CI scheitern.
        val erkannt = CaptureStatus.state.value.lastMessage
        assertTrue("Sendung erkannt", erkannt.contains("Sendung erkannt"))
        assertTrue("mit ihrer Art", erkannt.contains("MIX"))

        CaptureStatus.onEvent(
            CaptureEvent.TracklistEntryAdded(
                TracklistEntry(offsetMs = 65_000, rawTitle = "Nils Frahm - Says", parsed = null, silentBefore = true),
            ),
        )
        val message = CaptureStatus.state.value.lastMessage
        assertTrue("Eintrag steht in der Meldung", message.contains("Nils Frahm - Says"))
        assertTrue("mit Zeitmarke in Sekunden", message.contains("65"))
    }

    @Test
    fun `describe baut kurze Zeilen für Benachrichtigung und Log`() {
        assertEquals(
            "Miles Davis - So What",
            CaptureStatus.describe(CaptureEvent.TitleChanged(raw = "Miles Davis - So What", parsed = parsed())),
        )
        assertEquals(
            "Fertig: 01.mp3 (3:07)",
            CaptureStatus.describe(CaptureEvent.TrackFinished(result())),
        )
        assertEquals(
            "Verbunden: DRS 3",
            CaptureStatus.describe(CaptureEvent.SessionStarted(metaInt = 0, stationName = "DRS 3")),
        )
        assertEquals(
            "Sendung erkannt: MIX",
            CaptureStatus.describe(CaptureEvent.ShowDetected(ShowKind.MIX, 0.82, emptyList())),
        )
        assertNull(
            "ein Titel ohne Roh-Titel hat nichts zu melden",
            CaptureStatus.describe(CaptureEvent.TrackStarted(info(title = null))),
        )
    }
}
