package app.radiograb.android

/**
 * „Needs review“ (`docs/05` § 10, `docs/10` M5) — welche Aufnahme lohnt einen Blick?
 *
 * Der Kern rechnet beim Schreiben eine Confidence (`Confidence.score`), aber diese Zahl landet
 * **nicht** im Tag: Ein zusätzliches Feld im ID3-Tag wäre für fremde Player Ballast, und die
 * Bibliothek kann sie nicht nachträglich ehrlich rekonstruieren. Deshalb prüft die App beim
 * Einlesen das Ergebnis: Fehlt der Tag ganz, ist der Titel leer oder steht dort nur der Sendername
 * (Rückfall), taugt die Datei nicht als „Titel/Künstler“-Eintrag — dann gehört sie in die
 * Prüf-Liste.
 *
 * Bewusst **keine** Fehlalarme bei „nur Sender, kein Künstler“: Bei einem Sender ohne Titelangaben
 * ist das normal (Blöcke aus fester Intervallteilung) und kein Fehler.
 */
object ReviewHeuristic {

    fun assess(tags: TrackTags.Tags?, station: String?): Boolean {
        if (tags == null) return true

        val title = tags.title?.trim().orEmpty()
        val artist = tags.artist?.trim().orEmpty()
        val tagStation = tags.station?.trim().orEmpty()
        val knownStation = tagStation.ifBlank { station?.trim().orEmpty() }

        // 1) Kein Titel im Tag → die Liste zeigt nur den Dateinamen.
        if (title.isEmpty()) return true

        // 2) Titel ist nur der Sendername (Rückfall der Kette) → nichts Identifizierbares.
        if (knownStation.isNotEmpty() && title.equals(knownStation, ignoreCase = true)) return true

        // 3) Weder Künstler noch Sender → weder Person noch Herkunft.
        if (artist.isEmpty() && knownStation.isEmpty()) return true

        return false
    }
}
