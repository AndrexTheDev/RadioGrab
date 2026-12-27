package app.radiograb.capture

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** Ein Stille-Bereich, in Millisekunden relativ zum Beginn des übergebenen PCM-Puffers. */
data class SilenceSpan(val startMs: Long, val endMs: Long) {
    val centerMs: Long get() = startMs + (endMs - startMs) / 2
    val durationMs: Long get() = endMs - startMs
}

/**
 * Findet Stille in PCM-Audio — die Grundlage für den frame-genauen, aber hörbar korrekten
 * Titelschnitt (vgl. Streamrippers `--xs_silence_length`/`--xs_search_window`).
 *
 * Erwartet **mono, 16 Bit, little endian als `ShortArray`**. Der Aufrufer (Recorder) dekodiert
 * nur ein Fenster von wenigen Sekunden — das kostet auf modernen Geräten wenige Millisekunden.
 */
object SilenceDetector {

    /**
     * @param thresholdDbfs alles unter diesem Pegel gilt als Stille (−45 dBFS ist ein guter Default:
     *        leiser als Zimmergeräusch, lauter als digitaler Nullpunkt).
     * @return längster zusammenhängender Stille-Bereich oder `null`.
     */
    @JvmStatic
    fun longestSilence(
        pcm: ShortArray,
        sampleRate: Int,
        thresholdDbfs: Double = -45.0,
        windowMs: Int = 20,
    ): SilenceSpan? {
        if (pcm.isEmpty() || sampleRate <= 0) return null
        val windowSamples = max(1, sampleRate * windowMs / 1000)
        var bestStart = -1
        var bestEnd = -1
        var runStart = -1
        var i = 0
        while (i + windowSamples <= pcm.size) {
            val db = rmsDb(pcm, i, windowSamples)
            if (db < thresholdDbfs) {
                if (runStart < 0) runStart = i
            } else if (runStart >= 0) {
                if (i - runStart > bestEnd - bestStart) {
                    bestStart = runStart
                    bestEnd = i
                }
                runStart = -1
            }
            i += windowSamples
        }
        if (runStart >= 0 && pcm.size - runStart > bestEnd - bestStart) {
            bestStart = runStart
            bestEnd = pcm.size
        }
        if (bestStart < 0) return null
        val startMs = bestStart * 1000L / sampleRate
        val endMs = bestEnd * 1000L / sampleRate
        return SilenceSpan(startMs, endMs)
    }

    /** RMS-Pegel eines Fensters in dBFS (0 dBFS = Vollaussteuerung). */
    @JvmStatic
    fun rmsDb(pcm: ShortArray, from: Int, count: Int): Double {
        var sum = 0.0
        val end = minOf(from + count, pcm.size)
        for (i in from until end) {
            val v = pcm[i] / 32768.0
            sum += v * v
        }
        val n = max(1, end - from)
        return 20.0 * log10(max(sqrt(sum / n), 1e-7))
    }
}

/** Port zum Dekodieren von MP3-Frames nach PCM (Android: `MediaCodec`, Tests: Synthese). */
interface PcmDecoder {
    val sampleRate: Int

    /** Dekodiert die übergebenen Frames zu mono 16-Bit-PCM. */
    fun decode(frames: List<ByteArray>): ShortArray
}

/**
 * Verfeinert einen nominellen Schnittpunkt (Zeitpunkt des ICY-Titelwechsels) auf die Mitte der
 * nächstgelegenen Stille.
 *
 * Der nominelle Punkt ist nur so genau wie das Metadaten-Intervall (bei 128 kbit/s und
 * `icy-metaint: 24576` sind das ~1,5 s). Die Stille-Suche holt typischerweise 80–95 % dieses
 * Fehlers zurück — außer bei Sendern mit Crossfade, dort bleibt der nominelle Punkt.
 */
class SilenceRefiner(
    private val decoder: PcmDecoder,
    private val windowMs: Int = 20,
    /** Verschiebt den Schnitt um diese Zeit nach **vorn** (kein verlorener erster Ton). */
    private val prepadMs: Long = 0,
    /** Verschiebt den Schnitt um diese Zeit nach **hinten** (kein abgeschnittener Nachklang). */
    private val postpadMs: Long = 0,
) {

    /**
     * @return verfeinerter Zeitpunkt in Mikrosekunden (absolut, gleiche Zeitbasis wie die
     *         übergebenen Grenzen) oder `null`, wenn keine Stille gefunden wurde.
     */
    fun refine(
        frames: List<ByteArray>,
        windowStartUs: Long,
        windowEndUs: Long,
        thresholdDbfs: Double,
    ): Long? {
        if (frames.isEmpty()) return null
        val pcm = decoder.decode(frames)
        if (pcm.isEmpty()) return null
        val span = SilenceDetector.longestSilence(pcm, decoder.sampleRate, thresholdDbfs, windowMs) ?: return null
        // Nur kurze Stille ist ein Titelschnitt; 1 ms „Stille“ mitten im Song ist Zufall.
        if (span.durationMs < MIN_SILENCE_MS) return null
        val shiftedMs = span.centerMs - prepadMs + postpadMs
        val refinedUs = windowStartUs + shiftedMs * 1000
        return refinedUs.coerceIn(windowStartUs, windowEndUs)
    }

    private companion object {
        const val MIN_SILENCE_MS = 120L
    }
}
