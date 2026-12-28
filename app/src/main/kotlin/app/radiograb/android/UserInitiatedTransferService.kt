package app.radiograb.android

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkRequest
import android.net.NetworkCapabilities
import android.os.Build
import androidx.annotation.RequiresApi
import app.radiograb.capture.StationRef

/**
 * Aufnahme in einem **user-initiated data transfer job** (Android 14+, `docs/06` § 1).
 *
 * Warum es diesen zweiten Host gibt: Ein `dataSync`-Vordergrunddienst darf für Apps ab Ziel-Android
 * 15 nur **6 h in 24 h** laufen — eine lange Nachtsendung würde abgeschnitten. UIDT-Jobs sind genau
 * für „der Nutzer hat es angestoßen und es dauert lange“ gedacht und kennen dieses Budget nicht.
 *
 * Preis (ehrlich benannt): Der Job darf nur geplant werden, solange die App sichtbar ist, und er
 * braucht zwingend eine Benachrichtigung (`setNotification`). Deshalb ist der Weg ein **Opt-in** und
 * die Fallback-Kette lautet:
 *
 *  1. Schalter aus oder Android < 14 → Vordergrunddienst (wie bisher).
 *  2. Schalter an, aber `JobScheduler.schedule` scheitert (App im Hintergrund, Zeitplan-Alarm) →
 *     Vordergrunddienst; die Anfrage wird dabei nicht verbraucht.
 *  3. Job läuft, System stoppt ihn (Netz weg, thermisch, Task-Manager) → Aufnahme endet **ohne**
 *     automatische Wiederholung; [SessionMarker] bietet in der App „Fortsetzen“ an.
 *
 * **Nicht auf einem Gerät geprüft** (kein Emulator in der CI, siehe `docs/11`): Der Pfad ist hinter
 * dem Schalter, damit ein Fehlschlag im Zweifel nur eine Einstellung kostet.
 */
class UserInitiatedTransferService : JobService() {

    private var runner: CaptureRunner? = null
    private var parameters: JobParameters? = null

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun onStartJob(params: JobParameters): Boolean {
        parameters = params
        CaptureNotifications.ensureChannel(this)
        setNotification(
            params,
            CaptureNotifications.NOTIFICATION_ID,
            CaptureNotifications.build(
                this,
                CaptureNotifications.runningTitle(this),
                "Aufnahme läuft (lange Aufnahme)",
            ),
            JOB_END_NOTIFICATION_POLICY_DETACH,
        )

        val pending = CaptureRequest.take(this)
        if (pending == null) {
            // Prozess wurde zwischendurch beendet oder der Job doppelt gestartet: nichts zu tun.
            CaptureStatus.markStopped("Aufnahme-Anfrage verloren")
            CaptureNotifications.cancel(this)
            parameters = null
            return false
        }

        if (CaptureRuntime.isRunning) {
            // Es läuft schon eine Aufnahme (z. B. aus dem Vordergrunddienst) — nicht doppelt starten.
            CaptureNotifications.cancel(this)
            parameters = null
            return false
        }

        val created = CaptureRunner(
            context = this,
            showNotification = { notification ->
                val job = parameters ?: return@CaptureRunner
                runCatching {
                    setNotification(
                        job,
                        CaptureNotifications.NOTIFICATION_ID,
                        notification,
                        JOB_END_NOTIFICATION_POLICY_DETACH,
                    )
                }
            },
            onFinished = { finishJob() },
        )
        runner = created
        CaptureRuntime.attach(created)
        created.start(pending.station, pending.stopAfterMs, pending.scheduleLabel)
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        // Kein automatischer Neustart: Eine Aufnahme, die das System abgelehnt hat, soll nicht
        // Stunden später von selbst beginnen. Der Marker lässt „Fortsetzen“ in der App anbieten.
        val current = runner
        runner = null
        parameters = null
        current?.stop("Vom System beendet (lange Aufnahme)", interrupted = true)
        if (current != null) CaptureRuntime.detach(current)
        CaptureNotifications.cancel(this)
        return false
    }

    /** Aufräumen, wenn die Aufnahme zu Ende ist — von innen (Runner) oder von außen (Stop). */
    private fun finishJob() {
        val job = parameters
        val current = runner
        parameters = null
        runner = null
        if (current != null) CaptureRuntime.detach(current)
        runCatching { current?.shutdown() }
        CaptureNotifications.cancel(this)
        CaptureRequest.clear(this)
        if (job != null) runCatching { jobFinished(job, false) }
    }

    companion object {

        /** Eine Job-ID reicht: Es läuft höchstens eine Aufnahme. */
        const val JOB_ID = 4711

        /** Grobe Schätzung fürs System (MP3 mit ~128 kbit/s ≈ 60 MB/h), sonst keine Angabe. */
        private const val ESTIMATED_BYTES_PER_HOUR = 64L * 1024 * 1024

        /**
         * Plant den Job. Muss aus einer sichtbaren App (oder einer Ausnahme wie einem exakten
         * Alarm) heraus passieren.
         *
         * @return `true`, wenn der Job angenommen wurde; `false` → Aufrufer nimmt den
         *   Vordergrunddienst.
         */
        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        fun schedule(context: Context): Boolean {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
            val network = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val info = JobInfo.Builder(
                JOB_ID,
                ComponentName(context, UserInitiatedTransferService::class.java),
            )
                .setUserInitiated(true)
                .setRequiredNetwork(network)
                // Kein WLAN-Zwang: Manche Sender laufen nur mobil, und der Nutzer hat es angestoßen.
                .setEstimatedNetworkBytes(ESTIMATED_BYTES_PER_HOUR, 0L)
                .setPersisted(false)
                .build()
            val result = runCatching { scheduler.schedule(info) }.getOrDefault(JobScheduler.RESULT_FAILURE)
            return result == JobScheduler.RESULT_SUCCESS
        }

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        fun cancel(context: Context) {
            runCatching { context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID) }
        }
    }
}
