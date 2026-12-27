package app.radiograb.capture

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.abs

/**
 * Winziger Test-Runner ohne externe Abhängigkeiten.
 *
 * Warum kein JUnit? In der Sandbox ist Maven Central nicht erreichbar. Die Testfälle sind so
 * geschrieben, dass sie 1:1 nach JUnit/Kotest portierbar sind (`@Test fun …` + `assertEquals`).
 * Der Runner erlaubt trotzdem echte, ausführbare Verifikation statt „sieht plausibel aus“.
 */
object T {

    private var failures = 0
    private var checks = 0
    private val failureMessages = mutableListOf<String>()
    private val durations = mutableListOf<Pair<String, Long>>()

    fun test(name: String, body: () -> Unit) {
        val started = System.nanoTime()
        try {
            body()
        } catch (t: Throwable) {
            failures++
            val message = "FAIL $name\n       ${t::class.simpleName}: ${t.message}"
            failureMessages += message
            println(message)
            return
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        durations += name to ms
        println("ok   $name (${ms}ms)")
    }

    fun check(condition: Boolean, message: String) {
        checks++
        if (!condition) throw AssertionError(message)
    }

    fun eq(actual: Any?, expected: Any?, message: String) {
        checks++
        if (actual != expected) {
            throw AssertionError("$message\n       expected: $expected\n       actual:   $actual")
        }
    }

    fun near(actual: Double, expected: Double, tolerance: Double, message: String) {
        checks++
        if (abs(actual - expected) > tolerance) {
            throw AssertionError("$message\n       expected: $expected ± $tolerance\n       actual:   $actual")
        }
    }

    fun nearLong(actual: Long, expected: Long, tolerance: Long, message: String) {
        checks++
        if (abs(actual - expected) > tolerance) {
            throw AssertionError("$message\n       expected: $expected ± $tolerance\n       actual:   $actual")
        }
    }

    fun bytesEq(actual: ByteArray, expected: ByteArray, message: String) {
        checks++
        if (!actual.contentEquals(expected)) {
            var firstDiff = -1
            for (i in 0 until minOf(actual.size, expected.size)) {
                if (actual[i] != expected[i]) { firstDiff = i; break }
            }
            throw AssertionError(
                "$message\n       length expected=${expected.size} actual=${actual.size}" +
                    if (firstDiff >= 0) "\n       first difference at byte $firstDiff" else "",
            )
        }
    }

    fun throws(expected: Class<out Throwable>, message: String, body: () -> Unit) {
        checks++
        try {
            body()
        } catch (t: Throwable) {
            if (expected.isInstance(t)) return
            throw AssertionError("$message\n       expected ${expected.simpleName}, got ${t::class.simpleName}")
        }
        throw AssertionError("$message\n       expected ${expected.simpleName}, nothing was thrown")
    }

    fun summary(): Boolean {
        println()
        println("-".repeat(72))
        val total = durations.sumOf { it.second }
        println("${durations.size} tests, $checks assertions, ${total}ms")
        return if (failures == 0) {
            println("RESULT: PASS")
            true
        } else {
            println("RESULT: FAIL ($failures)")
            failureMessages.forEach { println(it) }
            false
        }
    }
}

/** Fixture-Bausteine: erzeugen deterministische MP3-/ICY-Ströme ohne Binärdateien im Repo. */
object Fixtures {

    const val FRAME_MS = 26.122448 // 1152 Samples @ 44.1 kHz

    data class TrackSpec(
        val title: String?,
        val frames: Int,
        val trailingSilentFrames: Int = 0,
    )

    class BuiltStream(
        val bytes: ByteArray,
        val audioBytes: ByteArray,
        val frameCount: Int,
        val trackStartFrame: List<Int>,
        val trackStartByte: List<Int>,
    )

    fun mp3Frame(loud: Boolean = true, bitrateKbps: Int = 128): ByteArray =
        Mp3FrameHeader.encodeFrame(
            payloadFiller = if (loud) 0x55 else 0x00,
            bitrateKbps = bitrateKbps,
        )

    /**
     * Baut einen ICY-Strom: MP3-Frames + Metadatenblöcke im `metaint`-Raster.
     * Der Titel von Track *n* wird am ersten Metadaten-Slot **nach** dem Track-Beginn gemeldet —
     * genau wie ein echter Server (darin liegt die Schnitt-Ungenauigkeit, die wir verfeinern).
     */
    fun icyMp3Stream(
        tracks: List<TrackSpec>,
        metaInt: Int = 2000,
        bitrateKbps: Int = 128,
    ): BuiltStream {
        val audio = ByteArrayOutputStream()
        val frameCounts = mutableListOf<Int>()
        val trackStartFrame = mutableListOf<Int>()
        val trackStartByte = mutableListOf<Int>()
        var framesSoFar = 0

        for (spec in tracks) {
            trackStartFrame += framesSoFar
            trackStartByte += audio.size()
            repeat(spec.frames) {
                audio.write(mp3Frame(loud = true, bitrateKbps = bitrateKbps))
                framesSoFar++
            }
            repeat(spec.trailingSilentFrames) {
                audio.write(mp3Frame(loud = false, bitrateKbps = bitrateKbps))
                framesSoFar++
            }
            frameCounts += spec.frames + spec.trailingSilentFrames
        }

        val audioBytes = audio.toByteArray()
        // Jeder Track meldet seinen Titel im ersten Metadaten-Slot nach seinem Beginn —
        // auch der erste: den übernimmt die Engine (er darf keinen Schnitt auslösen).
        val titleAtOffset = tracks.mapIndexedNotNull { index, spec ->
            if (spec.title == null) null else trackStartByte[index] to spec.title
        }.sortedBy { it.first }

        val stream = interleaveMetadata(audioBytes, metaInt, titleAtOffset)
        return BuiltStream(stream, audioBytes, framesSoFar, trackStartFrame, trackStartByte)
    }

    fun interleaveMetadata(
        audio: ByteArray,
        metaInt: Int,
        titleAtOffset: List<Pair<Int, String>>,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val pending = titleAtOffset.toMutableList()
        var offset = 0
        while (offset < audio.size) {
            val end = minOf(offset + metaInt, audio.size)
            out.write(audio, offset, end - offset)
            offset = end

            // Nach dem letzten Audio-Chunk folgt kein Metadatenblock mehr.
            if (offset >= audio.size) break

            var block: String? = null
            while (pending.isNotEmpty() && pending.first().first <= offset) {
                block = pending.removeAt(0).second
            }
            if (block == null) {
                out.write(0)
            } else {
                val payload = "StreamTitle='$block';".toByteArray(Charsets.ISO_8859_1)
                val padded = ((payload.size + 15) / 16) * 16
                out.write(padded / 16)
                out.write(payload)
                out.write(ByteArray(padded - payload.size))
            }
        }
        return out.toByteArray()
    }

    /** Öffnet einen ICY-Strom inkl. Antwortkopf und liefert den positionierten Stream. */
    fun openIcy(
        body: ByteArray,
        metaInt: Int = 2000,
        stationName: String = "Radio Example",
        shoutcast: Boolean = true,
    ): Pair<IcyResponseHead, InputStream> {
        val statusLine = if (shoutcast) "ICY 200 OK" else "HTTP/1.0 200 OK"
        val head = buildString {
            append(statusLine).append("\r\n")
            append("icy-name: ").append(stationName).append("\r\n")
            append("icy-genre: Jazz\r\n")
            append("icy-br: 128\r\n")
            append("Content-Type: audio/mpeg\r\n")
            if (metaInt > 0) append("icy-metaint: ").append(metaInt).append("\r\n")
            append("\r\n")
        }.toByteArray(Charsets.ISO_8859_1)

        val stream = ByteArrayInputStream(head + body)
        val responseHead = IcyResponseHead.read(stream)
        return responseHead to stream
    }

    fun station(name: String = "Radio Example") =
        StationRef(uuid = "station-uuid", name = name, streamUrl = "http://stream.example/$name")

    fun concatenate(frames: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        frames.forEach { out.write(it) }
        return out.toByteArray()
    }
}

/**
 * PCM-Decoder-Attrappe: liest die „Lautstärke“ aus dem Payload-Byte des Frames.
 * So kann ein Fixture Stille erzeugen, ohne einen echten Decoder zu brauchen.
 */
class PayloadPcmDecoder(
    override val sampleRate: Int = 44_100,
    private val samplesPerFrame: Int = 1152,
) : PcmDecoder {

    override fun decode(frames: List<ByteArray>): ShortArray {
        val out = ShortArray(frames.size * samplesPerFrame)
        frames.forEachIndexed { index, frame ->
            val loud = frame.size > 4 && frame[4] != 0.toByte()
            if (!loud) return@forEachIndexed
            val base = index * samplesPerFrame
            for (i in 0 until samplesPerFrame) {
                out[base + i] = if (i % 2 == 0) 12_000 else -12_000
            }
        }
        return out
    }
}

/** InputStream, der absichtlich klein liefert (1 Byte), um Chunk-Grenzen zu testen. */
class TrickleInputStream(private val delegate: InputStream, private val chunk: Int = 1) : InputStream() {
    override fun read(): Int = delegate.read()
    override fun read(b: ByteArray, off: Int, len: Int): Int =
        delegate.read(b, off, minOf(len, chunk))

    override fun close() = delegate.close()
}

/** InputStream, der nach [failAfter] Bytes eine IOException wirft (Netzabbruch). */
class FailingInputStream(
    private val delegate: InputStream,
    private val failAfter: Int,
) : InputStream() {
    private var served = 0

    override fun read(): Int {
        if (served >= failAfter) throw java.io.IOException("connection reset by peer")
        val value = delegate.read()
        if (value >= 0) served++
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (served >= failAfter) throw java.io.IOException("connection reset by peer")
        val n = delegate.read(b, off, minOf(len, failAfter - served))
        if (n > 0) served += n
        return n
    }
}

/**
 * Minimaler HTTP-Server auf Loopback für Client-Tests.
 *
 * Warum ein eigener Server statt echter Sender: Tests müssen deterministisch sein (kein Netz,
 * keine Laune eines Servers) — und genau die Fälle prüfen, die im Radioalltag wehtun:
 * `ICY 200 OK` ohne HTTP, Weiterleitungsketten, Wiedergabelisten, 4xx.
 *
 * Jede akzeptierte Verbindung bekommt der Reihe nach eine [CannedResponse]; ist die Liste
 * erschöpft, wird die letzte wiederholt.
 */
class FakeHttpServer(private val responses: List<CannedResponse>) : java.io.Closeable {

    data class CannedResponse(
        val statusLine: String,
        val headers: List<Pair<String, String>> = emptyList(),
        val body: ByteArray = ByteArray(0),
        /** Verbindung nach dem Body noch so lange offen halten (für Stopp-Tests). */
        val holdOpenMs: Long = 0,
    )

    private val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
    private val recorded = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val counter = java.util.concurrent.atomic.AtomicInteger()

    val port: Int get() = server.localPort
    val baseUrl: String get() = "http://127.0.0.1:$port"

    private val thread = Thread({ acceptLoop() }, "fake-http-server").apply {
        isDaemon = true
        start()
    }

    /** Köpfe aller eingegangenen Anfragen, in Reihenfolge. */
    fun requests(): List<String> = synchronized(recorded) { recorded.toList() }

    fun requestPaths(): List<String> = requests().map { head ->
        head.lineSequence().firstOrNull()?.split(' ')?.getOrNull(1) ?: ""
    }

    private fun acceptLoop() {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (e: java.io.IOException) {
                return
            }
            socket.use {
                try {
                    it.soTimeout = 3_000
                    val input = it.getInputStream()
                    val head = readHead(input)
                    recorded += head
                    val index = counter.getAndIncrement()
                    val response = responses.getOrNull(index) ?: responses.lastOrNull() ?: CannedResponse("HTTP/1.1 503 Busy")
                    val out = it.getOutputStream()
                    val bytes = buildString {
                        append(response.statusLine).append("\r\n")
                        // `{base}` wird zur Laufzeit durch die Server-URL ersetzt (absolute Redirects).
                        val base = "http://127.0.0.1:$port"
                        response.headers.forEach { (name, value) ->
                            append(name).append(": ").append(value.replace("{base}", base)).append("\r\n")
                        }
                        append("\r\n")
                    }.toByteArray(Charsets.ISO_8859_1)
                    out.write(bytes)
                    if (response.body.isNotEmpty()) {
                        // `{base}` gilt auch im Body — aber nur in Text-Antworten, sonst würde
                        // binäres Audio beim Umkodieren beschädigt.
                        val textual = response.headers.any { (name, value) ->
                            name.equals("content-type", ignoreCase = true) &&
                                listOf("json", "text", "xml").any { value.contains(it, ignoreCase = true) }
                        }
                        if (textual) {
                            out.write(
                                String(response.body, Charsets.UTF_8)
                                    .replace("{base}", "http://127.0.0.1:$port")
                                    .toByteArray(Charsets.UTF_8),
                            )
                        } else {
                            out.write(response.body)
                        }
                    }
                    out.flush()
                    if (response.holdOpenMs > 0) {
                        try {
                            Thread.sleep(response.holdOpenMs)
                        } catch (_: InterruptedException) {
                            // Test endet
                        }
                    }
                } catch (_: java.io.IOException) {
                    // Verbindung abgebrochen — für den Test unerheblich
                }
            }
        }
    }

    private fun readHead(input: java.io.InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) break
            out.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break       // \r\n\r\n
            if (out.size() > 16 * 1024) break
        }
        return out.toString("ISO-8859-1")
    }

    override fun close() {
        server.close()
    }
}
