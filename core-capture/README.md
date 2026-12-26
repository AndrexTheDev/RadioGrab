# `core-capture` — Aufnahme-Kern (M0, implementiert)

Der Kern der App als **reines JVM-Kotlin** (`app.radiograb.capture`): ICY-Demuxing,
MP3-Frame-Splitting, Stille-Verfeinerung, ID3v2.3-Tagging, Dateibenennung — ohne Android, ohne
Netz, ohne Fremdbibliothek. Damit ist die riskanteste Logik der App vollständig unit-testbar und
auf dem Desktop reproduzierbar; der Android-Dienst (M1) setzt nur noch Transport, Decoder und
Speicherort davor/dahinter.

Stand: **2026-12-26** · Umfang: 11 Produktionsdateien, 7 Testdateien, **57 Tests / 184 Assertions,
alle grün** · Java 11+, Kotlin 2.x, keine Abhängigkeiten außer `java.io`/`java.time`/`java.nio`.

## Was drin ist

| Datei | Aufgabe |
|-------|---------|
| `Mp3FrameHeader.kt` | MPEG-1/2/2.5-Header parsen/erzeugen, Frame-Länge exakt berechnen (`144*BR/SR + Padding`), Dauer in µs |
| `Mp3FrameAssembler.kt` | zustandsbehafteter Resync-Parser: findet Frames in beliebig zerschnittenen Chunks, überspringt ID3v2-Blöcke/ID3v1-Rest/Junk, emittiert nur komplette Frames |
| `IcyResponseHead.kt` | Antwortkopf lesen: `ICY 200 OK` **und** `HTTP/1.x`, `icy-metaint`, `icy-name`, `icy-br`, Charset |
| `IcyDemuxer.kt` | trennt Audio und Metadatenblöcke (`metaint`-Raster, Längenbyte, 16-Byte-Blöcke), dekodiert `StreamTitle` |
| `StreamTitleParser.kt` | `Artist – Title`, `Artist: …`, Key-Value, Pipe-Separatoren, Mojibake-Reparatur, Emoji, Confidence |
| `SilenceDetector.kt` | RMS-Fenster über PCM, längste Stille, `SilenceRefiner` (Schnitt in die Stille zurücksetzen) |
| `TrackModel.kt` | `StationRef`, `SplitMode`, `CutReason`, `TrackFlags`, `SplitPolicy`, `TrackInfo`, `TrackResult`, `SessionSummary`, `CaptureEvent` |
| `TrackNaming.kt` | Vorlagen-Namen (`{yyyy-MM-dd}/{HH-mm} {station} - {artist} - {title}`), Sanitizing (Windows-Reservate, 100-Zeichen-Grenze), `FileNameAllocator` (` (2)`, ` (3)` …) |
| `Id3v23Writer.kt` | eigener ID3v2.3-Writer (`TIT2/TPE1/TALB/TPE2/TYER/TRCK/TCON/COMM/TXXX/APIC`, UTF-16LE+BOM, reservierter Bereich) **plus** Reader zum Verifizieren |
| `TrackWriter.kt` | `TrackWriter`-Interface, In-Memory-Senke für Tests, Datei-Senke (`.part` → `fd.sync()` → atomares Umbenennen), `TagMapper` |
| `CaptureEngine.kt` | die eigentliche Aufnahme: blockierend, frame-genaue Schnitte, Titelwechsel-Verfeinerung, Tagesgrenze, Abbruchbehandlung |

## Benutzung

```kotlin
val engine = CaptureEngine(
    audio = socketInputStream,          // bereits hinter dem ICY-Kopf
    head = IcyResponseHead.read(socketInputStream),
    station = StationRef(uuid, "Radio Example", url),
    writerFactory = FileTrackWriterFactory(File(dir, "RadioGrab"), TrackNaming(zone = ZoneId.systemDefault())),
    policy = SplitPolicy(mode = SplitMode.METADATA_AND_SILENCE),   // Defaults: 45 s … 6 min
    sessionStartEpochMs = System.currentTimeMillis(),
    pcmDecoder = mediaCodecPcmDecoder,  // optional; nur für die Stille-Suche
    events = { event -> notifier.publish(event) },
)
val summary = engine.run()               // kehrt beim Stream-Ende oder bei IOException zurück
```

Ergebnis pro Titel: `TIT2` = Titel, `TPE1` = Interpret, `TALB` = Sender (bis ein Lookup greift),
`TRCK` = laufende Nummer, `COMM` = „Recorded from <Sender> on <Datum> (<Dauer>)“, dazu
`TXXX:RADIO_STATION`, `TXXX:STREAM_URL`, `TXXX:RAW_STREAM_TITLE` und optional `APIC` (Cover).

## Verhaltensvertrag (das, was die Tests festnageln)

1. **Schnitte liegen immer auf Frame-Grenzen.** `snapToFrameBoundary` wählt den letzten Frame,
   dessen Start ≤ Zielzeit liegt; jede Zieldatei beginnt mit einem vollständigen Frame und endet
   mit einem — nie mit einem halben.
2. **Byte-Treue.** Die Frames einer Sitzung ergeben in Reihenfolge exakt die empfangenen
   Audio-Bytes (`split: drei Titel … Frames gehen nicht verloren`). Es wird nichts neu encodiert.
3. **Erster Titel wird übernommen, nicht geschnitten.** Der erste `StreamTitle` nach dem
   Verbinden gehört zum laufenden Stück → er benennt den offenen Track (`NO_METADATA`-Flag fällt).
4. **Stille-Verfeinerung kostet 2 s Verzögerung, nicht Genauigkeit.** Im Modus
   `METADATA_AND_SILENCE` werden Frames bis `silenceSearchMs` zurückgehalten, bis der Schnittpunkt
   feststeht (Flag `SILENCE_REFINED`). Ohne Decoder verhält sich der Modus wie `METADATA`.
5. **Deterministische Schnitte schlagen Titelwechsel**, wenn sie früher liegen: festes Intervall,
   `maxTrackMs` (Sicherheitsgrenze gegen hängende Titel) und die lokale Mitternacht (`DAY_BOUNDARY`,
   DST-sicher über `atStartOfDay(zone)`).
6. **Nichts Halbfertiges ist sichtbar.** Dateien entstehen als `.part`, werden `fsync`-ed und erst
   dann umbenannt; bricht der Strom ab, wird die Teil-Datei trotzdem finalisiert und mit
   `TRUNCATED` geflaggt; ein Track ohne einen einzigen Frame wird verworfen.
7. **Kein Überschreiben.** Existiert der Zielname schon (Neustart, gleiche Minute), kommt ` (2)`
   dazu — geprüft wird gegen den Allocator **und** das Dateisystem.
8. **Metadatenlose Sender werden nicht bestraft:** Flag `NO_METADATA`, optional feste Intervalle
   (`FIXED_INTERVAL`), Jingles (< `minTrackMs`) werden geflaggt, aber behalten.

## Verifikation

```bash
./tools/run-selftest.sh     # 57 Tests, Exit-Code 0 = grün
./tools/run-demo.sh         # nimmt einen synthetischen Sender auf und zeigt Dateien + Tags
```

Beides braucht nur `kotlinc` + ein JDK — kein Gradle, kein Netz (bewusst, damit die Sandbox und
CI ohne Maven-Central-Zugriff laufen).

Unabhängig gegengeprüft (nicht Teil des Repos, nur zur Validierung gelaufen):

* **Echte MP3-Dateien** (MPEG-1 128 kbit/s, MPEG-1 32 kbit/s mit ID3v2 **und** ID3v1, MPEG-2
  64 kbit/s/24 kHz, MPEG-2.5 32 kbit/s/12 kHz, Xing-Header): alle Frames korrekt erkannt,
  Parameter (Bitrate/Samplerate/Kanäle/Version) richtig, Frame-Ströme byte-identisch
  rekonstruiert; ID3v2-Kopf und ID3v1-Fuß korrekt als Junk verworfen.
* **mutagen** (Python-Referenzimplementierung für ID3/MPEG) liest die erzeugten Dateien:
  Version `(2, 3, 0)`, `TIT2/TPE1/TALB/TRCK/COMM/TXXX` korrekt, Dauer und Bitrate plausibel —
  d. h. der handgeschriebene Writer erzeugt standardkonforme Tags, nicht nur selbstlesbare.

## Bekannte Lücken (bewusst M1, nicht M0)

| Lücke | Wirkung | Plan |
|-------|---------|------|
| Kein HTTP/ICY-Client im Modul | Aufrufer liefert den offenen Socket-Stream | `IcyHttpClient` mit TLS, Redirects, Timeout, Reconnect (docs/03) |
| Xing-/Info-Header-Frame bleibt in der Datei | Spieler zeigen bei VBR-Streams falsche Dauer | erste Frames mit `Xing`/`Info` beim Öffnen verwerfen (1 Frame = 26 ms) |
| Nur MPEG-Audioframe-Splitting | AAC-/Ogg-/HLS-Sender brauchen anderen Pfad | `AdtsSplitter` (ADTS-Remux nach `.m4a`/LAME), docs/03 |
| Stille-Suche braucht `PcmDecoder` | Android: MediaCodec/`MediaExtractor`-Brücke fehlt | `MediaCodecPcmDecoder` (M1) |
| Kein Cover-Lookup | `APIC` bleibt leer, solange keiner einsetzt | `coverProvider` + Deezer/CAA-Kette (docs/05) |
| Ein Track = eine Datei, keine Deduplizierung | Wiederholungen im Programm erzeugen mehrere Dateien | Hash über die ersten Frames + `title/artist`-Vergleich (M2) |
| Kein Abbruch von außen | `run()` blockiert bis Stream-Ende | `IcyDemuxer.stop()` existiert; Engine-Abbruch + `Future.cancel` (M1) |
