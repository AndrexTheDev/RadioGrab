# 11 — Qualität, Teststrategie, Risiko-Register

## 1. Testpyramide

| Ebene | Was | Werkzeug | Anteil |
|---|---|---|---|---|
| **Unit (JVM)** | `StreamTitleParser`, `Mp3Header`, JunkFilter, ID3-Writer, Dateinamen-Sanitizer, Dedup-Logik, `HttpHeaderParser`, Ringpuffer | JUnit 5, Kotest, Property-Tests | ~55 % |
| **Fixture/Integration (JVM)** | kompletter Capture-Lauf gegen `testdata/*.bin`, Golden-Files | JUnit + temporäre Ordner | ~15 % |
| **App-Unit (JVM)** | JSON-Ablage (Favoriten/Sitzungs-Marker), Tag-Lesen (`TrackTags`), Export-Ziele und Tagesordner (`RecordingExport`, `MediaStoreExport.dayFolder`) | JUnit 4, `gradle :app:testDebugUnitTest` (in der CI) | wachsend |
| **Instrumentiert (Gerät)** | **Skelett vorhanden** (`src/androidTest`: Compose-Smoke-Test über die vier Tabs, LAN-Server über echtes `HttpURLConnection`, Pfad-Guard), dazu künftig MediaStore-Export, SAF, MediaCodec/MediaMuxer, Room-Migrationen, Service-Lifecycle | AndroidX Test, Compose `ui-test-junit4` | ~20 % |
| **E2E / manuell** | echte Sender, Hintergrund, Doze, OEMs, Auto | Checkliste (Abschnitt 4) | ~10 % |

**Gerätetests in der CI:** `gradle :app:assembleDebugAndroidTest` **kompiliert** die Tests in jedem
Lauf (ohne Emulator, ohne Kosten) — dadurch verrottet der Testcode nicht unbemerkt. Ausgeführt
werden sie erst auf Hardware (`gradle :app:connectedDebugAndroidTest`). Die Reihenfolge ist Absicht:
lieber ein Test, der auf dem Gerät noch nie lief, als einer, der seit Monaten nicht mehr kompiliert.

## 2. Fixture-Korpus (das wichtigste Asset)

```
testdata/
  mp3/icy_8192_3tracks.bin           3 Titel, inkl. Werbeblock (35 s)
  mp3/icy_24576_title_changes.bin    metaint 24576, 12 Titelwechsel
  mp3/icy_with_junk.bin              ID3-Block mitten im Strom, Nullen
  mp3/icy_mono_talk.bin              Mono 64 kbit/s, kein Musikformat
  aac/icy_16384_adts.bin             ADTS + ID3-Metadaten, HE-AAC
  aac/adts_single_track.bin
  hls/playlist.m3u8 + seg0..2.ts
  ogg/stream.ogg
  expected/*.json                    erwartete Titel, Schnittzeiten, Flags
```

Regeln: Fixtures sind **klein** (< 2 MB), lizenzfrei (selbst mit Icecast/Liquidsoap erzeugt) und
mit Metadaten dokumentiert (Quelle, Bitrate, Aufnahmedatum). Sie werden im Repo versioniert, nicht
zur Laufzeit geladen.

## 3. Kritische Testfälle (Muss)

1. **Schnittgenauigkeit:** Bei einem Fixture mit bekannter Stille zwischen Titeln muss der Schnitt
   innerhalb ±150 ms um den Stillen-Mittelpunkt liegen.
2. **Nie mitten im Frame:** Jede Ausgabedatei beginnt mit einem gültigen MP3-Sync-Wort und endet
   mit einem vollständigen Frame (Property-Test über alle Fixtures).
3. **Tagesgrenze:** Aufnahme über 23:59:59 erzeugt zwei Dateien, beide korrekt in `local_day`.
4. **Zeilensalat:** `StreamTitle` mit Emojis, Umlauten, doppelt kodiertem UTF-8, 4 kB langen
   Strings, `\0`-Müll → kein Crash, sinnvoller Fallback.
5. **Netz-Chaos:** 30 s Stille im Socket, TCP-Reset, DNS-Fehler, 302-Kette, `ICY 200 OK` vs.
   `HTTP/1.0 200`, Redirect auf HTTPS.
6. **Service-Lifecycle:** `onTimeout`, `force-stop`, Prozess-Kill durch Low Memory, Reboot,
   Nutzer-„Stop all“ während Schreibvorgang.
7. **Storage:** voller Speicher, SAF-URI entzogen, MediaStore-`SecurityException`.
8. **Zeit/DST:** Wechsel Sommer-/Winterzeit, manuelle Uhrzeit-Änderung, Zeitzonenwechsel im Flug.
9. **Migrationen:** Room-Schema v1→v2 mit Daten (Room-Migration-Test mit `MigrationTestHelper`).
10. **HLS-Wiedergabe:** Das Modul `media3-exoplayer-hls` ist eingebunden, damit ExoPlayer
    `.m3u8`-Sender abspielen kann. Auf einem Gerät ungeprüft: Verhalten bei Playlists mit
    Werbe-Einschüben, bei `#EXT-X-DISCONTINUITY` und beim Umschalten zwischen Varianten. Die
    Aufnahme bleibt für HLS bewusst gesperrt (`StationQuality.recordable`).
11. **UIDT-Job-Pfad (Android 14+):** Der zweite Host der Aufnahme
    (`UserInitiatedTransferService`) ist **nicht auf einem Gerät gelaufen** — weder Start,
    Benachrichtigung (`setNotification`), Stopp durch das System noch `jobFinished`. Bekannte
    offene Fragen: Verhalten ohne `POST_NOTIFICATIONS`-Freigabe, Stopp über den Task-Manager
    (System tötet den Prozess ohne `onStopJob`) und ob das System eine Dauerstrom-Aufnahme als
    „läuft länger als nötig“ beendet. Deshalb Opt-in und sichtbare Fallback-Kette (`docs/06` § 2.2).
12. **Barrierefreiheit:** TalkBack-Durchlauf aller Hauptflows, 200 % Schriftgröße, Kontrastcheck.

### 3b. Sendungs-/Mix-Fixtures (neu)

| Fixture | Inhalt | Erwartung |
|---|---|---|
| `mix_essential.bin` | Sendungsname + 3 Ansagen ohne Stille (`Essential Mix`) | **eine** Datei, `SHOW`, ≥ 3 Zeitmarken |
| `songs_radio.bin` | 8 Ansagen, 3 min Abstand, Stille am Übergang | 8 Dateien, kein `SHOW` |
| `mix_then_songs.bin` | Set, danach Musiksender mit Stille | Sendung als eine Datei, danach Einzeltitel; landet der Folgetitel noch im Set (Austritt blockiert), trennt `MixTailSplitter` ihn ab — Set + Nachlauf byte-identisch |
| `mix_long.bin` | 3,5 h ohne Ansagewechsel | Schnitt an `showMaxTrackMs` (3 h), Teil-Dateien bleiben `SHOW` |
| `track_version.bin` | nur `(Extended Mix)`-Titel | keine Sendung (Gegenprobe) |
| `podcast.bin` | `… Podcast – Episode 42` | `SHOW`, Genre `Spoken Word` |

Messgrößen (nicht nur „läuft“): Anteil korrekt zusammengehaltener Sendungen, Fehlalarme pro 6 h
Musiksender (< 1), Zeitmarken-Genauigkeit (±2 s), Frame-Verlust (0).

Diese Fixtures laufen im JVM-Kern als `MixTests` (Erkennung) bzw. `ExportTests` (Beiwerk). Der
Export-Teil prüft ohne Dateisystem-Romantik:

| Fall | Erwartung |
|---|---|
| Zeitmarke `10 501 ms` | `INDEX 01 00:10:37` (75 fps), Rundung auf ganze Frames |
| Cue-Kopf | `REM GENRE` (`DJ Mix`/`Spoken Word`), `REM DATE`, `REM COMMENT`, `PERFORMER`, `TITLE`, `FILE "…" MP3` |
| Kapitel | fortlaufend `TRACK 01…n`, `INDEX 01` je Eintrag, Einrückung 2/4/6 Leerzeichen |
| Quoting | `"` im Titel/Interpreten wird zu `'`, Zeilenumbrüche werden entfernt (kein Cue-Bruch) |
| Selbsteintrag | Eintrag `0 ms` == Sendungsname ⇒ kein Kapitel, JSON ohne diesen Eintrag |
| Dateiname | `…​.cue` / `…​.tracklist.json` liegen neben der MP3 (`parentFile`, gleicher Stem) |
| JSON | gültig, `kind`/`show`/`startedAt` (ISO mit Offset)/`durationMs`/`tracks[]` vollständig, Sonderzeichen escapt |
| Ende-zu-Ende | Engine-Lauf gegen DJ-Set-Fixture ⇒ MP3 + `.cue` + `.tracklist.json`; Einzeltitel ⇒ nur MP3 |
| Dateiende | Zeitmarken `> durationMs` erscheinen nicht im Cue-Sheet |
| Nachlauf-Plan | nur letzter Eintrag mit `silentBefore`, ≥ 20 s, ≥ 1 Kapitel bleibt; Einträge hinter dem Dateiende zählen nicht |
| Nachlauf-Schnitt | Set-Datei + Nachlauf = exakt die geschriebenen Frames (Reihenfolge!), Set-Dauer und Kapitelzahl neu, Nachlauf ohne Cue-Sheet und ohne `RADIOGRAB_KIND` |
| Nachlauf aus | `splitShowTail = false` bzw. Einzeltitel ⇒ eine Datei, alle Kapitel bleiben |

### 3b-2. Stations-APIs (Stufe 2, M4)

| Fall | Erwartung |
|---|---|
| Icecast `source` als Objekt/Array, mehrere Streams | Quelle über `listenurl`-Host gewählt (sonst käme der Nachbarsender) |
| Icecast ohne `title` | kein Treffer (`null`), Aufnahme läuft weiter |
| SHOUTcast DNAS 1/2 | `songtitle` oben, in `streams[0]` oder `currentsong`; Fallback `/currentsong`, wenn `/stats` 404 |
| AzuraCast Liste + Einzelstation | Shortcode aus `/listen/{code}`; `elapsed`/`duration`/`played_at` ⇒ Dauer/Startzeit; ohne `now_playing` kein Treffer |
| SomaFM | Host-Erkennung, Kanal aus `…-128-mp3` |
| Custom-JSON | Pfade inkl. Array-Index, fehlender Pfad ⇒ `null` |
| Merge | API gewinnt bei Artist+Titel, ICY füllt Lücken, Album/Cover nur aus der API, ohne API `source=icy` |
| Mehrfachantwort | identischer Artist/Titel ersetzt den ICY-String nicht (`replacedIcy=false`) |
| Tag | `TALB/TPE1/TIT2` aus der API, `TPE2` folgt dem Artist, ohne API Sender als Album + `TRCK` |
| Polling | 15 s, je Fehler ×2 bis 60 s, `forget()` zurück auf 15 s |
| Rate-Limit | pro Host, Subdomain erbt, injizierte Uhr (kein echtes Warten) |
| Cover-Cache | SHA-1-Dateiname, zweiter Aufruf ohne Netzanfrage, HTML-Antwort und Überlänge verworfen, LRU räumt die älteste Datei, nach Neustart aus der Datei lesbar |
| `.part`-Rettung | abgestürzte Senke (Reservierung + Frames, letzter Frame halb) ⇒ Track mit vollständigen Frames, `_recovered/`-Ordner, Tag mit „Recovered“, `.part` weg |
| `.part`-Reste | < 1 s ⇒ nur aufgeräumt, kein Track; 0 Frames ⇒ gelöscht; zwei Reste mit gleichem Zeitstempel ⇒ Kollisionszähler, vorhandene Datei bleibt |
| MusicBrainz-Auswahl | Score < 80 oder fremder Artist ⇒ kein Treffer; Dauer ±10 s vor Score; bei Gleichstand gewinnt `Album`+`Official` gegen `Single`; Jahr aus `first-release-date` |
| MusicBrainz-Artist | „miles davis“ = „Miles Davis“, „Bjork“ = „Björk“, „Beatles“ = „The Beatles“, Levenshtein ≤ 2 nur bei kurzen Namen |
| Cover Art Archive | `thumbnails.large` → 500 px; 404 und leere ID ⇒ `null`, kein Fehler |
| Confidence | Formel exakt nachgerechnet (1,0 / 0,57 / 0,45), Schwelle 0,55, Umlaut- und Klammer-Normalisierung |
| Dedup | Versions-Zusätze zählen nicht zum Schlüssel; Reihenfolge vollständig → Bitrate → +3 s → ältere Kopie; Verlierer werden markiert, nichts gelöscht |

### 3c. Senderkatalog (M2-Vorleistung)

Alles gegen `FakeHttpServer` mit vorgegebenen Antworten — kein Netz, deterministisch:

| Fall | Erwartung |
|---|---|
| Suchergebnis (JSON-Array) | `url_resolved` gewinnt, Tags getrimmt, `countrycode` groß, `hls`/`lastcheckok` als Zahl **oder** Bool |
| Kaputter Eintrag (ohne UUID/Name/URL) | fällt einzeln raus, die Seite bleibt nutzbar |
| Query-Bau | stabile Reihenfolge (cachebar), Leerzeichen als `%20`, `hidebroken=true`, `order`/`reverse`, `limit`/`offset` am Ende |
| Mirror-Failover | 503 auf Spiegel 1 ⇒ Antwort von Spiegel 2, dieser wird gemerkt; alle kaputt ⇒ `CatalogException` mit Statuscode |
| Antwort ist HTML/kein JSON | `CatalogException`, kein Parserabbruch |
| `Transfer-Encoding: chunked`, BOM, `charset=` | Body korrekt dekodiert |
| Rate-Limit | zwischen zwei Anfragen wird die fehlende Zeit gewartet (Uhr/Sleep injiziert) |
| Duplikate | gleiche normalisierte URL erscheint einmal |
| JSON-Parser | Escapes, `\uXXXX`, Surrogatpaare (Emoji), Zahlen/Exponenten; kaputtes JSON → `JsonException` mit Offset |

### 3d. Build-Prüfung auf GitHub Actions

Der Android-Teil wird dort gebaut, wo JDK **und** Android-SDK vorhanden sind
(`.github/workflows/android.yml`):

| Stufe | Kommando | Zweck |
|---|---|---|
| Kern-Selbsttest | `gradle :core-capture:coreSelfTest` | dieselben ~170 Fälle wie `tools/run-selftest.sh`, aber im Gradle-Leben |
| App-Build | `gradle :app:assembleDebug` | Compose/Manifest/Ressourcen kompilieren, APK erzeugen |
| Artefakt | `actions/upload-artifact` | `radiograb-debug-apk` zum Installieren |
| Diagnose | `::error::`-Annotationen | Fehler ohne Log-Download sichtbar (Blob-Storage ist nicht überall erreichbar) |

Was das **nicht** ersetzt: einen Lauf auf einem Gerät (Berechtigungen, `dataSync`-Timeout,
Benachrichtigungen, Media3-Wiedergabe, Akku). Diese Punkte bleiben in der Gerätematrix (§ 4).

## 4. Manuelle Release-Checkliste (Gerätematrix)

| Gerät | Warum | L4 |
|---|---|
| Pixel (aktuelles Android 17) | Referenz für neue Restrictions |
| Samsung One UI (Android 15/16) | restriktives Batteriemanagement |
| Xiaomi/Redmi (HyperOS) | aggressives Prozess-Killing |
| Ein Gerät Android 10/11 | Legacy-Pfade (MediaStore, `SCHEDULE_EXACT_ALARM`-Vorversion) |
| Ein Low-End-Gerät (2–3 GB RAM, A53-Klasse) | Perf-Budget, Transcode-Dauer |
| Bluetooth-Headset + Android Auto (Emulator) | MediaSession, AVRCP, Auto-Metadaten |

Je Gerät: 2-h-Aufnahme Screen-off, 30-min-Radio-Streaming, Transcode 1 h, Export 200 Dateien,
Reboot-Recovery.

### 4b. Abnahme der ausgelieferten Funktionen (Gerät)

Was die CI **nicht** prüfen kann: Berechtigungen, Vordergrunddienst-Timeouts, Benachrichtigungen,
Media3-Wiedergabe, Akku — und alles, was ein Mensch beurteilen muss (TalkBack, 200 %-Schrift).
Diese Liste ist die Abnahme für den Stand „alles außer Gerät ist fertig“:

```
gradle :app:connectedDebugAndroidTest     # Compose-Smoke + LAN-Server am echten Socket
tools/device-acceptance.sh                # Gerät prüfen, bauen, installieren, Tests, Liste ausgeben
```

| # | Prüfung | Erwartung | Stand | Ebene |
|---|---|---|---|---|
| G1 | Aufnahme 20 min, Bildschirm aus | keine Lücke, Datei spielbar, Benachrichtigung zeigt den Titel | **offen** | L4 |
| G2 | Flugmodus 60 s mitten in der Aufnahme | Fortsetzung ohne zweite Datei, ein Trackresult | **offen** | L4 |
| G3 | Android 14+: „Lange Aufnahmen“ an | UIDT-Job wird angenommen, kein 6-h-Abbruch; Ablehnung fällt sichtbar auf den Dienst zurück | **offen** | L4 |
| G4 | `dataSync`-Timeout (DeviceConfig 60 s) | sauberer Stop + „Fortsetzen?“-Karte, kein Crash | **offen** (Karte und „Verwerfen“ L2-grün; der Timeout selbst nur am Gerät) | L2 + L4 |
| G5 | Zeitplan in 2 min, App geschlossen | startet ±60 s; Ausnahmedatum verhindert den Start | **offen** | L0 + L4 |
| G6 | Sender-Detail → „Zeitplan“, dann feuern lassen | Sender vorausgewählt, Eintrag erscheint in den Einstellungen; nach dem Lauf beginnt die Verlaufszeile mit „Zeitplan: …“ (auch über den UIDT-Job-Pfad) | **offen** (Verlaufszeile und gemerkte Job-Anfrage L1/L2-grün; Feuern auf Hardware) | L1 + L2 + L4 |
| G7 | Cover-Schalter **aus** | kein Netz zu `musicbrainz.org`/`coverartarchive.org` (Wireshark/`netstats`) | **offen** | L4 |
| G8 | Cover-Schalter **an**, Sender ohne API | Cover landet als `APIC` in der Datei, Suche kommt aus MusicBrainz | **offen** | L4 |
| G9 | LAN-Server + Zugriffsschutz | ohne Code `401` (auch für existierende Dateien), Adresse aus der App `200` | **offen** (Mechanik seit `53050250196` L2-grün) | L1 + L2 + L4 |
| G10 | Tagesauslieferung | `/zip/<tag>` nur dieser Tag, `/day/<tag>.m3u` spielt im PC-Player, `/manifest.json` korrekt | **offen** (ZIP/M3U/Manifest L2-grün; PC-Player bleibt Handarbeit) | L0 + L2 + L4 |
| G11 | TalkBack | Aufnahme starten/stoppen ohne Hinsehen | **offen** | L4 |
| G12 | Schriftgröße 200 % | nichts abgeschnitten in Aufnahme, Bibliothek, Einstellungen | **offen** | L4 |
| G13 | R8-Release auf dem Gerät | Start ohne Crash, Aufnahme läuft, Tags lesbar | **offen** | L4 |
| G14 | Media3-Wiedergabe 1 h Screen-off | stabil, Lockscreen-Steuerung, Anruf pausiert | **offen** | L4 |
| G15 | „Dubletten aufräumen“ im Dubletten-Filter | Bestand danach dublettenfrei, Verlierer im Fach „Quarantäne“ und per „Zurückholen“ wieder da | **offen** | L1 + L4 |

Spalte **Ebene** sagt, wer die Zeile abnimmt (`docs/12`): `L0` JVM-Kern, `L1` Robolectric/Room,
`L2` Emulator in der CI, `L4` eigenes Gerät. Wichtig: L0–L2 sind **Vorarbeit**, sie ersetzen keine
L4-Zeile — „offen“ heißt weiterhin „auf Hardware nicht gesehen“. Wo eine Zeile mehrere Ebenen nennt,
ist der mechanische Teil automatisiert und nur der Geräteteil offen.

Solange eine Zeile „offen“ ist, steht das im Freigabestand von `docs/10` — und die Prozentangaben
im README sind Schätzungen, keine Messungen.

## 5. Messmethoden (nicht schätzen, messen)

* **CPU:** `adb shell top -H -p <pid>`, Perfetto-Trace über 30 min (`cpu_freq`, `sched`).
* **Akku:** `dumpsys batterystats` + Battery Historian; Vergleich „App tot“ vs. „1 Stream“.
* **Netz:** `TrafficStats` (Bytes pro Stream), Abgleich mit `bitrate/8`.
* **Speicher:** `dumpsys meminfo <pkg>` (PSS), LeakCanary im Debug.
* **Kaltstart:** Macrobenchmark `StartupTimingMetric` mit Baseline Profile.
* **Verpasste Frames:** Recorder zählt Frames; Sollwert = `dauer * bitrate / (frame_size*8)`;
  Abweichung > 0,5 % = Warnung (Indikator für Aussetzer).

## 6. Risiko-Register

| # | Risiko | W | A | Gegenmaßnahme |
|---|---|---|---|---|
| R1 | Android-15/16/17-Limits (6 h, Background-Audio, Memory) brechen Aufnahmen | hoch | hoch | UIDT + FGS-Fallback, `onTimeout`, Session-Längen begrenzen, Selbsttest im Onboarding, intensive Gerätetests |
| R2 | Sender ohne ICY-Metadaten (viele AAC-Streams) → keine Titel | hoch | mittel | Stations-APIs (Kap. 05.3), Fallback Zeitintervall, optional Fingerprint |
| R3 | Schnitt ungenau (Crossfade, verspätete Titel) | hoch | mittel | Silence-Refinement, `xs_offset`-Setting pro Sender, manuelles Trim im Editor |
| R4 | Reconnect-Schleifen → Datenverbrauch/Akku | mittel | mittel | Backoff + Max-Versuche + `unmetered`-Default |
| R5 | Play-Store-Ablehnung (FGS/IP) | mittel | mittel | F-Droid-first, Erklärung + Demo-Video, keine sensiblen Permissions |
| R6 | Rechtsrisiko (Aufnahme/Verbreitung) | mittel | hoch | Nur privat, Disclaimer, kein Sharing, Blockliste, keine DRM-Umgehung |
| R7 | iTunes-/Deezer-Terms verletzt | mittel | mittel | MusicBrainz/CAA als Default, iTunes gar nicht |
| R8 | AcoustID-Änderung 01/2027 (User-Key) | sicher | niedrig | Opt-in, klare UI, Alternative AudD (kostenpflichtig) |
| R9 | LAME-LGPL-Verstoß | niedrig | hoch | dynamisches Linken, Quellen im Release, Lizenz-Screen, Review |
| R10 | OEM-Kills | hoch | mittel | Onboarding, Selbsttest, Doku, `ignore battery optimization`-Flow |
| R11 | Metadaten-APIs ändern sich (Sender) | mittel | niedrig | Connectoren als Daten (JSON-Regeln) statt Code, Remote-Update-fähig |
| R12 | Speicher voll bei Nachtaufnahme | mittel | mittel | Speicherwächter, Vorab-Schätzung, Auto-Delete |
| R13 | Zu große Dateien (24 h Daueraufnahme) | mittel | niedrig | Session-Limit + Tagesgrenze + Hinweis |
| R14 | Nutzer erwartet Studioqualität | hoch | niedrig | Onboarding-Text „Records exactly what the station streams“ |
| R15 | Zeitplan feuert nicht (Doze/exakte Alarme verweigert) | mittel | mittel | `setAlarmClock` + Fallback + Warnbanner in „Schedules“ |
| R16 | Media3-API-Änderungen (UnstableApi) | mittel | niedrig | Version pinnen, Upgrade-Test je Quartal |

W = Wahrscheinlichkeit, A = Auswirkung.

## 7. Offene Fragen (vor M1 zu beantworten)

1. ~~Sollen Aufnahmen **standardmäßig** in den MediaStore (sichtbar für andere Apps) oder
   app-intern bleiben?~~ **Entschieden (M1b):** beides — die **Arbeitsdatei** bleibt app-intern
   (robust, keine Rechte-Fehler bei Nacht), und jede fertige Datei wird zusätzlich nach
   `Music/RadioGrab/<Datum>/` kopiert. Standard **an**, im Ordner gleichen Namens, abschaltbar in
   den Einstellungen (`docs/07` § 2a).
2. Wird der „Auto-Recorder“ (Wunschliste) gebraucht? → rechtliche Frage, Kap. 01.6.
3. Wie viele parallele Streams sind Produktanforderung? (Default 3, Setting max 6?)
4. Soll ein Sender-Wechsel während einer laufenden Aufnahme erlaubt sein (Crossfade zwischen
   Sendern)? → v2, technisch zwei Sessions.
5. Ist die App kostenlos/open source (F-Droid) oder kommerziell? → entscheidet AcoustID/Deezer/
   iTunes-Nutzung und Play-Strategie.
