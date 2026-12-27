package app.radiograb.android

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import java.io.File

/**
 * Der Bibliotheksbaum für Android Auto / Automotive (`docs/10`, M2/M4).
 *
 * Warum das im Wiedergabedienst hängt: Ein Auto-Browser fragt nicht die Oberfläche, sondern den
 * `MediaLibraryService`. Ohne ihn sieht man im Fahrzeug nur „Radio läuft“, aber keine Aufnahmen —
 * genau die will man dort aber hören.
 *
 * Struktur bewusst flach (Autos sind schlechte Dateimanager):
 *
 * ```
 * RadioGrab
 * ├── Zuletzt gehört      (nach `lastPlayedAtMs`, dann Aufnahmedatum)
 * └── Alle Aufnahmen      (neueste zuerst)
 * ```
 *
 * IDs sind stabil und lesbar (`radiograb.all`), Pfade tauchen **nicht** als ID auf: Zwischen
 * `onGetChildren` und dem Abspielen können sich Dateien ändern, und ein Auto-Browser cached IDs
 * über Stunden.
 */
object AutoLibrary {

    const val ROOT_ID = "radiograb.root"
    const val RECENT_ID = "radiograb.recent"
    const val ALL_ID = "radiograb.all"

    /** Angezeigte Zahl im Auto — mehr blättert niemand während der Fahrt durch. */
    const val MAX_ITEMS = 200

    /** Obergrenze für zwischengespeicherte Cover im Auto-Cache. */
    const val MAX_ARTWORK_FILES = 200

    fun rootItem(): MediaItem = MediaItem.Builder()
        .setMediaId(ROOT_ID)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle("RadioGrab")
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .build(),
        )
        .build()

    fun folderItems(): List<MediaItem> = listOf(
        folder(RECENT_ID, "Zuletzt gehört"),
        folder(ALL_ID, "Alle Aufnahmen"),
    )

    fun folder(id: String, title: String): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .build(),
        )
        .build()

    /** Aufnahme als abspielbarer Eintrag; Reihenfolge bleibt wie übergeben. */
    fun recording(entry: LibraryViewModel.Entry, artwork: Uri? = null): MediaItem = MediaItem.Builder()
        .setMediaId("radiograb.file:" + entry.relativePath)
        .setUri(Uri.fromFile(entry.file))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(entry.title)
                .setArtist(entry.byline)
                .setSubtitle(entry.timeLabel)
                .setArtworkUri(artwork)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .build(),
        )
        .build()

    /**
     * Cover als eigene Datei für das Auto.
     *
     * Warum nicht direkt aus dem Tag: `MediaMetadata` will eine URI, keine Bytes. Zwischenablage
     * also: Cover einmal nach `cacheDir/artwork/` schreiben, Dateiname aus Pfad und Größe (ändert
     * sich der Tag, ändert sich der Name — kein Cache-Problem). Die Ablage bleibt klein, weil alte
     * Cover ab [MAX_ARTWORK_FILES] gelöscht werden.
     */
    fun artworkUri(cacheDir: File, entry: LibraryViewModel.Entry): Uri? {
        val cover = entry.tags?.cover ?: return null
        if (cover.isEmpty()) return null
        val dir = File(cacheDir, "artwork")
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val name = entry.relativePath.hashCode().toUInt().toString(16) + "-" + cover.size + ".jpg"
        val file = File(dir, name)
        if (!file.isFile || file.length() != cover.size.toLong()) {
            if (runCatching { file.writeBytes(cover) }.isFailure) return null
        }
        pruneArtwork(dir)
        return Uri.fromFile(file)
    }

    private fun pruneArtwork(dir: File) {
        val files = dir.listFiles() ?: return
        if (files.size <= MAX_ARTWORK_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_ARTWORK_FILES)
            .forEach { it.delete() }
    }

    /** Ordner, aus dem der Dienst liest — derselbe wie in der Bibliothek. */
    fun recordingsDir(filesDir: File): File = File(filesDir, "RadioGrab")

    fun isFolder(mediaId: String): Boolean = mediaId == ROOT_ID || mediaId == RECENT_ID || mediaId == ALL_ID
}
