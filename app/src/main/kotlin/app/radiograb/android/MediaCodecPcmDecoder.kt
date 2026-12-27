package app.radiograb.android

import android.media.MediaCodec
import android.media.MediaFormat
import app.radiograb.capture.PcmDecoder
import app.radiograb.capture.PcmMixdown
import java.io.ByteArrayOutputStream

/**
 * MP3 → PCM über `MediaCodec` — die Brücke, ohne die die Stille-Suche nicht läuft (`docs/03`,
 * `docs/10`: „MediaCodec-Brücke“).
 *
 * Warum nicht selbst dekodieren: MP3-Dekodieren ist Huffman + IMDCT + Bit-Reservoir — hunderte
 * Zeilen, die auf jedem Gerät anders klingen können. Android hat für `audio/mpeg` einen
 * Hardware-/System-Dekoder; ihn zu benutzen ist die einzige Variante, die auf Akku und CPU vertretbar
 * ist.
 *
 * Lebenszyklus: Der Dekoder wird **einmal pro Aufnahme** erzeugt und über den Lauf wiederverwendet.
 * Zwischen zwei Fenstern wird `flush()` aufgerufen, damit kein Zustand des vorherigen Fensters
 * hineinragt — die Suche arbeitet nur mit einem Ausschnitt von wenigen Sekunden.
 *
 * Fehlerverhalten: Jede Ausnahme wird nach oben gereicht; [CaptureService] erzeugt den Dekoder in
 * `runCatching` und nimmt `null`, wenn das Gerät keinen MP3-Dekoder hat. Dann schneidet die Engine
 * wie bisher auf Metadaten — schlechter, aber nie kaputt.
 */
class MediaCodecPcmDecoder(
    private val mime: String = MediaFormat.MIMETYPE_AUDIO_MPEG,
) : PcmDecoder, AutoCloseable {

    private val codec: MediaCodec = MediaCodec.createDecoderByType(mime)
    private val info = MediaCodec.BufferInfo()
    private val pending = ByteArrayOutputStream(64 * 1024)
    private var started = false
    private var presentationUs = 0L

    /** Vom Dekoder gemeldet (nach dem ersten `INFO_OUTPUT_FORMAT_CHANGED`). */
    override var sampleRate: Int = FALLBACK_SAMPLE_RATE
        private set

    private var channels = FALLBACK_CHANNELS

    override fun decode(frames: List<ByteArray>): ShortArray {
        if (frames.isEmpty()) return ShortArray(0)
        ensureStarted()
        runCatching { codec.flush() }
        pending.reset()
        presentationUs = 0L
        for (frame in frames) {
            feed(frame)
            drain(timeoutUs = 0L)
        }
        drain(timeoutUs = DRAIN_TIMEOUT_US)
        return PcmMixdown.toMono(pending.toByteArray(), channels)
    }

    private fun ensureStarted() {
        if (started) return
        val format = MediaFormat.createAudioFormat(mime, FALLBACK_SAMPLE_RATE, FALLBACK_CHANNELS)
        codec.configure(format, null, null, 0)
        codec.start()
        started = true
    }

    private fun feed(frame: ByteArray) {
        var offset = 0
        while (offset < frame.size) {
            val index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (index < 0) {
                // Dekoder hängt: erst ausgeben, dann weiterfüttern statt zu blockieren.
                drain(timeoutUs = 0L)
                continue
            }
            val buffer = codec.getInputBuffer(index)
            if (buffer == null) {
                codec.queueInputBuffer(index, 0, 0, presentationUs, 0)
                continue
            }
            buffer.clear()
            val count = minOf(buffer.remaining(), frame.size - offset)
            buffer.put(frame, offset, count)
            codec.queueInputBuffer(index, 0, count, presentationUs, 0)
            // Ein MP3-Frame entspricht 1152 Samples; die exakte Zeit braucht hier niemand,
            // wichtig ist nur, dass Zeitstempel monoton steigen.
            presentationUs += 1_152L * 1_000_000L / FALLBACK_SAMPLE_RATE
            offset += count
        }
    }

    /** Holt alle fertigen Ausgabepuffer ab. */
    private fun drain(timeoutUs: Long) {
        var idle = 0
        while (idle < MAX_IDLE_ROUNDS) {
            val index = codec.dequeueOutputBuffer(info, timeoutUs)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = codec.outputFormat
                    runCatching {
                        sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            .coerceAtLeast(1)
                    }
                    idle = 0
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0) {
                        val chunk = ByteArray(info.size)
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        buffer.get(chunk)
                        pending.write(chunk)
                    }
                    codec.releaseOutputBuffer(index, false)
                    idle = 0
                }
                else -> {
                    // INFO_TRY_AGAIN_LATER: nichts mehr da. Bei timeout 0 sofort aufgeben,
                    // beim letzten Durchlauf ein paar Runden warten.
                    if (timeoutUs <= 0L) return
                    idle++
                }
            }
        }
    }

    override fun close() {
        runCatching { if (started) codec.stop() }
        runCatching { codec.release() }
        started = false
    }

    private companion object {
        const val FALLBACK_SAMPLE_RATE = 44_100
        const val FALLBACK_CHANNELS = 2
        const val INPUT_TIMEOUT_US = 10_000L
        const val DRAIN_TIMEOUT_US = 10_000L
        const val MAX_IDLE_ROUNDS = 8
    }
}
