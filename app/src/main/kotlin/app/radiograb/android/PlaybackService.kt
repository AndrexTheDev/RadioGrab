// Media3 markiert Teile (C-Konstanten, ExoPlayer-Feinheiten) als „unstable API“. Genau diese
// Stellen sind hier bewusst benutzt — deshalb die Opt-in-Erklärung für die ganze Datei.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.radiograb.android

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Wiedergabedienst für **Live**-Radio (M3, `docs/06` § 2).
 *
 * Der Dienst ist der Besitzer von Player und `MediaSession`. Damit überlebt die Wiedergabe den
 * Wechsel in den Hintergrund, und Android bekommt die Steuerung, die es erwartet: Benachrichtigung
 * mit Play/Pause, Lockscreen, Kopfhörer-/Bluetooth-Tasten, Android Auto.
 *
 * Anders als [CaptureService] (`dataSync`, 6 h/24 h-Budget) läuft dieser Dienst als
 * `mediaPlayback` — **unbegrenzt**, solange hörbar wiedergegeben wird. Aufnehmen und Hören sind
 * deshalb zwei Dienste, die sich nicht ins Budget reden.
 *
 * Die `MediaSession` ist absichtlich ohne eigene Activity-Kopplung: `MediaSessionService` baut die
 * Benachrichtigung selbst (`DefaultMediaNotificationProvider`).
 *
 * Der **Sleep-Timer** läuft hier und nicht in der Oberfläche: Wer einschläft, hat die App längst
 * zu — ein Timer im ViewModel würde mit der Activity sterben. Die Oberfläche schickt nur einen
 * Intent (`ACTION_SLEEP_TIMER`, Minuten; `0` = aus), der Dienst stoppt die Wiedergabe selbst.
 */
class PlaybackService : MediaLibraryService() {

    private var mediaSession: MediaLibrarySession? = null

    /** Kurzzeit-Cache des Bibliotheksscans: Autos fragen beim Blättern mehrfach hintereinander. */
    @Volatile
    private var scanCache: List<LibraryViewModel.Entry> = emptyList()

    @Volatile
    private var scanAtMs: Long = 0L

    private val handler = Handler(Looper.getMainLooper())
    private var sleepRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // Kopfhörer raus → Pause
            .build()
        mediaSession = MediaLibrarySession.Builder(this, player, libraryCallback).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaSession

    /**
     * Bibliothek für Android Auto (`AutoLibrary`): zwei Ordner, mehr braucht man beim Fahren nicht.
     * Der Scan läuft im Callback — mit 30-Sekunden-Cache, weil ein Browser beim Aufklappen mehrere
     * Anfragen hintereinander schickt und ID3-Tags zu lesen teuer ist.
     */
    private val libraryCallback = object : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(AutoLibrary.rootItem(), params))

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (AutoLibrary.isFolder(mediaId)) {
                val title = when (mediaId) {
                    AutoLibrary.RECENT_ID -> "Zuletzt gehört"
                    AutoLibrary.ALL_ID -> "Alle Aufnahmen"
                    else -> "RadioGrab"
                }
                return Futures.immediateFuture(
                    LibraryResult.ofItem(AutoLibrary.folder(mediaId, title), null),
                )
            }
            return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val items = when (parentId) {
                AutoLibrary.ROOT_ID -> AutoLibrary.folderItems()
                AutoLibrary.RECENT_ID -> recentItems()
                AutoLibrary.ALL_ID -> allItems()
                else -> emptyList()
            }
            return Futures.immediateFuture(LibraryResult.ofItemList(items, params))
        }
    }

    /** Alle Aufnahmen, neueste zuerst (der Scan liefert sie schon so). */
    private fun allItems(): List<MediaItem> =
        scan().take(AutoLibrary.MAX_ITEMS).map { entry ->
            AutoLibrary.recording(entry, AutoLibrary.artworkUri(cacheDir, entry))
        }

    /** Zuletzt gehört zuerst; Rest nach Aufnahmedatum. */
    private fun recentItems(): List<MediaItem> =
        scan()
            .filter { it.playCount > 0 }
            .sortedWith(compareByDescending<LibraryViewModel.Entry> { it.playCount })
            .take(AutoLibrary.MAX_ITEMS)
            .map { entry -> AutoLibrary.recording(entry, AutoLibrary.artworkUri(cacheDir, entry)) }

    private fun scan(): List<LibraryViewModel.Entry> {
        val now = System.currentTimeMillis()
        val cached = scanCache
        if (cached.isNotEmpty() && now - scanAtMs < SCAN_CACHE_MS) return cached
        val entries = runCatching {
            LibraryViewModel.scan(AutoLibrary.recordingsDir(filesDir))
        }.getOrDefault(emptyList())
        scanCache = entries
        scanAtMs = now
        return entries
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SLEEP_TIMER) {
            scheduleSleepTimer(intent.getIntExtra(EXTRA_SLEEP_MINUTES, 0))
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /** `0` oder negativ = Timer aus. */
    private fun scheduleSleepTimer(minutes: Int) {
        sleepRunnable?.let(handler::removeCallbacks)
        sleepRunnable = null
        if (minutes <= 0) return
        val task = Runnable {
            sleepRunnable = null
            // Nur pausieren, nicht beenden: der Nutzer will morgens weiterspielen können.
            mediaSession?.player?.pause()
        }
        sleepRunnable = task
        handler.postDelayed(task, minutes * 60_000L)
    }

    /**
     * „App aus dem Letzten entfernt“: läuft nichts, beendet sich der Dienst; läuft etwas, bleibt
     * er (der Nutzer hört ja zu). Kein `stopSelf()` bei laufender Wiedergabe — das ist der häufigste
     * Fehler an dieser Stelle.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        sleepRunnable?.let(handler::removeCallbacks)
        sleepRunnable = null
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        private const val SCAN_CACHE_MS = 30_000L

        const val ACTION_SLEEP_TIMER = "app.radiograb.action.SLEEP_TIMER"
        const val EXTRA_SLEEP_MINUTES = "app.radiograb.extra.SLEEP_MINUTES"

        /** Sleep-Timer setzen (Minuten, `0` = aus). Die Wiedergabe stoppt der Dienst selbst. */
        fun setSleepTimer(context: Context, minutes: Int) {
            val intent = Intent(context, PlaybackService::class.java)
                .setAction(ACTION_SLEEP_TIMER)
                .putExtra(EXTRA_SLEEP_MINUTES, minutes)
            context.startService(intent)
        }
    }
}
