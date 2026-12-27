package app.radiograb.android

import android.content.Context

/**
 * Angaben für „Über“ (`docs/09` § 3: Lizenzpflichten-Checkliste).
 *
 * Warum die Daten hier stehen und nicht in `strings.xml`: Es sind **rechtliche** Texte, keine
 * Oberflächentexte. Sie ändern sich mit den Abhängigkeiten, nicht mit der Sprache — und beim
 * Nachlesen im Diff will man sehen, was sich geändert hat.
 */
object AboutInfo {

    const val LICENSE_NAME = "Apache License 2.0"

    /** Version aus dem Paket — kein `BuildConfig`, weil das Feature im Build nicht aktiviert ist. */
    fun versionName(context: Context): String =
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "?"

    /** Kurzfassung des Lizenztexts; der vollständige Text liegt in `assets/LICENSE.txt`. */
    fun licenseSummary(): String =
        "Copyright 2026 AndrexTheDev\n\n" +
            "Lizenziert unter der Apache License, Version 2.0 (die „Lizenz“). " +
            "Sie dürfen dieses Werk nur in Übereinstimmung mit der Lizenz verwenden. " +
            "Eine Kopie der Lizenz erhalten Sie unter\n\n" +
            "    http://www.apache.org/licenses/LICENSE-2.0\n\n" +
            "Sofern nicht durch geltendes Recht vorgeschrieben oder schriftlich vereinbart, wird " +
            "diese Software „wie besehen“ bereitgestellt, ohne Gewährleistungen oder Bedingungen " +
            "jeglicher Art."

    /** Vollständiger Lizenztext aus den Assets; `null`, wenn er fehlt. */
    fun fullLicense(context: Context): String? =
        runCatching {
            context.assets.open("LICENSE.txt").bufferedReader().use { it.readText() }
        }.getOrNull()

    /** Quellen und eingebundene Komponenten, die genannt werden müssen (`NOTICE`, `docs/09`). */
    val attributions: List<Pair<String, String>> = listOf(
        "AndroidX / Media3" to "Apache-2.0 — Wiedergabe, MediaSession, Bibliothek.",
        "Kotlin, Kotlin Coroutines" to "Apache-2.0 — Sprache und Nebenläufigkeit.",
        "Jetpack Compose (Material 3)" to "Apache-2.0 — Oberfläche.",
        "Room" to "Apache-2.0 — Metadaten-Cache und Verlauf.",
        "radio-browser.info" to "Senderverzeichnis (Community-Daten). Station directory by radio-browser.info.",
        "MusicBrainz / Cover Art Archive" to "Metadaten und Cover, wenn aktiviert: „Metadata provided by " +
            "MusicBrainz (CC0 / CC BY-NC-SA)“.",
        "Sender selbst" to "Sendernamen und Logos sind Marken der jeweiligen Inhaber — " +
            "„Station names and logos are trademarks of their respective owners.“",
    )

    /** Ehrliche Datenschutz-Kurzfassung (`docs/01` § 4). */
    val privacySummary: List<String> = listOf(
        "Keine Konten, keine Cloud, keine Analyse- oder Werbe-SDKs.",
        "Aufnahmen bleiben im App-Speicher, bis Sie sie selbst exportieren.",
        "Netzanfragen gehen nur an den gewählten Sender, das Senderverzeichnis und — falls " +
            "eingeschaltet — an MusicBrainz/Cover Art Archive. Übertragen werden Suchbegriffe " +
            "(Künstler/Titel), nie Audiodaten.",
        "Es gibt keinen Fingerprint-Upload; AcoustID ist nicht eingebunden.",
    )
}
