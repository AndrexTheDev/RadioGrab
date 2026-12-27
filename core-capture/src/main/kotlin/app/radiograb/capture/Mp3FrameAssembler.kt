package app.radiograb.capture

/**
 * Setzt aus einem beliebigen Bytestrom wieder vollständige MP3-Frames zusammen.
 *
 * Warum das nötig ist: ICY-Ströme sind nicht sauber gerahmt. Es können
 *   * ein `ID3`-Block am Anfang oder mitten im Strom stehen (manche AAC-/MP3-Sender),
 *   * Nullen oder Werbe-Bytes eingestreut sein,
 *   * Chunks beliebig zerschnitten ankommen (Socket-Reads!), inklusive mitten im Header.
 *
 * Der Assembler ist deshalb ein *zustandsbehafteter* Resync-Parser: er sucht das Sync-Wort,
 * prüft, dass der nächste Frame an der berechneten Position wieder beginnt, und emittiert
 * ausschließlich komplette Frames. Das ist die Voraussetzung dafür, dass jede Zieldatei
 * mit einem gültigen Frame beginnt und mit einem vollständigen endet.
 */
class Mp3FrameAssembler(
    private val listener: Listener,
) {

    interface Listener {
        fun onFrame(header: Mp3FrameHeader, frame: ByteArray)
    }

    private var buffer = ByteArray(INITIAL_CAPACITY)
    private var size = 0

    /** Zuletzt emittierter Header — erlaubt es, einen Frame auch ohne Folge-Sync zu akzeptieren. */
    private var lastHeader: Mp3FrameHeader? = null

    /** Anzahl verworfener Bytes (Junk) — nützlich für Diagnose/Logging. */
    var discardedBytes: Long = 0L
        private set

    /** Anzahl emittierter Frames. */
    var frameCount: Long = 0L
        private set

    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) { "invalid range" }
        if (length == 0) return
        ensureCapacity(size + length)
        System.arraycopy(bytes, offset, buffer, size, length)
        size += length
        drain(final = false)
    }

    /** Verarbeitet den Rest (Stream-Ende): letzter Frame wird ohne Nachfolge-Prüfung akzeptiert. */
    fun finish() {
        drain(final = true)
        if (size > 0) {
            discardedBytes += size
            size = 0
        }
    }

    fun reset() {
        size = 0
    }

    private fun drain(final: Boolean) {
        while (size >= Mp3FrameHeader.HEADER_BYTES) {
            // 1) ID3v2-Block? ("ID3" + Version + Flags + Synchsafe-Größe)
            if (isId3At(0)) {
                val total = id3BlockLength()
                if (total == null) return // Header noch unvollständig
                if (size < total) {
                    if (!final) return else {
                        discardedBytes += size; size = 0; return
                    }
                }
                consume(total, asJunk = true)
                continue
            }

            // 2) Frame-Header?
            val header = Mp3FrameHeader.parse(buffer, 0)
            if (header == null) {
                resync(1)
                continue
            }
            if (size < header.frameLength) {
                if (!final) return
                resync(1)
                continue
            }

            // 3) Plausibilität: nach dem Frame muss (falls Daten vorhanden) wieder ein Sync folgen.
            val nextOffset = header.frameLength
            if (size >= nextOffset + 2) {
                if (!Mp3FrameHeader.hasSyncWord(buffer, nextOffset) && !isContinuation(header)) {
                    resync(1)
                    continue
                }
            } else if (!final) {
                return // auf Folge-Bytes warten, um Fehlsync auszuschließen
            }

            val frame = buffer.copyOfRange(0, header.frameLength)
            consume(header.frameLength, asJunk = false)
            frameCount++
            lastHeader = header
            listener.onFrame(header, frame)
        }
    }

    /**
     * Ist [header] eine glaubwürdige Fortsetzung des bisherigen Stroms?
     *
     * Folgt dem Frame kein Sync (Junk, ID3-Rest, Stream-Ende), wird er trotzdem behalten, wenn er
     * exakt dieselben Formatparameter hat wie der vorige Frame. Das rettet den letzten Frame vor
     * einem Junk-Anhang, ohne bei zufälligen `0xFF`-Bytes im Junk Frames zu erfinden.
     */
    private fun isContinuation(header: Mp3FrameHeader): Boolean {
        val previous = lastHeader ?: return false
        return previous.version == header.version &&
            previous.sampleRateHz == header.sampleRateHz &&
            previous.bitrateKbps == header.bitrateKbps &&
            previous.channels == header.channels
    }

    private fun isId3At(offset: Int): Boolean =
        size >= offset + 3 &&
            buffer[offset] == 'I'.code.toByte() &&
            buffer[offset + 1] == 'D'.code.toByte() &&
            buffer[offset + 2] == '3'.code.toByte()

    /** Gesamtlänge des ID3v2-Blocks inklusive 10-Byte-Header, oder null wenn unvollständig. */
    private fun id3BlockLength(): Int? {
        if (size < 10) return null
        val b6 = buffer[6].toInt() and 0x7F
        val b7 = buffer[7].toInt() and 0x7F
        val b8 = buffer[8].toInt() and 0x7F
        val b9 = buffer[9].toInt() and 0x7F
        val bodySize = (b6 shl 21) or (b7 shl 14) or (b8 shl 7) or b9
        return 10 + bodySize
    }

    private fun resync(bytes: Int) {
        discardedBytes += bytes
        if (bytes >= size) {
            size = 0
        } else {
            System.arraycopy(buffer, bytes, buffer, 0, size - bytes)
            size -= bytes
        }
    }

    private fun consume(bytes: Int, asJunk: Boolean) {
        if (asJunk) discardedBytes += bytes
        if (bytes >= size) {
            size = 0
        } else {
            System.arraycopy(buffer, bytes, buffer, 0, size - bytes)
            size -= bytes
        }
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buffer.size) return
        var newSize = buffer.size
        while (newSize < required) newSize *= 2
        buffer = buffer.copyOf(newSize)
    }

    private companion object {
        const val INITIAL_CAPACITY = 8 * 1024
    }
}
