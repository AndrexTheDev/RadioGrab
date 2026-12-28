package app.radiograb.metadata

import app.radiograb.catalog.HttpTextClient
import app.radiograb.json.Json
import app.radiograb.json.JsonValue
import java.net.URLEncoder

/** Ein Kandidat aus der MusicBrainz-Suche, auf das reduziert, was die App braucht. */
data class MbCandidate(
    val recordingId: String,
    val title: String,
    val artist: String?,
    val score: Int,
    val lengthMs: Long?,
    val releaseId: String?,
    val album: String?,
    val releaseDate: String?,
    /** `Album`, `Single`, `EP` … aus der `release-group`. */
    val primaryType: String?,
    val status: String?,
) {
    val year: Int? get() = releaseDate?.take(4)?.toIntOrNull()
}

/**
 * MusicBrainz als **Stufe 4** (`docs/05` § 4): ergänzt Album, Jahr und MBIDs, wenn die
 * Stations-API nur Artist/Titel kennt.
 *
 * Regeln (ToS + Auswahl-Logik aus dem Dossier):
 *  * max. **1 Anfrage/s**, aussagekräftiger `User-Agent` (beides über [HostRateLimiter] und Header),
 *  * `score >= 80` **und** ähnlicher Artist-String (normalisiert, Levenshtein ≤ 2 bei kurzen Namen),
 *  * ist die Mitschnitt-Dauer bekannt, gewinnt der Kandidat mit `length` ± 10 s,
 *  * Release: bevorzugt `primary-type=Album`, `status=Official`, frühestes `first-release-date`,
 *  * Cover: `coverartarchive.org/release/{mbid}` — **404 ist der Normalfall** (kein Cover).
 *
 * Datensparsamkeit (`docs/01`): nur Artist/Titel gehen raus, keine Dateien, keine Senderdaten.
 */
class MusicBrainzClient(
    private val http: HttpTextClient = HttpTextClient(),
    private val rateLimiter: HostRateLimiter? = HostRateLimiter(),
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val baseUrl: String = "https://musicbrainz.org",
    private val coverArtBaseUrl: String = "https://coverartarchive.org",
) {

    /** Beste Aufnahme für Artist/Titel oder `null` (kein Treffer ist ein normaler Fall). */
    fun search(title: String, artist: String? = null, durationMs: Long? = null, limit: Int = 5): MbCandidate? {
        if (title.isBlank()) return null
        val query = buildQuery(title, artist)
        val url = "$baseUrl/ws/2/recording/?query=" + urlEncode(query) +
            "&fmt=json&limit=" + limit.coerceIn(1, 10)
        val json = getJson(url) ?: return null
        val recordings = json.array("recordings") ?: return null
        val candidates = recordings.mapNotNull { toCandidate(it) }
        return pick(candidates, artist, durationMs)
    }

    /**
     * Cover zu einer Aufnahme in **einem** Schritt: erst die Suche, dann das Archiv.
     *
     * Das ist die Rückfallebene für Sender ohne Metadaten-API (`docs/05` § 7.3): Interpret und Titel
     * sind dort alles, was bekannt ist. Ohne `release` in der Antwort wird das Archiv **gar nicht**
     * gefragt (eine Anfrage gespart), und jeder Fehler endet in `null` — eine Aufnahme darf nie an
     * einem fehlenden Cover scheitern. Der Takt kommt aus dem gemeinsamen [HostRateLimiter]
     * (MusicBrainz und coverartarchive.org je 1 Anfrage/s).
     */
    fun coverFor(title: String, artist: String? = null, durationMs: Long? = null): String? {
        if (title.isBlank()) return null
        val candidate = search(title, artist, durationMs) ?: return null
        val releaseId = candidate.releaseId?.takeIf { it.isNotBlank() } ?: return null
        return coverUrl(releaseId)
    }

    /** Cover-URL (500 px) über das Cover Art Archive; `null` bei 404 oder kaputter Antwort. */
    fun coverUrl(releaseId: String): String? {
        if (releaseId.isBlank()) return null
        val json = getJson("$coverArtBaseUrl/release/$releaseId") ?: return null
        val images = json.array("images") ?: return null
        val first = images.firstOrNull { (it.objectOrNull("thumbnails")) != null } ?: images.firstOrNull()
        val thumbnails = first?.objectOrNull("thumbnails")
        return thumbnails?.string("large")?.takeIf { it.isNotBlank() }
            ?: thumbnails?.string("small")?.takeIf { it.isNotBlank() }
            ?: first?.string("image")?.takeIf { it.isNotBlank() }
    }

    /** Auswahl-Logik aus `docs/05` § 4 — separat, damit sie ohne Netz testbar ist. */
    fun pick(candidates: List<MbCandidate>, artist: String?, durationMs: Long?): MbCandidate? {
        if (candidates.isEmpty()) return null
        return candidates
            .filter { it.score >= MIN_SCORE }
            .filter { artist == null || isSimilarArtist(artist, it.artist) }
            .sortedWith(
                compareByDescending<MbCandidate> { durationFit(it.lengthMs, durationMs) }
                    .thenByDescending { it.score }
                    .thenByDescending { releaseQuality(it) },
            )
            .firstOrNull()
    }

    // ---------------------------------------------------------------- Intern

    private fun buildQuery(title: String, artist: String?): String {
        val escapedTitle = title.replace("\"", "")
        val parts = mutableListOf("recording:\"$escapedTitle\"")
        artist?.takeIf { it.isNotBlank() }?.let { parts += "artist:\"" + it.replace("\"", "") + "\"" }
        return parts.joinToString(" AND ")
    }

    private fun toCandidate(value: JsonValue): MbCandidate? {
        val id = value.string("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = value.string("title")?.takeIf { it.isNotBlank() } ?: return null
        val score = scoreOf(value.field("score")) ?: 0
        val artistName = value.array("artist-credit")
            ?.firstOrNull()
            ?.let { it.string("name") ?: it.objectOrNull("artist")?.string("name") }
        val releases = value.array("releases").orEmpty()
        val release = releases
            .map { it to (it.objectOrNull("release-group")) }
            .sortedWith(
                compareByDescending<Pair<JsonValue, JsonValue?>> { releaseQualityOf(it.first, it.second) },
            )
            .firstOrNull()
        val releaseNode = release?.first
        val releaseGroup = release?.second
        return MbCandidate(
            recordingId = id,
            title = title,
            artist = artistName?.takeIf { it.isNotBlank() },
            score = score,
            lengthMs = numberOrNull(value.field("length"))?.toLong(),
            releaseId = releaseNode?.string("id")?.takeIf { it.isNotBlank() },
            album = releaseNode?.string("title")?.takeIf { it.isNotBlank() },
            releaseDate = (releaseGroup?.string("first-release-date")
                ?: releaseNode?.string("date"))?.takeIf { it.isNotBlank() },
            primaryType = releaseGroup?.string("primary-type")?.takeIf { it.isNotBlank() },
            status = releaseNode?.string("status")?.takeIf { it.isNotBlank() },
        )
    }

    private fun releaseQuality(candidate: MbCandidate): Int = when {
        candidate.primaryType?.equals("Album", true) == true && candidate.status?.equals("Official", true) == true -> 3
        candidate.primaryType?.equals("Album", true) == true -> 2
        candidate.status?.equals("Official", true) == true -> 1
        else -> 0
    }

    private fun releaseQualityOf(release: JsonValue, group: JsonValue?): Int {
        val type = group?.string("primary-type")
        val status = release.string("status")
        return when {
            type?.equals("Album", true) == true && status?.equals("Official", true) == true -> 3
            type?.equals("Album", true) == true -> 2
            status?.equals("Official", true) == true -> 1
            else -> 0
        }
    }

    /** 0 = Dauer passt nicht, 1 = unbekannt, 2 = passt (dann entscheidet der Score). */
    private fun durationFit(candidateMs: Long?, captureMs: Long?): Int = when {
        candidateMs == null || candidateMs <= 0 -> 1
        captureMs == null || captureMs <= 0 -> 1
        kotlin.math.abs(candidateMs - captureMs) <= DURATION_TOLERANCE_MS -> 2
        else -> 0
    }

    /** Normalisiert vergleichen; kurze Namen mit Levenshtein ≤ 2, sonst „enthält“. */
    fun isSimilarArtist(expected: String, actual: String?): Boolean {
        if (actual == null) return false
        val a = normalize(expected)
        val b = normalize(actual)
        if (a == b) return true
        if (a.isEmpty() || b.isEmpty()) return false
        if (a.length <= 12 && b.length <= 12) return levenshtein(a, b) <= 2
        return a.contains(b) || b.contains(a)
    }

    private fun normalize(value: String): String = value.lowercase()
        .replace(Regex("""\s*\(.*?\)\s*"""), " ")
        .replace(Regex("""[^\p{L}\p{N} ]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
        // „The Beatles“ und „Beatles“ sind derselbe Artist.
        .removePrefix("the ").removePrefix("die ").removePrefix("der ").removePrefix("das ")
        .trim()

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        val previous = IntArray(b.length + 1) { it }
        val current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(current[j - 1] + 1, previous[j] + 1, previous[j - 1] + cost)
            }
            previous.indices.forEach { previous[it] = current[it] }
        }
        return previous[b.length]
    }

    private fun getJson(url: String): JsonValue? {
        rateLimiter?.acquire(url)
        val text = runCatching { http.getText(url, mapOf("User-Agent" to userAgent)) }.getOrNull() ?: return null
        return Json.parseOrNull(text)
    }

    private fun scoreOf(value: JsonValue?): Int? = when (value) {
        is JsonValue.Num -> value.value.toInt()
        is JsonValue.Str -> value.value.toIntOrNull()
        else -> null
    }

    private fun numberOrNull(value: JsonValue?): Double? = when (value) {
        is JsonValue.Num -> value.value
        is JsonValue.Str -> value.value.toDoubleOrNull()
        else -> null
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    companion object {
        const val DEFAULT_USER_AGENT =
            "RadioGrab/0.1 ( https://github.com/AndrexTheDev/RadioGrab )"
        const val MIN_SCORE = 80
        const val DURATION_TOLERANCE_MS = 10_000L
    }
}
