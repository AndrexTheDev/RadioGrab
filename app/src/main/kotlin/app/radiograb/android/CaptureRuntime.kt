package app.radiograb.android

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import app.radiograb.capture.StationRef

/**
 * Einstiegspunkt für „Aufnahme starten/stoppen“ — die einzige Stelle, die entscheidet, **wo** die
 * Aufnahme läuft.
 *
 * Beide Hosts sind Dienste im selben Prozess; der laufende [CaptureRunner] liegt deshalb hier, und
 * UI wie Benachrichtigung greifen ohne Umwege darauf zu. Das ist bewusst prozesslokal: Stirbt der
 * Prozess, ist die Aufnahme ohnehin vorbei und [SessionMarker] bietet „Fortsetzen“ an.
 */
object CaptureRuntime {

    /**
     * Der laufende Runner — prozessweit, absichtlich: Oberfläche und Benachrichtigung müssen ihn
     * ohne Umweg erreichen, und beide Hosts (Dienst/Job) liegen im selben Prozess.
     *
     * `StaticFieldLeak` ist hier bewusst unterdrückt: [CaptureRunner] hält nur den
     * **Anwendungskontext** (siehe dort), und [detach] räumt die Referenz beim Ende der Aufnahme ab.
     */
    @SuppressLint("StaticFieldLeak")
    @Volatile
    private var runner: CaptureRunner? = null

    val isRunning: Boolean get() = runner?.isRunning == true

    fun attach(runner: CaptureRunner) {
        this.runner = runner
    }

    fun detach(runner: CaptureRunner) {
        if (this.runner === runner) this.runner = null
    }

    /**
     * Startet die Aufnahme auf dem passenden Host (Fallback-Kette, siehe [UserInitiatedTransferService]):
     * langer Job, wenn eingeschaltet und möglich — sonst Vordergrunddienst.
     *
     * @param stopAfterMs > 0 beendet die Aufnahme nach dieser Dauer von selbst (Zeitpläne).
     * @param scheduleLabel Kurzform des Zeitplans („Mo–Fr 07:30, 90 min“) oder `null`; landet im
     *   Verlauf, damit später sichtbar ist, **warum** aufgenommen wurde.
     */
    fun start(
        context: Context,
        station: StationRef,
        stopAfterMs: Long = 0L,
        scheduleLabel: String? = null,
    ) {
        if (isRunning) return
        val longCapture = SettingsRepository(context).state.value.longCapture
        val backend = CaptureBackend.choose(Build.VERSION.SDK_INT, longCapture)
        if (backend == CaptureBackend.USER_INITIATED_JOB &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            CaptureRequest.save(context, station, stopAfterMs, scheduleLabel)
            val scheduled = runCatching {
                UserInitiatedTransferService.schedule(context)
            }.getOrDefault(false)
            if (scheduled) {
                CaptureStatus.markBackend("Lange Aufnahme (Job ohne 6-h-Grenze)")
                return
            }
            // Nicht angenommen (App im Hintergrund, Zeitplan-Alarm): Anfrage zurücknehmen, sonst
            // startet der Job später doppelt.
            CaptureRequest.clear(context)
            CaptureStatus.markBackend("Job nicht angenommen – Vordergrunddienst (6-h-Grenze)")
            CaptureService.start(context, station, stopAfterMs, scheduleLabel)
            return
        }
        CaptureStatus.markBackend(
            if (longCapture) "Vordergrunddienst (lange Aufnahme erst ab Android 14)" else "Vordergrunddienst",
        )
        CaptureService.start(context, station, stopAfterMs, scheduleLabel)
    }

    fun stop(context: Context) {
        val current = runner
        if (current != null) {
            current.stop("Nutzer hat gestoppt")
            return
        }
        // Kein Runner im Prozess: Der Dienst könnte trotzdem laufen (z. B. nach einem Neustart der
        // UI). Dann der alte Weg über den Dienst.
        CaptureService.stop(context)
    }
}
