package app.radiograb.android

import android.content.Context
import android.net.Uri
import app.radiograb.catalog.StationPlaylistImport

/**
 * Datei-Auswahl für den Senderlisten-Import (`StationPlaylistImport` im Kern).
 *
 * Warum SAF und nicht ein Pfad: Die App hat keinen Zugriff auf beliebige Ordner, und der Nutzer soll
 * die Datei selbst aussuchen. Gelesen wird über den `ContentResolver`; die Datei bleibt liegen, wo
 * sie ist — importiert werden nur die Adressen.
 */
object StationImport {

    /** Obergrenze, damit eine versehentlich gewählte Riesendatei nicht den Speicher füllt. */
    private const val MAX_BYTES = 512 * 1024

    /**
     * Dateitypen, die der Systemdialog anbietet. Der Platzhalter für „alle Dateien“ bleibt nötig:
     * Viele Senderlisten haben gar keinen passenden MIME-Typ.
     */
    val MIME_TYPES = arrayOf(
        "audio/x-mpegurl",
        "audio/mpegurl",
        "application/vnd.apple.mpegurl",
        "audio/x-scpls",
        "text/plain",
        "*/*",
    )

    /** Liest die Datei und parst sie; `null`, wenn sie nicht lesbar oder zu groß ist. */
    fun read(context: Context, uri: Uri, limit: Int = 200): StationPlaylistImport.Result? {
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(MAX_BYTES + 1)
                var read = 0
                while (read < buffer.size) {
                    val n = input.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                if (read > MAX_BYTES) null else String(buffer, 0, read, Charsets.UTF_8)
            }
        }.getOrNull() ?: return null
        return StationPlaylistImport.parse(text.removePrefix("\uFEFF"), limit)
    }
}
