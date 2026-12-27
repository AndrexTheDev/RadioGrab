package app.radiograb.capture

/**
 * Kurzer Blick in eine MP3-Datei: Bitrate, Samplerate und eine Dauer-Schätzung (`docs/10`, M4).
 *
 * Wozu: Die Duplikat-Regel (`Dedup`) entscheidet anhand von Bitrate und Dauer, welche Kopie bleibt —
 * ohne diese beiden Werte bliebe nur „die ältere gewinnt“, was bei einem neu aufgenommenen,
 * vollständigeren Schnitt falsch wäre. Die Werte stehen nicht im ID3-Tag (dort steht nur Text),
 * sondern im **MPEG-Frame-Kopf** direkt nach dem Tag.
 *
 * Bewusst billig: Es werden nur die ersten [MAX_SCAN_BYTES] gelesen. Das reicht, weil der erste
 * gültige Frame direkt hinter dem ID3-Tag liegt; ein Tag mit Cover ist allerdings groß, deshalb
 * wird die Tag-Größe aus dem Header gelesen und übersprungen statt blind gesucht.
 *
 * Grenze: Die Dauer ist eine **CBR-Schätzung** (Größe ÷ Bitrate). Bei VBR-Dateien weicht sie ab —
 * für „welche Kopie ist besser“ reicht das, weil beide Kopien gleich geschätzt werden.
 */
object Mp3Probe {

    const val MAX_SCAN_BYTES = 16 * 1024

    data class Info(
        val bitrateKbps: Int,
        val sampleRateHz: Int,
        val frameLength: Int,
    ) {
        /** Geschätzte Dauer aus der Dateigröße (CBR). `0`, wenn die Bitrate unbekannt ist. */
        fun estimateDurationMs(sizeBytes: Long): Long =
            if (bitrateKbps <= 0 || sizeBytes <= 0) 0L else sizeBytes * 8 / bitrateKbps
    }

    /** Sucht den ersten gültigen Frame; `null`, wenn in den ersten 16 kB keiner steht. */
    fun probe(bytes: ByteArray): Info? {
        val start = audioStart(bytes)
        val limit = minOf(bytes.size, MAX_SCAN_BYTES)
        var offset = start
        while (offset + 4 <= limit) {
            val header = Mp3FrameHeader.parse(bytes, offset)
            if (header != null) {
                return Info(
                    bitrateKbps = header.bitrateKbps,
                    sampleRateHz = header.sampleRateHz,
                    frameLength = header.frameLength,
                )
            }
            offset++
        }
        return null
    }

    /**
     * Wo beginnt das Audio? ID3v2-Tag überspringen (`ID3` + Version + Flags + Syncsafe-Größe),
     * sonst ab Byte 0 suchen.
     */
    fun audioStart(bytes: ByteArray): Int {
        if (bytes.size < 10) return 0
        if (bytes[0] != 'I'.code.toByte() || bytes[1] != 'D'.code.toByte() || bytes[2] != '3'.code.toByte()) {
            return 0
        }
        val size = ((bytes[6].toInt() and 0x7F) shl 21) or
            ((bytes[7].toInt() and 0x7F) shl 14) or
            ((bytes[8].toInt() and 0x7F) shl 7) or
            (bytes[9].toInt() and 0x7F)
        val footer = if (bytes[5].toInt() and 0x10 != 0) 10 else 0
        return 10 + size + footer
    }
}
