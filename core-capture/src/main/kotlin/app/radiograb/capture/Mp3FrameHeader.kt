package app.radiograb.capture

/**
 * Header eines MPEG-1/2/2.5 Audio-Layer-III-Frames (4 Byte, Big Endian).
 *
 * Nur Layer III wird unterstützt — das ist der einzige Layer, der in relevanten
 * Internetradio-Strömen vorkommt. MPEG-2/2.5 (niedrigere Bitraten, niedrigere
 * Sampleraten) wird korrekt behandelt, weil viele Talk- und Spar-Streams damit laufen.
 *
 * Der Header ist der Grund, warum wir nie mitten in einem Frame schneiden können/dürfen:
 * Seine Länge steht *im* Frame, also muss jeder Schnitt auf eine Frame-Grenze gerundet werden.
 */
class Mp3FrameHeader private constructor(
    val version: MpegVersion,
    val bitrateKbps: Int,
    val sampleRateHz: Int,
    val channelMode: ChannelMode,
    val frameLength: Int,
    val hasCrc: Boolean,
    val samplesPerFrame: Int,
    val hasPadding: Boolean,
) {

    enum class MpegVersion { MPEG_1, MPEG_2, MPEG_2_5 }

    enum class ChannelMode { STEREO, JOINT_STEREO, DUAL_CHANNEL, MONO }

    val channels: Int get() = if (channelMode == ChannelMode.MONO) 1 else 2

    val bitrateBps: Int get() = bitrateKbps * 1000

    val durationUs: Long get() = samplesPerFrame * 1_000_000L / sampleRateHz

    val durationMs: Double get() = samplesPerFrame * 1000.0 / sampleRateHz

    /** Nur eine Schätzung (CBR); bei VBR-Strömen ungenau — für Dateigrößen-Prognosen reicht das. */
    fun estimateDurationMs(byteCount: Long): Double = byteCount * 8000.0 / bitrateBps

    override fun toString(): String =
        "Mp3FrameHeader(${version.name.lowercase()} ${bitrateKbps}kbps ${sampleRateHz}Hz " +
            "${channelMode.name.lowercase()} len=$frameLength${if (hasCrc) " crc" else ""})"

    companion object {
        const val HEADER_BYTES = 4

        // Bitraten-Tabellen (Index 0 = "free", 15 = ungültig)
        private val BITRATE_V1_L3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
        private val BITRATE_V2_L3 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)

        private val SAMPLE_RATES_V1 = intArrayOf(44100, 48000, 32000, 0)
        private val SAMPLE_RATES_V2 = intArrayOf(22050, 24000, 16000, 0)
        private val SAMPLE_RATES_V25 = intArrayOf(11025, 12000, 8000, 0)

        /**
         * Ist [frame] ein Xing-/Info-/VBRI-Header-Frame (VBR-Kopfsatz)?
         *
         * Solche Frames stehen am Anfang mancher Streams und enthalten **keine** Audiodaten,
         * sondern nur eine Seek-Tabelle für die ganze Datei. Landen sie in einer Aufnahme, zeigen
         * Player eine falsche Dauer und „springen“ ins Leere, weil die Tabelle nicht mehr stimmt.
         * Deshalb wird so ein Frame beim Start eines Titels verworfen (26 ms Verlust, dafür
         * korrekte Zeitangaben in jedem Player).
         *
         * Geprüft wird nur der Bereich direkt hinter dem Header (dort steht der Marker laut
         * Spezifikation) — nicht der ganze Frame, damit ein zufälliges „Info“ im Audiomaterial
         * keinen echten Frame kostet.
         */
        fun isVbrInfoFrame(frame: ByteArray): Boolean {
            if (frame.size < 16) return false
            val last = minOf(frame.size - 4, 64)
            for (offset in 4..last) {
                if (matches(frame, offset, "Xing") || matches(frame, offset, "Info")) return true
                if (offset <= 40 && matches(frame, offset, "VBRI")) return true
            }
            return false
        }

        private fun matches(frame: ByteArray, offset: Int, marker: String): Boolean {
            if (offset + marker.length > frame.size) return false
            for (i in marker.indices) {
                if (frame[offset + i] != marker[i].code.toByte()) return false
            }
            return true
        }

        /** Prüft das 11-Bit-Sync-Wort an [offset]. */
        fun hasSyncWord(bytes: ByteArray, offset: Int): Boolean {
            if (offset < 0 || offset + 1 >= bytes.size) return false
            return (bytes[offset].toInt() and 0xFF) == 0xFF &&
                (bytes[offset + 1].toInt() and 0xE0) == 0xE0
        }

        /** Parst einen Frame-Header oder liefert `null`, wenn dort kein gültiger Layer-III-Frame beginnt. */
        fun parse(bytes: ByteArray, offset: Int = 0): Mp3FrameHeader? {
            if (offset < 0 || offset + HEADER_BYTES > bytes.size) return null
            val b0 = bytes[offset].toInt() and 0xFF
            val b1 = bytes[offset + 1].toInt() and 0xFF
            if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return null

            val versionBits = (b1 ushr 3) and 0x03
            val layerBits = (b1 ushr 1) and 0x03
            if (layerBits != 0x01) return null // nur Layer III
            val version = when (versionBits) {
                0 -> MpegVersion.MPEG_2_5
                2 -> MpegVersion.MPEG_2
                3 -> MpegVersion.MPEG_1
                else -> return null
            }
            val hasCrc = (b1 and 0x01) == 0

            val b2 = bytes[offset + 2].toInt() and 0xFF
            val b3 = bytes[offset + 3].toInt() and 0xFF
            val bitrateIndex = (b2 ushr 4) and 0x0F
            val sampleRateIndex = (b2 ushr 2) and 0x03
            val hasPadding = ((b2 ushr 1) and 0x01) == 1
            val mode = ChannelMode.entries[(b3 ushr 6) and 0x03]

            val bitrates = if (version == MpegVersion.MPEG_1) BITRATE_V1_L3 else BITRATE_V2_L3
            val bitrateKbps = bitrates[bitrateIndex]
            val sampleRateHz = when (version) {
                MpegVersion.MPEG_1 -> SAMPLE_RATES_V1[sampleRateIndex]
                MpegVersion.MPEG_2 -> SAMPLE_RATES_V2[sampleRateIndex]
                MpegVersion.MPEG_2_5 -> SAMPLE_RATES_V25[sampleRateIndex]
            }
            if (bitrateKbps == 0 || sampleRateHz == 0) return null

            val samplesPerFrame = if (version == MpegVersion.MPEG_1) 1152 else 576
            val coef = if (version == MpegVersion.MPEG_1) 144 else 72
            val frameLength = coef * bitrateKbps * 1000 / sampleRateHz + if (hasPadding) 1 else 0
            if (frameLength < HEADER_BYTES) return null

            return Mp3FrameHeader(
                version = version,
                bitrateKbps = bitrateKbps,
                sampleRateHz = sampleRateHz,
                channelMode = mode,
                frameLength = frameLength,
                hasCrc = hasCrc,
                samplesPerFrame = samplesPerFrame,
                hasPadding = hasPadding,
            )
        }

        /** Baut einen strukturell gültigen Header — ausschließlich für Tests und Fixture-Generatoren. */
        fun encode(
            version: MpegVersion = MpegVersion.MPEG_1,
            bitrateKbps: Int = 128,
            sampleRateHz: Int = 44_100,
            channelMode: ChannelMode = ChannelMode.JOINT_STEREO,
            hasPadding: Boolean = false,
            hasCrc: Boolean = false,
        ): ByteArray {
            val versionBits = when (version) {
                MpegVersion.MPEG_2_5 -> 0
                MpegVersion.MPEG_2 -> 2
                MpegVersion.MPEG_1 -> 3
            }
            val bitrates = if (version == MpegVersion.MPEG_1) BITRATE_V1_L3 else BITRATE_V2_L3
            val bitrateIndex = bitrates.indexOf(bitrateKbps)
            require(bitrateIndex > 0) { "unsupported bitrate $bitrateKbps for $version" }
            val rates = when (version) {
                MpegVersion.MPEG_1 -> SAMPLE_RATES_V1
                MpegVersion.MPEG_2 -> SAMPLE_RATES_V2
                MpegVersion.MPEG_2_5 -> SAMPLE_RATES_V25
            }
            val sampleRateIndex = rates.indexOf(sampleRateHz)
            require(sampleRateIndex >= 0) { "unsupported sample rate $sampleRateHz for $version" }

            val b1 = 0xE0 or (versionBits shl 3) or (0x01 shl 1) or (if (hasCrc) 0 else 1)
            val b2 = (bitrateIndex shl 4) or (sampleRateIndex shl 2) or (if (hasPadding) 2 else 0)
            val b3 = (channelMode.ordinal shl 6)
            return byteArrayOf(
                0xFF.toByte(),
                b1.toByte(),
                b2.toByte(),
                b3.toByte(),
            )
        }

        /** Erzeugt einen kompletten Frame (Header + Füllbytes) — für Fixtures und Tests. */
        fun encodeFrame(
            payloadFiller: Byte = 0x55,
            version: MpegVersion = MpegVersion.MPEG_1,
            bitrateKbps: Int = 128,
            sampleRateHz: Int = 44_100,
            channelMode: ChannelMode = ChannelMode.JOINT_STEREO,
            hasPadding: Boolean = false,
            hasCrc: Boolean = false,
        ): ByteArray {
            val header = encode(version, bitrateKbps, sampleRateHz, channelMode, hasPadding, hasCrc)
            val parsed = requireNotNull(parse(header)) { "encoded header does not parse" }
            val frame = ByteArray(parsed.frameLength) { payloadFiller }
            header.copyInto(frame, 0)
            return frame
        }
    }
}
