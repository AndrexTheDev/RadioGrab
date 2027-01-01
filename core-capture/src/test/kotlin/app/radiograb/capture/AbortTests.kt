package app.radiograb.capture

import java.io.File
import java.nio.file.Files
import java.time.ZoneId

/**
 * Tests für zwei **destruktive** Pfade, die bisher nur indirekt berührt wurden:
 *
 *  * `TrackWriter.abort()` — die Aufnahme wird verworfen (kein einziger Frame, Nutzer stoppt sofort).
 *    Danach darf keine `.part`-Datei und keine halbe Aufnahme im Ordner liegen.
 *  * `Mp3FrameAssembler.reset()` — nach einem Abbruch beginnt der nächste Abschnitt bei null. Ein
 *    angefangener Frame aus dem alten Strom darf nicht in die neue Datei rutschen.
 */
object AbortTests {

    private val BERLIN = ZoneId.of("Europe/Berlin")

    private fun tempDir(): File = Files.createTempDirectory("radiograb-abort").toFile()

    private fun info(index: Int = 0) = TrackInfo(
        index = index,
        startElapsedMs = 0,
        startEpochMs = 1_766_000_000_000,
        station = Fixtures.station(),
        rawTitle = "Interpret - Titel",
        parsed = ParsedTitle("Interpret", "Titel", null, "Interpret - Titel", 0.9),
        openedBy = CutReason.SESSION_START,
    )

    fun register() {
        T.test("abort: verwirft die .part, es bleibt keine Datei zurück") {
            val dir = tempDir()
            val writer = FileTrackWriter(
                directory = dir,
                naming = TrackNaming(zone = BERLIN),
                allocator = FileNameAllocator(),
                tagMapper = TagMapper(BERLIN),
            )
            writer.write(Fixtures.mp3Frame())
            writer.write(Fixtures.mp3Frame())

            val before = dir.listFiles().orEmpty()
            T.eq(before.size, 1, "die .part existiert während der Aufnahme")
            T.check(before.first().name.endsWith(".part"), "Arbeitsdatei heißt .part")

            writer.abort()

            T.eq(dir.listFiles().orEmpty().size, 0, "nach abort liegt nichts mehr im Ordner")
        }

        T.test("abort: finish nach abort schreibt keine Datei mehr") {
            val dir = tempDir()
            val writer = FileTrackWriter(
                directory = dir,
                naming = TrackNaming(zone = BERLIN),
                allocator = FileNameAllocator(),
                tagMapper = TagMapper(BERLIN),
            )
            writer.write(Fixtures.mp3Frame())
            writer.abort()

            // Ein später `finish` (Aufräumpfad im Engine-Code) darf aus dem abgebrochenen Lauf
            // keine Datei machen — auch keine leere.
            writer.finish(info(), durationMs = 1_000)

            T.eq(dir.listFiles().orEmpty().size, 0, "kein Track nach abgebrochenem Lauf")
            T.eq(writer.extraFiles.size, 0, "auch keine Cue-/JSON-Datei")
        }

        T.test("abort: zweimal abbrechen ist harmlos") {
            val dir = tempDir()
            val writer = FileTrackWriter(
                directory = dir,
                naming = TrackNaming(zone = BERLIN),
                allocator = FileNameAllocator(),
                tagMapper = TagMapper(BERLIN),
            )
            writer.write(Fixtures.mp3Frame())
            writer.abort()
            writer.abort()
            T.eq(dir.listFiles().orEmpty().size, 0, "zweiter abort ändert nichts")
        }

        T.test("assembler: reset verwirft den angefangenen Frame") {
            val frame = Fixtures.mp3Frame()
            val emitted = mutableListOf<ByteArray>()
            val assembler = Mp3FrameAssembler(object : Mp3FrameAssembler.Listener {
                override fun onFrame(header: Mp3FrameHeader, frame: ByteArray) {
                    emitted += frame
                }
            })

            assembler.feed(frame.copyOfRange(0, frame.size / 2)) // mitten im Frame abgebrochen
            T.eq(assembler.frameCount, 0L, "halber Frame wird nicht emittiert")

            assembler.reset()
            assembler.feed(frame)
            assembler.finish()

            T.eq(emitted.size, 1, "genau ein Frame nach dem Neustart")
            T.bytesEq(emitted.first(), frame, "der neue Frame kommt unverändert an")
            T.eq(assembler.discardedBytes, 0L, "reset zählt die Reste nicht als Junk")
        }

        T.test("assembler: reset setzt Zähler zurück, finish ohne Daten bleibt leer") {
            val assembler = Mp3FrameAssembler(object : Mp3FrameAssembler.Listener {
                override fun onFrame(header: Mp3FrameHeader, frame: ByteArray) = Unit
            })
            val frame = Fixtures.mp3Frame()
            // Zwei Frames: Der Assembler gibt einen Frame erst heraus, wenn er den Folge-Sync
            // gesehen hat (Schutz vor Fehlsync) — genau deshalb steht hier der zweite mit dabei.
            assembler.feed(frame + frame)
            T.eq(assembler.frameCount, 1L, "ein Frame vor dem reset")
            T.eq(assembler.discardedBytes, 0L, "nichts verworfen")

            assembler.reset()
            assembler.feed(ByteArray(10)) // zu kurz für einen Header
            assembler.finish()

            T.eq(assembler.discardedBytes, 10L, "die 10 Bytes landen in den verworfenen Bytes")
            T.eq(assembler.frameCount, 1L, "kein weiterer Frame")
        }
    }
}
