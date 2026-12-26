package app.radiograb.capture

import java.io.ByteArrayInputStream
import java.io.IOException

/** Tests für Antwortkopf, ICY-Demuxer und Metadaten-Dekodierung. */
object IcyTests {

    fun register() {
        T.test("icy: SHOUTcast-Statuszeile 'ICY 200 OK' wird akzeptiert") {
            val raw = "ICY 200 OK\r\nicy-name: Radio Example\r\nicy-metaint: 8192\r\n" +
                "icy-br: 128\r\nicy-genre: Jazz\r\nContent-Type: audio/mpeg\r\n\r\n"
            val head = IcyResponseHead.read(ByteArrayInputStream(raw.toByteArray(Charsets.ISO_8859_1)))
            T.eq(head.statusCode, 200, "status")
            T.check(head.isShoutcastV1, "als SHOUTcast v1 erkannt")
            T.eq(head.metaInt, 8192, "metaInt")
            T.eq(head.stationName, "Radio Example", "Sender")
            T.eq(head.bitrateKbps, 128, "Bitrate")
            T.eq(head.genre, "Jazz", "Genre")
            T.check(!head.isAac, "kein AAC")
        }

        T.test("icy: HTTP-Statuszeile und AAC-Content-Type") {
            val raw = "HTTP/1.1 200 OK\r\nContent-Type: audio/aacp\r\nicy-metaint: 16384\r\n\r\n"
            val head = IcyResponseHead.read(ByteArrayInputStream(raw.toByteArray(Charsets.ISO_8859_1)))
            T.check(!head.isShoutcastV1, "kein SHOUTcast v1")
            T.eq(head.metaInt, 16384, "metaInt")
            T.check(head.isAac, "AAC erkannt")
        }

        T.test("icy: Stream ohne icy-metaint liefert metaInt = 0") {
            val raw = "HTTP/1.0 200 OK\r\nContent-Type: audio/mpeg\r\n\r\n"
            val head = IcyResponseHead.read(ByteArrayInputStream(raw.toByteArray(Charsets.ISO_8859_1)))
            T.eq(head.metaInt, 0, "metaInt")
        }

        T.test("icy: 404 wird als IOException gemeldet") {
            T.throws(IOException::class.java, "404") {
                IcyResponseHead.read(
                    ByteArrayInputStream("HTTP/1.1 404 Not Found\r\n\r\n".toByteArray(Charsets.ISO_8859_1)),
                )
            }
        }

        T.test("icy: Demuxer trennt Audio und Metadaten exakt") {
            val frames = List(20) { Fixtures.mp3Frame() }
            val audio = Fixtures.concatenate(frames)
            val stream = Fixtures.interleaveMetadata(audio, 1024, listOf(0 to "A - One", 3000 to "B - Two"))

            val receivedAudio = java.io.ByteArrayOutputStream()
            val titles = mutableListOf<String>()
            val demuxer = IcyDemuxer(ByteArrayInputStream(stream), 1024)
            demuxer.pump(
                onAudio = { bytes, offset, length -> receivedAudio.write(bytes, offset, length) },
                onMetadata = { meta -> IcyDemuxer.streamTitle(meta)?.let { titles += it } },
            )

            T.bytesEq(receivedAudio.toByteArray(), audio, "Audiodaten unverändert")
            T.eq(demuxer.audioBytes, audio.size.toLong(), "Byte-Zähler")
            T.eq(titles, listOf("A - One", "B - Two"), "Titelreihenfolge")
        }

        T.test("icy: Demuxer funktioniert auch bei metaInt = 0 (reiner Durchlauf)") {
            val audio = Fixtures.concatenate(List(3) { Fixtures.mp3Frame() })
            val out = java.io.ByteArrayOutputStream()
            val demuxer = IcyDemuxer(ByteArrayInputStream(audio), 0)
            demuxer.pump({ b, o, l -> out.write(b, o, l) }, { error("keine Metadaten erwartet") })
            T.bytesEq(out.toByteArray(), audio, "Durchlauf")
            T.eq(demuxer.metadataBlocks, 0L, "keine Metadatenblöcke")
        }

        T.test("icy: Null-Längen-Metadatenblöcke werden nicht als Titel gemeldet") {
            val audio = Fixtures.concatenate(List(10) { Fixtures.mp3Frame() })
            // keine Titel -> alle Blöcke sind Länge 0
            val stream = Fixtures.interleaveMetadata(audio, 512, emptyList())
            var callbacks = 0
            val demuxer = IcyDemuxer(ByteArrayInputStream(stream), 512)
            demuxer.pump({ _, _, _ -> }, { callbacks++ })
            T.eq(callbacks, 0, "keine Callbacks")
            T.check(demuxer.metadataBlocks > 0, "Blöcke gezählt (${demuxer.metadataBlocks})")
        }

        T.test("icy: Metadaten-Dekodierung UTF-8, ISO-8859-1 und NUL-Padding") {
            val utf8 = "StreamTitle='Björk - Jóga';".toByteArray(Charsets.UTF_8) + ByteArray(10)
            T.eq(
                IcyDemuxer.streamTitle(IcyDemuxer.decodeMetadata(utf8)),
                "Björk - Jóga",
                "UTF-8",
            )
            val latin1 = "StreamTitle='Motörhead - Ace of Spades';".toByteArray(Charsets.ISO_8859_1) + ByteArray(8)
            T.eq(
                IcyDemuxer.streamTitle(IcyDemuxer.decodeMetadata(latin1)),
                "Motörhead - Ace of Spades",
                "ISO-8859-1",
            )
            T.eq(IcyDemuxer.decodeMetadata(ByteArray(32)), "", "leerer Block")
        }

        T.test("icy: StreamTitle-Varianten mit und ohne Anführungszeichen") {
            T.eq(IcyDemuxer.streamTitle("StreamTitle='A - B';StreamUrl='http://x';"), "A - B", "Standard")
            T.eq(IcyDemuxer.streamTitle("StreamTitle=A - B;"), "A - B", "ohne Quotes")
            T.eq(IcyDemuxer.streamTitle("StreamUrl='http://x';"), null, "kein Titel")
        }
    }
}
