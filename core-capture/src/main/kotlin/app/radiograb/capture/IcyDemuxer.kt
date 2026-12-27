package app.radiograb.capture

import java.io.IOException
import java.io.InputStream

/**
 * Trennt den ICY-Byte-Strom in reine Audiodaten und Metadatenblöcke.
 *
 * Aufbau (siehe `docs/03-stream-capture.md`):
 * ```
 * [metaInt Byte Audio][1 Byte L][L*16 Byte Metadaten][metaInt Byte Audio]...
 * ```
 * `L == 0` heißt „kein neuer Titel“. Der Metadatenblock ist `StreamTitle='Artist - Title';`
 * mit `\0`-Padding.
 *
 * Der Demuxer ruft die Callbacks strikt in Stromreihenfolge auf; der Audio-Callback bekommt
 * einen Ausschnitt des internen Puffers (also kopieren, wenn er ihn behalten will).
 */
class IcyDemuxer(
    private val input: InputStream,
    private val metaInt: Int,
    private val bufferSize: Int = 8 * 1024,
) {

    /** Bereits gelieferte Audio-Bytes (ohne Metadatenblöcke). */
    var audioBytes: Long = 0L
        private set

    /** Anzahl der empfangenen Metadatenblöcke (inkl. leerer). */
    var metadataBlocks: Long = 0L
        private set

    @Volatile
    var stopped: Boolean = false

    fun stop() {
        stopped = true
    }

    /**
     * Liest den Strom bis zum Ende (oder bis [stop]).
     *
     * @param onAudio `(buffer, offset, length)` — reine MP3-/AAC-Bytes ohne Metadaten.
     * @param onMetadata dekodierter Metadatenblock, z. B. `StreamTitle='…';`
     */
    @Throws(IOException::class)
    fun pump(
        onAudio: (ByteArray, Int, Int) -> Unit,
        onMetadata: (String) -> Unit,
    ) {
        val buf = ByteArray(bufferSize)
        if (metaInt <= 0) {
            // Kein Metadatenblock angekündigt: reiner Durchlauf.
            while (!stopped) {
                val n = input.read(buf)
                if (n < 0) return
                if (n == 0) continue
                audioBytes += n
                onAudio(buf, 0, n)
            }
            return
        }

        var untilMetadata = metaInt
        while (!stopped) {
            val want = minOf(untilMetadata, buf.size)
            val n = input.read(buf, 0, want)
            if (n < 0) return
            if (n == 0) continue
            audioBytes += n
            onAudio(buf, 0, n)
            untilMetadata -= n
            if (untilMetadata > 0) continue

            val lengthByte = input.read()
            if (lengthByte < 0) return
            metadataBlocks++
            val metadataBytes = (lengthByte and 0xFF) * 16
            if (metadataBytes > 0) {
                val raw = readFully(metadataBytes)
                onMetadata(decodeMetadata(raw))
            }
            untilMetadata = metaInt
        }
    }

    private fun readFully(length: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(out, offset, length - offset)
            if (n < 0) throw IOException("stream ended inside metadata block")
            offset += n
        }
        return out
    }

    companion object {
        /** NUL-Padding entfernen und Zeichensatz bestimmen (UTF-8, sonst ISO-8859-1). */
        @JvmStatic
        fun decodeMetadata(raw: ByteArray): String {
            var end = raw.indexOf(0.toByte())
            if (end < 0) end = raw.size
            if (end == 0) return ""
            val utf8 = String(raw, 0, end, Charsets.UTF_8)
            return if (utf8.contains('\uFFFD')) String(raw, 0, end, Charsets.ISO_8859_1) else utf8
        }

        /** Zieht `StreamTitle` aus einem Metadatenblock (oder `null`). */
        @JvmStatic
        fun streamTitle(metadata: String): String? {
            val key = "StreamTitle='"
            val start = metadata.indexOf(key)
            if (start >= 0) {
                val valueStart = start + key.length
                val end = metadata.indexOf("';", valueStart)
                if (end > valueStart) return metadata.substring(valueStart, end).trim()
            }
            // Manche Server liefern ohne Anführungszeichen/Strichpunkt.
            val alt = Regex("""StreamTitle=([^;]*)""").find(metadata)?.groupValues?.get(1)?.trim()
            return alt?.trim('\'', ' ')?.takeIf { it.isNotEmpty() }
        }
    }
}
