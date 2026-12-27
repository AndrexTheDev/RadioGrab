package app.radiograb.capture

/** Tests für Header-Parsing und Frame-Assembler — die Byte-Grundlage des Recorders. */
object Mp3Tests {

    fun register() {
        T.test("mp3: Probe findet Bitrate und Samplerate im ersten Frame") {
            val info = requireNotNull(Mp3Probe.probe(Fixtures.mp3Frame(bitrateKbps = 128)))
            T.eq(info.bitrateKbps, 128, "bitrate")
            T.eq(info.sampleRateHz, 44_100, "sample rate")
            T.check(info.frameLength > 0, "Frame-Länge ${info.frameLength}")
        }

        T.test("mp3: Probe überspringt einen ID3v2-Tag") {
            val frame = Fixtures.mp3Frame(bitrateKbps = 192)
            // ID3v2.3-Header mit Syncsafe-Größe 40 (0x28) und 40 Byte Nutzdaten.
            val tag = ByteArray(50)
            tag[0] = 'I'.code.toByte(); tag[1] = 'D'.code.toByte(); tag[2] = '3'.code.toByte()
            tag[3] = 3; tag[4] = 0; tag[5] = 0
            tag[6] = 0; tag[7] = 0; tag[8] = 0; tag[9] = 40
            val info = requireNotNull(Mp3Probe.probe(tag + frame))
            T.eq(info.bitrateKbps, 192, "bitrate hinter dem Tag")
            T.eq(Mp3Probe.audioStart(tag + frame), 50, "Audio beginnt nach dem Tag")
        }

        T.test("mp3: Probe liefert null bei Müll") {
            T.eq(Mp3Probe.probe(ByteArray(64) { 0x42 }), null, "kein Frame")
            T.eq(Mp3Probe.probe(ByteArray(0)), null, "leer")
        }

        T.test("mp3: Dauer-Schätzung aus der Größe") {
            val info = Mp3Probe.Info(bitrateKbps = 128, sampleRateHz = 44_100, frameLength = 417)
            // 10 MB bei 128 kbit/s ≈ 625 s
            T.eq(info.estimateDurationMs(10L * 1024 * 1024), 655_360L, "10 MiB")
            T.eq(info.estimateDurationMs(0), 0L, "leer")
        }

        T.test("mp3: Header MPEG-1 128k/44.1k stereo") {
            val header = requireNotNull(Mp3FrameHeader.parse(Mp3FrameHeader.encode()))
            T.eq(header.version, Mp3FrameHeader.MpegVersion.MPEG_1, "version")
            T.eq(header.bitrateKbps, 128, "bitrate")
            T.eq(header.sampleRateHz, 44_100, "sample rate")
            T.eq(header.channels, 2, "channels")
            T.eq(header.samplesPerFrame, 1152, "samples per frame")
            T.eq(header.frameLength, 417, "frame length (144*128000/44100 = 417)")
            T.near(header.durationMs, 26.122, 0.001, "frame duration")
        }

        T.test("mp3: Padding verlängert den Frame um genau ein Byte") {
            val plain = requireNotNull(Mp3FrameHeader.parse(Mp3FrameHeader.encode(hasPadding = false)))
            val padded = requireNotNull(Mp3FrameHeader.parse(Mp3FrameHeader.encode(hasPadding = true)))
            T.eq(padded.frameLength, plain.frameLength + 1, "padded frame length")
        }

        T.test("mp3: MPEG-2 64k/22.05k nutzt 576 Samples und Koeffizient 72") {
            val header = requireNotNull(
                Mp3FrameHeader.parse(
                    Mp3FrameHeader.encode(
                        version = Mp3FrameHeader.MpegVersion.MPEG_2,
                        bitrateKbps = 64,
                        sampleRateHz = 22_050,
                    ),
                ),
            )
            T.eq(header.samplesPerFrame, 576, "samples")
            T.eq(header.frameLength, 208, "frame length (72*64000/22050 = 208)")
            T.near(header.durationMs, 26.122, 0.001, "gleiche Dauer wie MPEG-1-Frame")
        }

        T.test("mp3: Mono wird erkannt") {
            val header = requireNotNull(
                Mp3FrameHeader.parse(Mp3FrameHeader.encode(channelMode = Mp3FrameHeader.ChannelMode.MONO)),
            )
            T.eq(header.channels, 1, "channels")
        }

        T.test("mp3: Xing-/Info-/VBRI-Kopfsatz wird erkannt") {
            val plain = Fixtures.mp3Frame()
            T.check(!Mp3FrameHeader.isVbrInfoFrame(plain), "normaler Frame hat keinen Kopfsatz")

            val xing = plain.copyOf().also { "Xing".toByteArray(Charsets.ISO_8859_1).copyInto(it, 36) }
            T.check(Mp3FrameHeader.isVbrInfoFrame(xing), "Xing")

            val info = plain.copyOf().also { "Info".toByteArray(Charsets.ISO_8859_1).copyInto(it, 36) }
            T.check(Mp3FrameHeader.isVbrInfoFrame(info), "Info (CBR mit Xing-Kopf)")

            val vbri = plain.copyOf().also { "VBRI".toByteArray(Charsets.ISO_8859_1).copyInto(it, 36) }
            T.check(Mp3FrameHeader.isVbrInfoFrame(vbri), "VBRI (Fraunhofer)")

            // Marker mitten im Audiomaterial darf keinen echten Frame kosten.
            val payload = plain.copyOf().also { "Xing".toByteArray(Charsets.ISO_8859_1).copyInto(it, 200) }
            T.check(!Mp3FrameHeader.isVbrInfoFrame(payload), "Marker abseits des Kopfbereichs")
        }

        T.test("mp3: ungültige Header werden abgelehnt") {
            T.eq(Mp3FrameHeader.parse(byteArrayOf(0, 0, 0, 0)), null, "kein Sync")
            // Layer II (layerBits = 10) wird nicht unterstützt
            val layer2 = byteArrayOf(0xFF.toByte(), 0xFD.toByte(), 0x90.toByte(), 0x00)
            T.eq(Mp3FrameHeader.parse(layer2), null, "Layer II")
            // free bitrate (Index 0)
            val free = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x00.toByte(), 0x00)
            T.eq(Mp3FrameHeader.parse(free), null, "free bitrate")
        }

        T.test("mp3: Assembler liefert exakt die Frames zurück (auch bei 1-Byte-Chunks)") {
            val frames = List(5) { Fixtures.mp3Frame() }
            val stream = Fixtures.concatenate(frames)
            val collected = mutableListOf<ByteArray>()
            val assembler = Mp3FrameAssembler(object : Mp3FrameAssembler.Listener {
                override fun onFrame(header: Mp3FrameHeader, frame: ByteArray) {
                    collected += frame
                }
            })
            val trickle = TrickleInputStream(stream.inputStream(), chunk = 1)
            val buffer = ByteArray(7)
            while (true) {
                val n = trickle.read(buffer)
                if (n < 0) break
                assembler.feed(buffer, 0, n)
            }
            assembler.finish()
            T.eq(collected.size, 5, "frame count")
            T.eq(assembler.frameCount, 5L, "assembler counter")
            collected.forEachIndexed { index, bytes ->
                T.bytesEq(bytes, frames[index], "frame $index identisch")
            }
        }

        T.test("mp3: Junk vor/nach den Frames wird verworfen, nicht in Dateien geschrieben") {
            val frames = List(3) { Fixtures.mp3Frame() }
            val junkHead = ByteArray(37) { 0x11 }
            val junkTail = ByteArray(11) { 0x22 }
            val stream = junkHead + Fixtures.concatenate(frames) + junkTail
            val collected = mutableListOf<ByteArray>()
            val assembler = Mp3FrameAssembler(object : Mp3FrameAssembler.Listener {
                override fun onFrame(header: Mp3FrameHeader, frame: ByteArray) {
                    collected += frame
                }
            })
            assembler.feed(stream)
            assembler.finish()
            T.eq(collected.size, 3, "frame count")
            T.check(assembler.discardedBytes >= 48, "Junk erkannt (${assembler.discardedBytes} B)")
        }

        T.test("mp3: ID3v2-Block am Anfang wird übersprungen") {
            val body = ByteArray(200) { 0x00 }
            val id3 = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 1, 0x48) +
                body // Größe 200 (synchsafe: 0x00 0x00 0x01 0x48)
            val frames = List(2) { Fixtures.mp3Frame() }
            val collected = mutableListOf<ByteArray>()
            val assembler = Mp3FrameAssembler(object : Mp3FrameAssembler.Listener {
                override fun onFrame(header: Mp3FrameHeader, frame: ByteArray) {
                    collected += frame
                }
            })
            assembler.feed(id3 + Fixtures.concatenate(frames))
            assembler.finish()
            T.eq(collected.size, 2, "frames nach ID3")
            T.check(assembler.discardedBytes >= id3.size.toLong(), "ID3-Block als Junk gezählt")
        }

        T.test("mp3: unvollständiger Frame am Stream-Ende wird verworfen") {
            val frame = Fixtures.mp3Frame()
            val half = frame.copyOfRange(0, frame.size / 2)
            val collected = mutableListOf<ByteArray>()
            val assembler = Mp3FrameAssembler(object : Mp3FrameAssembler.Listener {
                override fun onFrame(header: Mp3FrameHeader, frame: ByteArray) {
                    collected += frame
                }
            })
            assembler.feed(frame)
            assembler.feed(half)
            assembler.finish()
            T.eq(collected.size, 1, "nur der vollständige Frame")
            T.check(assembler.discardedBytes >= half.size, "Rest verworfen")
        }
    }
}
