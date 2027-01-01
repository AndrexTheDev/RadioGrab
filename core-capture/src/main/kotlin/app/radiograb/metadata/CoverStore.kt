package app.radiograb.metadata

import app.radiograb.catalog.HttpTextClient
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Cover-Cache (`docs/05` § 7.3, Punkte 2–4): einmal laden, dann von der Platte.
 *
 * Warum überhaupt ein Cache: Ein Cover wird pro Track angefragt, aber pro **Album** gebraucht —
 * ohne Cache lädt die App dasselbe Bild bei jedem Titel eines Albums erneut (und die
 * Cover-Art-Archive-Bilder sind 50–300 kB). Der Dateiname ist der SHA-1 der URL, damit derselbe
 * Link immer dieselbe Datei trifft und die URL nicht im Dateisystem landet.
 *
 * Regeln, die hier festgenagelt sind:
 *  * **Nur Bilder.** Antworten, die nicht mit `FF D8` (JPEG) beginnen, werden verworfen — eine
 *    HTML-Fehlerseite darf nicht als Cover in der Bibliothek landen.
 *  * **Grenzen.** Einzelbild ≤ [maxImageBytes] (Default 3 MB), Cache insgesamt ≤ [maxBytes]
 *    (Default 300 MB); darüber wird nach `lastModified` ausgeräumt (LRU).
 *  * **Atomar.** Erst in `.tmp` schreiben, dann umbenennen — ein abgebrochener Download hinterlässt
 *    keine halbe Datei, die als Cover gilt.
 *  * **Nie werfen.** Ein fehlendes Cover ist der Normalfall (404); Fehler ergeben `null`.
 *
 * Die Skalierung auf 600×600 (`BitmapFactory`) bleibt auf dem Gerät — hier wird nur gespeichert,
 * was heruntergeladen wurde.
 */
class CoverStore(
    private val directory: File,
    private val http: HttpTextClient = HttpTextClient(),
    private val maxBytes: Long = 300L * 1024 * 1024,
    private val maxImageBytes: Int = 3 * 1024 * 1024,
) {

    fun fileFor(url: String): File = File(directory, sha1(url.trim()) + ".jpg")

    /** Liegt das Cover schon im Cache? */
    fun cached(url: String): File? = fileFor(url).takeIf { it.isFile && it.length() > 0 }

    /** Nur aus dem Cache (Bibliothek im Flugmodus). */
    fun get(url: String): ByteArray? {
        val file = cached(url) ?: return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    /**
     * Cache-Treffer oder Download. Gibt die Bytes zurück, die gespeichert wurden.
     * `null` = kein Bild (404, HTML, zu groß, Netzfehler).
     */
    fun fetch(url: String, userAgent: String? = null): ByteArray? {
        if (url.isBlank()) return null
        get(url)?.let { return it }
        val headers = if (userAgent != null) mapOf("User-Agent" to userAgent) else emptyMap()
        val bytes = runCatching { http.getBytes(url, headers) }.getOrNull() ?: return null
        return store(url, bytes)
    }

    /** Legt bereits geladene Bytes ab (z. B. nach dem Skalieren auf dem Gerät). */
    fun store(url: String, bytes: ByteArray): ByteArray? {
        if (!isJpeg(bytes) || bytes.size > maxImageBytes) return null
        directory.mkdirs()
        val target = fileFor(url)
        val temp = File(directory, target.name + ".tmp")
        return try {
            temp.writeBytes(bytes)
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            evict()
            bytes
        } catch (ignored: IOException) {
            // Cache-Schreibfehler sind nicht schlimm: Das Cover wird dann eben erneut geladen.
            temp.delete()
            null
        }
    }

    /** Gesamtgröße des Caches. */
    fun sizeBytes(): Long = directory.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0

    /** LRU: älteste Dateien löschen, bis die Grenze wieder passt. @return Anzahl gelöschter Dateien. */
    fun evict(): Int {
        val files = directory.listFiles()?.filter { it.isFile } ?: return 0
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return 0
        var removed = 0
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= maxBytes) break
            val length = file.length()
            if (file.delete()) {
                total -= length
                removed++
            }
        }
        return removed
    }

    companion object {
        /** JPEG-Magic: `FF D8`. Mehr braucht es nicht, um eine HTML-Fehlerseite abzulehnen. */
        fun isJpeg(bytes: ByteArray): Boolean =
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()

        fun sha1(value: String): String {
            val digest = MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
