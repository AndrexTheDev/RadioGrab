package app.radiograb.android

import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Alle Aufnahmen als ein ZIP (`docs/07` § 5: „Open on computer“ mit ZIP-Download).
 *
 * Gedacht für den LAN-Server: Der Nutzer klickt im Browser auf „Alles als ZIP“, bekommt eine Datei
 * und kann sie am PC ablegen — ohne Sync-Client, ohne Cloud.
 *
 * Regeln:
 *  * **Pfade im Archiv** sind relativ zum Aufnahmeordner (`2026-12-26/13-45 ….mp3`), also genau die
 *    Tagesstruktur, die auch auf der Platte liegt.
 *  * **Grenzen:** maximal [MAX_FILES] Dateien und [MAX_BYTES] Gesamtgröße. Darüber gibt es einen
 *    Fehler statt eines halben Downloads oder eines vollen Telefonspeichers.
 *  * **Strom statt Speicher:** Das ZIP wird **auf die Platte** geschrieben (nicht in den Heap) und
 *    danach ausgeliefert; die Datei wird nach dem Senden gelöscht.
 */
object ZipExport {

    const val MAX_FILES = 2_000
    const val MAX_BYTES = 2L * 1024 * 1024 * 1024

    /** Zu viele/große Dateien → eigener Fehler, damit der Server 413 antworten kann. */
    class TooLargeException(message: String) : IOException(message)

    /**
     * Schreibt [files] (Pfade relativ zu [root]) in [dest].
     *
     * @return Größe des fertigen Archivs in Bytes.
     */
    fun build(files: List<File>, root: File, dest: File): Long {
        if (files.size > MAX_FILES) {
            throw TooLargeException("Zu viele Dateien (${files.size} > $MAX_FILES).")
        }
        val total = files.sumOf { it.length() }
        if (total > MAX_BYTES) {
            throw TooLargeException("Zu groß für ein ZIP (${total / (1024 * 1024)} MB).")
        }
        dest.parentFile?.mkdirs()
        ZipOutputStream(dest.outputStream().buffered(64 * 1024)).use { zip ->
            for (file in files.sortedBy { it.path }) {
                val entryName = file.relativeTo(root).path.replace(File.separatorChar, '/')
                val entry = ZipEntry(entryName).apply { time = file.lastModified() }
                zip.putNextEntry(entry)
                file.inputStream().use { input -> input.copyTo(zip, 64 * 1024) }
                zip.closeEntry()
            }
        }
        return dest.length()
    }

    /** Dateien im Aufnahmeordner, die in ein ZIP gehören (MP3, Cue, Titelliste). */
    fun candidates(root: File): List<File> {
        if (!root.isDirectory) return emptyList()
        return root.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in INCLUDED_EXTENSIONS }
            .sortedByDescending { it.lastModified() }
            .toList()
    }

    /** Was mit ausgeliefert wird: Audio, Cue-Sheet, Titelliste (JSON). */
    val INCLUDED_EXTENSIONS = setOf("mp3", "cue", "json")
}
