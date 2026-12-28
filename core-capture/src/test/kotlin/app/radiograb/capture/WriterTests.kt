package app.radiograb.capture

import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime

/** Tests für Tag-Writer, Tag-Mapper, Dateinamen und die Datei-Senke (echtes Dateisystem). */
object WriterTests {

    private val BERLIN = ZoneId.of("Europe/Berlin")
    private val SESSION_START: Long =
        ZonedDateTime.of(2026, 12, 26, 13, 45, 0, 0, BERLIN).toInstant().toEpochMilli()

    private fun tempDir(): File = Files.createTempDirectory("radiograb-test").toFile()

    fun register() {
        // ------------------------------------------------------------ Tag-Edit (M4)

        T.test("tag-edit: neuer Tag ersetzt den alten, Audiodaten bleiben gleich") {
            val dir = tempDir()
            val audio = Fixtures.mp3Frame() + Fixtures.mp3Frame() + Fixtures.mp3Frame()
            val oldTag = Id3v23Writer.buildTag(
                TagMetadata(title = "Alter Titel", artist = "Alter Künstler"),
                reservedBytes = 1_024,
            )
            val source = File(dir, "old.mp3").apply { writeBytes(oldTag + audio) }
            val target = File(dir, "new.mp3")

            val written = TagRewriter.rewrite(
                source = source,
                target = target,
                meta = TagMetadata(
                    title = "So What",
                    artist = "Miles Davis",
                    album = "Kind of Blue",
                    stationName = "Radio Beispiel",
                ),
                reservedBytes = 1_024,
            )
            T.eq(written, target.length(), "Rückgabe = Dateigröße")

            val bytes = target.readBytes()
            val tag = requireNotNull(Id3v23Reader.read(bytes))
            T.eq(tag.frames["TIT2"], "So What", "Titel")
            T.eq(tag.frames["TPE1"], "Miles Davis", "Künstler")
            T.eq(tag.frames["TALB"], "Kind of Blue", "Album")
            T.eq(tag.userText["RADIO_STATION"], "Radio Beispiel", "Sender")

            // Audiodaten unverändert: alles ab Tag-Ende muss byte-gleich sein.
            val newAudioStart = TagRewriter.audioStartOf(target)
            val newAudio = bytes.copyOfRange(newAudioStart.toInt(), bytes.size)
            T.eq(newAudio.size, audio.size, "Audiolänge")
            T.check(newAudio.contentEquals(audio), "Audiodaten byte-gleich")
        }

        T.test("tag-edit: Datei ohne Tag bekommt einen") {
            val dir = tempDir()
            val audio = Fixtures.mp3Frame() + Fixtures.mp3Frame()
            val source = File(dir, "bare.mp3").apply { writeBytes(audio) }
            T.eq(TagRewriter.audioStartOf(source), 0L, "kein Tag vor den Daten")

            val ok = TagRewriter.rewriteInPlace(
                file = source,
                meta = TagMetadata(title = "Nachtstunde", stationName = "DLF Kultur"),
                reservedBytes = 512,
            )
            T.check(ok, "Datei ersetzt")
            val tag = requireNotNull(Id3v23Reader.read(source.readBytes()))
            T.eq(tag.frames["TIT2"], "Nachtstunde", "Titel")
            val audioStart = TagRewriter.audioStartOf(source)
            val kept = source.readBytes().copyOfRange(audioStart.toInt(), source.length().toInt())
            T.check(kept.contentEquals(audio), "Audio unverändert")
        }

        T.test("tag-edit: Änderungszeit bleibt erhalten") {
            val dir = tempDir()
            val source = File(dir, "keep-time.mp3").apply {
                writeBytes(Id3v23Writer.buildTag(TagMetadata(title = "x"), reservedBytes = 256) + Fixtures.mp3Frame())
            }
            val stamp = 1_700_000_000_000L
            source.setLastModified(stamp)
            TagRewriter.rewriteInPlace(source, TagMetadata(title = "y"), reservedBytes = 256)
            T.eq(source.lastModified(), stamp, "lastModified unverändert")
            T.eq(Id3v23Reader.read(source.readBytes())?.frames?.get("TIT2"), "y", "Titel neu")
        }

        T.test("tag-edit: fehlende Quelle liefert false statt Ausnahme") {
            val dir = tempDir()
            val missing = File(dir, "gibtsnicht.mp3")
            T.check(!TagRewriter.rewriteInPlace(missing, TagMetadata(title = "x")), "kein Absturz")
            T.check(!missing.exists(), "nichts angelegt")
        }

        // ------------------------------------------------------------ ID3-Tag

        T.test("tag: Header, Synchsafe-Größe und reservierter Bereich") {
            val meta = TagMetadata(title = "So What", artist = "Miles Davis")
            val tag = Id3v23Writer.buildTag(meta, reservedBytes = 65_536)
            T.eq(tag.size, 65_536, "Tag füllt den reservierten Bereich exakt")
            T.eq(String(tag, 0, 3, Charsets.ISO_8859_1), "ID3", "Magic")
            T.eq(tag[3].toInt(), 3, "Version 2.3")
            T.eq(tag[4].toInt(), 0, "Revision")
            val sizeField = ((tag[6].toInt() and 0x7F) shl 21) or ((tag[7].toInt() and 0x7F) shl 14) or
                ((tag[8].toInt() and 0x7F) shl 7) or (tag[9].toInt() and 0x7F)
            T.eq(sizeField, 65_536 - 10, "Größenfeld ohne 10-Byte-Header")
        }

        T.test("tag: alle Frames überstehen den Roundtrip") {
            val cover = ByteArray(3_000) { (it % 251).toByte() }
            val meta = TagMetadata(
                title = "So What",
                artist = "Miles Davis",
                album = "Kind of Blue",
                albumArtist = "Miles Davis",
                year = 1959,
                trackNumber = 3,
                genre = "Jazz",
                stationName = "Radio Example",
                streamUrl = "http://stream.example/jazz",
                rawTitle = "Miles Davis - So What (Remastered)",
                comment = "Recorded from Radio Example on 2026-12-26",
            )
            val tag = Id3v23Writer.buildTag(meta, coverJpeg = cover)
            val parsed = requireNotNull(Id3v23Reader.read(tag))

            T.eq(parsed.frames["TIT2"], "So What", "TIT2")
            T.eq(parsed.frames["TPE1"], "Miles Davis", "TPE1")
            T.eq(parsed.frames["TALB"], "Kind of Blue", "TALB")
            T.eq(parsed.frames["TPE2"], "Miles Davis", "TPE2")
            T.eq(parsed.frames["TYER"], "1959", "TYER")
            T.eq(parsed.frames["TRCK"], "3", "TRCK")
            T.eq(parsed.frames["TCON"], "Jazz", "TCON")
            T.eq(parsed.userText["RADIO_STATION"], "Radio Example", "TXXX:RADIO_STATION")
            T.eq(parsed.userText["STREAM_URL"], "http://stream.example/jazz", "TXXX:STREAM_URL")
            T.eq(parsed.userText["RAW_STREAM_TITLE"], "Miles Davis - So What (Remastered)", "TXXX:RAW")
            T.check(parsed.frames["COMM"]!!.contains("Radio Example"), "COMM enthält Sender")
            T.bytesEq(requireNotNull(parsed.cover), cover, "Cover-Bytes")
        }

        T.test("tag: Unicode übersteht UTF-16-Kodierung") {
            val meta = TagMetadata(title = "Jóga", artist = "Björk", album = "Homogenic")
            val parsed = requireNotNull(Id3v23Reader.read(Id3v23Writer.buildTag(meta)))
            T.eq(parsed.frames["TIT2"], "Jóga", "TIT2")
            T.eq(parsed.frames["TPE1"], "Björk", "TPE1")
        }

        T.test("tag: ohne Reservierung ist der Tag exakt so groß wie sein Inhalt") {
            val meta = TagMetadata(title = "X")
            val tag = Id3v23Writer.buildTag(meta, reservedBytes = 0)
            val frames = Id3v23Writer.buildFrames(meta)
            T.eq(tag.size, 10 + frames.sumOf { it.size }, "Größe = Header + Frames")
        }

        T.test("tag: zu großes Cover überschreitet den reservierten Bereich") {
            val hugeCover = ByteArray(70_000)
            val tag = Id3v23Writer.buildTag(TagMetadata("X"), hugeCover, reservedBytes = 65_536)
            T.check(tag.size > 65_536, "Tag wächst über die Reserve hinaus (${tag.size} B)")
        }

        T.test("tag: Mapper setzt Fallbacks (Titel, Album, Track-Nummer, Kommentar)") {
            val info = TrackInfo(
                index = 4,
                startElapsedMs = 0,
                startEpochMs = SESSION_START,
                station = Fixtures.station(),
                rawTitle = "Unbekannter Roh-Titel",
                parsed = null,
                openedBy = CutReason.TITLE_CHANGE,
            )
            val meta = TagMapper(BERLIN).from(info, durationMs = 187_000)
            T.eq(meta.title, "Unbekannter Roh-Titel", "Titel-Fallback auf Rohwert")
            T.eq(meta.album, "Radio Example", "Album-Fallback = Sender")
            T.eq(meta.trackNumber, 5, "Track-Nummer = index + 1")
            T.check(meta.comment!!.contains("Radio Example"), "Kommentar nennt Sender")
            T.check(meta.comment!!.contains("2026-12-26 13:45"), "Kommentar nennt Zeit")
            T.check(meta.comment!!.contains("3:07"), "Kommentar nennt Dauer")
        }

        // ------------------------------------------------------------ Dateinamen

        T.test("name: Default-Vorlage erzeugt Tagesordner und lesbaren Namen") {
            val info = TrackInfo(
                index = 0,
                startElapsedMs = 0,
                startEpochMs = SESSION_START,
                station = Fixtures.station(),
                rawTitle = "Miles Davis - So What",
                parsed = ParsedTitle("Miles Davis", "So What", null, "Miles Davis - So What", 0.9),
                openedBy = CutReason.SESSION_START,
            )
            val name = TrackNaming(zone = BERLIN).fileNameFor(info)
            T.eq(name, "2026-12-26/13-45 Radio Example - Miles Davis - So What.mp3", "Dateiname")
        }

        T.test("name: verbotene Zeichen und Windows-Reservate werden entschärft") {
            val naming = TrackNaming(zone = BERLIN)
            T.eq(naming.sanitizeSegment("AC/DC: Live?"), "AC_DC_ Live", "Sonderzeichen")
            T.eq(naming.sanitizeSegment("CON"), "_CON", "Reservat")
            T.eq(naming.sanitizeSegment("   "), "unknown", "leer")
            T.check(naming.sanitizeSegment("x".repeat(300)).length <= 100, "Längenbegrenzung")
        }

        T.test("name: Kollisionen bekommen Zähler, Endung wird nicht verdoppelt") {
            val allocator = FileNameAllocator()
            T.eq(allocator.allocate("a.mp3"), "a.mp3", "erster")
            T.eq(allocator.allocate("a.mp3"), "a (2).mp3", "zweiter")
            T.eq(allocator.allocate("a.mp3"), "a (3).mp3", "dritter")

            val info = TrackInfo(
                index = 0,
                startElapsedMs = 0,
                startEpochMs = SESSION_START,
                station = Fixtures.station(),
                rawTitle = null,
                parsed = null,
                openedBy = CutReason.SESSION_START,
            )
            val name = TrackNaming(template = "{station}.mp3", zone = BERLIN).fileNameFor(info)
            T.eq(name, "Radio Example.mp3", "Endung nicht verdoppelt")
        }

        // ------------------------------------------------------------ Datei-Senke

        T.test("file: Aufnahme erzeugt getaggte Datei, kein .part bleibt zurück") {
            val dir = tempDir()
            val built = Fixtures.icyMp3Stream(listOf(Fixtures.TrackSpec("Miles Davis - So What", 30)))
            val (head, stream) = Fixtures.openIcy(built.bytes, 2_000)
            val naming = TrackNaming(zone = BERLIN)
            val engine = CaptureEngine(
                audio = stream,
                head = head,
                station = Fixtures.station(),
                writerFactory = FileTrackWriterFactory(dir, naming),
                policy = SplitPolicy(mode = SplitMode.METADATA, maxTrackMs = 0, splitAtDayBoundary = false, zone = BERLIN),
                sessionStartEpochMs = SESSION_START,
            )

            val summary = engine.run()
            T.eq(summary.trackCount, 1, "eine Datei")
            val relative = requireNotNull(summary.tracks[0].fileName)
            T.eq(relative, "2026-12-26/13-45 Radio Example - Miles Davis - So What.mp3", "Dateiname")

            val file = File(dir, relative)
            T.check(file.exists(), "Datei existiert")
            val bytes = file.readBytes()
            T.check(bytes.size > Id3v23Writer.DEFAULT_RESERVE_BYTES, "Datei enthält Audio")

            val tag = requireNotNull(Id3v23Reader.read(bytes))
            T.eq(tag.frames["TIT2"], "So What", "TIT2")
            T.eq(tag.frames["TPE1"], "Miles Davis", "TPE1")
            T.eq(tag.frames["TALB"], "Radio Example", "TALB")
            T.eq(tag.sizeBytes, Id3v23Writer.DEFAULT_RESERVE_BYTES - 10, "Reservegröße")

            val audioPart = bytes.copyOfRange(Id3v23Writer.DEFAULT_RESERVE_BYTES, bytes.size)
            T.bytesEq(audioPart, built.audioBytes, "Audio-Bytes nach dem Tag")
            T.check(
                dir.walkTopDown().none { it.isFile && it.name.endsWith(".part") },
                "keine temporären Dateien",
            )
        }

        T.test("file: gleicher Name in zwei Sessions wird nicht überschrieben") {
            val dir = tempDir()
            val built = Fixtures.icyMp3Stream(listOf(Fixtures.TrackSpec("Miles Davis - So What", 10)))
            fun record(): String {
                val (head, stream) = Fixtures.openIcy(built.bytes, 2_000)
                val engine = CaptureEngine(
                    audio = stream,
                    head = head,
                    station = Fixtures.station(),
                    writerFactory = FileTrackWriterFactory(dir, TrackNaming(zone = BERLIN)),
                    policy = SplitPolicy(
                        mode = SplitMode.METADATA,
                        maxTrackMs = 0,
                        splitAtDayBoundary = false,
                        minTrackMs = 0,
                        zone = BERLIN,
                    ),
                    sessionStartEpochMs = SESSION_START,
                )
                return requireNotNull(engine.run().tracks[0].fileName)
            }
            val first = record()
            val second = record()
            T.check(first != second, "zweiter Name unterscheidet sich ($first vs $second)")
            T.check(second.contains(" (2)"), "Zähler im Namen")
            T.check(File(dir, first).exists() && File(dir, second).exists(), "beide Dateien existieren")
        }

        T.test("file: zu großes Cover kostet die Aufnahme nicht (Tag ohne Bild)") {
            val dir = tempDir()
            val built = Fixtures.icyMp3Stream(listOf(Fixtures.TrackSpec("Miles Davis - So What", 30)))
            val (head, stream) = Fixtures.openIcy(built.bytes, 2_000)
            // 200 kB „JPEG“ passen nie in die 64-kB-Reserve — der Writer muss das Bild weglassen,
            // die Datei aber vollständig schreiben.
            val hugeCover = ByteArray(200_000) { (it % 251).toByte() }
            val engine = CaptureEngine(
                audio = stream,
                head = head,
                station = Fixtures.station(),
                writerFactory = FileTrackWriterFactory(
                    directory = dir,
                    naming = TrackNaming(zone = BERLIN),
                    coverProvider = { hugeCover },
                ),
                policy = SplitPolicy(mode = SplitMode.METADATA, maxTrackMs = 0, splitAtDayBoundary = false, zone = BERLIN),
                sessionStartEpochMs = SESSION_START,
            )

            val summary = engine.run()
            T.eq(summary.trackCount, 1, "Aufnahme trotz zu großem Cover")
            val file = File(dir, requireNotNull(summary.tracks[0].fileName))
            val bytes = file.readBytes()
            val tag = requireNotNull(Id3v23Reader.read(bytes))
            T.eq(tag.sizeBytes, Id3v23Writer.DEFAULT_RESERVE_BYTES - 10, "Tag bleibt in der Reserve")
            T.check(tag.cover == null, "kein Cover im Tag")
            T.eq(tag.frames["TIT2"], "So What", "Titel trotzdem gesetzt")
            val audioPart = bytes.copyOfRange(Id3v23Writer.DEFAULT_RESERVE_BYTES, bytes.size)
            T.bytesEq(audioPart, built.audioBytes, "Audio komplett")
        }

        T.test("file: passendes Cover wird eingebettet") {
            val dir = tempDir()
            val built = Fixtures.icyMp3Stream(listOf(Fixtures.TrackSpec("Miles Davis - So What", 20)))
            val (head, stream) = Fixtures.openIcy(built.bytes, 2_000)
            val cover = ByteArray(4_000) { (it % 97).toByte() }
            val engine = CaptureEngine(
                audio = stream,
                head = head,
                station = Fixtures.station(),
                writerFactory = FileTrackWriterFactory(
                    directory = dir,
                    naming = TrackNaming(zone = BERLIN),
                    coverProvider = { cover },
                ),
                policy = SplitPolicy(mode = SplitMode.METADATA, maxTrackMs = 0, splitAtDayBoundary = false, zone = BERLIN),
                sessionStartEpochMs = SESSION_START,
            )

            val summary = engine.run()
            val file = File(dir, requireNotNull(summary.tracks[0].fileName))
            val tag = requireNotNull(Id3v23Reader.read(file.readBytes()))
            T.bytesEq(requireNotNull(tag.cover), cover, "Cover-Bytes im Tag")
        }

        T.test("file: leerer Stream hinterlässt keine Dateien") {
            val dir = tempDir()
            val (head, stream) = Fixtures.openIcy(ByteArray(0), 2_000)
            val engine = CaptureEngine(
                audio = stream,
                head = head,
                station = Fixtures.station(),
                writerFactory = FileTrackWriterFactory(dir, TrackNaming(zone = BERLIN)),
                policy = SplitPolicy(mode = SplitMode.METADATA, zone = BERLIN),
                sessionStartEpochMs = SESSION_START,
            )
            val summary = engine.run()
            T.eq(summary.trackCount, 0, "kein Track")
            T.eq(dir.listFiles()?.size ?: 0, 0, "Verzeichnis leer")
        }
    }
}
