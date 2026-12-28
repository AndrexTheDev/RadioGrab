package app.radiograb.metadata

import app.radiograb.catalog.HttpTextClient
import app.radiograb.json.Json
import java.net.URLEncoder

/**
 * Cover-Suche über **MusicBrainz → Cover Art Archive** (`docs/05` § 7.3, Stufe 2b).
 *
 * Warum das überhaupt nötig ist: Cover kommen bisher nur aus der Stations-API. Sender ohne API
 * (die Mehrheit) bekommen also nie ein Bild — obwohl das Cover-Art-Archive zu vielen Aufnahmen ein
 * freies Bild hat. Diese Klasse schließt die Lücke, ohne eine zweite Abhängigkeit in die App zu
 * holen: zwei JSON-Abfragen, dieselbe Leitung wie der Senderkatalog.
 *
 * Regeln, die hier festgenagelt sind:
 *  * **Takt:** MusicBrainz verlangt höchstens **eine Anfrage pro Sekunde** je Client und einen
 *    aussagekräftigen `User-Agent`. Beides wird eingehalten, sonst sperrt der Dienst.
 *  * **Nur bei Treffer**: Ohne `release-group` gibt es kein Bild — dann wird das Archiv gar nicht
 *    erst gefragt (eine Anfrage gespart).
 *  * **Fehler sind normal**: Kein Netz, 404, kaputtes JSON → `null`. Eine Aufnahme darf nie an einem
 *    fehlenden Cover scheitern.
 *  * **Kein Raten**: Gesucht wird mit Interpret **und** Titel, wenn beide bekannt sind. Ein
 *    „irgendein Bild“ wäre schlimmer als kein Bild — es landet im ID3-Tag der Datei.
 *
 * Datenschutz: Suchbegriffe (Interpret/Titel) verlassen das Gerät. Deshalb ist die Funktion in der
 * App **standardmäßig aus** (`SettingsRepository.useCoverLookup`).
 */
class CoverArtLookup(
    private val http: HttpTextClient = HttpTextClient(),
    private val musicBrainzBase: String = "https://musicbrainz.org",
    private val coverArtBase: String = "https://coverartarchive.org",
    private val userAgent: String = DEFAULT_USER_AGENT,
    /** Mindestabstand zwischen zwei MusicBrainz-Anfragen (Fair-Use-Regel des Dienstes). */
    private val minIntervalMs: Long = 1_000,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleeper: (Long) -> Unit = { ms -> if (ms > 0) Thread.sleep(ms) },
) {

    /**
     * @param imageUrl direkte Bild-Adresse (Archiv, meist 500 px breit) — für `CoverStore.fetch`.
     * @param releaseGroupId MusicBrainz-`release-group`; nützlich für Log/Diagnose.
     * @param score MusicBrainz-Trefferbewertung (0–100).
     */
    data class Hit(
        val imageUrl: String,
        val releaseGroupId: String,
        val artist: String?,
        val title: String?,
        val score: Int,
    )

    @Volatile
    private var lastRequestAt: Long = Long.MIN_VALUE

    /**
     * Sucht ein Cover zu Interpret/Titel. `null`, wenn nichts gefunden wurde oder ein Fehler
     * auftrat — es gibt bewusst keine Exception nach außen.
     */
    fun lookup(artist: String?, title: String?): Hit? = runCatching { lookupOrThrow(artist, title) }.getOrNull()

    private fun lookupOrThrow(artist: String?, title: String?): Hit? {
        val cleanTitle = title?.trim().orEmpty()
        if (cleanTitle.isEmpty()) return null
        val cleanArtist = artist?.trim()?.takeIf { it.isNotEmpty() }

        // Lucene-Syntax: Die Werte werden in Anführungszeichen gesetzt und maskiert.
        val query = buildString {
            append("recording:\"").append(escape(cleanTitle)).append('"')
            if (cleanArtist != null) append(" AND artist:\"").append(escape(cleanArtist)).append('"')
        }
        val searchUrl = "$musicBrainzBase/ws/2/recording?query=" +
            URLEncoder.encode(query, "UTF-8") + "&fmt=json&limit=3"

        val search = call(searchUrl, throttle = true)
        val recording = Json.parse(search).array("recordings").orEmpty().firstOrNull() ?: return null
        val releaseGroupId = recording.array("releases").orEmpty()
            .mapNotNull { it.objectOrNull("release-group")?.string("id") }
            .firstOrNull()
            ?: return null

        // Erst jetzt das Archiv fragen — ohne Release-Gruppe gäbe es dort nichts.
        val archive = call("$coverArtBase/release-group/$releaseGroupId", throttle = false)
        val images = Json.parse(archive).array("images").orEmpty()
        val imageUrl = images.asSequence()
            .mapNotNull { image ->
                // 500 px reichen für ein ID3-Bild (max. 1 MB) und sind deutlich kleiner als das Original.
                image.objectOrNull("thumbnails")?.string("500") ?: image.string("image")
            }
            .firstOrNull()
            ?: return null

        return Hit(
            imageUrl = imageUrl,
            releaseGroupId = releaseGroupId,
            artist = recording.array("artist-credit").orEmpty()
                .firstOrNull()?.string("name")
                ?: cleanArtist,
            title = recording.string("title") ?: cleanTitle,
            score = recording.int("score") ?: 0,
        )
    }

    /**
     * Eine Anfrage; nur die MusicBrainz-Suche wird gedrosselt, das Archiv nicht (andere Regeln).
     *
     * Die Drosselung hängt bewusst am Aufrufer und **nicht** an der URL: sonst würde ein Test oder
     * eine Umleitung, die beide Dienste auf denselben Host legt, das Archiv mitbremsen.
     */
    private fun call(url: String, throttle: Boolean): String {
        if (throttle) {
            val wait = minIntervalMs - (clock() - lastRequestAt)
            if (lastRequestAt != Long.MIN_VALUE && wait > 0) sleeper(wait)
            lastRequestAt = clock()
        }
        return http.getText(url, mapOf("User-Agent" to userAgent))
    }

    /** Maskiert Anführungszeichen und Backslashes für die Lucene-Abfrage. */
    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    companion object {
        /**
         * MusicBrainz verlangt einen `User-Agent` mit Kontaktmöglichkeit; ein nacktes
         * `Java/17` wird blockiert.
         */
        const val DEFAULT_USER_AGENT: String =
            "RadioGrab/0.1.0 ( https://github.com/AndrexTheDev/RadioGrab )"
    }
}
