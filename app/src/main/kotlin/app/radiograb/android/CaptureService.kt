package app.radiograb.android

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import app.radiograb.capture.StationRef

/**
 * Vordergrunddienst für **eine** laufende Aufnahme (`docs/06`, M1b).
 *
 * Warum ein Dienst und nicht ein Thread in der Activity: Eine Radiosendung dauert Stunden, die
 * Activity darf sterben. Android erlaubt Netz-/Dateiarbeit im Hintergrund nur mit einem
 * Vordergrunddienst; `dataSync` ist hier der passende Typ.
 *
 * Der Dienst ist absichtlich dünn: Er besitzt nur die Benachrichtigung und den Lebenszyklus. Die
 * Arbeit macht [CaptureRunner] — derselbe Runner läuft ab Android 14 auf Wunsch auch in einem
 * user-initiated Job ([UserInitiatedTransferService]), weil `dataSync` dort nach 6 h im 24-h-Fenster
 * endet.
 */
class CaptureService : Service() {

    private var runner: CaptureRunner? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        CaptureNotifications.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Kompatibilität: alte Benachrichtigungen schickten diesen Intent noch an den Dienst.
            CaptureRuntime.stop(this)
            return START_NOT_STICKY
        }
        startCapture(
            stationFrom(intent),
            intent?.getLongExtra(EXTRA_STOP_AFTER_MS, 0L) ?: 0L,
            intent?.getStringExtra(EXTRA_SCHEDULE_LABEL),
        )
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val current = runner
        runner = null
        if (current != null) {
            CaptureRuntime.detach(current)
            current.shutdown()
        }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Aufnahme

    private fun startCapture(target: StationRef, stopAfterMs: Long = 0L, scheduleLabel: String? = null) {
        if (runner != null || CaptureRuntime.isRunning) return
        startForeground(
            CaptureNotifications.NOTIFICATION_ID,
            CaptureNotifications.build(this, CaptureNotifications.runningTitle(this), target.name),
        )
        val created = CaptureRunner(
            context = this,
            showNotification = { notification -> show(notification) },
            onFinished = { finish() },
        )
        runner = created
        CaptureRuntime.attach(created)
        created.start(target, stopAfterMs, scheduleLabel)
    }

    private fun show(notification: Notification) {
        val manager = getSystemService(android.app.NotificationManager::class.java) ?: return
        manager.notify(CaptureNotifications.NOTIFICATION_ID, notification)
    }

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        CaptureNotifications.cancel(this)
        stopSelf()
    }

    /**
     * Android 15 beendet `dataSync`-Dienste nach 6 h im 24-h-Fenster (`docs/06` § 1). Statt eines
     * harten Kills durch das System beenden wir hier **selbst** und ordentlich: Datei schließen,
     * Benachrichtigung aktualisieren, Marker stehen lassen (→ „Fortsetzen“ in der App).
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        runner?.stop("Zeitbudget erschöpft (Android-Limit für Hintergrundaufnahmen)", interrupted = true)
        finish()
    }

    private fun stationFrom(intent: Intent?): StationRef {
        val url = intent?.getStringExtra(EXTRA_URL) ?: DEMO_STATION.streamUrl
        val name = intent?.getStringExtra(EXTRA_NAME) ?: DEMO_STATION.name
        return StationRef(uuid = intent?.getStringExtra(EXTRA_UUID) ?: name, name = name, streamUrl = url)
    }

    companion object {
        const val ACTION_STOP = "app.radiograb.action.STOP"
        const val EXTRA_URL = "app.radiograb.extra.URL"
        const val EXTRA_NAME = "app.radiograb.extra.NAME"
        const val EXTRA_UUID = "app.radiograb.extra.UUID"

        /** > 0: Aufnahme nach dieser Zeit selbst beenden (Zeitplan, `docs/10`). */
        const val EXTRA_STOP_AFTER_MS = "app.radiograb.extra.STOP_AFTER_MS"

        /** Kurzform des auslösenden Zeitplans — landet im Verlauf („Letzte Sitzungen“). */
        const val EXTRA_SCHEDULE_LABEL = "app.radiograb.extra.SCHEDULE_LABEL"

        /** Fallback, falls die App ohne Sender startet (Play-Button auf der Hauptseite). */
        val DEMO_STATION = StationRef(
            uuid = "demo",
            name = "Radio Example",
            streamUrl = "http://stream.example/jazz",
        )

        /** Startet den Vordergrunddienst. Fachlich immer über [CaptureRuntime.start] gehen. */
        fun start(
            context: Context,
            station: StationRef,
            stopAfterMs: Long = 0L,
            scheduleLabel: String? = null,
        ) {
            val intent = Intent(context, CaptureService::class.java)
                .putExtra(EXTRA_URL, station.streamUrl)
                .putExtra(EXTRA_NAME, station.name)
                .putExtra(EXTRA_UUID, station.uuid)
                .putExtra(EXTRA_STOP_AFTER_MS, stopAfterMs)
                .putExtra(EXTRA_SCHEDULE_LABEL, scheduleLabel)
            context.startForegroundService(intent)
        }

        /** Stoppt den Dienst über den alten Weg (Intent), ohne den Runner im Prozess zu kennen. */
        fun stop(context: Context) {
            runCatching {
                context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
            }
        }
    }
}
