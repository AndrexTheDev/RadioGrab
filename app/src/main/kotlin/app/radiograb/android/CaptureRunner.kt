package app.radiograb.android

import android.app.Notification
import android.content.Context
import app.radiograb.android.data.RadioGrabDatabase
import app.radiograb.android.data.SessionEntity
import app.radiograb.capture.CaptureEvent
import app.radiograb.capture.CaptureSupervisor
import app.radiograb.capture.FileTrackWriterFactory
import app.radiograb.capture.IcyHttpClient
import app.radiograb.capture.ReconnectPolicy
import app.radiograb.capture.SplitMode
import app.radiograb.capture.StationRef
import app.radiograb.capture.StreamOpener
import app.radiograb.capture.TrackInfo
import app.radiograb.capture.TrackNaming
import app.radiograb.metadata.ConnectorRegistry
import app.radiograb.metadata.CoverStore
import app.radiograb.metadata.MusicBrainzClient
import app.radiograb.metadata.NowPlaying
import app.radiograb.metadata.NowPlayingService
import java.io.File
import java.time.ZoneId
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import android.os.Handler
import android.os.Looper

/**
 * Die Aufnahme selbst — **ohne** Android-Dienst im Rücken.
 *
 * Warum das aus [CaptureService] herausgezogen ist: Seit Android 14 gibt es zwei zulässige Hosts für
 * eine lange Aufnahme. Bis Android 13 (und auf Wunsch weiterhin) ein `dataSync`-Vordergrunddienst;
 * ab Android 14 ein *user-initiated data transfer job* (`UserInitiatedTransferService`), das nicht
 * unter das 6-h-Budget fällt (`docs/06` § 1). Beide Hosts brauchen dieselbe Arbeit: Supervisor
 * bauen, Cover vorladen, Dateien exportieren, Verlauf schreiben, Benachrichtigung nachführen.
 *
 * Der Runner kennt deshalb nur zwei Andockpunkte:
 *  * [showNotification] — wie die Benachrichtigung auf den Bildschirm kommt (Dienst:
 *    `startForeground`/`notify`; Job: `JobService.setNotification`).
 *  * [onFinished] — Aufräumen des Hosts, wenn die Aufnahme von selbst endet.
 *
 * Alles andere (Zeitpläne, Prozess-Kill, Fortsetzen) bleibt beim Host bzw. in [SessionMarker].
 */
class CaptureRunner(
    context: Context,
    private val showNotification: (Notification) -> Unit,
    private val onFinished: () -> Unit,
) {

    /**
     * Immer der **Anwendungskontext**: Der Runner liegt statisch in [CaptureRuntime] (damit
     * Oberfläche und Benachrichtigung ihn erreichen) und darf deshalb keinen Dienst festhalten —
     * sonst lebt ein beendeter `CaptureService` samt Benachrichtigung weiter (Lint:
     * `StaticFieldLeak`).
     */
    private val context: Context = context.applicationContext

    /** Momentaufnahme der Einstellungen beim Start (gilt für diese Session). */
    private var exportTargets: RecordingExport.Targets = RecordingExport.Targets.NONE
    @Volatile
    private var sessionStartedAtMs: Long = 0

    /** Zeitplan, der diese Sitzung gestartet hat (für den Verlauf), sonst `null`. */
    private var sessionScheduleLabel: String? = null

    /** MP3-Dekoder für die Stille-Suche; `null`, wenn das Gerät keinen hat oder der Modus ihn nicht braucht. */
    private var pcmDecoder: MediaCodecPcmDecoder? = null

    /** Beendet die Aufnahme nach einer festen Dauer — für Zeitpläne. */
    private val stopHandler = Handler(Looper.getMainLooper())
    private var embedCover: Boolean = false

    private var supervisor: CaptureSupervisor? = null
    private var worker: Thread? = null

    /** Sender und Zielordner der laufenden Session. */
    private var station: StationRef? = null
    private var targetDir: File? = null

    /** Stations-API (nur wenn eingeschaltet) und Cover-Cache. */
    private var stationApi: NowPlayingService? = null
    private var coverStore: CoverStore? = null

    /**
     * MusicBrainz als Cover-Rückfallebene — nur wenn der Nutzer sie eingeschaltet hat
     * (`docs/05` § 7.3). Kein zweiter Client: Suche, Takt und `User-Agent` liegen in
     * [MusicBrainzClient], damit es genau eine MusicBrainz-Implementierung gibt.
     */
    private var musicBrainz: MusicBrainzClient? = null

    /**
     * `true`, wenn die Sitzung **nicht** sauber zu Ende ging (Zeitbudget, Prozess-Kill, harter
     * Fehler). Dann bleibt der Marker in [SessionMarker] stehen und die Oberfläche bietet
     * „Fortsetzen“ an — siehe `docs/06` § 6.
     */
    @Volatile
    private var interrupted: Boolean = false

    /** Vom Vorladen gemerkte Cover-URL — beim Schließen der Datei wird nur noch die Platte gelesen. */
    @Volatile
    private var currentCoverUrl: String? = null

    /** `true`, solange eine Aufnahme läuft. */
    val isRunning: Boolean get() = supervisor != null || worker?.isAlive == true

    /** Cover-Vorladen und Export laufen hier — getrennt von Aufnahme und UI. */
    private val backgroundExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "radiograb-cover-export").apply { isDaemon = true }
        }

    /** Ein Registry-Objekt pro Aufnahme; die Connectoren sind zustandslos. */
    private val nowPlayingRegistry by lazy { ConnectorRegistry.defaults() }

    // ---------------------------------------------------------------- Aufnahme

    /**
     * Startet die Aufnahme. Mehrfachaufrufe sind harmlos: Läuft schon eine, passiert nichts.
     *
     * @param stopAfterMs > 0 beendet die Aufnahme nach dieser Dauer von selbst (Zeitpläne).
     * @param scheduleLabel Kurzform des Zeitplans, der diese Aufnahme gestartet hat — landet im
     *   Verlauf („Letzte Sitzungen“). `null` heißt: von Hand gestartet.
     */
    fun start(target: StationRef, stopAfterMs: Long = 0L, scheduleLabel: String? = null) {
        if (supervisor != null) return
        CaptureStatus.markStarted(target)

        val settings = SettingsRepository(context)
        val dir = File(context.filesDir, "RadioGrab")
        station = target
        targetDir = dir
        exportTargets = RecordingExport.Targets.of(context, settings.state.value)
        embedCover = settings.state.value.embedCover
        interrupted = false
        sessionScheduleLabel = scheduleLabel
        sessionStartedAtMs = System.currentTimeMillis()
        SessionMarker.markStarted(context, target)
        coverStore = CoverStore(File(context.filesDir, "covers"))
        currentCoverUrl = null

        // Stations-API nur, wenn der Nutzer sie will — und nur für *diesen* Sender.
        val api: NowPlayingService? =
            if (settings.state.value.useStationApi) NowPlayingService(nowPlayingRegistry) else null
        stationApi = api
        musicBrainz = if (settings.state.value.useCoverLookup) MusicBrainzClient() else null

        val nowPlaying: ((TrackInfo) -> NowPlaying?)? = if (api != null) {
            val provider: (TrackInfo) -> NowPlaying? = { _ -> api.fetch(target) }
            provider
        } else {
            null
        }

        // Cover kommen heute aus der Stations-API; ohne sie gibt es keine Bild-URL.
        val coverProvider: ((TrackInfo) -> ByteArray?)? = if (api != null && embedCover) {
            val provider: (TrackInfo) -> ByteArray? = { _ -> cachedCover() }
            provider
        } else {
            null
        }

        // Ein Dekoder pro Aufnahme; er lebt genau so lange wie die Aufnahme.
        pcmDecoder?.close()
        val decoder = if (settings.toPolicy().mode == SplitMode.METADATA_AND_SILENCE) {
            runCatching { MediaCodecPcmDecoder() }.getOrNull()
        } else {
            null
        }
        pcmDecoder = decoder

        val running = CaptureSupervisor(
            opener = StreamOpener(IcyHttpClient(readTimeoutMs = 30_000)),
            writerFactory = FileTrackWriterFactory(
                directory = dir,
                naming = TrackNaming(zone = ZoneId.systemDefault()),
                coverProvider = coverProvider,
                nowPlaying = nowPlaying,
                splitShowTail = settings.state.value.splitShowTail,
            ),
            policy = settings.toPolicy(),
            reconnect = ReconnectPolicy(),
            // Stille-Suche nur im Modus „Titel + Stille“: Dort verfeinert sie den Schnitt auf die
            // Stille vor der Ansage (docs/03 § 4). Ohne System-Dekoder bleibt es beim Metadaten-Schnitt.
            pcmDecoder = decoder,
            events = { event -> onCaptureEvent(event) },
        )
        supervisor = running

        worker = Thread({
            val outcome = runCatching { running.run(target.streamUrl, target) }
            supervisor = null
            if (outcome.isFailure) {
                // Harter Fehler (nicht: normaler Sendeschluss) → Resume anbieten.
                interrupted = true
            } else {
                SessionMarker.markStopped(context)
            }
            val message = when {
                outcome.isFailure -> "Fehler: ${outcome.exceptionOrNull()?.message}"
                else -> "Beendet: ${outcome.getOrNull()?.endReason}"
            }
            CaptureStatus.markStopped(message)
            // Grund der Beendigung in den Verlauf, bevor der Dienst verschwindet.
            recordSession(message)
            showNotification(CaptureNotifications.build(context, CaptureNotifications.runningTitle(context), message))
            finish()
        }, "radiograb-capture").apply { start() }

        // Zeitplan: nach der gewünschten Dauer von selbst aufhören („Sendung vorbei“).
        if (stopAfterMs > 0) {
            stopHandler.postDelayed(
                { stop("Zeitplan beendet") },
                stopAfterMs,
            )
        }
    }

    /**
     * Beendet die Aufnahme.
     *
     * @param interrupted `true` lässt den [SessionMarker] stehen, damit die App „Fortsetzen“ anbietet
     *   (Zeitbudget des Systems, harter Fehler).
     */
    fun stop(reason: String, interrupted: Boolean = false) {
        if (interrupted) this.interrupted = true
        stopHandler.removeCallbacksAndMessages(null)
        pcmDecoder?.close()
        pcmDecoder = null
        if (!this.interrupted) SessionMarker.markStopped(context)
        recordSession(reason)
        supervisor?.stop()
        supervisor = null
        if (worker?.isAlive == true) worker?.interrupt()
        worker = null
        CaptureStatus.markStopped(reason)
        finish()
    }

    /** Räumt die Hintergrundarbeiten auf — kurz warten, damit die letzte Kopie nicht verloren geht. */
    fun shutdown() {
        stop("Aufnahme beendet")
        backgroundExecutor.shutdown()
        runCatching {
            backgroundExecutor.awaitTermination(BACKGROUND_SHUTDOWN_SECONDS, TimeUnit.SECONDS)
        }
    }

    private fun finish() {
        stopHandler.removeCallbacksAndMessages(null)
        onFinished()
    }

    /**
     * Verlauf schreiben (`data/SessionEntity`): Sender, Dauer, Dateien/Bytes und der Grund.
     *
     * Ein einzelner `INSERT` auf einem Hintergrund-Dispatcher; `runBlocking` nur, damit der Eintrag
     * auch dann noch landet, wenn der Host unmittelbar danach beendet wird. Fehler bleiben hier —
     * ein fehlender Verlaufseintrag darf keine Aufnahme kosten.
     */
    private fun recordSession(reason: String) {
        val current = station ?: return
        val startedAt = sessionStartedAtMs
        if (startedAt == 0L) return
        sessionStartedAtMs = 0L
        val snapshot = CaptureStatus.state.value
        runCatching {
            runBlocking(Dispatchers.IO) {
                val dao = RadioGrabDatabase.get(context.applicationContext).sessions()
                dao.insert(
                    SessionEntity(
                        stationName = current.name,
                        streamUrl = current.streamUrl,
                        startedAtMs = startedAt,
                        endedAtMs = System.currentTimeMillis(),
                        files = snapshot.files,
                        bytes = snapshot.bytes,
                        endReason = reason,
                        interrupted = interrupted,
                        scheduleLabel = sessionScheduleLabel,
                    ),
                )
                dao.prune()
            }
        }
    }

    private fun onCaptureEvent(event: CaptureEvent) {
        CaptureStatus.onEvent(event)
        when (event) {
            // Beim Sitzungsstart gibt es noch keinen Titel (nur das Stations-Cover), beim Titel
            // zusätzlich die MusicBrainz-Suche als Rückfallebene.
            is CaptureEvent.SessionStarted -> prefetchCover(null)
            is CaptureEvent.TrackStarted -> prefetchCover(event.info)
            is CaptureEvent.TrackFinished -> exportWhenWanted(event)
            else -> Unit
        }
        // Titel in die Benachrichtigung spiegeln — der Nutzer sieht, was gerade läuft.
        val line = CaptureStatus.describe(event) ?: return
        showNotification(
            CaptureNotifications.build(context, CaptureNotifications.runningTitle(context), line),
        )
    }

    // ---------------------------------------------------------------- Cover

    /**
     * Lädt das Cover des laufenden Titels **bevor** die Datei geschlossen wird. Der Puffer ist
     * großzügig: Tracks dauern Minuten, der Download Sekunden. Schlägt es fehl, bleibt die Datei
     * ohne Bild — kein Grund, die Aufnahme zu stören.
     */
    private fun prefetchCover(info: TrackInfo?) {
        if (!embedCover) return
        val current = station ?: return
        val store = coverStore ?: return
        val api = stationApi
        val musicBrainz = this.musicBrainz
        runCatching {
            backgroundExecutor.execute {
                // Erst die Stations-API (sie weiß, was gerade läuft), dann — falls eingeschaltet —
                // MusicBrainz/Cover-Art-Archive. Beides hier, weil Netz nur auf diesem Thread läuft.
                val fromStation = api?.let { service ->
                    runCatching { service.fetch(current) }.getOrNull()?.coverUrl?.takeIf { it.isNotBlank() }
                }
                val url = fromStation ?: lookupCover(musicBrainz, info) ?: return@execute
                currentCoverUrl = url
                // Zweiter Aufruf trifft den Cache — pro Cover also genau ein Download.
                val raw = runCatching { store.fetch(url) }.getOrNull() ?: return@execute
                // Gleich klein ablegen: dann muss beim Tag-Schreiben nicht erneut komprimiert werden.
                val small = CoverEncoder.shrink(raw)
                if (small != null && small.size < raw.size) store.store(url, small)
            }
        }
    }

    /**
     * MusicBrainz-Suche für den laufenden Titel; `null`, wenn sie aus ist, kein Titel bekannt ist
     * oder nichts gefunden wurde. Fehler bleiben hier — ein fehlendes Cover ist kein Aufnahmefehler.
     */
    private fun lookupCover(musicBrainz: MusicBrainzClient?, info: TrackInfo?): String? {
        if (musicBrainz == null || info == null) return null
        val artist = info.parsed?.artist
        val title = info.parsed?.title ?: info.rawTitle ?: return null
        return runCatching { musicBrainz.coverFor(title, artist) }.getOrNull()
    }

    /** Nur aus dem Cache — hier darf **kein** Netzverkehr entstehen (läuft im Aufnahme-Thread). */
    private fun cachedCover(): ByteArray? = runCatching {
        val url = currentCoverUrl ?: return null
        val bytes = coverStore?.get(url) ?: return null
        CoverEncoder.shrink(bytes) ?: bytes.takeIf { it.size <= CoverEncoder.MAX_EMBED_BYTES }
    }.getOrNull()

    // ---------------------------------------------------------------- Export

    /**
     * Kopiert die eben fertiggestellten Dateien (auch einen abgetrennten Nachlauf) in den
     * Musikordner. Fehler bleiben hier: eine misslungene Kopie darf die Aufnahme nicht stören,
     * und der Nutzer kann sie in der Bibliothek jederzeit nachholen.
     */
    private fun exportWhenWanted(event: CaptureEvent.TrackFinished) {
        if (!exportTargets.any) return
        val dir = targetDir ?: return
        val names = listOfNotNull(event.result.fileName) + event.result.extraFiles
        val files = names.mapNotNull { name -> name.takeIf { it.isNotBlank() }?.let { File(dir, it) } }
            .filter { it.isFile }
        if (files.isEmpty()) return
        runCatching {
            val targets = exportTargets
            backgroundExecutor.execute {
                RecordingExport.run(context.applicationContext, files, targets) { file -> TrackTags.read(file) }
            }
        }
    }

    companion object {
        /** Wie lange beim Beenden auf laufende Cover-/Kopierarbeiten gewartet wird. */
        private const val BACKGROUND_SHUTDOWN_SECONDS = 3L
    }
}
