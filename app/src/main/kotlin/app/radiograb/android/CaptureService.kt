package app.radiograb.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import app.radiograb.capture.CaptureEvent
import app.radiograb.capture.CaptureSupervisor
import app.radiograb.capture.FileTrackWriterFactory
import app.radiograb.capture.IcyHttpClient
import app.radiograb.capture.ReconnectPolicy
import app.radiograb.capture.SplitMode
import app.radiograb.capture.SplitPolicy
import app.radiograb.capture.StationRef
import app.radiograb.capture.StreamOpener
import app.radiograb.capture.TrackInfo
import app.radiograb.capture.TrackNaming
import app.radiograb.android.data.RadioGrabDatabase
import app.radiograb.android.data.SessionEntity
import app.radiograb.metadata.ConnectorRegistry
import app.radiograb.metadata.CoverStore
import app.radiograb.metadata.NowPlaying
import app.radiograb.metadata.NowPlayingService
import java.io.File
import java.time.ZoneId
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Vordergrunddienst für **eine** laufende Aufnahme (`docs/06`, M1b).
 *
 * Warum ein Dienst und nicht ein Thread in der Activity: Eine Radiosendung dauert Stunden, die
 * Activity darf sterben. Android erlaubt Netz-/Dateiarbeit im Hintergrund nur mit einem
 * Vordergrunddienst; `dataSync` ist hier der passende Typ (`docs/00`: 6 h/24 h-Budget, Fallback
 * `mediaPlayback` bei Bedarf).
 *
 * Der Dienst ist absichtlich dünn: Er kennt nur Start/Stop, die Benachrichtigung und den
 * Ereignis-Kanal zur UI. Die Arbeit selbst macht der JVM-Kern (`CaptureSupervisor`), der ohne
 * Android testbar bleibt.
 *
 * Zwei Nebenaufgaben laufen auf einem eigenen Thread, **nie** im Aufnahme-Thread (ein Netz- oder
 * Kopiervorgang dort würde den Socket stehen lassen und Frames kosten):
 *  * **Cover vorladen** — beim Titelwechsel wird das Stations-Cover geholt, verkleinert und in den
 *    `CoverStore` gelegt. Beim Schließen der Datei liegt es damit schon auf der Platte.
 *  * **Export** — jede fertige Datei geht in die eingeschalteten Ziele (`RecordingExport`:
 *    Musikordner und/oder ein vom Nutzer gewählter SAF-Ordner).
 *
 * Beim Beenden wartet der Dienst kurz auf laufende Kopien, damit die letzte Datei nicht verloren
 * geht.
 */
class CaptureService : Service() {

    /** Momentaufnahme der Einstellungen beim Start (gilt für diese Session). */
    private var exportTargets: RecordingExport.Targets = RecordingExport.Targets.NONE
    @Volatile
    private var sessionStartedAtMs: Long = 0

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
     * `true`, wenn die Sitzung **nicht** sauber zu Ende ging (Zeitbudget, Prozess-Kill, harter
     * Fehler). Dann bleibt der Marker in [SessionMarker] stehen und die Oberfläche bietet
     * „Fortsetzen“ an — siehe `docs/06` § 6.
     */
    @Volatile
    private var interrupted: Boolean = false

    /** Vom Vorladen gemerkte Cover-URL — beim Schließen der Datei wird nur noch die Platte gelesen. */
    @Volatile
    private var currentCoverUrl: String? = null

    /** Cover-Vorladen und Export laufen hier — getrennt von Aufnahme und UI. */
    private val backgroundExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "radiograb-cover-export").apply { isDaemon = true }
        }

    /** Ein Registry-Objekt pro Dienst; die Connectoren sind zustandslos. */
    private val nowPlayingRegistry by lazy { ConnectorRegistry.defaults() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCapture(reason = "Nutzer hat gestoppt")
                return START_NOT_STICKY
            }
            else -> {
                val station = stationFrom(intent)
                startCapture(station, intent?.getLongExtra(EXTRA_STOP_AFTER_MS, 0L) ?: 0L)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopCapture(reason = "Dienst beendet")
        backgroundExecutor.shutdown()
        runCatching { backgroundExecutor.awaitTermination(BACKGROUND_SHUTDOWN_SECONDS, TimeUnit.SECONDS) }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Aufnahme

    private fun startCapture(target: StationRef, stopAfterMs: Long = 0L) {
        if (supervisor != null) return
        startForeground(NOTIFICATION_ID, buildNotification(getString(R.string.capture_running), target.name))
        CaptureStatus.markStarted(target)

        val settings = SettingsRepository(this)
        val dir = File(filesDir, "RadioGrab")
        station = target
        targetDir = dir
        exportTargets = RecordingExport.Targets.of(this, settings.state.value)
        embedCover = settings.state.value.embedCover
        interrupted = false
        sessionStartedAtMs = System.currentTimeMillis()
        SessionMarker.markStarted(this, target)
        coverStore = CoverStore(File(filesDir, "covers"))
        currentCoverUrl = null

        // Stations-API nur, wenn der Nutzer sie will — und nur für *diesen* Sender.
        val api: NowPlayingService? =
            if (settings.state.value.useStationApi) NowPlayingService(nowPlayingRegistry) else null
        stationApi = api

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
                SessionMarker.markStopped(this)
            }
            val message = when {
                outcome.isFailure -> "Fehler: ${outcome.exceptionOrNull()?.message}"
                else -> "Beendet: ${outcome.getOrNull()?.endReason}"
            }
            CaptureStatus.markStopped(message)
            // Grund der Beendigung in den Verlauf, bevor der Dienst verschwindet.
            recordSession(message)
            updateNotification(message)
            stopSelf()
        }, "radiograb-capture").apply { start() }

        // Zeitplan: nach der gewünschten Dauer von selbst aufhören („Sendung vorbei“).
        if (stopAfterMs > 0) {
            stopHandler.postDelayed(
                { stopCapture(reason = "Zeitplan beendet") },
                stopAfterMs,
            )
        }
    }

    private fun stopCapture(reason: String) {
        stopHandler.removeCallbacksAndMessages(null)
        pcmDecoder?.close()
        pcmDecoder = null
        if (!interrupted) SessionMarker.markStopped(this)
        recordSession(reason)
        supervisor?.stop()
        supervisor = null
        if (worker?.isAlive == true) worker?.interrupt()
        worker = null
        CaptureStatus.markStopped(reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * Verlauf schreiben (`data/SessionEntity`): Sender, Dauer, Dateien/Bytes und der Grund.
     *
     * Ein einzelner `INSERT` auf einem Hintergrund-Dispatcher; `runBlocking` nur, damit der Eintrag
     * auch dann noch landet, wenn der Dienst unmittelbar danach beendet wird. Fehler bleiben hier —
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
                val dao = RadioGrabDatabase.get(applicationContext).sessions()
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
                    ),
                )
                dao.prune()
            }
        }
    }

    private fun onCaptureEvent(event: CaptureEvent) {
        CaptureStatus.onEvent(event)
        when (event) {
            is CaptureEvent.SessionStarted -> prefetchCover()
            is CaptureEvent.TrackStarted -> prefetchCover()
            is CaptureEvent.TrackFinished -> exportWhenWanted(event)
            else -> Unit
        }
        // Titel in die Benachrichtigung spiegeln — der Nutzer sieht, was gerade läuft.
        val line = CaptureStatus.describe(event) ?: return
        updateNotification(line)
    }

    /**
     * Android 15 beendet `dataSync`-Dienste nach 6 h im 24-h-Fenster (`docs/06` § 1). Statt eines
     * harten Kills durch das System beenden wir hier **selbst** und ordentlich: Datei schließen,
     * Benachrichtigung aktualisieren, Marker stehen lassen (→ „Fortsetzen“ in der App).
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        interrupted = true
        stopCapture(reason = "Zeitbudget erschöpft (Android-Limit für Hintergrundaufnahmen)")
    }

    // ---------------------------------------------------------------- Cover

    /**
     * Lädt das Cover des laufenden Titels **bevor** die Datei geschlossen wird. Der Puffer ist
     * großzügig: Tracks dauern Minuten, der Download Sekunden. Schlägt es fehl, bleibt die Datei
     * ohne Bild — kein Grund, die Aufnahme zu stören.
     */
    private fun prefetchCover() {
        if (!embedCover) return
        val api = stationApi ?: return
        val current = station ?: return
        val store = coverStore ?: return
        runCatching {
            backgroundExecutor.execute {
                val nowPlaying = runCatching { api.fetch(current) }.getOrNull() ?: return@execute
                val url = nowPlaying.coverUrl?.takeIf { it.isNotBlank() } ?: return@execute
                currentCoverUrl = url
                // Zweiter Aufruf trifft den Cache — pro Cover also genau ein Download.
                val raw = runCatching { store.fetch(url) }.getOrNull() ?: return@execute
                // Gleich klein ablegen: dann muss beim Tag-Schreiben nicht erneut komprimiert werden.
                val small = CoverEncoder.shrink(raw)
                if (small != null && small.size < raw.size) store.store(url, small)
            }
        }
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
                RecordingExport.run(applicationContext, files, targets) { file -> TrackTags.read(file) }
            }
        }
    }

    // ---------------------------------------------------------------- Benachrichtigung

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.capture_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.capture_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(getString(R.string.capture_running), text))
    }

    private fun stationFrom(intent: Intent?): StationRef {
        val url = intent?.getStringExtra(EXTRA_URL) ?: DEMO_STATION.streamUrl
        val name = intent?.getStringExtra(EXTRA_NAME) ?: DEMO_STATION.name
        return StationRef(uuid = intent?.getStringExtra(EXTRA_UUID) ?: name, name = name, streamUrl = url)
    }

    companion object {
        private const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 42

        /** Wie lange der Dienst beim Beenden auf laufende Cover-/Kopierarbeiten wartet. */
        private const val BACKGROUND_SHUTDOWN_SECONDS = 3L
        const val ACTION_STOP = "app.radiograb.action.STOP"
        const val EXTRA_URL = "app.radiograb.extra.URL"
        const val EXTRA_NAME = "app.radiograb.extra.NAME"
        const val EXTRA_UUID = "app.radiograb.extra.UUID"

        /** > 0: Aufnahme nach dieser Zeit selbst beenden (Zeitplan, `docs/10`). */
        const val EXTRA_STOP_AFTER_MS = "app.radiograb.extra.STOP_AFTER_MS"

        /** Fallback, falls die App ohne Sender startet (Play-Button auf der Hauptseite). */
        val DEMO_STATION = StationRef(
            uuid = "demo",
            name = "Radio Example",
            streamUrl = "http://stream.example/jazz",
        )

        /**
         * @param stopAfterMs > 0 beendet die Aufnahme nach dieser Dauer von selbst (Zeitpläne);
         *   0 bedeutet: läuft, bis der Nutzer stoppt oder der Stream endet.
         */
        fun start(context: Context, station: StationRef, stopAfterMs: Long = 0L) {
            val intent = Intent(context, CaptureService::class.java)
                .putExtra(EXTRA_URL, station.streamUrl)
                .putExtra(EXTRA_NAME, station.name)
                .putExtra(EXTRA_UUID, station.uuid)
                .putExtra(EXTRA_STOP_AFTER_MS, stopAfterMs)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
        }
    }
}
