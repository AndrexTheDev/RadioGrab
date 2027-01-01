package app.radiograb.catalog

/**
 * Wie gut ein Sender technisch ist — als **eine** Zeile Text (`docs/08`, Sender-Detail).
 *
 * Warum das in den Kern gehört: Dieselbe Beschreibung brauchen Karte, Detaildialog und später der
 * Export. Sie ist reine Textlogik ohne Android und entscheidet mit, ob ein Sender überhaupt
 * aufnehmbar ist (HLS: nein) — das darf nicht an drei Stellen leicht unterschiedlich formuliert
 * werden.
 *
 * Regeln:
 *  * Codec wird groß geschrieben, `unknown`/leer fällt weg.
 *  * Bitrate nur, wenn bekannt (0 = unbekannt) — keine erfundene Zahl.
 *  * HLS wird **immer** genannt, auch ohne Codec: Es ist die Information, die die Aufnahme
 *    verhindert.
 */
object StationQuality {

    /** „MP3 · 128 kbit/s“, „AAC · 96 kbit/s · HLS“, „unbekannt“. */
    fun describe(codec: String?, bitrateKbps: Int, hls: Boolean): String {
        val parts = ArrayList<String>(3)
        val cleanCodec = codec?.trim()?.takeIf { it.isNotEmpty() && !it.equals("unknown", true) }
        cleanCodec?.let { parts += it.uppercase() }
        if (bitrateKbps > 0) parts += "$bitrateKbps kbit/s"
        if (hls) parts += "HLS"
        return if (parts.isEmpty()) "unbekannt" else parts.joinToString(" · ")
    }

    /**
     * Kann dieser Sender aufgenommen werden? (`docs/03`: HLS ist eine Segmentliste, kein
     * MP3-Strom — die Aufnahme lehnt sie bewusst ab, statt eine Textdatei zu schreiben.)
     */
    // Kein `codec`-Parameter mehr: Aufnehmbar heißt aufnehmbar — die Entscheidung hängt allein an
    // HLS. Der ungenutzte Parameter hat nur den Eindruck erzeugt, AAC/HE-AAC würden geprüft
    // (detekt: `UnusedParameter`).
    fun recordable(hls: Boolean): Boolean = !hls

    /** Kurze, ehrliche Begründung für die Oberfläche; `null`, wenn nichts zu sagen ist. */
    fun recordingHint(hls: Boolean): String? = if (hls) {
        "HLS-Stream: Live hören geht, Aufnehmen nicht (Segmentliste statt MP3-Strom)."
    } else {
        null
    }
}
