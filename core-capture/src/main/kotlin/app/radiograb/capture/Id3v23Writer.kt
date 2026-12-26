package app.radiograb.capture

import java.io.ByteArrayOutputStream
import java.io.OutputStream

/** Alle Werte, die in einen ID3v2.3-Tag geschrieben werden. */
data class TagMetadata(
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
    val genre: String? = null,
    val stationName: String? = null,
    val streamUrl: String? = null,
    val rawTitle: String? = null,
    val comment: String? = null,
    /** `mix` oder `show` bei Sendungen — landes in `TXXX:RADIOGRAB_KIND`. */
    val contentKind: String? = null,
    /** Anzahl der Kapitel einer Sendung — landet in `TXXX:RADIOGRAB_TRACKLIST_COUNT`. */
    val tracklistCount: Int? = null,
)

/**
 * Minimaler, vollständig testbarer ID3v2.3-Writer.
 *
 * Warum selbst schreiben statt mp3agic/jaudiotagger:
 *  * mp3agic schreibt die **ganze Datei** neu (Tag vorn einfügen), das kostet bei vielen kurzen
 *    Tracks unnötig I/O und Strom;
 *  * jaudiotagger ist LGPL (zusätzliche Lizenzpflicht) und der Android-Fork ist veraltet.
 *
 * Trick: Beim Anlegen der Datei wird der Tag-Bereich **reserviert** (Default 64 kB). Am Ende wird
 * der fertige Tag in genau diesen Bereich geschrieben — kein zweiter Dateidurchlauf, die
 * Audio-Offsets bleiben stabil.
 */
object Id3v23Writer {

    const val DEFAULT_RESERVE_BYTES = 64 * 1024

    /** Baut den kompletten Tag (Header + Frames + Padding). Größe = `reservedBytes` (oder mehr). */
    @JvmStatic
    fun buildTag(
        meta: TagMetadata,
        coverJpeg: ByteArray? = null,
        reservedBytes: Int = DEFAULT_RESERVE_BYTES,
    ): ByteArray {
        val frames = buildFrames(meta, coverJpeg)
        val bodySize = frames.sumOf { it.size }
        val minimum = 10 + bodySize
        val total = if (reservedBytes > 0) maxOf(reservedBytes, minimum) else minimum
        val sizeField = total - 10
        require(total >= minimum) { "tag does not fit" }

        val out = ByteArrayOutputStream(total)
        out.write('I'.code)
        out.write('D'.code)
        out.write('3'.code)
        out.write(3) // v2.3
        out.write(0) // Revision
        out.write(0) // Flags
        out.write(synchsafe(sizeField))
        frames.forEach { out.write(it) }
        val padding = sizeField - bodySize
        if (padding > 0) out.write(ByteArray(padding))
        return out.toByteArray()
    }

    @JvmStatic
    fun writeTag(
        out: OutputStream,
        meta: TagMetadata,
        coverJpeg: ByteArray? = null,
        reservedBytes: Int = DEFAULT_RESERVE_BYTES,
    ): Int {
        val tag = buildTag(meta, coverJpeg, reservedBytes)
        out.write(tag)
        return tag.size
    }

    @JvmStatic
    fun buildFrames(meta: TagMetadata, coverJpeg: ByteArray? = null): List<ByteArray> = buildList {
        add(text("TIT2", meta.title))
        meta.artist?.takeIf { it.isNotBlank() }?.let { add(text("TPE1", it)) }
        meta.album?.takeIf { it.isNotBlank() }?.let { add(text("TALB", it)) }
        add(text("TPE2", meta.albumArtist ?: meta.artist ?: "Various Artists"))
        meta.year?.let { add(text("TYER", it.toString())) }
        meta.trackNumber?.let { add(text("TRCK", it.toString())) }
        meta.genre?.takeIf { it.isNotBlank() }?.let { add(text("TCON", it)) }
        meta.comment?.takeIf { it.isNotBlank() }?.let { add(comment(it)) }
        meta.stationName?.takeIf { it.isNotBlank() }?.let { add(userText("RADIO_STATION", it)) }
        meta.streamUrl?.takeIf { it.isNotBlank() }?.let { add(userText("STREAM_URL", it)) }
        meta.rawTitle?.takeIf { it.isNotBlank() }?.let { add(userText("RAW_STREAM_TITLE", it)) }
        meta.contentKind?.takeIf { it.isNotBlank() }?.let { add(userText("RADIOGRAB_KIND", it)) }
        meta.tracklistCount?.takeIf { it > 0 }?.let { add(userText("RADIOGRAB_TRACKLIST_COUNT", it.toString())) }
        coverJpeg?.let { add(cover(it)) }
    }

    // ---- Frame-Bausteine (ID3v2.3: ISO-8859-1 = 0x00, UTF-16 mit BOM = 0x01) ----

    @JvmStatic
    fun text(frameId: String, value: String): ByteArray =
        frame(frameId, byteArrayOf(0x01) + utf16(value))

    @JvmStatic
    fun comment(value: String, language: String = "eng", description: String = ""): ByteArray =
        frame(
            "COMM",
            byteArrayOf(0x01) +
                language.padEnd(3, ' ').take(3).toByteArray(Charsets.ISO_8859_1) +
                utf16(description) + byteArrayOf(0, 0) +
                utf16(value),
        )

    @JvmStatic
    fun userText(description: String, value: String): ByteArray =
        frame(
            "TXXX",
            byteArrayOf(0x01) + utf16(description) + byteArrayOf(0, 0) + utf16(value),
        )

    @JvmStatic
    fun cover(jpeg: ByteArray, mime: String = "image/jpeg", pictureType: Byte = 0x03): ByteArray =
        frame(
            "APIC",
            byteArrayOf(0x00) + // ISO-8859-1 für MIME/Description
                mime.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0) +
                byteArrayOf(pictureType) +
                byteArrayOf(0) + // leere Beschreibung
                jpeg,
        )

    private fun frame(id: String, body: ByteArray): ByteArray {
        require(id.length == 4) { "frame id must be 4 chars: $id" }
        val out = ByteArrayOutputStream(10 + body.size)
        out.write(id.toByteArray(Charsets.ISO_8859_1))
        out.write(u32(body.size))
        out.write(0) // Flags High
        out.write(0) // Flags Low
        out.write(body)
        return out.toByteArray()
    }

    private fun utf16(value: String): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + value.toByteArray(Charsets.UTF_16LE)

    internal fun synchsafe(value: Int): ByteArray = byteArrayOf(
        ((value ushr 21) and 0x7F).toByte(),
        ((value ushr 14) and 0x7F).toByte(),
        ((value ushr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte(),
    )

    internal fun u32(value: Int): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte(),
    )
}

/**
 * Kleiner Reader, um geschriebene Tags zu verifizieren (Tests, „Verify tags“-Funktion).
 * Deckt nur die Frame-Typen ab, die der Writer erzeugt.
 */
object Id3v23Reader {

    data class Tag(
        val sizeBytes: Int,
        val frames: Map<String, String>,
        val userText: Map<String, String>,
        val cover: ByteArray?,
    )

    @JvmStatic
    fun read(bytes: ByteArray): Tag? {
        if (bytes.size < 10) return null
        if (bytes[0] != 'I'.code.toByte() || bytes[1] != 'D'.code.toByte() || bytes[2] != '3'.code.toByte()) return null
        val size = ((bytes[6].toInt() and 0x7F) shl 21) or
            ((bytes[7].toInt() and 0x7F) shl 14) or
            ((bytes[8].toInt() and 0x7F) shl 7) or
            (bytes[9].toInt() and 0x7F)
        val end = 10 + size
        val frames = LinkedHashMap<String, String>()
        val userText = LinkedHashMap<String, String>()
        var cover: ByteArray? = null
        var offset = 10
        while (offset + 10 <= end && offset + 10 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.ISO_8859_1)
            if (id[0] == '\u0000') break // Padding
            val frameSize = readU32(bytes, offset + 4)
            if (frameSize <= 0 || offset + 10 + frameSize > bytes.size) break
            val body = bytes.copyOfRange(offset + 10, offset + 10 + frameSize)
            when {
                id == "APIC" -> cover = readApic(body)
                id == "TXXX" -> {
                    val (desc, value) = readUserText(body)
                    if (desc.isNotEmpty()) userText[desc] = value
                }
                id == "COMM" -> frames["COMM"] = readComment(body)
                id.startsWith("T") -> frames[id] = readText(body)
            }
            offset += 10 + frameSize
        }
        return Tag(size, frames, userText, cover)
    }

    private fun readU32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)

    private fun decode(encoding: Int, body: ByteArray, from: Int, to: Int = body.size): String {
        if (to <= from) return ""
        return when (encoding) {
            0 -> String(body, from, to - from, Charsets.ISO_8859_1)
            1 -> {
                if (to - from >= 2 && body[from] == 0xFF.toByte() && body[from + 1] == 0xFE.toByte()) {
                    String(body, from + 2, to - from - 2, Charsets.UTF_16LE).trimEnd('\u0000')
                } else if (to - from >= 2 && body[from] == 0xFE.toByte() && body[from + 1] == 0xFF.toByte()) {
                    String(body, from + 2, to - from - 2, Charsets.UTF_16BE).trimEnd('\u0000')
                } else {
                    String(body, from, to - from, Charsets.UTF_16LE).trimEnd('\u0000')
                }
            }
            2 -> String(body, from, to - from, Charsets.UTF_16BE).trimEnd('\u0000')
            else -> String(body, from, to - from, Charsets.UTF_8).trimEnd('\u0000')
        }
    }

    private fun readText(body: ByteArray): String {
        if (body.isEmpty()) return ""
        val encoding = body[0].toInt()
        var end = body.size
        // Terminator abschneiden
        if (encoding == 1 || encoding == 2) {
            while (end - 2 >= 1 && body[end - 1] == 0.toByte() && body[end - 2] == 0.toByte()) end -= 2
        } else {
            while (end - 1 >= 1 && body[end - 1] == 0.toByte()) end -= 1
        }
        return decode(encoding, body, 1, end)
    }

    private fun readComment(body: ByteArray): String {
        if (body.size < 5) return ""
        val encoding = body[0].toInt()
        var offset = 4 // encoding + 3 Byte Sprache
        offset = if (encoding == 1 || encoding == 2) skipTerminatedUtf16(body, offset) else skipTerminatedSingleByte(body, offset)
        return decode(encoding, body, offset, body.size)
    }

    private fun readUserText(body: ByteArray): Pair<String, String> {
        if (body.isEmpty()) return "" to ""
        val encoding = body[0].toInt()
        val descEnd = if (encoding == 1 || encoding == 2) skipTerminatedUtf16(body, 1) else skipTerminatedSingleByte(body, 1)
        val desc = decode(encoding, body, 1, (descEnd - if (encoding == 1 || encoding == 2) 2 else 1).coerceAtLeast(1))
        val value = decode(encoding, body, descEnd, body.size)
        return desc to value
    }

    private fun skipTerminatedSingleByte(body: ByteArray, from: Int): Int {
        var i = from
        while (i < body.size && body[i] != 0.toByte()) i++
        return (i + 1).coerceAtMost(body.size)
    }

    private fun skipTerminatedUtf16(body: ByteArray, from: Int): Int {
        var i = from
        // BOM überspringen
        if (i + 2 <= body.size && body[i] == 0xFF.toByte() && body[i + 1] == 0xFE.toByte()) i += 2
        while (i + 2 <= body.size) {
            if (body[i] == 0.toByte() && body[i + 1] == 0.toByte()) return i + 2
            i += 2
        }
        return body.size
    }

    private fun readApic(body: ByteArray): ByteArray? {
        if (body.size < 4) return null
        var i = 1 // encoding
        while (i < body.size && body[i] != 0.toByte()) i++ // MIME
        i++ // NUL
        if (i >= body.size) return null
        i++ // picture type
        // Beschreibung (encoding 0 → 1 Byte Terminator, sonst UTF-16)
        if (body[0].toInt() == 1) {
            i = skipTerminatedUtf16(body, i)
        } else {
            i = skipTerminatedSingleByte(body, i)
        }
        if (i >= body.size) return null
        return body.copyOfRange(i, body.size)
    }
}
