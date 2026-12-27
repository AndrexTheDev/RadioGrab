package app.radiograb.android

/**
 * „Weiterhören, wo ich aufgehört habe“ (`docs/08`).
 *
 * Eine zweistündige Sendung hört niemand am Stück; wer die App schließt und zurückkommt, will an
 * derselben Stelle weiterhören — nicht bei 0 und auch nicht mitten in den letzten Sekunden vor dem
 * Ende.
 *
 * Regeln:
 *  * Unter [MIN_RESUME_MS] wird **nicht** fortgesetzt (Klickgeräusche, versehentliches Antippen).
 *  * Fast am Ende wird **von vorn** begonnen — sonst „spielt“ die Datei 3 Sekunden und ist zu Ende.
 *  * Ist die Länge unbekannt (0), gilt nur die Untergrenze.
 */
object ResumePolicy {

    const val MIN_RESUME_MS = 30_000L

    /** Wie viel Rest bleibt, damit noch „von vorn“ begonnen wird. */
    const val TAIL_MS = 15_000L

    fun resumeAt(positionMs: Long, durationMs: Long = 0L): Long {
        if (positionMs < MIN_RESUME_MS) return 0L
        if (durationMs > 0 && positionMs >= durationMs - TAIL_MS) return 0L
        return positionMs
    }

    /** „1:02:30“ bzw. „12:30“ — für die Anzeige „ab …“. */
    fun timecode(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        val mm = if (hours > 0) minutes.toString().padStart(2, '0') else minutes.toString()
        return if (hours > 0) {
            "$hours:$mm:${seconds.toString().padStart(2, '0')}"
        } else {
            "$mm:${seconds.toString().padStart(2, '0')}"
        }
    }
}
