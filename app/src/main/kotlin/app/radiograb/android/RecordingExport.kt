package app.radiograb.android

import android.content.Context
import java.io.File

/**
 * Ein Ort für die Frage „wohin mit der fertigen Aufnahme?“ (`docs/07` § 1).
 *
 * Zwei Ziele, ein Aufruf:
 *  * **MediaStore** (`Music/RadioGrab/<Tag>/`) — sichtbar für jeden Player, MTP/USB.
 *  * **SAF-Ordner** (vom Nutzer gewählt) — für Syncthing/Nextcloud/SD-Karte.
 *
 * Beide sind idempotent und unabhängig: ist nur eines eingeschaltet, läuft nur eines; ist keines
 * eingeschaltet, wird nichts kopiert (die Arbeitsdatei bleibt immer erhalten). Fehler eines Ziels
 * verhindern das andere nicht — der Nutzer will seine Datei, nicht eine perfekte Fehlerstatistik.
 */
object RecordingExport {

    data class Summary(val copied: Int = 0, val skipped: Int = 0, val failed: Int = 0) {
        val anything: Boolean get() = copied > 0 || skipped > 0 || failed > 0

        /** Zeile für die Oberfläche; `null`, wenn nichts versucht wurde. */
        fun message(target: String? = null): String? {
            if (!anything) return null
            val parts = buildList {
                if (copied > 0) add("$copied exportiert")
                if (skipped > 0) add("$skipped schon vorhanden")
                if (failed > 0) add("$failed fehlgeschlagen")
            }
            val suffix = target?.let { " ($it)" } ?: ""
            return parts.joinToString(", ") + suffix
        }
    }

    /** Was ist eingeschaltet? Wird beim Start einer Sitzung einmal festgehalten. */
    data class Targets(val mediaStore: Boolean, val saf: Boolean) {
        val any: Boolean get() = mediaStore || saf

        companion object {
            val NONE = Targets(mediaStore = false, saf = false)

            fun of(context: Context, settings: SettingsRepository.Settings): Targets = Targets(
                mediaStore = settings.exportToMediaStore,
                // SAF nur, wenn tatsächlich ein Ordner freigegeben ist — sonst sinnlos.
                saf = settings.exportToSaf && SafExport.treeUri(context) != null,
            )
        }
    }

    /**
     * Exportiert [files] in alle eingeschalteten Ziele. Blockiert (Datei-I/O) — Aufrufer nutzen
     * dafür einen Hintergrund-Thread.
     */
    fun run(
        context: Context,
        files: List<File>,
        targets: Targets,
        tagsFor: (File) -> TrackTags.Tags?,
    ): Summary {
        if (!targets.any || files.isEmpty()) return Summary()
        var copied = 0
        var skipped = 0
        var failed = 0

        for (file in files) {
            val tags = runCatching { tagsFor(file) }.getOrNull()

            if (targets.mediaStore) {
                val outcome = runCatching { MediaStoreExport.export(context, file, tags) }.getOrNull()
                when {
                    outcome == null -> failed++
                    outcome.skipped -> skipped++
                    else -> copied++
                }
            }

            if (targets.saf) {
                val outcome = runCatching {
                    SafExport.export(context, file, MediaStoreExport.dayFolder(file))
                }.getOrNull()
                when {
                    outcome == null -> failed++
                    outcome.skipped -> skipped++
                    else -> copied++
                }
            }
        }
        return Summary(copied = copied, skipped = skipped, failed = failed)
    }
}
