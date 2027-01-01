package app.radiograb.capture

import java.io.Closeable
import java.io.IOException

/**
 * Wacht über eine Aufnahme-Sitzung, die länger dauern soll als eine TCP-Verbindung hält.
 *
 * Ein Radiosender bricht die Verbindung im Alltag ständig ab: Server-Wartung, Lastverteiler,
 * WLAN-Wechsel, Doze. Ein Recorder, der beim ersten `IOException` aufhört, nimmt praktisch nichts
 * auf. Dieser Supervisor verbindet deshalb immer wieder neu — mit Backoff, Obergrenze und der
 * Regel, *nicht* bei Fehlern zu wiederholen, die nie besser werden (404, HLS, unbekanntes Format).
 *
 * Was dabei bewusst **nicht** passiert:
 *  * Es wird nichts zusammengeklebt: jeder Verbindungsabschnitt ist ein eigener
 *    [CaptureEngine]-Lauf mit eigener [SessionSummary]; offene Titel werden beim Abbruch korrekt
 *    abgeschlossen (Flag [TrackFlags.TRUNCATED]), nicht verworfen.
 *  * Die Titel-Nummerierung läuft weiter (`firstTrackIndex`), Dateinamen kollidieren also nicht
 *    und `TRCK` bleibt fortlaufend.
 *  * Der Stopp ist ein Zustand, kein Abbruch von außen: [stop] beendet die laufende Engine sauber.
 *
 * ```kotlin
 * CaptureSupervisor(opener, writerFactory, SplitPolicy()).use { supervisor ->
 *     val outcome = supervisor.run(url, station)     // blockiert
 *     println("${outcome.trackCount} Titel aus ${outcome.segments.size} Abschnitten")
 * }
 * ```
 */
class CaptureSupervisor(
    private val opener: StreamOpener,
    private val writerFactory: TrackWriterFactory,
    private val policy: SplitPolicy = SplitPolicy(),
    private val reconnect: ReconnectPolicy = ReconnectPolicy(),
    private val pcmDecoder: PcmDecoder? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleeper: (Long) -> Unit = { millis -> Thread.sleep(millis) },
    private val events: (CaptureEvent) -> Unit = {},
) : Closeable {

    /** Ein zusammenhängender Verbindungsabschnitt (eine [CaptureEngine]-Ausführung). */
    data class Segment(
        val attempt: Int,
        val startedAtEpochMs: Long,
        val waitedMs: Long,
        val summary: SessionSummary,
    )

    /** Warum die Sitzung geendet hat — ein Stopp ist kein Fehler, eine Grenze auch nicht. */
    enum class EndReason {
        /** Nutzer (oder Dienst) hat gestoppt. */
        STOPPED_BY_USER,

        /** Konfigurierte Reconnect-Grenze erreicht (nur wenn `maxReconnects > 0`). */
        RECONNECT_LIMIT,

        /** Zu viele Fehlversuche in Folge (`maxAttempts`). */
        ATTEMPTS_EXHAUSTED,

        /** Fehler, der sich nicht durch Wiederholen beheben lässt (404/403/410). */
        FATAL_ERROR,

        /** Sender liefert ein nicht unterstütztes Format (z. B. HLS). */
        UNSUPPORTED_STREAM,
    }

    class Outcome(
        val segments: List<Segment>,
        val endReason: EndReason,
        /** Meldung zum Ende — bei [EndReason.FATAL_ERROR]/[EndReason.UNSUPPORTED_STREAM] der Grund. */
        val error: String?,
        val attempts: Int,
    ) {
        val tracks: List<TrackResult> get() = segments.flatMap { it.summary.tracks }
        val trackCount: Int get() = tracks.size
        val durationMs: Long get() = segments.sumOf { it.summary.durationMs }
        val audioBytes: Long get() = segments.sumOf { it.summary.audioBytes }
        val reconnects: Int get() = (segments.size - 1).coerceAtLeast(0)
        val stoppedByUser: Boolean get() = endReason == EndReason.STOPPED_BY_USER
    }

    private sealed interface AttemptResult
    private class Success(
        val summary: SessionSummary,
        val startedAtEpochMs: Long,
        val stableMs: Long,
    ) : AttemptResult

    private class Failure(val message: String, val permanent: Boolean) : AttemptResult

    @Volatile
    private var stopping = false

    @Volatile
    private var currentConnection: StreamOpener.OpenedStream? = null

    @Volatile
    private var currentEngine: CaptureEngine? = null

    private var trackCounter = 0

    /** Wie [stop] — erlaubt `use { … }`. */
    override fun close() = stop()

    /** Bittet die Sitzung zu enden: laufender Titel wird abgeschlossen, kein Reconnect mehr. */
    fun stop() {
        stopping = true
        currentEngine?.stop()
        // Ein blockierender Socket-Read würde sonst bis zum Timeout warten.
        try {
            currentConnection?.close()
        } catch (_: IOException) {
            // egal — es wird ohnehin beendet
        }
    }

    /** Blockiert bis [stop] gerufen wird, die Sitzung regulär endet oder aufgegeben wird. */
    fun run(url: String, station: StationRef, sessionStartEpochMs: Long = clock()): Outcome {
        val segments = mutableListOf<Segment>()
        var attempt = 0
        var failures = 0
        var nextDelay = reconnect.initialDelayMs
        var waitedBeforeAttempt = 0L

        while (true) {
            if (stopping) {
                return Outcome(segments, EndReason.STOPPED_BY_USER, error = null, attempts = attempt)
            }

            val startedAt = clock()
            val result: AttemptResult = try {
                attemptOnce(
                    url = url,
                    station = station,
                    // Nach einem Abbruch zählt die Zeit ab dem neuen Versuch, sonst ab Sitzungsstart.
                    sessionStartEpochMs = if (attempt == 0) sessionStartEpochMs else startedAt,
                )
            } catch (e: UnsupportedStreamException) {
                return Outcome(segments, EndReason.UNSUPPORTED_STREAM, e.message, attempts = attempt + 1)
            } catch (e: IcyHttpException) {
                if (e.isRetryable) {
                    Failure(e.message ?: "HTTP ${e.statusCode}", permanent = false)
                } else {
                    return Outcome(segments, EndReason.FATAL_ERROR, e.message, attempts = attempt + 1)
                }
            } catch (e: IOException) {
                Failure(e.message ?: "I/O error", permanent = false)
            }

            when (result) {
                is Success -> {
                    segments += Segment(
                        attempt = attempt,
                        startedAtEpochMs = result.startedAtEpochMs,
                        waitedMs = waitedBeforeAttempt,
                        summary = result.summary,
                    )
                    if (result.summary.error == null) {
                        // Reguläres Verbindungsende (Sender schließt): sofort weiter, kein Backoff.
                        if (!reconnect.alwaysBackoff) nextDelay = reconnect.initialDelayMs
                        failures = 0
                    } else {
                        failures++
                    }
                    if (result.stableMs >= reconnect.resetAfterMs) {
                        failures = 0
                        nextDelay = reconnect.initialDelayMs
                    }
                }

                is Failure -> {
                    failures++
                }
            }

            if (stopping) {
                return Outcome(segments, EndReason.STOPPED_BY_USER, error = null, attempts = attempt + 1)
            }
            if (reconnect.maxReconnects > 0 && attempt >= reconnect.maxReconnects) {
                return Outcome(segments, EndReason.RECONNECT_LIMIT, error = null, attempts = attempt + 1)
            }
            if (reconnect.maxAttempts > 0 && failures >= reconnect.maxAttempts) {
                val lastError = (result as? Failure)?.message ?: segments.lastOrNull()?.summary?.error
                return Outcome(segments, EndReason.ATTEMPTS_EXHAUSTED, lastError, attempts = attempt + 1)
            }

            attempt++
            waitedBeforeAttempt = nextDelay
            nextDelay = minOf((nextDelay * reconnect.backoffFactor).toLong(), reconnect.maxDelayMs)
            sleep(waitedBeforeAttempt)
        }
    }

    private fun attemptOnce(
        url: String,
        station: StationRef,
        sessionStartEpochMs: Long,
    ): AttemptResult {
        val connection = opener.open(url)
        currentConnection = connection
        try {
            val engine = CaptureEngine(
                audio = connection.stream,
                head = connection.head,
                station = station,
                writerFactory = writerFactory,
                policy = policy,
                sessionStartEpochMs = sessionStartEpochMs,
                pcmDecoder = pcmDecoder,
                events = events,
                firstTrackIndex = trackCounter,
            )
            currentEngine = engine
            val summary = engine.run()
            trackCounter += summary.trackCount
            return Success(summary = summary, startedAtEpochMs = sessionStartEpochMs, stableMs = summary.durationMs)
        } finally {
            currentEngine = null
            currentConnection = null
            connection.close()
        }
    }

    private fun sleep(millis: Long) {
        if (millis <= 0) return
        try {
            sleeper(millis)
        } catch (_: InterruptedException) {
            stopping = true
            Thread.currentThread().interrupt()
        }
    }
}

/**
 * Wie oft und wie lange nach einem Abbruch neu verbunden wird.
 *
 * Defaults sind auf „Stundenaufnahme“ ausgelegt: erster Versuch nach 1 s, Verdopplung bis 60 s,
 * unbegrenzt viele Versuche. [maxAttempts] begrenzt die **Fehlversuche in Folge** (0 = unbegrenzt);
 * nach [resetAfterMs] stabiler Aufnahme beginnt der Backoff wieder bei [initialDelayMs].
 */
data class ReconnectPolicy(
    /**
     * Wie viele **Reconnects** eine Sitzung insgesamt machen darf (0 = unbegrenzt).
     *
     * Schützt vor Endlosschleifen gegen Sender, die jede Verbindung sofort sauber schließen:
     * ohne Grenze würde der Recorder mit 0 ms Pause in einer Wiederholungsschleife hängen.
     */
    val maxReconnects: Int = 0,
    val maxAttempts: Int = 0,
    val initialDelayMs: Long = 1_000,
    val backoffFactor: Double = 2.0,
    val maxDelayMs: Long = 60_000,
    val resetAfterMs: Long = 120_000,
    /**
     * `true` = auch nach einem *sauberen* Verbindungsende (Sender schließt) den Backoff anwenden.
     * Default `false`: dann wird sofort neu verbunden, weil Sender statische Dateien oft einfach
     * „zu Ende“ liefern.
     */
    val alwaysBackoff: Boolean = false,
)

/** Macht aus einem Statuscode die Entscheidung „nochmal versuchen“ oder „aufgeben“. */
internal val IcyHttpException.isRetryable: Boolean
    get() = when (statusCode) {
        0 -> true // Netz-/Protokollfehler
        408, 425, 429 -> true // Server zu langsam / zu viele Anfragen
        in 500..599 -> true // Serverfehler, oft vorübergehend
        in 400..499 -> false // 404/403/410: Station weg oder gesperrt
        else -> true
    }
