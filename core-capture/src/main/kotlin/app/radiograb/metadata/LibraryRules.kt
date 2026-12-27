package app.radiograb.metadata

/**
 * Confidence-Formel aus `docs/05` § 10 — die Stelle, die entscheidet, ob ein Datensatz in der
 * Bibliothek unter „Needs review“ landet.
 *
 * ```
 * confidence = clamp(0.45*titleMatch + 0.25*artistMatch + 0.20*albumSource + 0.10*durationPlausibility)
 * ```
 * `titleMatch`/`artistMatch`: 1,0 exakt · 0,5 normalisiert · 0 fehlend;
 * `albumSource`: 1,0 Stations-API/ID3 · 0,6 MusicBrainz · 0 eigene Annahme (Sender als Album).
 */
object Confidence {

    /** Unter diesem Wert landet der Track in „Needs review“ (ein Tap bestätigt). */
    const val NEEDS_REVIEW_BELOW = 0.55

    enum class Match(val weight: Double) { EXACT(1.0), NORMALIZED(0.5), MISSING(0.0) }

    enum class AlbumSource(val weight: Double) {
        STATION_API(1.0),
        ID3(1.0),
        MUSICBRAINZ(0.6),
        ASSUMED(0.0), // Sender als Album (docs/05 § 7.4)
    }

    fun score(
        titleMatch: Match,
        artistMatch: Match,
        albumSource: AlbumSource,
        durationPlausible: Boolean,
    ): Double {
        val raw = 0.45 * titleMatch.weight +
            0.25 * artistMatch.weight +
            0.20 * albumSource.weight +
            0.10 * (if (durationPlausible) 1.0 else 0.0)
        // Auf 3 Stellen runden: 0,45+0,25+0,20+0,10 ist in Double nicht exakt 1,0, und in der
        // Bibliothek soll „alles exakt“ auch als 1,0 stehen.
        return (kotlin.math.round(raw * 1000.0) / 1000.0).coerceIn(0.0, 1.0)
    }

    fun needsReview(confidence: Double): Boolean = confidence < NEEDS_REVIEW_BELOW

    /** Vergleicht zwei Strings so, wie es die Formel erwartet (exakt/normalisiert/fehlend). */
    fun match(expected: String?, actual: String?): Match {
        if (expected.isNullOrBlank() || actual.isNullOrBlank()) return Match.MISSING
        if (expected == actual) return Match.EXACT
        return if (normalize(expected) == normalize(actual)) Match.NORMALIZED else Match.MISSING
    }

    fun normalize(value: String): String = normalizeKeepArticles(value)
        .removePrefix("the ").removePrefix("die ").removePrefix("der ").removePrefix("das ")
        .trim()

    private fun normalizeKeepArticles(value: String): String = value.lowercase()
        .replace('ä', 'a').replace('ö', 'o').replace('ü', 'u').replace('ß', 's')
        .replace(Regex("""\s*[\(\[].*?[\)\]]\s*"""), " ")
        .replace(Regex("""[^\p{L}\p{N} ]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
}

/**
 * Dedup und Qualitätswahl (`docs/05` § 9).
 *
 * ```
 * normalized_key = lowercase(trim(artist)) + "|" + lowercase(trim(title_without_version))
 * ```
 * Bei gleichem Schlüssel gewinnt: vollständig vor unvollständig, dann höhere Bitrate, dann
 * ≥ 3 s mehr Dauer. Ist beides gleich, bleibt die **ältere** Kopie — die neuere wird als
 * `duplicate` markiert und in Quarantäne geschoben (nicht gelöscht).
 */
object Dedup {

    /** Ab hier gilt eine Kopie als „mehr Song“ (Schnittfehler, Vorlauf). */
    const val LONGER_MS = 3_000L

    /** Schlüssel für die Duplikaterkennung; Versions-Zusätze zählen nicht mit. */
    fun keyOf(artist: String?, title: String?): String {
        val a = normalize(artist)
        val t = normalize(stripVersion(title))
        return "$a|$t"
    }

    /** `So What (Remastered)` → `So What`, `Baby [Extended Mix]` → `Baby`. */
    fun stripVersion(title: String?): String? {
        if (title == null) return null
        return title
            .replace(Regex("""\s*[\(\[]\s*(?i:remaster(?:ed)?|deluxe|extended mix|radio edit|live|mono|stereo|version|edit|remix)[^\)\]]*[\)\]]"""), "")
            .trim()
    }

    private fun normalize(value: String?): String = value.orEmpty().lowercase()
        .replace(Regex("""\s+"""), " ")
        .trim()

    /** Eine Kopie, wie sie in der Bibliothek steht. */
    data class Copy(
        val id: String,
        val incomplete: Boolean,
        val bitrateKbps: Int,
        val durationMs: Long,
        val recordedAtEpochMs: Long,
    )

    /** Welche Kopie bleibt? Beide müssen denselben [keyOf]-Schlüssel haben. */
    fun better(a: Copy, b: Copy): Copy = if (a.isBetterThan(b)) a else b

    fun Copy.isBetterThan(other: Copy): Boolean = when {
        incomplete != other.incomplete -> !incomplete
        bitrateKbps != other.bitrateKbps -> bitrateKbps > other.bitrateKbps
        durationMs - other.durationMs >= LONGER_MS -> true
        other.durationMs - durationMs >= LONGER_MS -> false
        else -> recordedAtEpochMs <= other.recordedAtEpochMs // ältere Kopie bleibt
    }

    /** Markiert die Verlierer einer Gruppe gleichnamiger Kopien. @return ids der Duplikate. */
    fun duplicatesOf(copies: List<Copy>): List<String> {
        if (copies.size < 2) return emptyList()
        var best = copies.first()
        for (copy in copies.drop(1)) best = better(best, copy)
        return copies.filter { it.id != best.id }.map { it.id }
    }
}
