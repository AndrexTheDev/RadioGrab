package app.radiograb.capture

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream

/**
 * Macht aus einer beliebigen Sender-URL einen aufnahmefähigen ICY-Strom.
 *
 * Drei Aufgaben, die im Radioalltag alle vorkommen:
 *  1. **Wiedergabeliste auflösen** — `.pls`/`.m3u`/`.xspf`/`.asx` oder eine Textdatei mit einer URL
 *     (siehe [PlaylistResolver]), inklusive relativer Einträge und mehrerer Ebenen.
 *  2. **Stream-Anfang erkennen, ohne Bytes zu verlieren** — die zum Prüfen gelesenen Bytes werden
 *     dem Strom wieder vorangestellt ([SequenceInputStream]); der Recorder sieht jedes Byte genau
 *     einmal. Ein „Sniff“ darf niemals die ersten 26 ms eines Titels verschlucken.
 *  3. **Klare Fehler** — HLS-Manifeste werden mit [UnsupportedStreamException] abgelehnt, statt
 *     eine 0-Byte-Aufnahme zu erzeugen.
 */
class StreamOpener(
    private val client: IcyHttpClient = IcyHttpClient(),
    private val maxPlaylistHops: Int = 3,
    private val sniffLimitBytes: Int = 4096,
) {

    /**
     * Aufgelöster Strom. [stream] liefert **alle** Bytes ab dem ersten Audio-Byte; [url] ist die
     * endgültige Stream-URL, [playlistUrl] die Liste, über die sie gefunden wurde (oder `null`).
     */
    class OpenedStream(
        val head: IcyResponseHead,
        val stream: InputStream,
        val url: String,
        val playlistUrl: String?,
        private val connection: IcyHttpClient.IcyConnection,
    ) : Closeable {

        val metaInt: Int get() = head.metaInt
        val stationName: String? get() = head.stationName

        override fun close() = connection.close()
    }

    @Throws(IOException::class)
    fun open(url: String, headers: Map<String, String> = emptyMap()): OpenedStream {
        var current = UrlTools.normalize(url)
        var playlistUrl: String? = null
        var hops = 0

        while (true) {
            val connection = client.open(current, headers)
            val head = connection.head

            // Fall 1: ICY-Metadaten angekündigt → das ist garantiert der Stream selbst.
            if (head.metaInt > 0) {
                return OpenedStream(head, connection.stream, connection.url, playlistUrl, connection)
            }

            // Fall 2: ohne Metadaten-Ankündigung kurz hinsehen, was da eigentlich kommt.
            val prefix = sniff(connection.stream)
            when (val result = PlaylistResolver.parse(String(prefix, Charsets.ISO_8859_1), connection.url)) {
                is PlaylistResolver.Result.Hls -> {
                    connection.close()
                    throw UnsupportedStreamException(
                        "HLS/DASH-Playlist ($current) wird noch nicht unterstützt — " +
                            "MP3-Streams funktionieren, Segmente folgen in M2",
                    )
                }

                is PlaylistResolver.Result.Stream -> {
                    connection.close()
                    if (++hops > maxPlaylistHops) {
                        throw UnsupportedStreamException("mehr als $maxPlaylistHops Wiedergabelisten-Ebenen ab $url")
                    }
                    if (playlistUrl == null) playlistUrl = connection.url
                    current = result.url
                }

                PlaylistResolver.Result.NotAPlaylist -> {
                    val stream: InputStream =
                        if (prefix.isEmpty()) connection.stream
                        else SequenceInputStream(ByteArrayInputStream(prefix), connection.stream)
                    return OpenedStream(head, stream, connection.url, playlistUrl, connection)
                }
            }
        }
    }

    /**
     * Liest so wenig wie möglich: erkennt der Anfang einen MP3-/AAC-/Ogg-/FLAC-Strom, ist nach
     * wenigen Bytes klar, dass keine Liste kommt.
     */
    private fun sniff(stream: InputStream): ByteArray {
        val out = ByteArrayOutputStream(1024)
        val buffer = ByteArray(512)
        while (out.size() < sniffLimitBytes) {
            val want = minOf(buffer.size, sniffLimitBytes - out.size())
            val n = try {
                stream.read(buffer, 0, want)
            } catch (e: IOException) {
                if (out.size() == 0) throw e else -1
            }
            if (n <= 0) break
            out.write(buffer, 0, n)
            if (out.size() >= 4 && isStreamStart(out.toByteArray())) break
        }
        return out.toByteArray()
    }

    private fun isStreamStart(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val first = bytes[0].toInt() and 0xFF
        if (first == 0xFF) return true // MPEG-Audio- oder ADTS-Sync
        if (bytes.size >= 3 &&
            bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()
        ) {
            return true
        }
        if (bytes.size >= 4) {
            val magic = String(bytes, 0, 4, Charsets.ISO_8859_1)
            if (magic == "OggS" || magic == "fLaC") return true
        }
        return false
    }
}
