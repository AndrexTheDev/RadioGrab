package app.radiograb.capture

import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime

/** Tests für die Nachlauf-Trennung einer Sendung ([MixTailSplitter], docs/05 § 12.2 Punkt 4). */
object TailSplitTests {

    private val BERLIN = ZoneId.of("Europe/Berlin")
    private val SESSION_START: Long =
        ZonedDateTime.of(2026, 12, 26, 20, 0, 0, 0, BERLIN).toInstant().toEpochMilli()

    private fun showInfo(raw: String = "Essential Mix - Pete Tong") = TrackInfo(
        index = 0,
        startElapsedMs = 0,
        startEpochMs = SESSION_START,
        station = Fixtures.station("Radio Example"),
        rawTitle = raw,
        parsed = StreamTitleParser.parse(raw),
        openedBy = CutReason.SESSION_START,
        kind = ShowKind.MIX,
    )

    private fun entry(offsetMs: Long, raw: String, silent: Boolean = false) = TracklistEntry(
        offsetMs = offsetMs,
        rawTitle = raw,
        parsed = StreamTitleParser.parse(raw),
        silentBefore = silent,
    )

    /** 40 s Set: Sendungsname, ein Mix-Kapitel, dann ein Nachlauf mit Stille davor. */
    private fun entries() = listOf(
        entry(0, "Essential Mix - Pete Tong"),
        entry(5_000, "Four Tet - Baby"),
        entry(20_000, "Artist Z - After Show", silent = true),
    )

    private fun frames(count: Int): List<ByteArray> {
        val frame = Fixtures.mp3Frame()
        return List(count) { frame.copyOf() }
    }

    private fun framesForMs(ms: Long): Int = (ms / Fixtures.FRAME_MS).toInt()

    /** Länge des ID3v2-Tags am Dateianfang (0, wenn keiner da ist). */
    private fun tagLength(file: File): Int {
        val head = file.readBytes().take(10).toByteArray()
        if (head.size < 10) return 0
        if (head[0] != 'I'.code.toByte() || head[1] != 'D'.code.toByte() || head[2] != '3'.code.toByte()) return 0
        val size = ((head[6].toInt() and 0x7F) shl 21) or
            ((head[7].toInt() and 0x7F) shl 14) or
            ((head[8].toInt() and 0x7F) shl 7) or
            (head[9].toInt() and 0x7F)
        return 10 + size
    }

    /** `…​.mp3` → `…​.cue` im *selben* Ordner (die Vorlage legt einen Tagesordner an). */
    private fun sibling(audio: File, suffix: String): File =
        File(audio.parentFile, audio.name.removeSuffix(".mp3") + suffix)

    private fun mp3s(dir: File): List<File> =
        dir.walkTopDown().filter { it.isFile && it.name.endsWith(".mp3") }.toList()

    private fun audioBytes(file: File): ByteArray {
        val all = file.readBytes()
        return all.copyOfRange(tagLength(file), all.size)
    }

    private class Harness(val dir: File) {
        val frames = mutableListOf<ByteArray>()
        val writer: FileTrackWriter
        init {
            val naming = TrackNaming(zone = BERLIN)
            writer = FileTrackWriter(
                directory = dir,
                naming = naming,
                allocator = FileNameAllocator(),
                tagMapper = TagMapper(BERLIN),
            )
        }
    }

    fun register() {
        T.test("tail: ohne Stille davor wird nichts getrennt") {
            val noSilence = entries().map { it.copy(silentBefore = false) }
            T.eq(MixTailSplitter.plan(showInfo(), 40_000, noSilence), null, "kein Plan ohne Stille")
        }

        T.test("tail: zu kurzer Nachlauf bleibt im Set") {
            val short = listOf(entry(0, "A - Zero"), entry(39_000, "B - One", silent = true))
            T.eq(MixTailSplitter.plan(showInfo(), 40_000, short), null, "1 s Nachlauf bleibt")
        }

        T.test("tail: ein einzelnes Kapitel ist kein Set mit Nachlauf") {
            val single = listOf(entry(0, "Essential Mix - Pete Tong"), entry(10_000, "A - B", silent = true))
            T.eq(MixTailSplitter.plan(showInfo(), 40_000, single), null, "nichts zu behalten")
        }

        T.test("tail: Plan nennt Startzeit und verbleibende Kapitel") {
            val plan = MixTailSplitter.plan(showInfo(), 40_000, entries())
            T.check(plan != null, "Plan erwartet")
            T.eq(plan!!.tailStartMs, 20_000L, "Nachlauf beginnt bei 20 s")
            T.eq(plan.tailDurationMs, 20_000L, "Nachlauf ist 20 s lang")
            T.eq(plan.remainingEntries.map { it.rawTitle }, listOf("Four Tet - Baby"), "ein Kapitel bleibt")
        }

        T.test("tail: Einträge hinter dem Dateiende zählen nicht") {
            // Der Folgetitel steht schon in der Liste, liegt aber nicht mehr in dieser Datei.
            val overrun = entries() + entry(45_000, "Late - Song", silent = true)
            val plan = MixTailSplitter.plan(showInfo(), 40_000, overrun)
            T.check(plan != null, "Plan erwartet")
            T.eq(plan!!.tailStartMs, 20_000L, "der letzte Eintrag *in* der Datei zählt")
        }

        T.test("tail: Trennung schneidet die Datei und legt den Nachlauf daneben") {
            val dir = Files.createTempDirectory("radiograb-tail").toFile()
            val h = Harness(dir)
            val frames = frames(framesForMs(40_000))
            frames.forEach { h.writer.write(it) }
            val bytes = h.writer.finish(showInfo(), 40_000, entries())

            val mix = File(dir, h.writer.fileName!!)
            T.check(mix.isFile, "Mix-Datei existiert")
            T.eq(h.writer.extraFiles.size, 1, "ein Nachlauf")
            val tail = File(dir, h.writer.extraFiles.first())
            T.check(tail.isFile, "Nachlauf-Datei existiert")

            // Byte-Treue: beide Teile zusammen ergeben exakt die geschriebenen Frames.
            val mixed = audioBytes(mix) + audioBytes(tail)
            T.eq(mixed.size.toLong(), frames.sumOf { it.size.toLong() }, "Frames vollständig verteilt")
            T.bytesEq(mixed, frames.reduce { a, b -> a + b }, "Reihenfolge bleibt erhalten")

            // Der Nachlauf hat ungefähr die erwartete Länge (Frame-Raster).
            val tailMs = audioBytes(tail).size / (frames.sumOf { it.size.toLong() } / 40_000.0)
            T.near(tailMs, 20_000.0, 1_000.0, "Nachlauf ~20 s (${tailMs.toLong()} ms)")

            // Der Mix kennt nur noch seine eigenen Kapitel.
            val cue = sibling(mix, ".cue").readText(Charsets.ISO_8859_1)
            T.eq(cue.lines().count { it.trim().startsWith("INDEX 01") }, 1, "ein Kapitel im Cue")
            T.check(!cue.contains("After Show"), "Nachlauf steht nicht mehr im Cue")
            val json = sibling(mix, ".tracklist.json").readText()
            T.check(json.contains("\"durationMs\": 40000").not(), "JSON-Dauer wurde korrigiert")
            T.check(json.contains("After Show").not(), "JSON ohne Nachlauf")

            // Der Nachlauf ist ein normaler Einzeltitel: kein Cue-Sheet, kein SHOW-Tag.
            T.check(!sibling(tail, ".cue").exists(), "kein Cue für den Nachlauf")
            val tag = Id3v23Reader.read(tail.readBytes())!!
            T.eq(tag.frames["TIT2"], "After Show", "Titel aus der Ansage")
            T.eq(tag.frames["TPE1"], "Artist Z", "Interpret aus der Ansage")
            T.eq(tag.userText["RADIOGRAB_KIND"], null, "kein RADIOGRAB_KIND mehr")
            T.eq(tag.frames["TCON"], null, "kein DJ-Mix-Genre")

            // Und die Mix-Datei trägt weiterhin ihre Art.
            val mixTag = Id3v23Reader.read(mix.readBytes())!!
            T.eq(mixTag.userText["RADIOGRAB_KIND"], "mix", "Mix bleibt Mix")
            T.eq(mixTag.userText["RADIOGRAB_TRACKLIST_COUNT"], "1", "Kapitelzahl angepasst")
            T.eq(mixTag.frames["TIT2"], "Essential Mix - Pete Tong", "Sendungsname bleibt")

            // Aufräumen
            dir.deleteRecursively()
            T.check(bytes > 0, "geschriebene Bytes > 0")
        }

        T.test("tail: abschaltbar — dann bleibt der Nachlauf im Set") {
            val dir = Files.createTempDirectory("radiograb-tail-off").toFile()
            val writer = FileTrackWriter(
                directory = dir,
                naming = TrackNaming(zone = BERLIN),
                allocator = FileNameAllocator(),
                tagMapper = TagMapper(BERLIN),
                splitShowTail = false,
            )
            frames(framesForMs(40_000)).forEach { writer.write(it) }
            writer.finish(showInfo(), 40_000, entries())
            T.eq(writer.extraFiles, emptyList<String>(), "kein Nachlauf")
            T.eq(mp3s(dir).size, 1, "nur eine Datei")
            val cue = sibling(File(dir, writer.fileName!!), ".cue").readText(Charsets.ISO_8859_1)
            T.eq(cue.lines().count { it.trim().startsWith("INDEX 01") }, 2, "beide Kapitel bleiben")
            dir.deleteRecursively()
        }

        T.test("tail: Einzeltitel werden nie getrennt") {
            val dir = Files.createTempDirectory("radiograb-tail-single").toFile()
            val writer = FileTrackWriter(
                directory = dir,
                naming = TrackNaming(zone = BERLIN),
                allocator = FileNameAllocator(),
                tagMapper = TagMapper(BERLIN),
            )
            frames(framesForMs(40_000)).forEach { writer.write(it) }
            writer.finish(showInfo(), 40_000, emptyList())
            T.eq(writer.extraFiles, emptyList<String>(), "kein Nachlauf ohne Titelliste")
            T.eq(File(dir, writer.fileName!!).length() > 0, true, "Datei existiert")
            dir.deleteRecursively()
        }
        T.test("tail: Engine reicht die Stille weiter, die Senke trennt den Nachlauf ab") {
            // Der Austritt aus dem Sendungsmodus ist absichtlich blockiert (showMinDurationMs):
            // genau dann rutscht der erste Titel nach dem Set in die Datei — der Fall, für den es
            // die Nachlauf-Trennung gibt.
            val built = Fixtures.icyMp3Stream(
                listOf(
                    Fixtures.TrackSpec("Essential Mix - Pete Tong", 120),
                    Fixtures.TrackSpec("01 Artist A - Track A", 120),
                    // Stille am Ende von B: der Titeltrenner, den ein Musiksender vor Song C hat.
                    Fixtures.TrackSpec("02 Artist B - Track B", 120, trailingSilentFrames = 12),
                    Fixtures.TrackSpec("Artist C - Song C", 1_200),
                ),
            )
            val dir = Files.createTempDirectory("radiograb-tail-engine").toFile()
            val (head, stream) = Fixtures.openIcy(built.bytes, 2000)
            val factory = FileTrackWriterFactory(
                directory = dir,
                naming = TrackNaming(zone = BERLIN),
                tagMapper = TagMapper(BERLIN),
            )
            val engine = CaptureEngine(
                audio = stream,
                head = head,
                station = Fixtures.station(),
                writerFactory = factory,
                policy = SplitPolicy(
                    mode = SplitMode.METADATA_AND_SILENCE,
                    minTrackMs = 0,
                    showMinDurationMs = 60 * 60_000, // Austritt unmöglich
                    splitAtDayBoundary = false,
                    zone = BERLIN,
                ),
                sessionStartEpochMs = SESSION_START,
                pcmDecoder = PayloadPcmDecoder(),
            )
            val summary = engine.run()

            T.eq(summary.trackCount, 1, "eine Datei (Set)")
            val show = summary.tracks.first()
            T.check(TrackFlags.has(show.flags, TrackFlags.SHOW), "SHOW-Flag")
            val silent = show.tracklist.filter { it.silentBefore }
            T.check(silent.isNotEmpty(), "Stille vor dem Nachlauf erkannt (${show.tracklist.map { it.silentBefore }})")
            T.eq(silent.last().parsed?.title, "Song C", "Nachlauf ist der Song nach dem Set")
            T.eq(show.extraFiles.size, 1, "Nachlauf abgetrennt")
            T.check(File(dir, show.extraFiles.first()).isFile, "Nachlauf-Datei existiert")
            T.check(show.durationMs < 20_000, "Set endet vor dem Song (${show.durationMs} ms)")

            val cue = sibling(File(dir, show.fileName!!), ".cue").readText(Charsets.ISO_8859_1)
            T.eq(cue.lines().count { it.trim().startsWith("INDEX 01") }, 2, "zwei Kapitel im Set")
            T.check(!cue.contains("Song C"), "Song C ist kein Kapitel des Sets")
            dir.deleteRecursively()
        }
    }
}
