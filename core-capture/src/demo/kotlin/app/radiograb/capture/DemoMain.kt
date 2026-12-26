package app.radiograb.capture

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Offline-Demo des Capture-Kerns — ohne Netz, ohne Android, ohne echten MP3-Decoder.
 *
 * Erzeugt einen synthetischen ICY-Sender (MPEG-1-Frames mit gültigen Headern, Titelwechsel im
 * `icy-metaint`-Raster), nimmt ihn über [CaptureEngine] in ein Verzeichnis auf und liest die
 * entstandenen Dateien mit [Id3v23Reader] zurück. Damit lässt sich die komplette Kette
 * Demuxer → Frame-Splitter → Stille-Verfeinerung → Tag → Dateiname auf jedem Rechner zeigen:
 *
 * ```
 * ./tools/run-demo.sh            # Ziel: build/demo
 * ```
 *
 * Die Audiodaten sind absichtlich Nullen/`0x55` — es geht um Rahmen, Schnitte und Tags, nicht
 * um Klang. Ein echter Sender liefert an dieser Stelle echte MP3-Frames; der Code ist identisch.
 */
fun main(args: Array<String>) {
    val target = File(args.getOrElse(0) { "build/demo" })
    target.deleteRecursively()
    target.mkdirs()

    val zone = ZoneId.systemDefault()
    val sessionStart = ZonedDateTime.of(2026, 12, 26, 13, 45, 0, 0, zone).toInstant().toEpochMilli()
    val station = StationRef(
        uuid = "demo-station",
        name = "Radio Example",
        streamUrl = "http://stream.example/jazz",
    )

    // ---------------------------------------------------------------- Sender bauen
    // Drei Titel hintereinander; jeder meldet seinen Namen im ersten Metadaten-Slot nach Beginn,
    // der erste Titel hat 20 stille Frames am Ende (damit die Stille-Suche etwas zu finden hat).
    val songs = listOf(
        DemoTitle("Miles Davis - So What", frames = 320, silentFrames = 20),
        DemoTitle("Bill Evans - Waltz for Debby", frames = 320, silentFrames = 20),
        DemoTitle("John Coltrane - Giant Steps", frames = 240, silentFrames = 0),
    )
    val metaInt = 4096
    val demo = buildStream(songs, metaInt)
    println("demo station: ${demo.frameCount} frames, ${demo.audioBytes} B audio, metaint=$metaInt")

    // ---------------------------------------------------------------- Aufnehmen
    // Der Antwortkopf wird wie beim echten Sender zuerst gelesen; danach beginnt der ICY-Body.
    val stream = IcyResponseHead.read(ByteArrayInputStream(demo.head + demo.body))
    val input = ByteArrayInputStream(demo.body)

    val engine = CaptureEngine(
        audio = input,
        head = stream,
        station = station,
        writerFactory = FileTrackWriterFactory(target, TrackNaming(zone = zone)),
        policy = SplitPolicy(mode = SplitMode.METADATA_AND_SILENCE, minTrackMs = 10_000, zone = zone),
        sessionStartEpochMs = sessionStart,
        // Ein echter Decoder (MediaCodec/FFmpeg) fehlt hier; für die Demo gilt alles als „laut“,
        // der Refiner bleibt dadurch neutral und schneidet am nächsten Frame.
        pcmDecoder = object : PcmDecoder {
            override val sampleRate: Int = 44_100
            override fun decode(frames: List<ByteArray>): ShortArray {
                val out = ShortArray(frames.size * 1152)
                for (i in out.indices) out[i] = if (i % 2 == 0) 8_000 else -8_000
                return out
            }
        },
        events = { event ->
            when (event) {
                is CaptureEvent.SessionStarted -> println("session started (metaint=${event.metaInt})")
                is CaptureEvent.TitleChanged -> println("title announced: ${event.raw}")
                is CaptureEvent.TrackFinished -> println(
                    "  -> ${event.result.fileName} | ${event.result.durationMs} ms | " +
                        "${event.result.frameCount} frames | ${TrackFlags.describe(event.result.flags)}",
                )
                is CaptureEvent.TrackStarted -> Unit
                is CaptureEvent.ShowDetected -> println(
                    "show detected: ${event.kind.name.lowercase()} " +
                        "(confidence ${"%.2f".format(event.confidence)}) — ${event.signals.joinToString()}",
                )
                is CaptureEvent.TracklistEntryAdded -> println(
                    "  tracklist +${event.entry.offsetMs} ms: ${event.entry.rawTitle}",
                )
            }
        },
    )

    val summary = engine.run()
    println()
    println("summary: ${summary.trackCount} tracks, ${summary.frameCount} frames, ${summary.durationMs} ms, error=${summary.error}")

    // ---------------------------------------------------------------- Ergebnis prüfen
    println()
    println("result tree (${target.absolutePath}):")
    target.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { file ->
        println("  ${file.relativeTo(target)}  ${file.length()} B")
        val tag = Id3v23Reader.read(file.readBytes()) ?: return@forEach
        println(
            "    ID3v2.3: title=${tag.frames["TIT2"]} | artist=${tag.frames["TPE1"]}" +
                " | album=${tag.frames["TALB"]} | track=${tag.frames["TRCK"]}",
        )
        println("    ${tag.frames["COMM"]}")
        tag.userText.forEach { (key, value) -> println("    $key=$value") }
    }
}

private data class DemoTitle(val title: String, val frames: Int, val silentFrames: Int)

private class DemoStream(
    val head: ByteArray,
    val body: ByteArray,
    val audioBytes: Int,
    val frameCount: Int,
)

/** Baut ICY-Bytes: `icy-metaint` Byte Audio, 1 Byte Länge, `L*16` Byte Metadaten, … */
private fun buildStream(
    titles: List<DemoTitle>,
    metaInt: Int,
): DemoStream {
    val audio = ByteArrayOutputStream()
    val titleAtOffset = mutableListOf<Pair<Int, String>>()
    var frames = 0
    for (song in titles) {
        titleAtOffset += audio.size() to song.title
        repeat(song.frames) {
            audio.write(Mp3FrameHeader.encodeFrame(payloadFiller = 0x55))
            frames++
        }
        repeat(song.silentFrames) {
            audio.write(Mp3FrameHeader.encodeFrame(payloadFiller = 0x00))
            frames++
        }
    }
    val pcm = audio.toByteArray()

    val body = ByteArrayOutputStream()
    val pending = titleAtOffset.sortedBy { it.first }.toMutableList()
    var offset = 0
    while (offset < pcm.size) {
        val end = minOf(offset + metaInt, pcm.size)
        body.write(pcm, offset, end - offset)
        offset = end
        if (offset >= pcm.size) break
        var payload = ""
        while (pending.isNotEmpty() && pending.first().first <= offset) {
            payload = "StreamTitle='${pending.removeAt(0).second}';"
        }
        if (payload.isEmpty()) {
            body.write(0)
        } else {
            val raw = payload.toByteArray(Charsets.ISO_8859_1)
            val padded = ((raw.size + 15) / 16) * 16
            body.write(padded / 16)
            body.write(raw)
            body.write(ByteArray(padded - raw.size))
        }
    }

    val head = buildString {
        append("ICY 200 OK\r\n")
        append("icy-name: Radio Example\r\n")
        append("icy-genre: Jazz\r\n")
        append("icy-br: 128\r\n")
        append("content-type: audio/mpeg\r\n")
        append("icy-metaint: ").append(metaInt).append("\r\n")
        append("\r\n")
    }.toByteArray(Charsets.ISO_8859_1)

    return DemoStream(head, body.toByteArray(), pcm.size, frames)
}
