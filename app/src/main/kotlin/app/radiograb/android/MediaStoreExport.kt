package app.radiograb.android

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Export fertiger Aufnahmen in den **Musikordner** (`docs/07` § 2).
 *
 * Aufnahmeort bleibt der app-interne Speicher: dort schreibt der Dienst ohne Rechte-Dialog und
 * ohne Fremdzugriff mitten in der Nacht. Erst die *fertige* Datei wird kopiert — und zwar in den
 * MediaStore, damit sie in jeder Musik-App, über MTP/USB und in der Dateien-App auftaucht.
 *
 * Zwei Wege, je nach Android-Version:
 *  * **API 29+** — `MediaStore.Audio` mit `RELATIVE_PATH = Music/RadioGrab/<Tag>` und
 *    `IS_PENDING=1` während des Kopierens. Kein `WRITE_EXTERNAL_STORAGE`, kein Dialog.
 *  * **API 26–28** — es gibt weder `RELATIVE_PATH` noch `IS_PENDING`. Deshalb Kopie in den
 *    app-eigenen Musikordner (`Android/data/…/Music/RadioGrab/<Tag>`) plus
 *    `MediaScannerConnection.scanFile()`. Das ist der in `docs/07` empfohlene Weg: kein
 *    zusätzlicher Permission-Dialog, trotzdem in Playern sichtbar.
 *
 * Der Export ist **idempotent**: existiert im Ziel schon ein Eintrag mit gleichem Namen, wird
 * nichts kopiert ([Outcome.skipped]). Damit darf „Alle exportieren“ beliebig oft laufen.
 */
object MediaStoreExport {

    /** Zielordner unter `Music/` — bewusst benannt, damit der Nutzer die App wiedererkennt. */
    const val FOLDER = "RadioGrab"

    data class Outcome(
        /** `content://…` (API 29+) oder `file://…` (Legacy) — `null`, wenn nichts zu holen war. */
        val uri: String?,
        /** Anzeigepfad für die Oberfläche, z. B. `Music/RadioGrab/2026-12-26/13-45 ….mp3`. */
        val path: String,
        /** `true`, wenn die Datei schon im Ziel lag (idempotenter Lauf). */
        val skipped: Boolean = false,
    )

    /**
     * Kopiert [source] in den Musikordner. [tags] füllt die MediaStore-Spalten (Komfort für
     * Sortierung/Anzeige) — verbindlich bleibt der ID3-Tag **in** der Datei.
     */
    fun export(context: Context, source: File, tags: TrackTags.Tags? = null): Outcome {
        require(source.isFile) { "Datei fehlt: ${source.name}" }
        val day = dayFolder(source)
        val path = "$FOLDER/$day/${source.name}"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            exportViaMediaStore(context, source, day, tags)
        } else {
            exportLegacy(context, source, day)
        }.copy(path = path)
    }

    // ------------------------------------------------------------------ API 29+ (Scoped Storage)

    // Bewusst `Throwable` (detekt: `TooGenericExceptionCaught`): Was auch immer schiefgeht — die
    // halb geschriebene Datei muss weg, sonst bleibt sie für immer „pending“ im Musik-Ordner.
    @Suppress("TooGenericExceptionCaught")
    private fun exportViaMediaStore(
        context: Context,
        source: File,
        day: String,
        tags: TrackTags.Tags?,
    ): Outcome {
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val relativePath = "${Environment.DIRECTORY_MUSIC}/$FOLDER/$day"

        findInMediaStore(context, relativePath, source.name)?.let { existing ->
            return Outcome(existing.toString(), "", skipped = true)
        }

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, source.name)
            put(MediaStore.Audio.Media.MIME_TYPE, MIME_MP3)
            put(MediaStore.Audio.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Audio.Media.IS_PENDING, 1) // unsichtbar, bis die Kopie fertig ist
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            put(MediaStore.Audio.Media.DATE_ADDED, source.lastModified() / 1000)
            // Ohne Tag bleibt der Dateiname der Titel — viele Player lesen ihn sowieso.
            put(MediaStore.Audio.Media.TITLE, tags?.title ?: source.name.removeSuffix(".mp3"))
            tags?.artist?.let { put(MediaStore.Audio.Media.ARTIST, it) }
            // Album-Fallback = Sender (docs/05 § 7.4) — so gruppiert jeder Player die Aufnahmen.
            (tags?.album ?: tags?.station)?.let { put(MediaStore.Audio.Media.ALBUM, it) }
            tags?.year?.let { if (it > 0) put(MediaStore.Audio.Media.YEAR, it) }
        }

        val uri = resolver.insert(collection, values)
            ?: throw IOException("MediaStore hat den Eintrag abgelehnt")
        try {
            val out = resolver.openOutputStream(uri)
                ?: throw IOException("Kein Schreibkanal für ${source.name}")
            out.use { sink -> source.inputStream().use { it.copyTo(sink, BUFFER) } }
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) },
                null,
                null,
            )
        } catch (t: Throwable) {
            // Keine halbe, für immer „pending“ Datei zurücklassen.
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        return Outcome(uri.toString(), "")
    }

    /** Sucht einen bestehenden Eintrag (auch einen hängengebliebenen, halbfertigen). */
    private fun findInMediaStore(context: Context, relativePath: String, displayName: String): Uri? {
        val projection = arrayOf(MediaStore.Audio.Media._ID)
        val selection = "${MediaStore.Audio.Media.RELATIVE_PATH} = ? AND " +
            "${MediaStore.Audio.Media.DISPLAY_NAME} = ?"
        return runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                arrayOf(relativePath, displayName),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(0)
                    Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    // ------------------------------------------------------------------ API 26–28 (Legacy)

    private fun exportLegacy(context: Context, source: File, day: String): Outcome {
        val musicRoot = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
            ?: File(context.filesDir, "music")
        val dir = File(File(musicRoot, FOLDER), day)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("Zielordner ließ sich nicht anlegen: $dir")
        }
        val target = File(dir, source.name)
        val alreadyThere = target.isFile && target.length() == source.length()
        if (!alreadyThere) {
            source.inputStream().use { input -> target.outputStream().use { input.copyTo(it, BUFFER) } }
        }
        // Dem Scanner sagen, dass es die Datei gibt — sonst fehlt sie in Playern bis zum Reboot.
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(MIME_MP3), null)
        }
        return Outcome(Uri.fromFile(target).toString(), "", skipped = alreadyThere)
    }

    // ------------------------------------------------------------------ Hilfen

    /** Tagesordner aus dem Dateidatum (nicht aus „jetzt“ — Nachtexporte laufen nach Mitternacht). */
    fun dayFolder(file: File): String = DAY.format(Instant.ofEpochMilli(file.lastModified()))

    private val DAY: DateTimeFormatter = DateTimeFormatter
        .ofPattern("yyyy-MM-dd")
        .withZone(ZoneId.systemDefault())

    private const val MIME_MP3 = "audio/mpeg"
    private const val BUFFER = 64 * 1024
}
