package app.radiograb.recovery

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Quarantäne statt Löschen (`docs/10` M4/M5): eine Aufnahme, die kaputt oder unbrauchbar aussieht,
 * wird **verschoben**, nicht gelöscht.
 *
 * Warum das überhaupt eine eigene Regel braucht: Löschen ist die einzige Aktion in der App, die
 * Daten vernichtet. Bei einer Datei mit falschem Tag ist aber nicht die Aufnahme schlecht, sondern
 * ihre Beschriftung — und eine kaputte Datei ist manchmal noch zu retten. Verschieben ist
 * umkehrbar, Löschen nicht.
 *
 * Regeln, die hier festgenagelt sind:
 *  * Es wird **nichts** außerhalb von [root] angefasst (kein `..`, keine Fremdpfade).
 *  * Die Ordnerstruktur bleibt erhalten: `2026-12-26/13-45 ….mp3` → `_quarantine/2026-12-26/13-45 ….mp3`.
 *  * Namenskollisionen werden durchnummeriert (`… (2).mp3`), nichts wird überschrieben.
 *  * Zurückholen ist der Gegenweg und ebenfalls kollisionssicher.
 *
 * Der Ordner `_quarantine` ist derselbe Ort, den die Bibliothek als eigenes Fach zeigt; die
 * Aufnahmen tauchen dort mit „Zurückholen“/„Löschen“ auf, statt im normalen Bestand zu fehlen.
 */
object Quarantine {

    const val FOLDER = "_quarantine"

    sealed interface Outcome {
        data class Moved(val to: File) : Outcome
        data class Refused(val reason: String) : Outcome
    }

    fun isQuarantined(root: File, file: File): Boolean = relativeTo(root, file)
        ?.startsWith("$FOLDER/") == true

    /** Verschiebt [file] nach `_quarantine` (Struktur bleibt). */
    fun quarantine(root: File, file: File): Outcome {
        val relative = relativeTo(root, file) ?: return Outcome.Refused("Datei liegt außerhalb des Aufnahmeordners.")
        if (relative.startsWith("$FOLDER/")) return Outcome.Refused("Liegt schon in Quarantäne.")
        if (!file.isFile) return Outcome.Refused("Datei gibt es nicht (mehr).")

        val target = uniqueTarget(File(root, "$FOLDER/$relative"))
        return move(file, target)
    }

    /** Holt [file] aus `_quarantine` an seinen ursprünglichen Platz zurück. */
    fun restore(root: File, file: File): Outcome {
        val relative = relativeTo(root, file) ?: return Outcome.Refused("Datei liegt außerhalb des Aufnahmeordners.")
        if (!relative.startsWith("$FOLDER/")) return Outcome.Refused("Datei ist nicht in Quarantäne.")
        if (!file.isFile) return Outcome.Refused("Datei gibt es nicht (mehr).")

        val original = relative.removePrefix("$FOLDER/")
        val target = uniqueTarget(File(root, original))
        return move(file, target)
    }

    // ---------------------------------------------------------------- Helfer

    /** Pfad relativ zu [root] mit `/` als Trenner; `null`, wenn [file] nicht darunter liegt. */
    private fun relativeTo(root: File, file: File): String? {
        val rootPath = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val filePath = runCatching { file.canonicalFile }.getOrNull() ?: return null
        val prefix = rootPath.path + File.separator
        if (!filePath.path.startsWith(prefix)) return null
        return filePath.path.removePrefix(prefix).replace(File.separatorChar, '/')
    }

    /**
     * Erster freier Name: `… (2).mp3`, `… (3).mp3` … — nie überschreiben.
     *
     * Bewusst `exists()` und nicht „atomic create“: Der Aufruf passiert aus der App (eine Datei,
     * ein Nutzer); ein Wettlauf zweier Prozesse um denselben Namen ist hier nicht zu erwarten, und
     * `Files.move` ohne `REPLACE_EXISTING` würde im Zweifel eher scheitern als Daten verlieren.
     */
    private fun uniqueTarget(target: File): File {
        if (!target.exists()) return target
        val name = target.name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val suffix = if (dot > 0) name.substring(dot) else ""
        var counter = 2
        while (true) {
            val candidate = File(target.parentFile, "$base ($counter)$suffix")
            if (!candidate.exists()) return candidate
            counter++
        }
    }

    private fun move(from: File, to: File): Outcome {
        to.parentFile?.mkdirs()
        val moved = runCatching {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }.recoverCatching {
            // Manche Speichermedien können nicht atomar verschieben — dann normal.
            Files.move(from.toPath(), to.toPath())
        }
        return moved.fold(
            onSuccess = { Outcome.Moved(to) },
            onFailure = { error ->
                if (error is IOException || error is UnsupportedOperationException) {
                    Outcome.Refused("Verschieben fehlgeschlagen: ${error.message}")
                } else {
                    Outcome.Refused("Verschieben fehlgeschlagen: ${error.javaClass.simpleName}")
                }
            },
        )
    }
}
