# 10 — Roadmap, Meilensteine, Akzeptanzkriterien

Annahmen: 1 Senior-Android-Entwickler (oder 2 mit halber Kapazität), 5 Tage/Woche,
Definition of Done = Code + Unit-Tests + Doku + Review.

## M0 — Fundament & Capture-Kern (1,5 Wochen)

**Ziel:** Der riskanteste Teil ist bewiesen, bevor UI existiert.

* Gradle-Setup, Version-Catalog, CI (**implementiert**: `settings.gradle.kts`, Version-Catalog,
  `:core-capture` als reines JVM-Modul mit `coreSelfTest`-Task, `:app`; CI auf GitHub Actions mit
  `assembleDebug` + Kern-Selbsttest und APK-Artefakt; **Android Lint** ist inzwischen ein Gate
  (**0 Fehler, 0 Warnungen**), `detekt`/`ktlint` stehen noch aus).
* ICY-Client (Socket/SSL, Statuszeilen `ICY`/`HTTP`, Redirects, `m3u`/`pls`).
* JunkFilter, `Mp3Header`, Frame-Splitter, `FileSink` (`.part` + atomarer Rename).
* Fixture-Korpus (Kapitel 03.7) + Golden-Tests.

**Akzeptanz:** Aus 5 Fixtures entstehen die erwarteten Dateien (Anzahl, Dauer ±0,3 s,
Byte-Gleichheit der Frame-Bereiche, korrekte `StreamTitle`-Sequenz) — **ohne** Android-Gerät.

## M1 — Aufnahme-Service & Recovery (2 Wochen)

* `RecordingService` (`dataSync`, **implementiert** als `CaptureService`: Vordergrunddienst,
  Stop-Aktion, `onTimeout` (API 35) beendet sauber). **Aufnahme-Logik ausgelagert** in
  `CaptureRunner` — derselbe Runner läuft auf Wunsch in einem **UIDT-Job**
  (`UserInitiatedTransferService`, API 34+, Schalter „Lange Aufnahmen“): kein 6-h-Budget,
  Pflicht-Benachrichtigung über `setNotification`, Anfrage in `CaptureRequest` persistent.
  Fallback-Kette sichtbar in der Aufnahmekarte („Job nicht angenommen → Vordergrunddienst“),
  Wahl als reine Funktion (`CaptureBackendTest`). **Risiko:** Der Job-Pfad ist auf keinem Gerät
  gelaufen (kein Emulator in der CI) — deshalb Opt-in, Details `docs/06` § 2.2.
* Notification (**einfacher Schnitt implementiert**: laufende Aufnahme, Stop, Titel-Spiegelung,
  `POST_NOTIFICATIONS`-Flow beim Start). **Offen:** Pause-Aktion, MediaStyle.
  **Bewusst nicht:** eine Sammel-Benachrichtigung — die App nimmt genau **eine** Aufnahme
  gleichzeitig auf (`CaptureRuntime` hält einen Runner; ein zweiter Start ist ein No-op). Zwei
  parallele Mitschnitte hätten zwei Vordergrunddienste, zwei Zeitbudgets und ein Gerät, das doppelt
  so viel Akku zieht.
* Reconnect-Backoff, Netzwerkwechsel (unmetered-Regel), Speicherwächter, Prozess-Tod-Recovery.
* `.part`-Reparatur (implementiert, JVM: `PartRecovery` + `RecoveryTests`), `_recovered`-Ordner
  (implementiert). Android-Seite (implementiert): `RecoveryViewModel` scannt beim App-Start und
  rettet Reste, `SessionMarker` erkennt „Aufnahme war aktiv“ und die Oberfläche bietet
  **Fortsetzen**/**Verwerfen**, `CaptureService.onTimeout` (API 35) beendet sauber. Offen:
  Room-Transaktion statt `SharedPreferences` und der `UIDT`-Job.

**Akzeptanz:** 2-h-Aufnahme über WLAN bei Screen-off ohne Lücke > 2 s; Flugmodus 60 s →
automatische Fortsetzung; Prozess-Kill (`adb shell am force-stop`) → nach Neustart ein
„Resume?“-Angebot, keine kaputte Datei; `dataSync`-Timeout (per DeviceConfig auf 60 s) führt zu
sauberem Stop + Resume-Hinweis, kein Crash.

## M2 — Senderkatalog & Senderverwaltung (1,5 Wochen)

* radio-browser-Client (implementiert, JVM): Suche nach Name/Land/Sprache/Tag/Codec/Bitrate,
  `hidebroken`, Paging (`offset`/`limit`, `hasMore`/`next()`), Mirror-Failover, User-Agent,
  Fair-Use-Limit 1 Anfrage/s, tolerantes Mapping, eigener JSON-Parser (`Json`) und Text-Client
  (chunked, BOM) — `RadioBrowserClient`, `CatalogTests`. **10-Minuten-Cache implementiert**
  (`CatalogCache`): dateibasiert (zeilenweises Textformat, kein JSON-Encoder im Kern), Schlüssel aus
  allen ergebnisrelevanten Filtern, TTL 10 Minuten, maximal 12 Einträge (ältester fliegt),
  abgelaufene Einträge werden schon beim Laden verworfen, **Fehlversuche werden nie gespeichert**;
  kaputte Datei wird ignoriert und beim nächsten Schreiben ersetzt. Sieben Fälle in
  `CatalogCacheTests`; `searchPage(fresh = true)` umgeht den Cache ausdrücklich.
* **Favoriten (implementiert, App):** Stern in der Senderzeile (`StationCard`), Liste ganz oben in
  Aufnahme- und Live-Tab, ohne Netz verfügbar. Ablage bewusst klein: JSON in `SharedPreferences`
  (`FavoritesViewModel`, max. 200 Sender) — die Tabelle zieht mit, sobald die Bibliothek ihre
  Room-Datenbank bekommt. **Eigene URL implementiert:** Dialog „Eigene URL“ (HTTP/HTTPS-Pflicht,
  Name optional, „als Favorit merken“) startet die Aufnahme sofort. **Playlist-Auflösung
  implementiert** (`StreamResolver`): sieht die Adresse nach Liste aus (`.pls`, `.m3u`, `.xspf`,
  `.asx`, `.txt`, ohne Pfad), werden die ersten 64 kB geholt und über den getesteten
  `PlaylistResolver` des Kerns aufgelöst; HLS wird mit klarer Meldung abgelehnt
  (`StreamResolverTest`). **Import aus Dateien implementiert:** Knopf „Liste“ liest eine
  `.m3u`/`.m3u8`/`.pls`-Datei über SAF (`StationImport`), parst sie im Kern
  (`StationPlaylistImport`: `#EXTINF`-Name, `FileN`/`TitleN`, Dubletten, Obergrenze 200, HLS wird
  erkannt und abgelehnt) und legt die Sender in die Favoriten (`FavoritesViewModel.addAll`). Sieben
  Fälle in `StationPlaylistImportTests`. **Sender-Detail implementiert:** Knopf „Info“ öffnet einen
  Dialog mit Qualitätszeile (`StationQuality`: Codec · Bitrate · HLS, „unbekannt“ ohne Angaben),
  Land/Sprache/Tags, Aufrufe/Stimmen, Homepage-Link, Warnung wenn der Katalog den Sender zuletzt
  nicht erreichte, und dem ehrlichen HLS-Hinweis. **HLS-Wiedergabe** ist jetzt möglich
  (`media3-exoplayer-hls`); der Aufnahme-Knopf heißt bei HLS-Sendern „Nur live“ und ist gesperrt,
  statt eine Aufnahme zu starten, die nur eine Fehlermeldung liefert. Sechs Fälle in
  `StationQualityTests`.
* Duplikat-Erkennung im Katalog (implementiert: `CatalogStation.dedupeKey()` normalisiert
  `url_resolved`; im UI wird sie inzwischen über `RadioBrowserClient.dedupe` genutzt).

**Akzeptanz:** Suche „jazz“ < 400 ms (warm) mit 20 Treffern; Offline-Start zeigt Favoriten;
kaputter Stream → verständliche Fehlermeldung statt Crash.

## M3 — Player (1,5 Wochen)

* `PlaybackService` (Media3, LoadControl, WakeMode) **implementiert** (`app/…/PlaybackService.kt`,
  `mediaPlayback` + `MediaSession` + `ExoPlayer`, Default-Notification, `onTaskRemoved`-Regel;
  vgl. `docs/06` § 2.1). **Mini-Leiste** über den Tabs **implementiert** (`MiniPlayer` in
  `MainActivity`, geteilter `LivePlayerViewModel`). **Player-Leiste mit Regler implementiert**
  (Bibliothek: Position/Länge werden im ViewModel nachgeführt, Sprung −15 s/+30 s, Regler schreibt
  erst beim Loslassen; Live-Radio hat weiterhin keinen Slider — ein Stream hat keine bekannte Länge).
* MediaSession-Integration **implementiert** (Lockscreen, Kopfhörer-/Bluetooth-Tasten kommen von
  Media3 mit). Android Auto: `res/xml/automotive_app_desc.xml` (`<uses name="media"/>`) und der
  Meta-Data-Eintrag im Manifest sind da. **Browsing implementiert** (`AutoLibrary` + `PlaybackService`
  als `MediaLibraryService`): im Auto erscheint „RadioGrab“ mit „Zuletzt gehört“ und „Alle Aufnahmen“
  (max. 200 Einträge, 30-Sekunden-Scan-Cache, stabile IDs ohne Pfade). **Offen:** Favoriten als
  eigener Ordner, Alphabet-Index. **Cover im Auto implementiert:** `AutoLibrary.artworkUri` legt das
  Tag-Cover einmal in `cacheDir/artwork/` ab (Dateiname aus Pfad + Größe, max. 200 Dateien, die
  ältesten fliegen raus) und hängt es als `setArtworkUri` an den Eintrag.
* **Tempo implementiert:** 1,25×/1,5×/2× über `PlaybackParameters` (Tonhöhe unverändert) —
  gedacht für Talk-Sender.
* **Sleep-Timer implementiert** (15/30/60/90 min): die Uhr läuft im `PlaybackService`
  (`Handler.postDelayed` → `player.pause()`), damit sie auch bei geschlossener App greift; die
  Oberfläche setzt sie per Intent. „Play recordings“ im **Live**-Tab (Aufnahmen im selben Player wie
  der Stream) **offen** — Aufnahmen laufen im Bibliotheks-Player, inklusive „Weiterhören“. Audio-Fokus
  und Noisy-Handling (Kopfhörer raus → Pause) **implementiert**.
* Record-and-Listen über einen Socket (Ringpuffer + `RelayDataSource`) **optional**, sonst zwei
  Verbindungen (dokumentiert).

**Akzeptanz:** Wiedergabe läuft 1 h bei Screen-off stabil; Lockscreen-Steuerung funktioniert;
eingehender Anruf pausiert und setzt fort; „Skip back 30 s“ funktioniert im Live-Radio.

## M4 — Metadaten, Tagging, Bibliothek (2,5 Wochen)

* `StreamTitleParser` + Regeln (Kap. 05.2) — **implementiert**.
* Stations-Connectoren (implementiert, JVM): `AzuraCastConnector`, `IcecastConnector`,
  `ShoutcastConnector`, `SomaFmConnector`, `CustomJsonConnector`, dazu `ConnectorRegistry`,
  `NowPlayingService` (15 s → Backoff 60 s), `HostRateLimiter` und `MetadataMerge`; die Werte
  landen über `FileTrackWriter(nowPlaying = …)` in `TALB/TPE1/TIT2` (`MetadataTests`).
  **Offen:** Spinitron/NPR/BBC (Token/IDs), XML-Endpunkte, Cover-Download + Cache.
* MusicBrainz + CAA (implementiert, JVM): `MusicBrainzClient.search()` (Score ≥ 80, Artist-Ähnlichkeit,
  Dauer ±10 s, Release-Wahl) und `coverUrl()` (CAA, 404 = kein Cover), 1 Anfrage/s über
  `HostRateLimiter`; Cover-Download/-Cache als `CoverStore` (SHA-1-Dateiname, JPEG-Prüfung,
  3-MB-Grenze, LRU 300 MB).
* **Cover-Kette in der App (implementiert):** Vorladen beim Titelwechsel, `CoverEncoder`
  (500 px / ≤ 48 kB, JPEG-Qualität stufenweise), Einbetten als `APIC` aus dem Cache, Anzeige als
  Thumbnail in der Bibliothek; zu große Bilder werden weggelassen statt die Aufnahme zu
  gefährden (`docs/05` § 7.3). **MusicBrainz/Cover-Art-Archive implementiert** — und zwar
  **einmal**, in `MusicBrainzClient.coverFor(title, artist)`: Suche, dann die 500-px-Adresse aus dem
  Archiv. Ein erster Anlauf hatte dafür einen zweiten Client (`CoverArtLookup`) gebaut; der ist
  wieder entfallen, weil zwei Suchabfragen, zwei `User-Agent`-Konstanten und zwei Bremsen
  zwangsläufig auseinanderlaufen. Jetzt gilt: Takt über den gemeinsamen `HostRateLimiter`
  (musicbrainz.org **und** coverartarchive.org je 1 Anfrage/s), `score ≥ 80` und Artist-Ähnlichkeit
  wie bei den Tags, ohne `release` in der Antwort wird das Archiv **gar nicht** gefragt, und alle
  Fehler enden in `null` — eine Aufnahme scheitert nie an einem fehlenden Cover. In der App
  **Standard aus** (`SettingsRepository.useCoverLookup`), weil dabei Interpret und Titel das Gerät
  verlassen; als Rückfallebene hinter der Stations-API im `CaptureRunner`. Fälle in
  `MetadataTests` (Kette, kein Release ⇒ keine zweite Anfrage, leerer Titel ⇒ keine Anfrage,
  404 = kein Cover, Takt). **Offen:** Skalieren auf 600×600 als Standard (heute 500 px wegen der
  64-kB-Reserve).
* Confidence (`Confidence.score`, Formel Kap. 05 § 10) und Dedup/Qualitätswahl (`Dedup`) sind
  implementiert. **„Needs review“ implementiert** (`ReviewHeuristic`): Die Zahl aus dem Kern landet
  bewusst nicht im Tag, deshalb bewertet die Bibliothek beim Einlesen das Ergebnis (kein Tag, kein
  Titel, Titel = Sendername, weder Künstler noch Sender) und schreibt das Urteil in
  `recordings.needsReview` fort; die Liste hat einen Filter „prüfen (n)“. **Quarantäne
  implementiert** (`Quarantine` im Kern + Fach „Quarantäne (n)“ in der Bibliothek): Verschieben nach
  `_quarantine/<Datum>/…` statt Löschen, Ordnerstruktur bleibt, Namenskollisionen werden
  durchnummeriert, „Zurückholen“ ist der Gegenweg; der DAO-Pfad wird umgeschrieben, damit
  Wiedergabezähler und Export-Zeitpunkt den Umzug überleben. Sechs Kern-Fälle in
  `QuarantineTests`, Filterfall in `LibraryQueryTest`. **Offen:** Dedup-Sicht in Room.
* ID3v2.3-Writer + Padding-Trick (implementiert), Tag-Schema (implementiert), Dateinamen-Template
  (implementiert).
* **Room-Grundgerüst (implementiert):** `RecordingEntity`/`RecordingDao`/`RadioGrabDatabase` —
  Metadaten-Cache plus `exportedAtMs`, `playCount`, `lastPlayedAtMs`, `needsReview`; Abgleich mit
  dem Dateisystem bei jedem `refresh()` (`docs/07` § 1a). **Verlauf implementiert:**
  `SessionEntity`/`SessionDao` (Version 2), geschrieben vom Dienst beim Beenden, angezeigt als
  „Letzte Sitzungen“ im Aufnahme-Tab (`SessionsViewModel`, `prune` bei 200 Zeilen).
  **Weiterhören implementiert** (`ResumePolicy`, DB-Version 3 mit `positionMs`): Position wird bei
  Pause/Stopp/Wechsel/Löschen gesichert, unter 30 s und am Ende der Datei bewusst nicht fortgesetzt,
  „Von vorn“ als Gegenknopf.
  **Suche + Sortierung implementiert** (`LibraryQuery`, `LibraryQueryTest`): Volltext über Titel,
  Künstler, Sender, Sendungstitel und Dateiname (mehrere Wörter = UND), Sortierung Neueste/Älteste/
  Gespielt/Größte; die Regel ist rein und wandert später unverändert in `RecordingDao`.
  **Gruppierung implementiert** (`LibraryQuery.groups`): Künstler/Alben/Sender als Übersichtskarten
  mit Anzahl; ein Tipp setzt die Gruppe als Suchbegriff (eine Filterlogik, nicht zwei).
  **Tag-Edit implementiert** (`TagRewriter` im Kern + Dialog in der Bibliothek): neuer ID3v2.3-Tag
  wird in eine temporäre Datei geschrieben, Audiolänge geprüft, atomar ausgetauscht, ursprüngliche
  Änderungszeit zurückgesetzt (sonst würde die Aufnahme in der Sortierung „neu“); Cover, Sender und
  Stream-URL bleiben erhalten (`TagRewriter`-Fälle in `WriterTests`, `TrackTags.Tags` um
  `streamUrl`/`rawTitle` erweitert). **Tagesansicht implementiert:** Gruppierung „Tage“ mit
  chronologischer Reihenfolge; der Tag („26.12.2026“) ist gleichzeitig Suchbegriff, damit „n
  anzeigen“ die Aufnahmen dieses Tages zeigt (`LibraryQueryTest`). **Genres implementiert:** eigene
  Achse in der Gruppierung; die Quelle ist ehrlich benannt — `icy-genre` des Senders wandert als
  `TCON` in Einzeltitel (`TrackInfo.stationGenre`, `TagMapper`), Sendungen behalten „Spoken
  Word“/„DJ Mix“, ohne Header bleibt das Genre leer („Ohne Genre“). Die Gruppen-Beschriftung ist
  gleichzeitig Suchbegriff. **Tages-Manifest und M3U implementiert** (`DayExport` + Routen im
  LAN-Server, siehe M5): `/manifest.json` zählt Tage/Dateien/Bytes, `/day/<tag>.m3u` liefert eine
  Playlist mit absoluten Adressen. **Offen:** „Needs review“ füllen (Confidence).
* **Dubletten implementiert** (`DuplicateScan` + `Mp3Probe`): Die Regel war fertig (`Dedup` im
  Kern), es fehlten Bitrate und Dauer — die stehen im MPEG-Frame-Kopf und werden beim Einlesen
  gelesen (erste 16 kB, ID3v2-Tag wird anhand seiner Größe übersprungen). Ergebnis: Etikett
  „Duplikat“ in der Zeile und Filter „Dubletten (n)“ mit der Anzahl betroffener Kopien
  (`DuplicateScanTest`: Bitrate gewinnt, Versionszusatz zählt nicht, abgebrochene Kopie verliert,
  Gleichstand → ältere Aufnahme). **„Keep best copy“ implementiert:** im Dubletten-Filter
  verschiebt ein Knopf (mit Rückfrage) alle markierten Verlierer in die **Quarantäne** — gelöscht
  wird nichts. Dieselbe Begründung wie beim Einzel-Löschen: hier entscheidet eine Maschine über
  Dateien (Bitrate, Dauer, Alter), und genau da irrt sie sich am ehesten; der Bestand ist danach
  dublettenfrei, die Verlierer sind mit „Zurückholen“ wieder da. Danach wird neu eingelesen (keine
  nachgebaute Bewertung) und ein laufender Player auf einer verschobenen Datei gestoppt.
  Die Zusammensetzung „Regel + Umzug“ ist in `DuplicateCleanupTest` festgenagelt. **Quarantäne statt Löschen
  implementiert** (siehe oben). **Bewusst nicht:** eine Dedup-Tabelle in Room — die Bewertung
  hängt an Bitrate und Dauer **im Dateikopf**; eine gespeicherte Entscheidung würde still veralten,
  sobald eine Datei ersetzt oder von außen kopiert wird. Die Regel rechnet deshalb bei jeder
  Aktualisierung neu (die Dateien bleiben die Wahrheit).
* Datei-Bibliothek ohne Room (**implementiert**): Dateisystem als Wahrheit, Tags werden beim
  Einlesen zurückgelesen (`TrackTags` → `Id3v23Reader`), Anzeige von Titel/Künstler/Sender und
  `MIX`/`SHOW`, Abspielen/Pause/Löschen, Export einzeln und für alle.

**Akzeptanz:** 30 zufällige Sender → ≥ 80 % der Tracks haben Artist **und** Title, ≥ 50 % ein
Album; Cover-Rate ≥ 60 % bei Musiksendern; kein Track bricht wegen eines Lookup-Fehlers ab;
offline aufgenommene Tracks werden nachträglich getaggt, sobald WLAN da ist.

## M4b — DJ-Mixe & Sendungen (1 Woche)

**Ziel:** Komplette DJ-Sets, Mix-Shows und Podcasts werden als **eine** Datei mit Titelliste
behandelt — nicht in 40 Schnipsel zerlegt. Signale/Gewichte: Kap. 05 § 12, Schnittfolgen: Kap. 03 § 8.

* `MixDetector` (implementiert, JVM): Signale aus `StreamTitle`, Übergängen (Stille ja/nein),
  Abständen, Tracklist-Format; Gewichte + Schwellen + erklärende `signals`.
* Engine-Integration (implementiert): `TrackFlags.SHOW`, `TracklistEntry`, `showMaxTrackMs`,
  Austritt nur mit positivem Gegenbeweis, `CaptureEvent.ShowDetected`.
* **Cue-Sheet + Tracklist-Export** (implementiert, JVM): `…​.cue` (`INDEX 01`, 75 fps, ISO-8859-1)
  und `…​.tracklist.json` je Sendung — geschrieben von der Datei-Senke nach dem Umbenennen, nur für
  `SHOW`-Dateien; der Sendungs-Selbsteintrag wird kein Kapitel, Einträge hinter dem Dateiende fallen
  weg (`TracklistExport.kt`, `ExportTests`); die Kapitelzahl steht zusätzlich in
  `TXXX:RADIOGRAB_TRACKLIST_COUNT`. **Kapitel im Player (implementiert, App):** die Bibliothek liest
  `…​.tracklist.json`, zeigt die Kapitelzahl und öffnet die Titelliste; ein Tipp setzt
  `MediaItem(…, startPositionMs)` und springt damit an die Stelle. Offen: eigene Detailseite,
  „Export cue sheet“ aus der App, Kapitel in der Live-Wiedergabe.
* **Post-Processing „Trennung des Nachlaufs“** (implementiert, JVM): `MixTailSplitter` trennt den
  letzten Eintrag mit Stille davor (≥ 20 s) beim Schließen ab — neue Datei, gleiche Bytes, Set-Datei
  mit korrigierter Dauer und Kapitelzahl; aus per `splitShowTail = false` (`TailSplitTests`).
* **Stille-Suche angebunden (implementiert):** `MediaCodecPcmDecoder` (Android, MP3 → PCM) +
  `PcmMixdown` (Kern, im Selbsttest geprüft: Stereo→Mono-Mittelwert, Vorzeichen, halbe Frames).
  Aktiv nur im Modus „Titel + Stille“; ein Gerät ohne MP3-Dekoder fällt still auf den
  Metadaten-Schnitt zurück. **`prepad`/`postpad` implementiert** (`SplitPolicy.silencePrepadMs`/
  `silencePostpadMs`, Einstellungen → „Stille-Suche“, Kern-Test prüft Verschiebung und Klemmen).
  Offen: Messung auf echten Geräten (CPU pro Titelwechsel).
* **Sonderfälle**: Sendung endet am Tagesende; Sender liefert keine Metadaten (bleibt
  `FIXED_INTERVAL` + Hinweis im UI); Sendername wechselt mitten im Set.
* UI: Umschalter „Shows & mixes als eine Datei (empfohlen) / in Einzeltitel zerlegen“
  (**implementiert** in den Einstellungen, samt „Nachlauf abtrennen“), Anzeige der erkannten
  Signale („Why is this one file?“) und Badge `MIX`/`SHOW` in der Bibliothek (**implementiert**:
  `LibraryViewModel.Entry.kindLabel` aus `TrackTags.kind`, gerendert in der Listenzeile).
* Akzeptanz-Messung: 10 echte Mix-Sendungen aufnehmen → ≥ 8 als **eine** Datei erkannt, keine
  Sendung zerlegt, ≤ 1 Fehlalarm bei einem normalen Musiksender über 6 h; Titelliste enthält
  ≥ 90 % der angesagten Titel mit Zeitmarke ±2 s.

**Akzeptanz:** Ein 2-Stunden-Set ergibt genau eine abspielbare Datei mit ≥ 20 Kapiteln; ein
Musiksender über 6 h ergibt weiterhin Einzeltitel (kein `SHOW`-Flag); Abschalten der Erkennung
liefert exakt das alte Verhalten.

## M5 — Zeitpläne, Export, Transcode, Feinschliff (2 Wochen)

* **Zeitpläne implementiert** (`schedule/`): Sender aus den Favoriten, Startzeit, Dauer
  (5–720 min), Wochentage (keine Auswahl = täglich), mehrere Pläne parallel; `setAlarmClock` mit
  `SCHEDULE_EXACT_ALARM`-Flow (Fallback `setAndAllowWhileIdle` + Hinweis in den Einstellungen),
  Boot-/Update-Rebuild (`ScheduleReceiver`), Aufnahmeende nach der geplanten Dauer
  (`CaptureService` `stopAfterMs`, Grund „Zeitplan beendet“ im Verlauf), Startblockade landet als
  Verlaufseintrag statt im Nichts. Logik getestet (`ScheduleTest`: Wochentage, „heute vorbei“,
  Mitternacht, JSON, Normalisierung). **Einmalige Termine implementiert** (`Schedule.onceDate`):
  Datum im Dialog („TT.MM.JJJJ“, ISO erlaubt), der Plan schaltet sich nach dem Lauf selbst ab
  (Wecker weg, Zeile bleibt als „aus“ sichtbar) und ignoriert dabei bewusst die Wochentage
  (`ScheduleTest`). **Ausnahmedaten implementiert** (`Schedule.skipDates`): Feiertage/Urlaub als
  Liste von Daten, im Dialog kommagetrennt (ungültige Eingabe blockiert „Anlegen“, statt still
  verschluckt zu werden); die Zeitrechnung überspringt sie und schaut dafür zwei Wochen voraus,
  damit eine Woche Urlaub den Plan nicht abschaltet. Fällt ein einmaliger Termin auf einen
  Ausnahmetag, gibt es **keinen** Ersatztermin (der Nutzer hat genau diesen Tag gemeint). Vier neue
  Fälle in `ScheduleTest`, Anzeige als „außer 25.12.2026“ in der Zeile. **Zeitplan aus dem
  Sender-Detail implementiert:** Der Dialog liegt jetzt in `schedule/ScheduleDialog` (von
  Einstellungen **und** Sender-Detail genutzt, mit vorausgewähltem Sender); die Eingabeprüfung ist
  als reine Funktion `ScheduleInput` herausgezogen und in `ScheduleInputTest` festgenagelt (Uhrzeit,
  deutsches/ISO-Datum, laufendes Jahr, unmögliche Daten, Liste mit einem Fehler = ungültig).
  **Zeitplan → Verlauf implementiert:** Beim Feuern wandert die Kurzform des Plans
  (`Schedule.sessionLabel`: „Mo–Fr 07:30, 1 h 30 min“) durch `CaptureRuntime` → `CaptureService`
  bzw. `CaptureRequest` (Job-Pfad) → `CaptureRunner` und landet als `sessions.scheduleLabel` (DB
  Version 4) im Verlauf; die Zeile beginnt dann mit „Zeitplan: …“ (`SessionSummary`, Test in
  `SessionSummaryTest`, Plan-Text in `ScheduleTest`). Bewusst **Text statt Plan-ID**: der Verlauf
  bleibt lesbar, wenn der Plan gelöscht wird. Ein von Hand gestarteter Mitschnitt trägt keinen
  Hinweis. **Bewusst nicht:** eingebauter Feiertagskalender (je Region falsch).
* MediaStore-Export (**implementiert**: `MediaStoreExport.kt`, `IS_PENDING` auf API 29+, Legacy-Weg
  für 26–28, idempotent, `docs/07` § 2a), SAF-Auto-Export (**implementiert**: `SafExport.kt` +
  `RecordingExport`, `docs/07` § 3), LAN-HTTP-Server (**implementiert**: `LanServer`, `Range`,
  Dateiliste, `docs/07` § 2b), ZIP-Download (`ZipExport`: `/zip`, Grenzen 2 000 Dateien / 2 GB,
  `ZipExportTest`), **Zugriffsschutz** (Code aus `LanAccess`, `?t=` oder Kopfzeile
  `X-RadioGrab-Token`, `401` vor der Pfadauflösung, Schalter „Freigabe im WLAN“; Fälle in
  `LanAccessTest`, `LanServerTest`, `LanServerHttpTest`), **ZIP je Tag + M3U je Tag + Manifest**
  (`DayExport`: `/zip/<tag>`, `/day/<tag>.m3u`, `/manifest.json`, Tagesliste auf der Startseite,
  unbekannter Tag = `404`; `DayExportTest` + Socket-Fälle in `LanServerHttpTest`); **offen**:
  QR-Code), „Open on computer“ (implementiert als Adressanzeige in der Bibliothek).
* AAC→M4A-Remux; optional MP3-Transcode (`mediaProcessing`), WorkManager-Queue.
* Onboarding, Batterie-Selbsttest, Fehlertexte, A11y-Pass (TalkBack, 200 % Font), Dark/Pure-Black.

**Abnahme:** Die Geräteprüfungen stehen als Tabelle in `docs/11` § 4b (G1–G14) und sind der
verbleibende Engpass; `tools/device-acceptance.sh` fährt sie der Reihe nach an.

**Akzeptanz:** Schedule „Mo–Fr 20:00–22:00 Sender X“ startet innerhalb ±60 s, auch nach Reboot;
Export 200 Dateien < 30 s; Transcode 1 h AAC → MP3 < 8 min am Ladegerät; TalkBack kann eine
Aufnahme starten und stoppen ohne Sicht.

## M6 — Release-Vorbereitung (1,5 Wochen + Puffer)

* **App-Symbol implementiert:** `res/drawable/ic_launcher.xml` (Vektor: Punkt zwischen zwei Wellen)
  — vorher hatte die App **kein** Icon (`MissingApplicationIcon`); F-Droid verlangt eins.
* **Lizenz + Metadaten implementiert:** `LICENSE` (Apache-2.0), `NOTICE` (eingebundene
  Komponenten, radio-browser/MusicBrainz-Attribution, Marken-Hinweis), F-Droid-Metadaten unter
  `fastlane/metadata/android/{de-DE,en-US}/`.
* **Signatur implementiert:** `signingConfigs.release` liest `RADIOGRAB_KEYSTORE*` aus der
  Umgebung; ohne Keystore entsteht ein unsigniertes APK (F-Droid-Weg). CI baut jetzt zusätzlich
  `:app:assembleRelease`, damit die Release-Konfiguration nicht unbemerkt kaputtgeht.
* **Dark Mode implementiert:** `values-night/themes.xml` (Fenster-Theme) plus
  `darkColorScheme()`/`lightColorScheme()` nach Systemeinstellung.
* **„Über“ implementiert:** Version, Apache-2.0-Volltext (aus Assets), Quellen/Komponenten und
  Datenschutz-Kurzfassung in der App (`AboutInfo`, Dialoge in den Einstellungen).
* **A11y ausgebaut (ohne Gerät):** Cover-Beschreibungen („Cover von …“), `heading()` für
  Abschnittstitel (Einstellungen) und den Aufnahmestatus, benannter Positionsregler,
  `FlowRow` in der Wiedergabeleiste (200 %-Schrift bricht um statt abzuschneiden). **Offen und nur
  am Gerät prüfbar:** kompletter TalkBack-Durchlauf, 200 %-Schrift aller Ansichten,
  Fokus-Reihenfolge, Kontrastmessung.
* **Gerätenahe Tests in der CI implementiert (`docs/12`):** eigener Job `instrumented` mit
  API-34-Emulator (KVM), montags per Cron; **18 Gerätetests** (Compose-Smoke, Navigation inkl.
  Activity-Neuaufbau, Verlauf mit echtem DB-Eintrag, Wiederaufnahme-Karte, LAN-Server inkl.
  Tagesauslieferung und Zugriffsschutz) und **165 JVM-Tests**, davon ein Robolectric-Block für Room,
  Einstellungen, Benachrichtigung, Auto-Baum, Musikordner-Export, Prozess-Tod-Marker,
  Senderlisten-Import, Verlaufstexte und Cover. **Offen:** die Hardware-Abnahme G1–G15.
* R8/Minify bleibt aus, bis ein Gerätetest die Regeln belegen kann.

* Perf-Budget-Messung (Kap. 06.7) auf 3 Geräteklassen, Baseline Profile.
* F-Droid-Metadaten, signierte APK, Release Notes, Datenschutz/Impressum, Lizenz-Screen.
* Optional Play: FGS-Erklärung + Demo-Video, Data-Safety-Formular.
* Beta mit 10–20 Nutzern (F-Droid-Repo oder APK), Crash-frei > 99,5 %.

## Abhängigkeiten / kritischer Pfad

```
M0 ──► M1 ──► M5(Schedules/Export)
        │
        └──► M4 ──► M4b (Mixe/Sendungen)
              ▲
              └── M2
        M3 unabhängig (parallel möglich)
```

`M4b` setzt auf der Streaming-/Signallogik aus M0/M4 auf; der Kern (`MixDetector`) ist bereits
implementiert und getestet, ebenso die Engine-Integration, der Cue-/JSON-Export, die
Player-Kapitel (`…​.tracklist.json` → Sprung an die Stelle) und der UI-Umschalter in den
Einstellungen. Offen bleibt nur die Feldmessung (Erkennungsquote auf echten Sendungen, siehe
`docs/11` § 4b).

## Was bewusst in v2 wandert

* Chromaprint/AcoustID-Fallback (Opt-in) + Onboarding für den User-Key.
* WebDAV-Server, SFTP-Export, Google-Drive-Export.
* Auto-Recorder „nimm alles auf, was ich noch nicht habe“ (rechtlich zu prüfen, Kap. 01.6).
* Ogg/Opus-Transcode, Loudness-Normalisierung/ReplayGain.
* Widgets, Wear-OS-Companion, Tablet-Zwei-Spalten-Layout.

## Schätzrisiken

| Risiko | Aufschlag |
|---|---|
| Play-Review-Schleifen (FGS/IP) | +1–2 Wochen |
| OEM-Spezifika (Xiaomi/Oppo/Samsung) | +0,5–1 Woche Test/Workarounds |
| HLS-Sonderfälle (Token, Diskontinuitäten) | +0,5 Woche |
| Metadaten-Connector-Pflege (Sender ändern APIs) | dauerhaft ~1 Tag/Monat |
| Fehlerkennung „Sendung“ (Mix bleibt Schnipsel / Sender wird Riesendatei) | +0,5 Woche Tuning an echten Sendern (10 Aufnahmen), Opt-out im UI als Netz |
