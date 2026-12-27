// Media3 markiert Teile (C-Konstanten, ExoPlayer-Feinheiten) als „unstable API“. Genau diese
// Stellen sind hier bewusst benutzt — deshalb die Opt-in-Erklärung für die ganze Datei.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.radiograb.android

import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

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
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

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
        mediaSession = MediaSession.Builder(this, player).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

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
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }
}
