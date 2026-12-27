package app.radiograb.capture

/**
 * PCM-Wandlung für die Stille-Suche (`SilenceDetector` erwartet **mono, 16 Bit, little endian**).
 *
 * Warum das hier im Kern steht und nicht in der Android-Schicht: Es ist reine Rechnerei auf Bytes —
 * kein Gerät, kein Codec, keine Bibliothek. Der Android-Dekoder (`MediaCodec`) liefert interleaved
 * PCM mit unbekannter Kanalzahl (viele Sender schicken Stereo, manche Mono); die Umrechnung passiert
 * deshalb genau an dieser Stelle und ist damit ohne Emulator prüfbar (`SilenceTests`).
 */
object PcmMixdown {

    /**
     * Interleaved PCM (16 Bit, little endian) → Mono.
     *
     * * Mehrere Kanäle werden **gemittelt** (Summe/Kanäle) — bei Stereo ist das der übliche Weg,
     *   und ein einseitig lauter Kanal bleibt hörbar.
     * * Unvollständige Frames am Ende (Restbytes unter einem Sample) werden verworfen; ein halber
     *   Frame ist kein Fehler, sondern das Ende eines Puffers.
     * * Der Rückgabewert ist **signed**; `0x8000` wird also zu `-32768` und nicht zu `+32768`.
     */
    @JvmStatic
    fun toMono(bytes: ByteArray, channels: Int, length: Int = bytes.size): ShortArray {
        val ch = channels.coerceAtLeast(1)
        val usable = minOf(length, bytes.size)
        val frames = usable / (2 * ch)
        if (frames <= 0) return ShortArray(0)
        val out = ShortArray(frames)
        var offset = 0
        for (frame in 0 until frames) {
            var sum = 0
            repeat(ch) {
                val lo = bytes[offset].toInt() and 0xFF
                val hi = bytes[offset + 1].toInt() // signed: shl 8 ergibt das richtige Vorzeichen
                sum += (hi shl 8) or lo
                offset += 2
            }
            out[frame] = (sum / ch).toShort()
        }
        return out
    }
}
