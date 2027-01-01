package app.radiograb.capture

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * ID3-Tag einer fertigen Aufnahme **ersetzen**, ohne die Audiodaten anzufassen (`docs/10`, M4:
 * „Edit-Dialog“).
 *
 * Warum das überhaupt gebraucht wird: Die Kette aus ICY, Stations-API und MusicBrainz liegt
 * gelegentlich daneben (falscher Künstler, Sendername als Titel, kein Album). Ohne diesen Weg
 * müsste man die Aufnahme löschen und neu aufnehmen.
 *
 * Sicherheit steht hier über Geschwindigkeit:
 *  1. Zuerst wird in eine **temporäre Datei im selben Ordner** geschrieben (gleiches Dateisystem,
 *     damit der Austausch atomar sein kann).
 *  2. Danach wird geprüft, dass die Audiodaten **byte-gleich lang** sind wie vorher. Stimmt das
 *     nicht, bleibt das Original unangetastet.
 *  3. Erst dann wird getauscht (`ATOMIC_MOVE`, sonst `REPLACE_EXISTING`) und die ursprüngliche
 *     Änderungszeit zurückgesetzt — die Bibliothek sortiert nach `lastModified`; ein Tag-Edit darf
 *     eine Aufnahme nicht plötzlich „neu“ machen.
 */
object TagRewriter {

    class VerifyException(message: String) : IOException(message)

    /**
     * Schreibt [source] mit neuem Tag nach [target].
     *
     * @param coverJpeg bestehendes Cover (Bytes) oder `null` — ein Tag-Edit soll das Bild behalten.
     * @return Größe der geschriebenen Datei.
     */
    @JvmStatic
    fun rewrite(
        source: File,
        target: File,
        meta: TagMetadata,
        coverJpeg: ByteArray? = null,
        reservedBytes: Int = Id3v23Writer.DEFAULT_RESERVE_BYTES,
    ): Long {
        if (!source.isFile) throw IOException("Quelle fehlt: ${source.path}")
        val tag = Id3v23Writer.buildTag(meta, coverJpeg, reservedBytes)
        val audioStart = audioStartOf(source)
        val audioBytes = source.length() - audioStart
        if (audioBytes < 0) throw VerifyException("Tag länger als Datei")

        FileOutputStream(target).use { out ->
            out.write(tag)
            source.inputStream().use { input ->
                if (audioStart > 0) skipFully(input, audioStart)
                input.copyTo(out, BUFFER_BYTES)
            }
            out.flush()
            out.fd.sync()
        }

        val expected = tag.size + audioBytes
        if (target.length() != expected) {
            target.delete()
            throw VerifyException("Größe passt nicht: ${target.length()} statt $expected")
        }
        return target.length()
    }

    /**
     * Ersetzt den Tag von [file] direkt. Bei jedem Fehler bleibt das Original unverändert.
     *
     * @return `true`, wenn die Datei ersetzt wurde.
     */
    @JvmStatic
    // Bewusst `Exception` (detekt: `TooGenericExceptionCaught`): Ein nicht schreibbarer Tag darf
    // eine fertige Aufnahme nicht unbrauchbar machen — im Fehlerfall bleibt die Originaldatei.
    @Suppress("TooGenericExceptionCaught")
    fun rewriteInPlace(
        file: File,
        meta: TagMetadata,
        coverJpeg: ByteArray? = null,
        reservedBytes: Int = Id3v23Writer.DEFAULT_RESERVE_BYTES,
    ): Boolean {
        if (!file.isFile) return false
        val lastModified = file.lastModified()
        val temp = File(file.parentFile, file.name + ".tagtmp")
        temp.delete()
        return try {
            rewrite(file, temp, meta, coverJpeg, reservedBytes)
            move(temp.toPath(), file.toPath())
            if (lastModified > 0) file.setLastModified(lastModified)
            true
        } catch (_: Exception) {
            temp.delete()
            false
        }
    }

    private fun move(from: java.nio.file.Path, to: java.nio.file.Path) {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (ignored: IOException) {
            // Dateisystem ohne atomares Verschieben (z. B. exFAT auf der SD-Karte).
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Wo beginnen die Audiodaten? ID3v2-Tag wird über seine Größe übersprungen. */
    @JvmStatic
    fun audioStartOf(file: File): Long {
        if (file.length() < 10) return 0
        val header = ByteArray(10)
        file.inputStream().use { input ->
            if (input.read(header) < 10) return 0
        }
        return Mp3Probe.audioStart(header).toLong()
    }

    private fun skipFully(input: java.io.InputStream, count: Long) {
        var remaining = count
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) {
                // skip() darf weniger überspringen als verlangt — dann lesen statt hängen.
                if (input.read() < 0) throw IOException("Datei zu kurz")
                remaining -= 1
            } else {
                remaining -= skipped
            }
        }
    }

    private const val BUFFER_BYTES = 64 * 1024
}
