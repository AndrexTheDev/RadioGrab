package app.radiograb.capture

/** Tests für Stille-Erkennung und Schnittpunkt-Verfeinerung. */
object SilenceTests {

    private const val RATE = 44_100

    private fun tone(ms: Int, amplitude: Int = 12_000): ShortArray {
        val samples = RATE * ms / 1000
        return ShortArray(samples) { index -> if (index % 2 == 0) amplitude.toShort() else (-amplitude).toShort() }
    }

    private fun silence(ms: Int): ShortArray = ShortArray(RATE * ms / 1000) { 0 }

    fun register() {
        T.test("pcm: Stereo wird zu Mono gemittelt") {
            // L = 0x1000 (4096), R = 0x2000 (8192) → Mittelwert 0x1800
            val stereo = byteArrayOf(0x00, 0x10, 0x00, 0x20)
            val mono = PcmMixdown.toMono(stereo, channels = 2)
            T.eq(mono.size, 1, "ein Frame")
            T.eq(mono[0].toInt(), 0x1800, "Mittelwert")
        }

        T.test("pcm: negative Werte bleiben negativ") {
            // 0x8000 = -32768 in beiden Kanälen
            val stereo = byteArrayOf(0x00, 0x80.toByte(), 0x00, 0x80.toByte())
            T.eq(PcmMixdown.toMono(stereo, 2)[0].toInt(), -32768, "Vorzeichen")
        }

        T.test("pcm: unvollständige Frames werden verworfen") {
            val threeBytes = byteArrayOf(0x00, 0x10, 0x00)
            T.eq(PcmMixdown.toMono(threeBytes, channels = 2).size, 0, "kein ganzer Frame")
            T.eq(PcmMixdown.toMono(ByteArray(0), channels = 2).size, 0, "leer")
        }

        T.test("pcm: Mono bleibt Mono") {
            val mono = byteArrayOf(0xFF.toByte(), 0x7F) // 32767
            T.eq(PcmMixdown.toMono(mono, channels = 1)[0].toInt(), 32767, "unverändert")
        }

        T.test("silence: Stille zwischen zwei Tönen wird gefunden") {
            val pcm = tone(1000) + silence(500) + tone(1000)
            val span = requireNotNull(SilenceDetector.longestSilence(pcm, RATE))
            T.near(span.startMs.toDouble(), 1000.0, 30.0, "Start")
            T.near(span.endMs.toDouble(), 1500.0, 30.0, "Ende")
            T.near(span.centerMs.toDouble(), 1250.0, 30.0, "Mitte")
            T.check(span.durationMs >= 450, "Dauer ${span.durationMs}ms")
        }

        T.test("silence: reiner Ton liefert keine Stille") {
            T.eq(SilenceDetector.longestSilence(tone(2000), RATE), null, "kein Treffer")
        }

        T.test("silence: leiser Grundpegel unter Schwelle zählt nicht als Stille") {
            val quietTone = tone(500, amplitude = 3_000) // ca. -20 dBFS
            T.eq(SilenceDetector.longestSilence(quietTone, RATE, thresholdDbfs = -45.0), null, "kein Treffer")
        }

        T.test("silence: RMS-Pegel stimmt für Vollaussteuerung") {
            val full = ShortArray(1000) { if (it % 2 == 0) 32767 else -32767 }
            T.near(SilenceDetector.rmsDb(full, 0, full.size), 0.0, 0.5, "0 dBFS")
        }

        T.test("silence: Refiner setzt den Schnitt in die Stille") {
            // Fenster: 40 Frames à 26,12 ms — Frames 10..17 sind still (209 ms).
            val frames = List(40) { index -> Fixtures.mp3Frame(loud = index !in 10..17) }
            val frameUs = 1_152 * 1_000_000L / RATE
            val windowStartUs = 0L
            val windowEndUs = 40 * frameUs
            val nominalUs = 30 * frameUs // Titelwechsel wird erst spät gemeldet
            val refiner = SilenceRefiner(PayloadPcmDecoder())

            val refined = requireNotNull(
                refiner.refine(
                    frames = frames,
                    windowStartUs = windowStartUs,
                    windowEndUs = windowEndUs,
                    thresholdDbfs = -45.0,
                ),
            )
            val refinedFrame = refined / frameUs
            T.check(refinedFrame in 12..16, "Schnitt liegt in der Stille (Frame $refinedFrame von 10..17)")
            T.check(refined < nominalUs, "Schnitt vor dem nominellen Punkt")
        }

        T.test("silence: Prepad verschiebt den Schnitt nach vorn, Postpad nach hinten") {
            // Frames 10..17 still; Mitte der Stille ≈ Frame 13,5.
            val frames = List(40) { index -> Fixtures.mp3Frame(loud = index !in 10..17) }
            val frameUs = 1_152 * 1_000_000L / RATE
            val windowEndUs = 40 * frameUs
            fun refine(prepadMs: Long, postpadMs: Long): Long = requireNotNull(
                SilenceRefiner(
                    decoder = PayloadPcmDecoder(),
                    prepadMs = prepadMs,
                    postpadMs = postpadMs,
                ).refine(frames, 0L, windowEndUs, -45.0),
            )

            val center = refine(0, 0)
            val earlier = refine(200, 0)
            val later = refine(0, 200)
            T.eq(center - earlier, 200_000L, "200 ms früher")
            T.eq(later - center, 200_000L, "200 ms später")

            // Ein Prepad größer als das Fenster darf nicht aus dem Fenster laufen.
            T.check(refine(5_000, 0) >= 0L, "nicht vor den Fensteranfang")
            T.check(refine(0, 5_000) <= windowEndUs, "nicht hinter das Fensterende")
        }

        T.test("silence: Refiner liefert null, wenn keine Stille vorhanden ist") {
            val frames = List(20) { Fixtures.mp3Frame(loud = true) }
            val frameUs = 1_152 * 1_000_000L / RATE
            val result = SilenceRefiner(PayloadPcmDecoder())
                .refine(frames, 0L, 20 * frameUs, -45.0)
            T.eq(result, null, "kein Treffer")
        }
    }
}
