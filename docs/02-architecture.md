# 02 — Architektur

## 1. Leitprinzipien

1. **Der Recorder ist eine Library, kein Service-Detail.** `:core:capture` kennt weder Android-UI
   noch Benachrichtigungen und ist mit JVM-Unit-Tests + Byte-Fixtures vollständig testbar.
2. **Ein Prozess, zwei Vordergrund-Rollen.** Player (Media3 `MediaSessionService`) und Recorder
   teilen sich Prozess, DI-Graph und Notification-Gruppe, bleiben aber zustandsgetrennt.
3. **Byte-Treue vor Bequemlichkeit.** MP3 wird kopiert, nicht neu encodiert; Transcoding ist ein
   optionaler, nachgelagerter Schritt.
4. **Alles, was schiefgehen kann, ist ein Zustand** (State-Machine, persistiert), kein Crash.
5. **Keine stille Magie:** Jede automatische Entscheidung (Titel, Album, Cover) hat eine
   Confidence und ist im UI editierbar.

## 2. Modulschnitt (Gradle)

```
:app                        Compose-UI, Navigation, DI-Verdrahtung
:core:model                 reine Datenklassen (Station, CaptureSession, Track, TagCandidate)
:core:capture               ICY-Demuxer, Mp3FrameSplitter, AdtsSplitter, SilentPointFinder
:core:metadata              Titel-Parsing, Stations-Connectoren, MusicBrainz/CAA/Deezer-Client
:core:tagging               ID3v2.3-Writer, Cover-Download, Datei-Benennung
:core:storage               Room (Metadaten-Cache), DataStore/Preferences, MediaStore-Export, SAF-Export
:core:playback              Media3-Wrapper, Ringpuffer-DataSource, MediaSession-Callbacks
:feature:player             Live-Player-Screen + Mini-Player
:feature:record             Aufnahme-Konfiguration, laufende Aufnahmen, Schedules
:feature:library            Day/Artist/Album-Browser, Suche, Edit-Dialog
:feature:stations           radio-browser-Katalog, Favoriten, eigene URLs
:feature:settings           Qualität, Speicherpfad, Transfer, Akku-Onboarding
:native:mp3lame             CMake/NDK: libmp3lame.so + JNI-Bridge (nur Transcode-Pfad)
```

Abhängigkeitsrichtung strikt nach innen: `feature → core`, `core` untereinander nur über
`:core:model`. `:core:capture` hat **keine** Android-Abhängigkeit außer `java.*` (OkHttp optional
über Interface).

## 3. Laufzeit-Topologie

```mermaid
flowchart TB
    UI[Compose UI] --> VM[ViewModels]
    VM -->|Commands| REC[RecordingController]
    VM -->|Player| MS[PlaybackService / MediaSession]
    REC --> SVC[RecordingService FGS]
    SVC --> ENG[CaptureEngine]
    ENG --> NET[(Socket / HTTP)]
    ENG --> SPL[Splitter]
    SPL --> SINK[FileSink]
    SINK --> TMP[(App-interner Speicher)]
    TMP --> TAG[Tagger + Exporter]
    TAG --> MS2[(MediaStore / SAF)]
    TAG --> DB[(Room)]
    ENG -->|IcyMetadata| META[MetaPipeline]
    ENG -->|"Titel + Übergänge"| MIXD[MixDetector: Songs/Mix/Show]
    MIXD -->|"Kind + Konfidenz"| ENG
    META --> API[(MusicBrainz / CAA / Deezer)]
    META --> DB
    RING[(RingBuffer 30-60 s)] <--> ENG
    RING <--> MS
    SCHED[AlarmManager + UIDT-Job] --> REC
```

### Dienste

| Komponente | Typ | FGS-Typ | Lebensdauer | Zweck |
|---|---|---|---|---|
| `PlaybackService` | `MediaSessionService` | `mediaPlayback` | solange Wiedergabe läuft | Live-Radio & Aufnahmen abspielen, Lockscreen, Auto |
| `RecordingService` | `Service` | `dataSync` (≤ 6 h/24 h) **oder** UIDT-Job | nutzerinitiiert bis Stop | Socket(s) halten, Dateien schreiben |
| `PostProcessWorker` | `CoroutineWorker` (WorkManager) | optional `mediaProcessing` via `setForeground` | Minuten | AAC→MP3, Tagging, Cover, Dedup |
| `LanServerService` | `Service` | `dataSync`/`shortService` | nur bei aktivem Transfer | HTTP/WebDAV im lokalen Netz |
| `ScheduleReceiver` | `BroadcastReceiver` | – | Sekunden | exakter Alarm → startet `RecordingService` |

`onTimeout(int, int)` (API 35+) ist in `RecordingService` **implementiert**: Aufnahme sauber
schließen, State `PAUSED_BY_SYSTEM`, Notification mit „Resume“, dann `stopSelf()`.
Verhalten bei `ForegroundServiceStartNotAllowedException`: persistieren und beim nächsten
Vordergrund-Kontakt nachholen (nie in Schleife retryen).

## 4. Threading-Modell

* **Capture-Thread** (nicht Main, `Process.THREAD_PRIORITY_AUDIO` bzw. eigene `HandlerThread`):
  blockierendes `read()` → ICY-Demux → `FileSink.write()`. Kein Kotlin-Flow im Hot Path.
* **Metadata-Thread**: parst `StreamTitle`, schreibt in `Room` (mit `@Transaction`), triggert
  `MetaPipeline` über Channel (conflated), damit Titel-Spam nicht in Requests explodiert.
* **Player**: Media3 eigener Playback-Thread; Datenquelle ist entweder eigener Socket oder
  `RelayDataSource` (Ringpuffer).
* **UI**: `StateFlow` aus `RecordingController`; Fortschritt/Level über `SharedFlow` mit 1 Hz.
* **Backpressure**: Datei-Schreiben ist schnell (≈ 16 kB/s bei 128 kbit/s); Netz-Aussetzer
  werden über Socket-Timeout + Reconnect-State-Machine behandelt, nicht über Thread-Abbruch.

## 5. Zustandsmaschinen

### 5.1 CaptureSession

```
IDLE → CONNECTING → BUFFERING → RECORDING ⇄ TRACK_SWITCH → RECORDING
                         ↘ ERROR_BACKOFF → CONNECTING
RECORDING → FINALIZING → COMPLETED | PARTIAL
CONNECTING/RECORDING → PAUSED_BY_SYSTEM (onTimeout / Netzabbruch / Nutzerpause)
```

Regeln:
* `ERROR_BACKOFF`: exponentiell 2 s → 4 → 8 … max 60 s, Jitter, max 20 Versuche, dann
  `PARTIAL` (nie endlos).
* `TRACK_SWITCH` ist ein kurzer, nicht-persistierter Zustand (Dateiwechsel dauert < 50 ms).
* Jede Session hat eine ID = Startzeit + Sender-UUID; alle Dateien tragen sie als Tag.

### 5.2 Track-Record

```
PENDING_METADATA → MATCHED → TAGGED → EXPORTED
        ↘ NEEDS_REVIEW (niedrige Confidence) → (Nutzer) → TAGGED
```

## 6. Datenmodell (Room, vereinfacht)

```sql
CREATE TABLE station (
  uuid TEXT PRIMARY KEY,            -- radio-browser stationuuid oder "custom:<hash>"
  name TEXT NOT NULL,
  stream_url TEXT NOT NULL,
  resolved_url TEXT,
  codec TEXT, bitrate INTEGER, hls INTEGER NOT NULL DEFAULT 0,
  homepage TEXT, favicon_url TEXT, country TEXT, language TEXT,
  tags TEXT,                        -- CSV
  is_favorite INTEGER NOT NULL DEFAULT 0,
  meta_source TEXT,                 -- 'icy' | 'azuracast' | 'icecast-json' | 'custom-json' | 'none'
  meta_url TEXT,
  created_at INTEGER NOT NULL
);

CREATE TABLE capture_session (
  id TEXT PRIMARY KEY,
  station_uuid TEXT NOT NULL REFERENCES station(uuid),
  started_at INTEGER NOT NULL, ended_at INTEGER,
  state TEXT NOT NULL,              -- siehe 5.1
  bytes_written INTEGER NOT NULL DEFAULT 0,
  output_format TEXT NOT NULL,      -- 'mp3-copy' | 'm4a-remux' | 'mp3-transcode'
  schedule_id TEXT,
  error TEXT
);

CREATE TABLE track (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES capture_session(id),
  station_uuid TEXT NOT NULL,
  recorded_at INTEGER NOT NULL,     -- UTC-Millis, Anzeige in Lokalzeit
  local_day TEXT NOT NULL,          -- '2026-12-26' (Index für Tagesansicht)
  duration_ms INTEGER,
  raw_title TEXT,                   -- exakt der StreamTitle-String
  title TEXT, artist TEXT, album TEXT, album_artist TEXT,
  genre TEXT, year INTEGER, track_no INTEGER,
  mb_recording_id TEXT, mb_release_id TEXT,
  cover_path TEXT,                  -- gecachtes JPEG
  confidence REAL NOT NULL DEFAULT 0,
  flags INTEGER NOT NULL DEFAULT 0, -- bit0=incomplete, bit1=ad, bit2=low_conf, bit3=duplicate
  file_uri TEXT,                    -- content:// oder file://
  file_name TEXT, file_size INTEGER, bitrate INTEGER, sample_rate INTEGER,
  exported INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX idx_track_day ON track(local_day);
CREATE INDEX idx_track_artist ON track(artist, title);
CREATE UNIQUE INDEX idx_track_dedup ON track(station_uuid, recorded_at);
```

Dedup-Schlüssel (nicht DB-unique): normalisierter `artist|title` über alle Sender, Qualitäts-
vergleich `bitrate`, `duration_ms`, `incomplete` (vgl. DK1MI/radio-recorder: „beste Kopie
behalten“).

## 7. Konfiguration (DataStore)

| Key | Default | Anmerkung |
|---|---|---|
| `output_format` | `mp3_if_possible` | `mp3_if_possible` \| `copy_native` (m4a/ogg) \| `always_mp3` |
| `transcode_bitrate` | 128 | nur wenn transkodiert wird |
| `split_mode` | `metadata_silence` | `metadata_only`, `metadata_silence`, `fixed_interval` |
| `min_track_seconds` | 45 | kürzer = Jingle/Ad → verwerfen (Flag) |
| `folder_template` | `{yyyy-MM-dd}/{HH-mm} {station} - {artist} - {title}` | SAF-kompatibel, sanitisiert |
| `metadata_lookup` | `wifi_only` | `off`, `wifi_only`, `always` |
| `fingerprint_fallback` | `off` | AcoustID opt-in |
| `embed_cover` | `true` | APIC-Frame |
| `store_in_media_store` | `true` | zusätzlich zur App-Bibliothek |
| `keep_best_copy` | `true` | Dedup |
| `max_parallel_recordings` | 3 | RAM/Bandbreite |

## 8. Fehler- und Resilienz-Design

* **Netz**: OkHttp mit `readTimeout = 30 s` (ICY sendet ständig; 30 s Stille = tot),
  `retryOnConnectionFailure = true`, eigener Reconnect-Loop mit Backoff.
* **Dateisystem**: Schreiben in `.part`-Datei, `fsync` beim Track-Wechsel, atomarer Rename.
  Beim Start: verwaiste `.part` → `_recovered/` (wie radio-recorder), als `incomplete` markiert.
* **Prozess-Tod**: `START_STICKY` + persistierter State; beim Neustart „resume last session?“
  (nur wenn Nutzer es erlaubt, sonst Notification).
* **Speicher voll**: Schwelle (500 MB) → Aufnahme stoppen, Notification „Storage full“.
* **Uhrzeit/Zeitzone**: `local_day` beim Schneiden berechnen (nicht beim Export), DST-sicher.

## 9. Build & Release

* `minSdk 26` (java.nio.file für mp3agic, `MediaCodec` stabil), `targetSdk 37`, `compileSdk 37`.
* Version-Catalog (`libs.versions.toml`), KSP für Room, Hilt für DI (oder manuelles DI, wenn
  Startzeit kritisch — Hilt kostet ~100 ms Kaltstart).
* **ABI-Splits** (`arm64-v8a` Pflicht, `armeabi-v7a` optional) — `libmp3lame.so` je ABI ≈ 300 kB.
* R8 mit Keep-Regeln für Room/Media3; **Baseline Profile** für Kaltstart < 400 ms.
* Signierte Release-APK + `.aab`; Reproducible-Build-Hinweise für F-Droid.

## 10. Warum kein FFmpeg?

FFmpegKit wurde am 06.01.2025 eingestellt, Prebuilts von Maven/GitHub entfernt
([Hintergrund](https://hackernoon.com/androids-missing-mp3-encoder-the-problem-and-four-workarounds)).
Ein eigener LGPL-Build wäre möglich, kostet aber Pflege + APK-Größe (+8–15 MB) und bringt für
unseren Kern (MP3-Copy + ADTS-Remux + LAME) keinen Mehrwert. Deshalb: **Media3-Extraktoren +
MediaCodec + LAME**. FFmpeg bleibt Option für spätere Formate (z. B. exotische Container).

## 11. Umsetzungsstand M0 (implementiert, 2026-12-26)

Die in § 2 geplanten Kernbausteine liegen als **eigenständiges JVM-Modul**
[`core-capture/`](../core-capture/README.md) vor (Paket `app.radiograb.capture`, keine
Android-Abhängigkeit, keine Fremdbibliothek). Die Gradle-Modulnamen aus § 2 bleiben gültig —
`core-capture/` ist genau der Inhalt von `:core:capture` plus dem ID3-Teil von `:core:tagging`.

| Architektur-Baustein (§ 3) | Umsetzung | Verifikation |
|---|---|---|
| Transport (HTTP/ICY) | `IcyHttpClient` (Socket/SSL, Redirects, Zeitlimits) | lokaler `FakeHttpServer`: `ICY 200 OK`, `HTTP/1.1`, Redirect-Ketten, 404/503 |
| Sender-URL → Strom | `PlaylistResolver`, `StreamOpener` | PLS/M3U/XSPF/ASX, reine URL-Antworten, HLS-Ablehnung, Byte-Verlustfreiheit |
| Sitzung/Reconnect | `CaptureSupervisor`, `ReconnectPolicy` | Backoff, Grenzen, `stop()`-Semantik, fortlaufende `TRCK` über Abschnitte |
| Sendungserkennung | `MixDetector`, `ShowKind`, `TracklistEntry`, `TrackFlags.SHOW` | Signale/Gewichte (docs/05 § 12), Engine-Tests: Mix bleibt eine Datei, Sender wird weiter geschnitten |
| `CaptureEngine` | `CaptureEngine.run()` — blockierend, framegenau, Events, `stop()`, Sendungsmodus | End-to-End-Tests gegen deterministische ICY-Fixtures (inkl. DJ-Set-Fixture) |
| Splitter | `Mp3FrameAssembler`, `Mp3FrameHeader` | MPEG-1/2/2.5, Padding, Junk/ID3-Resync, Xing-Kopfsatz, 1-Byte-Chunks |
| ICY-Demuxing | `IcyResponseHead`, `IcyDemuxer` | exakte Trennung Audio/Metadaten, `metaint=0`, Mojibake |
| Titel-Erkennung | `StreamTitleParser` | `Artist - Title`, Key-Value, Pipe, Emoji, Confidence |
| Silence-Suche | `SilenceDetector`, `SilenceRefiner` | RMS-Schwelle, längste Stille, Rückwärtsschnitt im ±2-s-Fenster |
| Tagger | `Id3v23Writer`/`Id3v23Reader`, `TagMapper` | Roundtrip + Gegenprobe mit `mutagen` |
| Datei-Senke | `FileTrackWriter`, `TrackNaming`, `FileNameAllocator` | `.part`-Atomik, kein Überschreiben, Tagesordner |
| Tracklist-Export (M4b) | `CueSheetWriter`, `TracklistJson`, `TXXX:RADIOGRAB_TRACKLIST_COUNT` | Zeitmarken (75 fps), Cue-Kopf/Kapitel, JSON-Escaping, Selbsteintrag-Filter, Kapitelzähler im Tag, Ende-zu-Ende-Lauf (`ExportTests`) |
| Stations-Metadaten (M4, Stufe 2) | `NowPlayingConnector` (AzuraCast/Icecast/SHOUTcast/SomaFM/Custom), `ConnectorRegistry`, `NowPlayingService`, `MetadataMerge`, `HostRateLimiter` | Antwortformen je System, Quellenwahl über `listenurl`, Connector-Merken, Backoff 15→60 s, Rate-Limit pro Host, Merge-Regeln, Tag-Inhalt (`MetadataTests`) |
| `.part`-Rettung (M1) | `PartRecovery` | Toleranz-Parser, Tag aus Dateizeitstempel, `_recovered`-Ordner, kurze Reste nur aufgeräumt, `.part` erst nach Erfolg weg (`RecoveryTests`) |
| Cover-Cache (M4) | `CoverStore` | SHA-1-Dateiname, JPEG-Prüfung, 3-MB-Grenze, atomar, LRU-Ausbau, offline lesbar (`MetadataTests`) |
| Lookups (M4, Stufe 4) | `MusicBrainzClient`, `Confidence`, `Dedup` | Kandidaten-Auswahl (Score/Artist/Dauer/Release), CAA-Cover mit 404, Confidence-Formel, Dedup-Schlüssel und Qualitätswahl (`MetadataTests`) |
| Senderkatalog (M2-Vorleistung) | `RadioBrowserClient`, `HttpTextClient`, `json/Json.kt` | Suche/Paging/Query-Bau, Mirror-Failover, Rate-Limit, tolerantes Mapping, Duplikate, chunked/BOM (`CatalogTests`) |
| Nachlauf-Trennung (M4b) | `MixTailSplitter`, `TracklistEntry.silentBefore`, `TrackResult.extraFiles` | Plan-Regeln (Stille, Mindestlänge), Byte-Treue Set + Nachlauf, neue Dauer in Tag/Cue/JSON, aus/Engine-Lauf (`TailSplitTests`) |

Die **Stations-APIs** (Stufe 2 der Metadaten-Kette) sind ebenfalls implementiert — inklusive der
Zusammenführung mit dem ICY-Titel (`MetadataMerge`) und dem Weg in den ID3-Tag; die 15-s-Abfrage
selbst gehört in den Android-Dienst (M1b).

Der **Senderkatalog** (radio-browser) liegt als Vorleistung für M2 ebenfalls schon im JVM-Kern
(`app.radiograb.catalog`, inkl. eigenem JSON-Parser) — Suche, Paging, Mirror-Failover und
Duplikaterkennung sind implementiert und getestet; Cache, Favoriten und UI fehlen (Android/Room).

**Android-Hülle (M1b, angefangen).** Das Gradle-Projekt ist angelegt: `settings.gradle.kts`,
`:core-capture` (Kotlin/JVM, bindet die vorhandenen Quellen ein und führt den Selbsttest als
`coreSelfTest`-Task aus) und `:app` (Android, Compose, Media3). Gebaut und geprüft wird auf GitHub
Actions (`.github/workflows/android.yml`), weil dort JDK, Android-SDK und Netzzugang vorhanden sind;
das Debug-APK liegt als Artefakt am Lauf. In der App: Katalogsuche, `CaptureService` (`dataSync`,
Benachrichtigung mit Stop, `CaptureSupervisor` im Worker-Thread), **Live-Wiedergabe** über einen
zweiten Dienst (`PlaybackService`, `mediaPlayback` + `MediaSession`), Live-Status, eine Bibliothek mit
ExoPlayer (Titel/Künstler aus dem ID3-Tag, `MIX`/`SHOW`-Etikett), der **MediaStore-Export** nach
`Music/RadioGrab/<Datum>/` (API 29+ mit `IS_PENDING`, Legacy-Pfad mit `MediaScannerConnection`) und
Einstellungen für Schnitt/Stations-API/Cover/Ablage (Musikordner + SAF-Ordner), Favoriten und
eigene Stream-Adressen (JSON in `SharedPreferences`, bis Room kommt), Kapitel aus der Titelliste,
Mini-Leiste + Sleep-Timer und die Cover-Kette bis in den ID3-Tag. Die **Room-Datenbank** (`data/`) hält den Metadaten-Cache und den Zustand, den eine Datei nicht
tragen kann (exportiert, gehört, „prüfen“, „weiterhören“); die Dateien bleiben die Wahrheit. Der
**Sitzungsverlauf** liegt in `sessions`, die **Stille-Suche** ist über den Android-Dekoder
(`MediaCodecPcmDecoder`) angeschlossen, die Byte-Wandlung (`PcmMixdown`) prüft der Kern-Selbsttest.
Offen sind Dedup-Kandidaten und die Quarantäne.

**Noch nicht umgesetzt** (bewusst M1b/M2/M4b): SAF-Auto-Export,
AAC-/Ogg-/HLS-Pfad, Cover aus MusicBrainz/CAA (zweite Quelle), Ringpuffer für den Player,
Deduplizierung — sowie aus M4b die
die Player-Kapitel und der UI-Umschalter
„Sendung als eine Datei / in Einzeltitel zerlegen“. Der **Cue-Sheet-/JSON-Export** und die
**Nachlauf-Trennung** sind umgesetzt (`TracklistExport.kt`, `MixTailSplitter.kt`; beide von
`FileTrackWriter.finish` nach dem Schließen der Audiodaten ausgeführt). Die vollständige
Lückenliste steht in [`core-capture/README.md`](../core-capture/README.md); die Konsequenzen für die
Zeitplanung in [`docs/10-roadmap.md`](10-roadmap.md).
