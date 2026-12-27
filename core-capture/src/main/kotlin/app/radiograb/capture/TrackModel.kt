package app.radiograb.capture

import java.time.ZoneId

/** Minimalidentität eines Senders, wie sie die Capture-Schicht braucht. */
data class StationRef(
    val uuid: String,
    val name: String,
    val streamUrl: String,
)

/** Wie geschnitten wird. */
enum class SplitMode {
    /** Nur auf ICY-Titelwechsel (Fallback: maxTrackMs / Tagesgrenze). */
    METADATA,

    /** Titelwechsel + Stille-Verfeinerung (empfohlener Standard). */
    METADATA_AND_SILENCE,

    /** Keine Titel im Stream: feste Intervalle (Fallback für Sender ohne Metadaten). */
    FIXED_INTERVAL,
}

/** Warum eine Datei endet bzw. beginnt. */
enum class CutReason { SESSION_START, TITLE_CHANGE, FIXED_INTERVAL, MAX_DURATION, DAY_BOUNDARY }

/** Bit-Flags einer Aufnahme (in der DB als `flags` gespeichert). */
object TrackFlags {
    const val NONE = 0

    /** Kürzer als `minTrackMs` — Jingle, Werbung, Moderation. */
    const val JINGLE = 1

    /** Der Sender liefert keine Titel; Datei ist ein Zeitfenster. */
    const val NO_METADATA = 1 shl 1

    /** Datei endet an der Tagesgrenze (Mitternacht). */
    const val DAY_BOUNDARY = 1 shl 2

    /** Datei endet am festen Intervall. */
    const val FIXED_INTERVAL = 1 shl 3

    /** Datei endet an der Sicherheitsgrenze `maxTrackMs`. */
    const val MAX_DURATION = 1 shl 4

    /** Schnittpunkt wurde per Stille-Suche verfeinert. */
    const val SILENCE_REFINED = 1 shl 5

    /** Aufnahme wurde durch Netz-/Systemabbruch beendet (Datei ist trotzdem gültig). */
    const val TRUNCATED = 1 shl 6

    /** Datei endet, weil der Nutzer die Aufnahme gestoppt hat (kein Fehler). */
    const val STOPPED_BY_USER = 1 shl 7

    /**
     * Durchgehende Sendung (DJ-Set, Mix-Show, Podcast): **eine** Datei statt Einzeltitel.
     * [TrackResult.tracklist] enthält dann die angesagten Titel mit ihren Zeitmarken.
     */
    const val SHOW = 1 shl 8

    fun has(flags: Int, flag: Int): Boolean = flags and flag != 0

    fun describe(flags: Int): String {
        if (flags == NONE) return "none"
        val parts = buildList {
            if (has(flags, JINGLE)) add("jingle")
            if (has(flags, NO_METADATA)) add("no-metadata")
            if (has(flags, DAY_BOUNDARY)) add("day-boundary")
            if (has(flags, FIXED_INTERVAL)) add("fixed-interval")
            if (has(flags, MAX_DURATION)) add("max-duration")
            if (has(flags, SILENCE_REFINED)) add("silence-refined")
            if (has(flags, TRUNCATED)) add("truncated")
            if (has(flags, STOPPED_BY_USER)) add("stopped")
            if (has(flags, SHOW)) add("show")
        }
        return parts.joinToString("|")
    }
}

/**
 * Konfiguration des Schnitts. Alle Defaults sind Produkt-Defaults aus `docs/02-architecture.md`.
 */
data class SplitPolicy(
    val mode: SplitMode = SplitMode.METADATA_AND_SILENCE,
    /** Kürzere Stücke werden behalten, aber als Jingle/Werbung geflaggt. */
    val minTrackMs: Long = 45_000,
    /** Sicherheitsnetz gegen Sender, die stundenlang denselben Titel melden (0 = aus). */
    val maxTrackMs: Long = 6 * 60_000,
    /** Nur im Modus FIXED_INTERVAL. */
    val fixedIntervalMs: Long = 15 * 60_000,
    /** Suchfenster links/rechts um den nominellen Schnittpunkt. */
    val silenceSearchMs: Long = 2_000,
    val silenceThresholdDbfs: Double = -45.0,
    val silenceWindowMs: Int = 20,
    /**
     * Vorlauf/Nachlauf um die gefundene Stille (Streamripper: `--xs_offset`/`prepad`).
     *
     * Warum das hörbar wichtig ist: Die Stille-Mitte liegt manchmal einen Hauch zu spät, und schon
     * fehlt der erste Ton der Ansage. Ein Prepad von 100–300 ms rettet ihn — auf Kosten einer
     * kleinen Überlappung mit dem vorherigen Track. Beides Standard **0**: Wer nichts einstellt,
     * bekommt exakt das bisherige Verhalten.
     */
    val silencePrepadMs: Long = 0,
    val silencePostpadMs: Long = 0,
    /** Kein Track über Mitternacht (Nutzerwunsch: „je nach Tag“). */
    val splitAtDayBoundary: Boolean = true,
    val zone: ZoneId = ZoneId.systemDefault(),
    /**
     * DJ-Mixe/Sendungen erkennen und **nicht** in Einzeltitel zerlegen
     * (siehe [MixDetector], `docs/05-metadata-and-tagging.md` § 12).
     */
    val detectShows: Boolean = true,
    /** Ab dieser Konfidenz gilt eine Ansage als Sendung. */
    val showMinConfidence: Double = 0.6,
    /** So lange bleibt eine erkannte Sendung offen, auch wenn die Signale kippen. */
    val showMinDurationMs: Long = 5 * 60_000,
    /** Sicherheitsgrenze für eine Sendung (danach wird geschnitten, z. B. 3 h). */
    val showMaxTrackMs: Long = 3 * 60 * 60_000,
    /**
     * Titel **nach** einer Sendung, der noch in die Set-Datei gerutscht ist, beim Schließen wieder
     * abtrennen ([MixTailSplitter], docs/05 § 12.2 Punkt 4).
     */
    val splitShowTail: Boolean = true,
    /** Kürzere Nachläufe bleiben im Set (kein Schnipsel). */
    val showTailMinMs: Long = MixTailSplitter.MIN_TAIL_MS,
) {
    init {
        require(minTrackMs >= 0) { "minTrackMs must be >= 0" }
        require(showMinConfidence in 0.5..1.0) { "showMinConfidence must be within 0.5..1.0" }
        require(showMaxTrackMs >= 1_000) { "showMaxTrackMs must be >= 1 s" }
        require(showTailMinMs >= 0) { "showTailMinMs must be >= 0" }
        require(silenceSearchMs in 0..30_000) { "silenceSearchMs out of range" }
        require(silenceWindowMs in 5..200) { "silenceWindowMs out of range" }
        require(silencePrepadMs in 0..2_000) { "silencePrepadMs out of range" }
        require(silencePostpadMs in 0..2_000) { "silencePostpadMs out of range" }
    }
}

/**
 * Ein Eintrag der Titelliste einer Sendung: welcher Titel lief ab welcher Stelle der Datei?
 * Damit lässt sich ein 2-Stunden-Mix als **eine** Datei behalten und trotzdem in Titeln springen
 * (Cue-Sheet, Kapitel im Player, Tracklist in der Bibliothek).
 */
data class TracklistEntry(
    /** Startzeit innerhalb der Datei (nicht der Sitzung). */
    val offsetMs: Long,
    val rawTitle: String?,
    val parsed: ParsedTitle?,
    /**
     * Vor dieser Ansage lag eine Stille (Titeltrenner) — im Gegensatz zum DJ-Übergang ohne Pause.
     * Das ist das Signal, an dem [MixTailSplitter] einen Nachlauf abtrennt.
     */
    val silentBefore: Boolean = false,
)

/** Zustand beim Öffnen einer Zieldatei. */
data class TrackInfo(
    val index: Int,
    val startElapsedMs: Long,
    val startEpochMs: Long,
    val station: StationRef,
    val rawTitle: String?,
    val parsed: ParsedTitle?,
    val openedBy: CutReason,
    /** Einzelner Titel oder durchgehende Sendung (DJ-Set, Podcast …). */
    val kind: ShowKind = ShowKind.SONGS,
    /**
     * Genre des Senders aus dem ICY-Header (`icy-genre`), z. B. „Jazz“.
     *
     * Wird als `TCON` in den Tag geschrieben, **aber nur bei Einzeltiteln**: Eine Sendung bekommt
     * „Spoken Word“/„DJ Mix“, weil das ihre Art beschreibt und nicht das, was der Sender behauptet.
     */
    val stationGenre: String? = null,
)

/** Ergebnis einer fertigen Datei. */
data class TrackResult(
    val info: TrackInfo,
    val endElapsedMs: Long,
    val durationMs: Long,
    val bytes: Long,
    val frameCount: Int,
    val flags: Int,
    val fileName: String?,
    /** Titelliste, wenn die Datei eine Sendung ist (sonst leer). */
    val tracklist: List<TracklistEntry> = emptyList(),
    /** Weitere Dateien, die zu diesem Titel gehören (z. B. der abgetrennte Nachlauf einer Sendung). */
    val extraFiles: List<String> = emptyList(),
) {
    val isShow: Boolean get() = TrackFlags.has(flags, TrackFlags.SHOW)
}

/** Zusammenfassung einer Aufnahme-Session. */
data class SessionSummary(
    val station: StationRef,
    val metaInt: Int,
    val tracks: List<TrackResult>,
    val audioBytes: Long,
    val frameCount: Long,
    val durationMs: Long,
    val error: String? = null,
    /** Verworfene Xing-/Info-Header-Frames (siehe [Mp3FrameHeader.isVbrInfoFrame]). */
    val skippedVbrFrames: Int = 0,
) {
    val trackCount: Int get() = tracks.size
    val totalBytes: Long get() = tracks.sumOf { it.bytes }
}

/** Ereignisse für UI/Logging (werden synchron im Capture-Thread emittiert). */
sealed interface CaptureEvent {
    data class SessionStarted(val metaInt: Int, val stationName: String) : CaptureEvent
    data class TitleChanged(val raw: String, val parsed: ParsedTitle?) : CaptureEvent
    data class TrackStarted(val info: TrackInfo) : CaptureEvent
    data class TrackFinished(val result: TrackResult) : CaptureEvent

    /** Der Sender spielt (wahrscheinlich) eine durchgehende Sendung — es wird nicht mehr geschnitten. */
    data class ShowDetected(val kind: ShowKind, val confidence: Double, val signals: List<String>) : CaptureEvent

    /** Titelansage *innerhalb* einer Sendung: wird zur Zeitmarke in der Titelliste. */
    data class TracklistEntryAdded(val entry: TracklistEntry) : CaptureEvent
}
