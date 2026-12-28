package app.radiograb.android

import android.content.Context
import app.radiograb.capture.SplitMode
import app.radiograb.capture.SplitPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.ZoneId

/**
 * Einstellungen, die das Aufnahmeverhalten bestimmen (`docs/08`, `docs/10`).
 *
 * Bewusst klein und ohne Fremdbibliothek: `SharedPreferences` reicht für ein halbes Dutzend
 * Schalter, und die App soll auch ohne Datenbank vollständig bedienbar bleiben. Was hier steht,
 * wird **beim Start einer Aufnahme** in [SplitPolicy] übersetzt — mitten in der Aufnahme ändert
 * sich nichts (das würde nur Schnitte an Zufallsstellen erzeugen).
 */
class SettingsRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    data class Settings(
        val splitMode: SplitMode = SplitMode.METADATA_AND_SILENCE,
        /** Sendungen (DJ-Sets, Podcasts) als **eine** Datei behalten. */
        val detectShows: Boolean = true,
        /** Nachlauf eines Sets abtrennen (`MixTailSplitter`). */
        val splitShowTail: Boolean = true,
        /** Stations-API abfragen (Album/Cover, `docs/05` § 3). */
        val useStationApi: Boolean = true,
        /**
         * Cover aus der Stations-API in den ID3-Tag einbetten (`docs/05` § 7).
         * Wirkt nur zusammen mit [useStationApi] — ohne sie gibt es keine Bild-URL.
         */
        val embedCover: Boolean = true,
        /** Feste Intervalllänge für Sender ohne Metadaten. */
        val fixedIntervalMinutes: Int = 15,
        /**
         * Vorlauf/Nachlauf um die gefundene Stille in Millisekunden (0–2000, Standard 0).
         * Nur im Modus „Titel + Stille“ wirksam (`docs/03` § 4).
         */
        val silencePrepadMs: Int = 0,
        val silencePostpadMs: Int = 0,
        /**
         * Jede fertige Datei zusätzlich in den Musikordner kopieren (`MediaStoreExport`).
         * Standard **an**: sonst findet der Nutzer seine Aufnahmen in keiner Musik-App und die
         * App wirkt „leer“ (Antwort auf die offene Frage in `docs/11` § 7).
         */
        val exportToMediaStore: Boolean = true,
        /**
         * Jede fertige Datei zusätzlich in den vom Nutzer gewählten SAF-Ordner kopieren
         * (`SafExport`, `docs/07` § 3). Standard **aus**: ohne gewählten Ordner wäre es wirkungslos,
         * und niemand soll ungefragt in einen fremden Baum schreiben.
         */
        val exportToSaf: Boolean = false,
        /**
         * Aufnahmen ab Android 14 in einem *user-initiated data transfer job* statt in einem
         * `dataSync`-Vordergrunddienst führen (`docs/06` § 1).
         *
         * Grund: `dataSync` endet für Apps ab Ziel-Android 15 nach **6 h in 24 h** — eine lange
         * Sendung würde mitten im Satz abgeschnitten. Der Job hat dieses Budget nicht, braucht aber
         * eine sichtbare App beim Start (deshalb Standard **aus**, Opt-in).
         */
        val longCapture: Boolean = false,
        /**
         * Cover über MusicBrainz/Cover-Art-Archive suchen, wenn die Stations-API keins liefert.
         *
         * Standard **aus**: Dabei verlassen Interpret und Titel das Gerät. Wer das nicht will,
         * soll es nicht abwählen müssen — die App ist sonst „ohne Konto, ohne Cloud“.
         */
        val useCoverLookup: Boolean = false,
        /**
         * Code für den LAN-Zugriffsschutz (`LanAccess`). Leer = offen: dann kann jeder im WLAN die
         * Aufnahmen herunterladen. Gesetzt = der Server antwortet ohne Code nur mit `401`.
         */
        val lanToken: String = "",
    )

    private val _state = MutableStateFlow(load())
    val state: StateFlow<Settings> = _state.asStateFlow()

    fun load(): Settings = Settings(
        splitMode = runCatching {
            SplitMode.valueOf(prefs.getString(KEY_SPLIT_MODE, SplitMode.METADATA_AND_SILENCE.name)!!)
        }.getOrDefault(SplitMode.METADATA_AND_SILENCE),
        detectShows = prefs.getBoolean(KEY_DETECT_SHOWS, true),
        splitShowTail = prefs.getBoolean(KEY_SPLIT_SHOW_TAIL, true),
        useStationApi = prefs.getBoolean(KEY_STATION_API, true),
        embedCover = prefs.getBoolean(KEY_EMBED_COVER, true),
        fixedIntervalMinutes = prefs.getInt(KEY_FIXED_INTERVAL, 15).coerceIn(1, 180),
        silencePrepadMs = prefs.getInt(KEY_SILENCE_PREPAD, 0).coerceIn(0, 2_000),
        silencePostpadMs = prefs.getInt(KEY_SILENCE_POSTPAD, 0).coerceIn(0, 2_000),
        exportToMediaStore = prefs.getBoolean(KEY_EXPORT_MEDIASTORE, true),
        exportToSaf = prefs.getBoolean(KEY_EXPORT_SAF, false),
        longCapture = prefs.getBoolean(KEY_LONG_CAPTURE, false),
        useCoverLookup = prefs.getBoolean(KEY_COVER_LOOKUP, false),
        lanToken = prefs.getString(KEY_LAN_TOKEN, "").orEmpty(),
    )

    fun update(transform: (Settings) -> Settings) {
        val next = transform(_state.value)
        prefs.edit()
            .putString(KEY_SPLIT_MODE, next.splitMode.name)
            .putBoolean(KEY_DETECT_SHOWS, next.detectShows)
            .putBoolean(KEY_SPLIT_SHOW_TAIL, next.splitShowTail)
            .putBoolean(KEY_STATION_API, next.useStationApi)
            .putBoolean(KEY_EMBED_COVER, next.embedCover)
            .putInt(KEY_FIXED_INTERVAL, next.fixedIntervalMinutes.coerceIn(1, 180))
            .putInt(KEY_SILENCE_PREPAD, next.silencePrepadMs.coerceIn(0, 2_000))
            .putInt(KEY_SILENCE_POSTPAD, next.silencePostpadMs.coerceIn(0, 2_000))
            .putBoolean(KEY_EXPORT_MEDIASTORE, next.exportToMediaStore)
            .putBoolean(KEY_EXPORT_SAF, next.exportToSaf)
            .putBoolean(KEY_LONG_CAPTURE, next.longCapture)
            .putBoolean(KEY_COVER_LOOKUP, next.useCoverLookup)
            .putString(KEY_LAN_TOKEN, next.lanToken)
            .apply()
        _state.value = next
    }

    /** Einstellungen → Schnittregeln der Engine. */
    fun toPolicy(zone: ZoneId = ZoneId.systemDefault()): SplitPolicy = SplitPolicy(
        mode = _state.value.splitMode,
        fixedIntervalMs = _state.value.fixedIntervalMinutes * 60_000L,
        detectShows = _state.value.detectShows,
        splitShowTail = _state.value.splitShowTail,
        silencePrepadMs = _state.value.silencePrepadMs.toLong(),
        silencePostpadMs = _state.value.silencePostpadMs.toLong(),
        zone = zone,
    )

    companion object {
        private const val NAME = "radiograb_settings"
        private const val KEY_SPLIT_MODE = "split_mode"
        private const val KEY_DETECT_SHOWS = "detect_shows"
        private const val KEY_SPLIT_SHOW_TAIL = "split_show_tail"
        private const val KEY_STATION_API = "station_api"
        private const val KEY_EMBED_COVER = "embed_cover"
        private const val KEY_FIXED_INTERVAL = "fixed_interval_minutes"
        private const val KEY_SILENCE_PREPAD = "silence_prepad_ms"
        private const val KEY_SILENCE_POSTPAD = "silence_postpad_ms"
        // Schlüssel bewusst stabil ("auto_export"): alte Installationen behalten ihre Einstellung.
        private const val KEY_EXPORT_MEDIASTORE = "auto_export"
        private const val KEY_EXPORT_SAF = "export_to_saf"
        private const val KEY_LONG_CAPTURE = "long_capture_job"
        private const val KEY_COVER_LOOKUP = "cover_lookup"
        private const val KEY_LAN_TOKEN = "lan_token"
    }
}
