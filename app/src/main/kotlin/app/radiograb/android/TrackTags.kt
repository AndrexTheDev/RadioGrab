package app.radiograb.android

import app.radiograb.capture.Id3v23Reader
import java.io.File
import java.io.RandomAccessFile

/**
 * Liest die Tags, die der Kern beim Schließen jeder Aufnahme schreibt (`Id3v23Writer`).
 *
 * Warum das überhaupt nötig ist: Der Dateiname ist eine Notlösung („13-45 Radio Example - Miles
 * Davis - So What“), der ID3-Tag ist die Wahrheit (`docs/05`). Für Bibliothek und MediaStore-Export
 * lesen wir deshalb dieselben Bytes zurück, die wir selbst geschrieben haben — ein zweiter Writer
 * wäre Overkill, `Id3v23Reader` im Kern ist bereits getestet.
 *
 * Gelesen wird nur der Tag-Bereich (Header + reservierter Block), nie die Audiodaten: bei einer
 * 40-MB-Datei sind das die ersten ~64 kB.
 */
object TrackTags {

    /** Was in der Bibliothek und im MediaStore-Eintrag landet. Alles optional — alte Dateien
     *  können ohne Tag entstanden sein (abgebrochene Aufnahme, Fremddatei). */
    data class Tags(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val year: Int? = null,
        val genre: String? = null,
        /** Sender, wie er im Stream hieß (`TXXX:RADIO_STATION`). */
        val station: String? = null,
        /** `mix` oder `show`, wenn die Datei eine Sendung ist (`TXXX:RADIOGRAB_KIND`). */
        val kind: String? = null,
        /**
         * Ursprüngliche Stream-Adresse und roher ICY-Titel — beim **Bearbeiten** des Tags wieder
         * mitgeschrieben, sonst ginge die Herkunft der Aufnahme verloren.
         */
        val streamUrl: String? = null,
        val rawTitle: String? = null,
        val cover: ByteArray? = null,
    )

    private const val HEADER_BYTES = 10

    /** Obergrenze gegen kaputte Längenangaben; ein Cover ist das größte, was wir schreiben. */
    private const val MAX_TAG_BYTES = 4 * 1024 * 1024

    /** Cover nur bis 2 MB in den Speicher holen — sonst reißt die Bibliotheksliste den Heap. */
    private const val MAX_COVER_BYTES = 2 * 1024 * 1024

    /** `null`, wenn die Datei keinen (lesbaren) ID3v2.3-Tag am Anfang hat. */
    fun read(file: File): Tags? {
        val bytes = runCatching { readTagBytes(file) }.getOrNull() ?: return null
        val tag = runCatching { Id3v23Reader.read(bytes) }.getOrNull() ?: return null
        val user = tag.userText
        return Tags(
            title = tag.frames["TIT2"]?.takeIf { it.isNotBlank() },
            artist = tag.frames["TPE1"]?.takeIf { it.isNotBlank() },
            album = tag.frames["TALB"]?.takeIf { it.isNotBlank() },
            year = tag.frames["TYER"]?.trim()?.toIntOrNull(),
            genre = tag.frames["TCON"]?.takeIf { it.isNotBlank() },
            station = user["RADIO_STATION"]?.takeIf { it.isNotBlank() },
            kind = user["RADIOGRAB_KIND"]?.takeIf { it.isNotBlank() },
            streamUrl = user["STREAM_URL"]?.takeIf { it.isNotBlank() },
            rawTitle = user["RAW_STREAM_TITLE"]?.takeIf { it.isNotBlank() },
            cover = tag.cover?.takeIf { it.isNotEmpty() && it.size <= MAX_COVER_BYTES },
        )
    }

    /** Schneidet den Tag-Bereich aus der Datei — Header lesen, dann genau so viel wie nötig. */
    private fun readTagBytes(file: File): ByteArray? {
        if (!file.isFile || file.length() < HEADER_BYTES) return null
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(HEADER_BYTES)
            raf.readFully(header)
            // "ID3" + Major-Version 3 (v2.3). v2.2/v2.4 schreiben wir nicht; dann lieber nichts
            // anzeigen als Unsinn.
            if (header[0] != 'I'.code.toByte() ||
                header[1] != 'D'.code.toByte() ||
                header[2] != '3'.code.toByte() ||
                header[3].toInt() != 3
            ) {
                return null
            }
            val size = ((header[6].toInt() and 0x7F) shl 21) or
                ((header[7].toInt() and 0x7F) shl 14) or
                ((header[8].toInt() and 0x7F) shl 7) or
                (header[9].toInt() and 0x7F)
            val total = (HEADER_BYTES.toLong() + size)
                .coerceAtMost(MAX_TAG_BYTES.toLong())
                .coerceAtMost(file.length())
                .toInt()
            if (total < HEADER_BYTES) return null
            val bytes = ByteArray(total)
            raf.seek(0)
            raf.readFully(bytes)
            return bytes
        }
    }
}
