package app.radiograb.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import app.radiograb.capture.CaptureEvent
import app.radiograb.capture.CaptureSupervisor
import app.radiograb.capture.FileTrackWriterFactory
import app.radiograb.capture.IcyHttpClient
import app.radiograb.capture.ReconnectPolicy
import app.radiograb.capture.SplitPolicy
import app.radiograb.capture.StationRef
import app.radiograb.capture.StreamOpener
import app.radiograb.capture.TrackInfo
import app.radiograb.capture.TrackNaming
import app.radiograb.metadata.ConnectorRegistry
import app.radiograb.metadata.NowPlaying
import app.radiograb.metadata.NowPlayingService
import java.io.File
import java.time.ZoneId
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
 * Neu in diesem Schnitt: jede **fertige** Datei wird auf einem eigenen Thread in den Musikordner
 * kopiert (`MediaStoreExport`), wenn die Einstellung „In den Musikordner kopieren“ an ist.
 * Absichtlich nicht im Aufnahme-Thread — ein Kopiervorgang darf den Socket nicht blockieren,
 * sonst verliert der Stream Frames. Beim Beenden wartet der Dienst kurz auf laufende Kopien.
 */
class CaptureService : Service() {

    /** Momentaufnahme der Einstellung beim Start (gilt für diese Session). */
    private var autoExport: Boolean = false

    private var supervisor: CaptureSupervisor? = null
    private var worker: Thread? = null

    /** Zielordner der laufenden Session (Quelle für den Export). */
    private var targetDir: File? = null

    /** Kopien laufen hier — getrennt von Aufnahme und UI. */
    private val exportExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "radiograb-export").apply { isDaemon = true }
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
                startCapture(station)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopCapture(reason = "Dienst beendet")
        exportExecutor.shutdown()
        runCatching { exportExecutor.awaitTermination(EXPORT_SHUTDOWN_SECONDS, TimeUnit.SECONDS) }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Aufnahme

    private fun startCapture(station: StationRef) {
        if (supervisor != null) return
        startForeground(NOTIFICATION_ID, buildNotification(getString(R.string.capture_running), station.name))
        CaptureStatus.markStarted(station)

        val settings = SettingsRepository(this)
        val target = File(filesDir, "RadioGrab")
        targetDir = target
        autoExport = settings.state.value.autoExport

        // Stations-API nur, wenn der Nutzer sie will — und nur für *diesen* Sender.
        val nowPlaying: ((TrackInfo) -> NowPlaying?)? = if (settings.state.value.useStationApi) {
            val service = NowPlayingService(nowPlayingRegistry)
            val provider: (TrackInfo) -> NowPlaying? = { _ -> service.fetch(station) }
            provider
        } else {
            null
        }

        val running = CaptureSupervisor(
            opener = StreamOpener(IcyHttpClient(readTimeoutMs = 30_000)),
            writerFactory = FileTrackWriterFactory(
                directory = target,
                naming = TrackNaming(zone = ZoneId.systemDefault()),
                nowPlaying = nowPlaying,
                splitShowTail = settings.state.value.splitShowTail,
            ),
            policy = settings.toPolicy(),
            reconnect = ReconnectPolicy(),
            pcmDecoder = null, // MediaCodec-Brücke folgt; ohne sie schneidet die Engine nur auf Metadaten
            events = { event -> onCaptureEvent(event) },
        )
        supervisor = running

        worker = Thread({
            val outcome = runCatching { running.run(station.streamUrl, station) }
            supervisor = null
            val message = when {
                outcome.isFailure -> "Fehler: ${outcome.exceptionOrNull()?.message}"
                else -> "Beendet: ${outcome.getOrNull()?.endReason}"
            }
            CaptureStatus.markStopped(message)
            updateNotification(message)
            stopSelf()
        }, "radiograb-capture").apply { start() }
    }

    private fun stopCapture(reason: String) {
        supervisor?.stop()
        supervisor = null
        if (worker?.isAlive == true) worker?.interrupt()
        worker = null
        CaptureStatus.markStopped(reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun onCaptureEvent(event: CaptureEvent) {
        CaptureStatus.onEvent(event)
        if (event is CaptureEvent.TrackFinished) exportWhenWanted(event)
        // Titel in die Benachrichtigung spiegeln — der Nutzer sieht, was gerade läuft.
        val line = CaptureStatus.describe(event) ?: return
        updateNotification(line)
    }

    // ---------------------------------------------------------------- Export

    /**
     * Kopiert die eben fertiggestellten Dateien (auch einen abgetrennten Nachlauf) in den
     * Musikordner. Fehler bleiben hier: eine misslungene Kopie darf die Aufnahme nicht stören,
     * und der Nutzer kann sie in der Bibliothek jederzeit nachholen.
     */
    private fun exportWhenWanted(event: CaptureEvent.TrackFinished) {
        if (!autoExport) return
        val dir = targetDir ?: return
        val names = listOfNotNull(event.result.fileName) + event.result.extraFiles
        val files = names.mapNotNull { name -> name.takeIf { it.isNotBlank() }?.let { File(dir, it) } }
            .filter { it.isFile }
        if (files.isEmpty()) return
        runCatching {
            exportExecutor.execute {
                val context = applicationContext
                files.forEach { file ->
                    runCatching { MediaStoreExport.export(context, file, TrackTags.read(file)) }
                }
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

        /** Wie lange der Dienst beim Beenden auf laufende Kopien wartet. */
        private const val EXPORT_SHUTDOWN_SECONDS = 3L
        const val ACTION_STOP = "app.radiograb.action.STOP"
        const val EXTRA_URL = "app.radiograb.extra.URL"
        const val EXTRA_NAME = "app.radiograb.extra.NAME"
        const val EXTRA_UUID = "app.radiograb.extra.UUID"

        /** Fallback, falls die App ohne Sender startet (Play-Button auf der Hauptseite). */
        val DEMO_STATION = StationRef(
            uuid = "demo",
            name = "Radio Example",
            streamUrl = "http://stream.example/jazz",
        )

        fun start(context: Context, station: StationRef) {
            val intent = Intent(context, CaptureService::class.java)
                .putExtra(EXTRA_URL, station.streamUrl)
                .putExtra(EXTRA_NAME, station.name)
                .putExtra(EXTRA_UUID, station.uuid)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
        }
    }
}
