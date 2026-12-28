package app.radiograb.android

/**
 * Wo die Aufnahme läuft (`docs/06` § 1).
 *
 * Zwei Hosts, ein Runner:
 *  * [FOREGROUND_SERVICE] — `dataSync`-Vordergrunddienst. Funktioniert ab Android 8, unterliegt aber
 *    für Apps ab Ziel-Android 15 einem Budget von **6 h in 24 h**.
 *  * [USER_INITIATED_JOB] — user-initiated data transfer job ab Android 14. Kennt dieses Budget
 *    nicht, darf aber nur gestartet werden, solange die App sichtbar ist (oder eine Ausnahme
 *    greift) und braucht zwingend eine Benachrichtigung.
 *
 * Die Entscheidung ist eine reine Funktion, damit sie ohne Gerät testbar bleibt: Es gibt keinen
 * Emulator in der CI, und ein falsch gewählter Host fällt sonst erst auf dem Telefon auf.
 */
enum class CaptureBackend {
    FOREGROUND_SERVICE,
    USER_INITIATED_JOB,
    ;

    companion object {

        /** Erste Android-Version mit user-initiated Jobs (Android 14). */
        const val JOB_MIN_SDK: Int = 34

        /**
         * @param sdkInt `Build.VERSION.SDK_INT` des Geräts.
         * @param longCaptureEnabled Schalter „lange Aufnahmen“ aus den Einstellungen.
         */
        fun choose(sdkInt: Int, longCaptureEnabled: Boolean): CaptureBackend =
            if (longCaptureEnabled && sdkInt >= JOB_MIN_SDK) USER_INITIATED_JOB else FOREGROUND_SERVICE
    }
}
