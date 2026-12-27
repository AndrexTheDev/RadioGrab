# `core-capture` — Aufnahme-Kern (M0 + M1-Netzwerkteil), Senderkatalog (M2) und Stations-Metadaten (M4)

Der Kern der App als **reines JVM-Kotlin** (`app.radiograb.capture`): HTTP/ICY-Client,
Wiedergabelisten-Auflösung, ICY-Demuxing, MP3-Frame-Splitting, Stille-Verfeinerung,
ID3v2.3-Tagging, Dateibenennung und eine Sitzungsbetreuung mit Reconnect — ohne Android, ohne
Fremdbibliothek. Damit ist die riskanteste Logik der App vollständig unit-testbar und auf dem
Desktop reproduzierbar; der Android-Dienst (M1b) setzt nur noch Decoder, Speicherort und
Benachrichtigungen drumherum.

Stand: **2026-12-26** · 28 Produktionsdateien (5 690 Zeilen), 17 Testdateien (3 694 Zeilen),
**174 Tests / 662 Assertions, alle grün** · Java 11+, Kotlin 2.x, keine Abhängigkeiten außer
`java.*` und `javax.net.ssl`.

## Was drin ist

### Netz & Sitzung (M1a)

| Datei | Aufgabe |
|-------|---------|
| `IcyHttpClient.kt` | eigener HTTP/1.1-Client über `Socket`/`SSLSocket`: `GET`, `Icy-MetaData: 1`, `ICY 200 OK` **und** `HTTP/1.x`, Weiterleitungen (relativ/absolut, Schleifenerkennung), Zeitlimits, `IcyHttpException` mit Statuscode |
| `PlaylistResolver.kt` | erkennt und löst `.pls`, `.m3u`/`.m3u8`, XSPF, ASX, Text-URL-Antworten auf; HLS wird **erkannt und abgelehnt** statt still 0 Byte aufzunehmen |
| `StreamOpener.kt` | Sender-URL → aufnahmefähiger Strom: Listen auflösen, Stream-Anfang erschnüffeln **ohne Bytes zu verlieren** (Präfix wird vorgestellt), klare Fehler |
| `CaptureSupervisor.kt` | Sitzung über viele Verbindungen: Reconnect mit Backoff, Grenzen, `stop()`, fortlaufende Track-Nummern, `Outcome` mit Abschnitten und `EndReason` |

### Aufnahme & Tagging (M0)

| Datei | Aufgabe |
|-------|---------|
| `Mp3FrameHeader.kt` | MPEG-1/2/2.5-Header parsen/erzeugen, Frame-Länge exakt, Dauer in µs, Xing-/Info-/VBRI-Erkennung |
| `Mp3FrameAssembler.kt` | Resync-Parser: findet Frames in beliebig zerschnittenen Chunks, überspringt ID3v2-Blöcke/ID3v1-Rest/Junk, emittiert nur komplette Frames |
| `IcyResponseHead.kt` | Antwortkopf lesen (`read` strikt, `readAny` für Weiterleitungen/Fehlercodes) |
| `IcyDemuxer.kt` | trennt Audio und Metadatenblöcke (`metaint`-Raster), dekodiert `StreamTitle` |
| `StreamTitleParser.kt` | `Artist – Title`, Key-Value, Pipe-Separatoren, Mojibake-Reparatur, Emoji, Confidence |
| `SilenceDetector.kt` | RMS-Fenster über PCM, längste Stille, `SilenceRefiner` (Schnitt in die Stille zurücksetzen) |
| `TrackModel.kt` | `StationRef`, `SplitMode`, `CutReason`, `TrackFlags`, `SplitPolicy`, `TrackInfo`, `TrackResult`, `SessionSummary`, `CaptureEvent` |
| `TrackNaming.kt` | Vorlagen-Namen, Sanitizing (Windows-Reservate, 100-Zeichen-Grenze), `FileNameAllocator` (` (2)`, ` (3)` …) |
| `Id3v23Writer.kt` | eigener ID3v2.3-Writer (`TIT2/TPE1/TALB/TPE2/TYER/TRCK/TCON/COMM/TXXX/APIC`, UTF-16LE+BOM, reservierter Bereich) **plus** Reader zum Verifizieren |
| `TrackWriter.kt` | `TrackWriter`-Interface, In-Memory-Senke für Tests, Datei-Senke (`.part` → `fsync` → atomares Umbenennen), `TagMapper` |
| `CaptureEngine.kt` | die Aufnahme selbst: blockierend, frame-genaue Schnitte, Titelwechsel-Verfeinerung, Tagesgrenze, `stop()`, Abbruchbehandlung, **Sendungsmodus** |
| `MixDetector.kt` | erkennt DJ-Sets/Mix-Shows/Podcasts statt Einzeltiteln (Signale: Sendungsschlüsselwörter, Crossfades, Abstände, statischer Titel, Tracklist-Format) und liefert `ShowVerdict` mit Konfidenz + Begründung |
| `TracklistExport.kt` | schreibt zur Sendungsdatei ein **Cue-Sheet** (Kapitel mit `INDEX 01`, ISO-8859-1, CRLF) und eine **`…​.tracklist.json`** (eigener Escaper, keine JSON-Bibliothek); der Selbsteintrag der Sendung wird kein Kapitel |
| `MixTailSplitter.kt` | trennt den **Nachlauf** einer Sendung ab (letzter Eintrag mit Stille davor, ≥ 20 s): Schnitt auf Frame-Grenze, Set-Datei mit korrigierter Dauer/Kapitelzahl, Nachlauf als normaler Einzeltitel |
| `json/Json.kt` | eigener, strenger JSON-Parser (`JsonValue`: Objekt/Array/String/Zahl/Bool/null, `\uXXXX` + Surrogatpaare, Fehler mit Offset) — Grundlage für Katalog und Stations-APIs, ohne Fremdbibliothek |
| `catalog/HttpTextClient.kt` | GET → Text über den vorhandenen `IcyHttpClient`: Body bis zum Ende (Grenze 2 MiB), `Transfer-Encoding: chunked`, BOM und `charset=` aus dem Content-Type |
| `metadata/NowPlaying.kt` | `NowPlaying` (Artist/Titel/Album/Cover/Dauer/Quelle) und `MetadataMerge`: die API gewinnt, ICY füllt Lücken, Album/Cover nur aus der API |
| `metadata/NowPlayingConnectors.kt` | Stufe 2 der Kette: AzuraCast, Icecast (`status-json.xsl`), SHOUTcast DNAS 2, SomaFM, Custom-JSON (Pfade wie `a.0.b`); `ConnectorRegistry` (Host-Erkennung zuerst), `NowPlayingService` (15 s, Backoff bis 60 s, Connector-Merken) |
| `recovery/PartRecovery.kt` | rettet `.part`-Reste nach einem Prozess-Kill: Frames tolerant neu parsen, Tag aus Dateizeitstempel, Ablage unter `_recovered/`, kurze Reste nur aufgeräumt, `.part` erst nach Erfolg löschen |
| `metadata/CoverStore.kt` | Cover-Cache: SHA-1-Dateiname, `Accept: */*`, **nur JPEG** (`FF D8`), max. 3 MB je Bild, atomar via `.tmp`, LRU-Ausbau (Default 300 MB), offline lesbar |
| `metadata/MusicBrainzClient.kt` | Stufe 4: `search()` (Score ≥ 80, Artist-Ähnlichkeit inkl. Levenshtein ≤ 2 bei kurzen Namen, Dauer ±10 s, Release-Wahl Album/Official, Jahr) und `coverUrl()` (Cover Art Archive, 404 = kein Cover), 1 Anfrage/s |
| `metadata/LibraryRules.kt` | `Confidence` (Formel aus `docs/05` § 10, Schwelle 0,55 = „Needs review“) und `Dedup` (Schlüssel ohne Versions-Zusatz, Qualitätswahl: vollständig → Bitrate → +3 s → ältere Kopie) |
| `metadata/HostRateLimiter.kt` | Mindestabstand pro Host (MusicBrainz 1/s, Deezer 50/5 s …), Subdomains erben, injizierbare Uhr |
| `catalog/RadioBrowserClient.kt` | Senderkatalog **radio-browser.info**: `StationQuery` (Name/Land/Sprache/Tag/Codec/Bitrate/Paging), Mirror-Failover, Fair-Use-Rate-Limit (1/s, injizierbare Uhr), tolerantes Mapping, Duplikat-Erkennung über die normalisierte Stream-URL |

## Benutzung

```kotlin
// Ein Sender, eine Sitzung — Reconnect inklusive.
CaptureSupervisor(
    opener = StreamOpener(IcyHttpClient(readTimeoutMs = 30_000)),
    writerFactory = FileTrackWriterFactory(File(dir, "RadioGrab"), TrackNaming(zone = ZoneId.systemDefault())),
    policy = SplitPolicy(mode = SplitMode.METADATA_AND_SILENCE),
    reconnect = ReconnectPolicy(),          // 1 s → 60 s Backoff, unbegrenzt
    pcmDecoder = mediaCodecPcmDecoder,      // optional; nur für die Stille-Suche
    events = { event -> notifier.publish(event) },
).use { supervisor ->
    val outcome = supervisor.run("http://stream.example/jazz", station)   // blockiert
    // supervisor.stop() aus einem anderen Thread beendet die Sitzung sauber
}
```

Ohne Sitzungsbetreuung (z. B. im Unit-Test) reicht die Engine:

```kotlin
val engine = CaptureEngine(
    audio = opened.stream, head = opened.head, station = station,
    writerFactory = FileTrackWriterFactory(dir, TrackNaming()),
    policy = SplitPolicy(),
)
val summary = engine.run()
```

Ergebnis pro Titel: `TIT2` = Titel, `TPE1` = Interpret, `TALB` = Sender (bis ein Lookup greift),
`TRCK` = laufende Nummer, `COMM` = „Recorded from <Sender> on <Datum> (<Dauer>)“, dazu
`TXXX:RADIO_STATION`, `TXXX:STREAM_URL`, `TXXX:RAW_STREAM_TITLE` und optional `APIC` (Cover).

## Verhaltensvertrag (das, was die Tests festnageln)

1. **Schnitte liegen immer auf Frame-Grenzen.** `snapToFrameBoundary` wählt den letzten Frame,
   dessen Start ≤ Zielzeit liegt; jede Zieldatei beginnt und endet mit einem vollständigen Frame.
2. **Byte-Treue.** Die Frames einer Sitzung ergeben in Reihenfolge exakt die empfangenen
   Audio-Bytes. Es wird nichts neu encodiert.
3. **Kein Byte geht beim Verbinden verloren.** Was der Listen-/Stream-Erkenner liest, wird dem
   Strom wieder vorangestellt (`SequenceInputStream`) — die ersten 26 ms eines Titels gehören in
   die Datei, nicht in den Müll.
4. **Erster Titel wird übernommen, nicht geschnitten** (Flag `NO_METADATA` fällt weg).
5. **Stille-Verfeinerung kostet 2 s Verzögerung, nicht Genauigkeit** (`SILENCE_REFINED`).
6. **Deterministische Schnitte schlagen Titelwechsel**, wenn sie früher liegen: festes Intervall,
   `maxTrackMs`, lokale Mitternacht (`DAY_BOUNDARY`, DST-sicher).
7. **Nichts Halbfertiges ist sichtbar.** `.part` → `fsync` → Umbenennen; Abbruch finalisiert die
   Teil-Datei (`TRUNCATED`); ein Track ohne Frame wird verworfen.
8. **Kein Überschreiben.** Vorhandene Namen bekommen ` (2)` — geprüft gegen Allocator **und**
   Dateisystem (auf POSIX würde `renameTo` sonst still ersetzen).
9. **Reconnect klebt nichts zusammen:** jeder Verbindungsabschnitt ist eine eigene Engine-Ausführung
   mit eigener `SessionSummary`; `TRCK` und Dateinamen laufen über Abschnitte hinweg weiter.
10. **Stopp ist kein Fehler:** `stop()` schließt den laufenden Titel mit `STOPPED_BY_USER` ab,
    setzt **kein** `TRUNCATED` und verbindet nicht neu.
11. **Fehler werden unterschieden:** 5xx/408/429 → neuer Versuch; 404/403/410, HLS oder
    nicht unterstütztes Format → sofort aufgeben (`EndReason.FATAL_ERROR`/`UNSUPPORTED_STREAM`).
12. **Xing-/Info-Kopfsätze** am Streamanfang landen nicht in der Datei (`skippedVbrFrames`), damit
    Player die Dauer richtig anzeigen.
13. **DJ-Sets bleiben ein Set.** Erkennt der `MixDetector` eine Sendung (Konfidenz ≥ 0,6), wird nicht
    mehr auf Titelansagen geschnitten: eine Datei (`TrackFlags.SHOW`), die Ansagen werden zu
    `TracklistEntry`s mit Zeitmarke, statt `maxTrackMs` (6 min) gilt `showMaxTrackMs` (3 h).
    Verlassen wird der Modus nur mit **positivem** Gegenbeweis (Stille zwischen Titeln, viele schnelle
    Wechsel) und erst nach `showMinDurationMs`. Ein normaler Musiksender bleibt unberührt — im Test
    wird dasselbe Material mit und ohne Erkennung verglichen (1 Datei vs. n Dateien, gleiche
    Frame-Summe).
14. **Eine Sendung ist eine Datei mit Beiwerk.** Ist die Datei eine Sendung (`TrackFlags.SHOW`), legt
    die Datei-Senke nach dem Umbenennen `<name>.cue` und `<name>.tracklist.json` daneben — nur dann,
    nur wenn Einträge übrig bleiben und nur mit `writeTracklistExport = true`. Einzeltitel bekommen
    kein Cue-Sheet. Im Tag steht die Kapitelzahl als `TXXX:RADIOGRAB_TRACKLIST_COUNT` (gezählt wie
    im Cue-Sheet).
15. **Der Nachlauf einer Sendung bleibt nicht im Set.** Ein Eintrag, vor dem eine *Stille* lag
    (`TracklistEntry.silentBefore` — Titeltrenner, kein Crossfade), ist der Kandidat; getrennt wird
    nur der letzte solche Eintrag, nur ab 20 s Länge und nur, wenn mindestens ein Kapitel bleibt.
    Beide Dateien sind byte-identisch zum Original (Set + Nachlauf = alle Frames in Reihenfolge);
    die Set-Datei bekommt Dauer und Kapitelzahl neu, der Nachlauf ist ein normaler Einzeltitel ohne
    Cue-Sheet. `TrackResult.durationMs`/`extraFiles` melden das Ergebnis, abschaltbar über
    `SplitPolicy.splitShowTail = false` bzw. `FileTrackWriter(splitShowTail = false)`.
16. **Das Cue-Sheet fängt bei Kapitel 1 an.** Der erste `StreamTitle` einer Sendung ist ihr eigener
    Name (`Essential Mix - Pete Tong`); steht er auf `0 ms` und entspricht `rawTitle`, wird er
    übersprungen. Einträge hinter dem Dateiende fallen weg — ein Cue-Punkt zeigt nie über die Datei
    hinaus. (Cue: `MM:SS:FF` mit 75 fps, `PERFORMER` = geschnittener Interpret bzw. Sender.)

### Senderkatalog (M2-Vorleistung, `app.radiograb.catalog`)

Der Katalog ist **kein** Teil der Aufnahme, teilt sich mit ihr aber den HTTP-Client und die
Testinfrastruktur (`FakeHttpServer`) — deshalb liegt er im selben JVM-Modul, bis M1b die
Gradle-Module `:core:capture` / `:core:catalog` schneidet.

```kotlin
val catalog = RadioBrowserClient()                       // Spiegel, User-Agent, 1 Anfrage/s
val page = catalog.searchPage(StationQuery(name = "jazz", countryCode = "DE", limit = 50))
page.stations.forEach { station -> println("${station.name} ${station.bitrateKbps} kbit/s") }
if (page.hasMore) catalog.searchPage(page.next())
```

Regeln (in `CatalogTests` festgenagelt):

1. **Mirror-Failover:** Scheitert ein Spiegel (5xx, Timeout, kaputtes JSON), wird der nächste
   probiert; der erfolgreiche bleibt „der aktuelle“ und wird danach zuerst gefragt.
2. **Fair Use:** höchstens eine Anfrage pro Sekunde (Uhr und `sleep` injizierbar → Tests warten
   nicht). `User-Agent` enthält App-Name/Version, **keine** Geräte-ID.
3. **Toleranz:** Fehlt `stationuuid`, `name` oder eine URL, fällt nur dieser Eintrag raus — nicht
   die ganze Seite. `bitrate`, `hls`, `lastcheckok` dürfen Zahl, String oder Bool sein.
4. **`url_resolved` gewinnt** gegen `url` (der Katalog löst Weiterleitungen selbst auf).
5. **Duplikate:** derselbe Strom (normalisierte URL ohne Schema, `www`, `user:pw@`, `/`) erscheint
   einmal; der erste Treffer gewinnt.
6. **Fehler sind unterscheidbar:** `CatalogException` (mit Statuscode) statt `IOException`-Rauschen,
   damit das UI „Katalog nicht erreichbar“ von „Sender spielt nicht“ trennen kann.

### Stations-Metadaten (M4, Stufe 2 — `app.radiograb.metadata`)

Der ICY-`StreamTitle` ist die billigste Quelle, aber selten die beste: Stations-APIs liefern
**Album**, Cover und Dauer. Der Kern holt sie ab und führt sie mit dem ICY-Titel zusammen:

```kotlin
val service = NowPlayingService()                       // AzuraCast/Icecast/SHOUTcast/SomaFM
val nowPlaying = service.fetch(station)                 // null = nichts Brauchbares
// Aufnahme: die Senke fragt selbst und schreibt Album/Artist/Titel in den Tag
FileTrackWriterFactory(dir, nowPlaying = { info -> service.fetch(info.station) })
```

Regeln (in `MetadataTests` festgenagelt):

1. **Quellenwahl ohne Netz:** Wo der Host das System verrät (SomaFM), wird zuerst gefragt; bei
   Icecast/SHOUTcast/AzuraCast entscheidet die Antwort, und `NowPlayingService` merkt sich den
   Gewinner pro Sender.
2. **Mehrere Streams pro Instanz:** Bei Icecast wird die Quelle über den Host der `listenurl`
   gewählt, bei AzuraCast über `listenurl`/Stationsname — sonst käme der Titel des Nachbarsenders.
3. **Merge:** API gewinnt bei Artist **und** Titel; kennt sie nur den Titel, bleibt der
   ICY-Interpret; Album/Cover/Dauer kommen ausschließlich von der API; ohne API bleibt alles beim
   ICY-Titel (`source = "icy"`).
4. **Nur Einzeltitel** bekommen API-Werte — eine Sendung behält ihren Sendungsnamen und bekommt
   kein fremdes Album.
5. **Robustheit:** 404, kaputtes JSON, fehlende Felder ⇒ `null` (kein Abbruch der Aufnahme);
   Fehler verdoppeln den Poll-Abstand bis 60 s.
6. **Fair Use:** `HostRateLimiter` hält den Mindestabstand pro Host ein.
7. **Stufe 4 (MusicBrainz)** wird nur gefragt, wenn Stufe 1–2 kein Album haben: `search()` wählt
   nach Score, Artist-Ähnlichkeit und Dauer, `coverUrl()` holt das 500-px-Cover (404 = normal).
   Fehler ⇒ `null`, die Aufnahme merkt davon nichts.
8. **Ein Absturz verliert nichts.** `PartRecovery` sammelt `.part`-Dateien ein, parst die Frames
   tolerant neu (Resync wie bei der Aufnahme) und legt sie als `… Recovered - unknown - unknown.mp3`
   unter `_recovered/` ab — mit Tag aus dem Dateizeitstempel. Unter ~1 s Rest wird nur aufgeräumt;
   schlägt irgendetwas fehl, bleibt die `.part` liegen.
9. **Cover werden einmal geladen.** `CoverStore` legt sie unter dem SHA-1 der URL ab, prüft die
   JPEG-Magic (keine HTML-Fehlerseite als Cover), begrenzt Bild (3 MB) und Cache (300 MB, LRU) und
   schreibt atomar — die Bibliothek zeigt Cover damit auch im Flugmodus.
10. **Bibliotheksregeln** (`Confidence`, `Dedup`) sind reine Funktionen: Die Formel aus
   `docs/05` § 10 entscheidet „Needs review“ (< 0,55), der Dedup-Schlüssel ignoriert
   Versions-Zusätze und die Qualitätswahl lässt die bessere Kopie stehen.

## Verifikation

```bash
./tools/run-selftest.sh     # 174 Tests, Exit-Code 0 = grün
./tools/run-demo.sh         # nimmt einen synthetischen Sender auf, zeigt Dateien + Tags
```

Die Sendungserkennung wird auf beiden Ebenen geprüft: als reine Logik (`MixDetector`: Gewichte,
Schwellen, Gegenproben wie `Extended Mix` oder schnelle Titelwechsel) und als Engine-Lauf gegen ein
DJ-Set-Fixture (Sendungsname + Ansagen ohne Stille ⇒ **eine** Datei mit Titelliste, danach wieder
Einzeltitel) samt Gegenprobe mit abgeschalteter Erkennung. `ExportTests` nagelt das Beiwerk fest:
Zeitmarken-Umrechnung (`10 501 ms → 00:10:37`, 75 fps), Cue-Kopf (Genre `DJ Mix`/`Spoken Word`,
Datum, Kommentar, `FILE`-Zeile), Kapitelnummerierung, Quoting, JSON-Aufbau und -Escaping, den
Dateinamen (`…​.cue`/`…​.tracklist.json` neben dem Audio), den Selbsteintrag-Filter und den
Ende-zu-Ende-Lauf (Engine → Datei + Cue + JSON). `MetadataTests` prüft die Stufe 2 gegen `FakeHttpServer`: jede Antwortform (Icecast-Array/Objekt,
SHOUTcast mit und ohne `streams[]`, AzuraCast-Liste und -Einzelstation, Custom-Pfade), die
Quellenwahl bei mehreren Streams, das Merge-Verhalten, das Connector-Merken, den Backoff und den
Rate-Limiter — bis hin zum fertigen ID3-Tag (`TALB/TPE1/TIT2` aus der API, Track-Nummer und
Sender-Album ohne API).

`TailSplitTests` prüft die Nachlauf-Trennung auf
beiden Ebenen: als Entscheidung (`plan`: Stille, Mindestlänge, Einträge hinter dem Dateiende) und
als Datei-Schnitt (Byte-Treue, neue Dauer in Tag/Cue/JSON, kein Cue für den Nachlauf), dazu ein
Engine-Lauf mit blockiertem Austritt — genau der Fall, in dem der Folgetitel im Set landet.

Beides braucht nur `kotlinc` + ein JDK — kein Gradle, kein Netz. Die Netzwerktests laufen gegen
einen **lokalen Server** (`FakeHttpServer` auf 127.0.0.1) mit vorgegebenen Antworten: `ICY 200 OK`,
Weiterleitungsketten, 404/503, PLS/M3U/HLS, abgebrochene Verbindungen. Damit sind auch die Fälle
deterministisch, die man mit echten Sendern nie reproduzieren kann.

Unabhängig gegengeprüft (nicht Teil des Repos, nur zur Validierung gelaufen):

* **Echte MP3-Dateien** (MPEG-1 128 kbit/s, MPEG-1 32 kbit/s mit ID3v2 **und** ID3v1, MPEG-2
  64 kbit/s/24 kHz, MPEG-2.5 32 kbit/s/12 kHz, Xing-Header): alle Frames erkannt, Parameter
  richtig, Frame-Ströme byte-identisch rekonstruiert; ID3v2-Kopf und ID3v1-Fuß korrekt verworfen.
* **mutagen** (Python-Referenz für ID3/MPEG) liest die erzeugten Dateien: Version `(2, 3, 0)`,
  `TIT2/TPE1/TALB/TRCK/COMM/TXXX` korrekt, Dauer und Bitrate plausibel.
* **Gegenprobe gegen einen echten HTTP-Server** (Python `http.server`, der `ICY 200 OK` von Hand
  schreibt, eine `.pls`-Liste ausliefert und zwei Titel mit Stille am Ende sendet): `StreamOpener`
  löst die Liste auf, `IcyHttpClient` liest den ICY-Kopf (`icy-name: Py Radio` → Tag-Album),
  die Engine schneidet 2 Titel (erster `silence-refined`), `mutagen` liest gültige Tags.

## Bekannte Lücken (bewusst offen)

| Lücke | Wirkung | Plan |
|-------|---------|------|
| Kein AAC-/Ogg-/HLS-Pfad | AAC-Sender werden erkannt, aber nicht aufgezeichnet | `AdtsSplitter` (ADTS-Remux), HLS-Segmente (docs/03) |
| `IcyHttpClient` ohne Proxy/HTTP-2/Cookies | reicht für Radioströme, nicht für Exoten | bei Bedarf nachrüsten |
| Stille-Suche braucht `PcmDecoder` | Android: MediaCodec-Brücke fehlt (M1b) | `MediaCodecPcmDecoder` |
| Kein Cover-Lookup im Kern | `APIC` bleibt leer, solange der Aufrufer keinen `coverProvider` setzt (die App tut es, sobald die Stations-API eine Bild-URL liefert) | Cover aus MusicBrainz/CAA als zweite Quelle (docs/05 § 7.3) |
| Ein Track = eine Datei, keine Deduplizierung | Wiederholungen erzeugen mehrere Dateien | Hash + `title/artist`-Vergleich (M2) |
| Kein Ringpuffer für den Player | Player und Recorder teilen (noch) keinen Strom | `RingBufferDataSource` (M2) |
| Reconnect verwirft den Rest des laufenden Titels | Der Titel endet beim Abbruch (`TRUNCATED`), der nächste startet neu | Pufferung der letzten 2 s + Zusammenführung (optional) |
| Zu großes Cover | Der Writer baut den Tag dann **ohne** Bild, die Aufnahme bleibt vollständig (Test in `WriterTests`) | Reserve erhöhen (kostet Platz je Datei) oder Bild kleiner skalieren (App: 48 kB) |
| Spinitron/NPR/BBC/XML fehlen | Diese Sender fallen auf ICY bzw. den Custom-Connector zurück | XML-Pull-Parser + Token-Flow (M4) |
| 15-s-Polling nicht im Kern | Der Kern hat den Abfragepunkt (`nowPlaying`), die Schleife fehlt | im Android-Dienst (M1b) |
| Katalog ohne Cache | Jede Suche fragt das Netz (Rate-Limit 1/s) | 10-Minuten-Cache + Favoriten in Room (M2) |
| Kein Katalog-„click“-Reporting im UI | Der Betreiber bekommt keine Rückmeldung, welcher Sender gespielt wurde (Aufruf existiert: `reportClick`) | beim Abspielen aufrufen (M2), Opt-out in den Einstellungen |
| Nachlauf einer Sendung ohne Stille davor | Rutscht ein Titel ohne Titeltrenner (direkt angesagt) ins Set, wird er nicht abgetrennt — bewusst, sonst würden echte Übergänge zerschnitten | im UI sichtbar machen („Kapitel manuell trennen“) |
| Sendungserkennung nur im Kern, kein UI-Schalter | Nutzer kann die Automatik noch nicht überstimmen | UI-Toggle + „Why is this one file?“ (M4b) |
