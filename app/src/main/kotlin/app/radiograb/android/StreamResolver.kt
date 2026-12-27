package app.radiograb.android

import app.radiograb.capture.PlaylistResolver
import app.radiograb.capture.StationRef
import app.radiograb.catalog.HttpTextClient

/**
 * Vor dem Aufnehmen klären, ob hinter einer Adresse wirklich der Stream steckt (`docs/03`).
 *
 * Viele Sender-URLs zeigen auf eine **Wiedergabeliste** (`.pls`, `.m3u`, `.xspf`, `.asx`) oder auf
 * eine Textdatei mit einer einzigen URL. Wer so etwas aufnimmt, bekommt keine Musik, sondern ein
 * paar hundert Bytes Text — und die Aufnahme sieht „kaputt“ aus, obwohl der Sender in Ordnung ist.
 *
 * Deshalb: Sieht die Adresse nach Liste aus, werden die ersten 64 kB geholt und über den
 * **getesteten Kern-Parser** (`PlaylistResolver`) aufgelöst.
 *
 * Wichtig: **nur** bei Listen-Verdacht. Eine echte Stream-URL würde sonst 64 kB Audio in den
 * Speicher ziehen, nur um festzustellen, dass es kein Text ist.
 */
object StreamResolver {

    sealed interface Outcome {
        /** Aufnehmen kann starten; [note] sagt dem Nutzer, was geändert wurde. */
        data class Ready(val station: StationRef, val note: String? = null) : Outcome

        /** Format, das der MP3-Copy-Pfad nicht kann (z. B. HLS). */
        data class Unsupported(val reason: String) : Outcome
    }

    private val PLAYLIST_HINTS = listOf(".pls", ".m3u", ".m3u8", ".xspf", ".asx", ".txt")

    /**
     * Sieht die Adresse nach Wiedergabeliste aus?
     *
     * **Nur** die Endung entscheidet. Eine Adresse ohne Endung (`/live`, `/stream`) ist in der
     * Praxis fast immer schon der Stream — dort 64 kB Audio zu ziehen, nur um festzustellen, dass es
     * kein Text ist, wäre Latenz und Traffic für nichts.
     */
    fun shouldInspect(url: String): Boolean {
        val lastSegment = url.substringBefore('?').lowercase().substringAfterLast('/')
        return PLAYLIST_HINTS.any { lastSegment.endsWith(it) }
    }

    /** Wertet die geholten Bytes aus — rein, damit es ohne Netz testbar bleibt. */
    fun interpret(bytes: ByteArray, url: String): Outcome {
        val text = String(bytes, Charsets.UTF_8)
        return when (val result = PlaylistResolver.parse(text, url)) {
            is PlaylistResolver.Result.Stream -> Outcome.Ready(
                StationRef(uuid = result.url, name = url, streamUrl = result.url),
                note = "Wiedergabeliste aufgelöst: ${result.url}",
            )
            is PlaylistResolver.Result.Hls -> Outcome.Unsupported(
                "HLS-Streams (m3u8) kann die App noch nicht aufnehmen — der MP3-Pfad braucht " +
                    "einen Segment-Download (docs/03).",
            )
            PlaylistResolver.Result.NotAPlaylist -> Outcome.Ready(StationRef(url, url, url))
        }
    }

    /** Holt bei Bedarf die ersten Bytes und liefert das Ergebnis; sonst direkt „bereit“. */
    fun resolve(station: StationRef, http: HttpTextClient = client): Outcome {
        if (!shouldInspect(station.streamUrl)) return Outcome.Ready(station)
        val bytes = runCatching { http.getBytes(station.streamUrl) }.getOrNull()
            ?: return Outcome.Ready(station) // Netz weg → lieber versuchen als blockieren
        return when (val outcome = interpret(bytes, station.streamUrl)) {
            is Outcome.Ready -> Outcome.Ready(
                station.copy(
                    uuid = outcome.station.streamUrl,
                    streamUrl = outcome.station.streamUrl,
                ),
                outcome.note,
            )
            is Outcome.Unsupported -> outcome
        }
    }

    /** Kleiner Client, der nach [PlaylistResolver.MAX_PLAYLIST_BYTES] aufhört zu lesen. */
    private val client = HttpTextClient(maxBytes = PlaylistResolver.MAX_PLAYLIST_BYTES)
}
