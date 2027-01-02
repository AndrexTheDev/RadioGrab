# RadioGrab

Technisches Dossier: **Bau einer leistungsfähigen Android-App aus freien Komponenten, die beliebige
Internet-Radiosender aufzeichnet, Titel automatisch erkennt, taggt, nach Tag/Interpret/Album
organisiert, als MP3 ablegt, auf den PC bringt — und gleichzeitig ein vollwertiger Player ist.**

Stand: 2026-12-26 · Ziel-Plattform: Android 8.0 (API 26) … Android 17 (API 37)
Alle Dokumente sind auf Deutsch (Analyse), die App-Oberfläche selbst ist zu 100 % Englisch.

## Dokumente (Lesereihenfolge)

| # | Dokument | Inhalt |
|---|----------|--------|
| 00 | [`docs/00-executive-summary.md`](docs/00-executive-summary.md) | Ergebnis in 2 Seiten, empfohlener Stack, harte Grenzen, Aufwand |
| 01 | [`docs/01-legal-and-distribution.md`](docs/01-legal-and-distribution.md) | § 53 UrhG, BGH „Internet-Radiorecorder“, Play-Policies, F-Droid-Strategie |
| 02 | [`docs/02-architecture.md`](docs/02-architecture.md) | Modulschnitt, Datenfluss, Threading, Prozess-/Service-Landschaft, DB-Schema |
| 03 | [`docs/03-stream-capture.md`](docs/03-stream-capture.md) | ICY/SHOUTcast-Protokoll, MP3-Frame-Splitting, Silence-Suche, ADTS/HLS/Ogg |
| 04 | [`docs/04-encoding-mp3.md`](docs/04-encoding-mp3.md) | Copy-vs-Transcode, LAME im NDK, MediaCodec, Bitraten, Rechenbudget |
| 05 | [`docs/05-metadata-and-tagging.md`](docs/05-metadata-and-tagging.md) | Titel-Parsing, Stations-APIs, MusicBrainz/CAA/Deezer, ID3v2.3, Cover, Fingerprinting |
| 06 | [`docs/06-background-execution.md`](docs/06-background-execution.md) | FGS-Typen 14–17, dataSync-6-h-Limit, UIDT-Jobs, Doze, Alarme, Akku |
| 07 | [`docs/07-storage-and-pc-sync.md`](docs/07-storage-and-pc-sync.md) | MediaStore/SAF, Ordnerstruktur, LAN-Server, WebDAV/Syncthing, Backup |
| 08 | [`docs/08-player-and-ui.md`](docs/08-player-and-ui.md) | Media3-Player, MediaSession, Screens, English-Copy, A11y |
| 09 | [`docs/09-components-and-licenses.md`](docs/09-components-and-licenses.md) | Komponenten-Matrix mit Lizenzen, Fallstricke (LAME, FFmpeg, iTunes) |
| 10 | [`docs/10-roadmap.md`](docs/10-roadmap.md) | Meilensteine inkl. **M4b DJ-Mixe/Sendungen**, Akzeptanzkriterien, Schätzung |
| 11 | [`docs/11-quality-risks-testing.md`](docs/11-quality-risks-testing.md) | Teststrategie, Messmethoden, Risiko-Register |
| 12 | [`docs/12-code-skeletons.md`](docs/12-code-skeletons.md) | Kopierfähige Kotlin-Skelette (ICY-Reader, Splitter, ID3, MediaStore, Service) |
| 13 | [`docs/13-sources.md`](docs/13-sources.md) | Quellenverzeichnis (Plattform, APIs, Recht, Vergleichsprojekte) |
| — | [`docs/adr.md`](docs/adr.md) | 12 Architektur-Entscheidungen im ADR-Kurzformat |
| — | [`core-capture/`](core-capture/README.md) | **Implementierter Aufnahme-Kern (M0)**: ICY-Demuxer, MP3-Frame-Splitter, Stille-Verfeinerung, ID3v2.3-Writer, Dateibenennung — 233 Tests grün |

## Implementierungsstand

Das Dossier ist nicht nur Papier: der riskanteste Teil — **aus einem ICY-Strom korrekte, getaggte
Einzeltitel machen** — ist als reines JVM-Kotlin umgesetzt und getestet
([`core-capture/`](core-capture/README.md)):

* **Netz:** eigener HTTP/ICY-Client über `Socket`/`SSLSocket` (`ICY 200 OK` *und* `HTTP/1.x`,
  `Icy-MetaData: 1`, Weiterleitungen, Zeitlimits), Wiedergabelisten-Auflöser für
  `.pls`/`.m3u`/XSPF/ASX (HLS wird erkannt und klar abgelehnt), Stream-Erkennung ohne Byte-Verlust.
* **Sitzung:** `CaptureSupervisor` verbindet nach Abbrüchen neu (1 s → 60 s Backoff), gibt bei
  404/403/HLS sofort auf, stoppt auf Wunsch sauber (`STOPPED_BY_USER`) und führt Titel-Nummern
  über Abschnitte hinweg weiter.
* **Aufnahme:** Demuxing, Resync auf MPEG-1/2/2.5-Frames in beliebig zerschnittenen Chunks,
  ID3v1/v2-Reste und Xing-Kopfsätze werden übersprungen; Schnitte **nur auf Frame-Grenzen**, erster
  `StreamTitle` wird übernommen statt zu schneiden, optional Rücksprung in die Stille im
  ±2-s-Fenster, Sicherheitsgrenzen (45 s … 6 min) und Mitternachtsgrenze.
* **DJ-Mixe/Sendungen:** `MixDetector` unterscheidet Einzeltitel von durchgehenden Sets (Sendungsname,
  Crossfades = keine Stille am Übergang, Abstände, unverändert gemeldete Titel, Tracklist-Formate).
  Ab Konfidenz 0,6 bleibt ein Set **eine Datei** mit Titelliste (`TracklistEntry`, 3-h-Grenze statt
  6-min-Grenze, `TrackFlags.SHOW`), statt in 40 Crossfade-Schnipsel zu zerfallen — ein normaler
  Musiksender wird weiter Titel für Titel geschnitten (im Test mit/ohne Erkennung verglichen).
  Details: [`docs/05`](docs/05-metadata-and-tagging.md) § 12, Schnittfolgen [`docs/03`](docs/03-stream-capture.md) § 8,
  Meilenstein [`docs/10`](docs/10-roadmap.md) M4b.
* **Stations-Metadaten (Stufe 2):** AzuraCast, Icecast, SHOUTcast, SomaFM und frei konfigurierbares
  JSON werden abgefragt und mit dem ICY-Titel zusammengeführt — die API gewinnt, wenn sie Artist
  *und* Titel kennt, sie liefert Album/Cover/Dauer, ICY füllt nur Lücken. Die Werte landen im Tag
  (`TALB`/`TPE1`/`TIT2`), Polling 15 s mit Backoff bis 60 s, Fair-Use-Limit pro Host.
* **Absturzfest:** Bleibt nach einem Prozess-Kill eine `.part` liegen, rettet `PartRecovery` sie beim
  nächsten Start — Frames werden tolerant neu geparst, der Tag aus dem Dateizeitstempel erzeugt, die
  Datei landet unter `_recovered/`. Kurze Reste werden nur aufgeräumt, nie als Song ausgegeben.
* **Cover:** `CoverStore` lädt einmal (Dateiname = SHA-1 der URL), prüft JPEG-Magic, begrenzt Bild
  und Cache (LRU) und schreibt atomar — Bibliothek zeigt Cover auch offline.
* **Lookups (Stufe 4):** MusicBrainz ergänzt Album/Jahr (Score ≥ 80, Artist-Ähnlichkeit, Dauer ±10 s,
  Release-Wahl), das Cover Art Archive das Bild (404 ist der Normalfall), 1 Anfrage/s. Dazu die
  Bibliotheksregeln: Confidence-Formel („Needs review“ < 0,55) und Dedup mit Qualitätswahl
  (vollständig → Bitrate → mehr Dauer → ältere Kopie).
* **Senderkatalog:** `RadioBrowserClient` (radio-browser.info) sucht nach Name, Land, Sprache, Tag,
  Codec und Bitrate, blättert seitenweise, wechselt bei einem ausgefallenen Spiegel automatisch zum
  nächsten, hält das Fair-Use-Limit (1 Anfrage/s) ein und wirft Duplikate (gleicher Strom unter
  mehreren UUIDs) raus — mit eigenem JSON-Parser, ohne Fremdbibliothek.
* **Titelliste als Beiwerk:** Zu jeder Sendungsdatei schreibt die Senke ein Cue-Sheet
  (`TRACK 01 AUDIO` … `INDEX 01 MM:SS:FF`, 75 fps, ISO-8859-1) und eine maschinenlesbare
  `… .tracklist.json` daneben — Sprungmarken im Player, Tracklist zum Weiterverwenden; die
  Kapitelzahl steht als `TXXX:RADIOGRAB_TRACKLIST_COUNT` im Tag. Der Selbsteintrag der Sendung wird
  dabei kein Kapitel. Einzeltitel bleiben ohne Cue-Sheet.
* **Nachlauf abgetrennt:** Rutscht der erste Titel nach dem Set noch in die Mix-Datei (der Austritt
  braucht ein Gegensignal), trennt `MixTailSplitter` ihn beim Schließen wieder ab — Kriterium ist die
  gemessene Stille vor der Ansage, beide Teile bleiben byte-identisch, das Set bekommt die kürzere
  Dauer zurück.
* **Ablage:** eigener ID3v2.3-Writer (UTF-16, `TIT2/TPE1/TALB/TPE2/TYER/TRCK/TCON/COMM/TXXX/APIC`,
  64 KiB reservierter Tag-Bereich) und Dateinamen nach Vorlage
  `{yyyy-MM-dd}/{HH-mm} {station} - {artist} - {title}.mp3` mit Kollisionszähler.
* `./tools/run-selftest.sh` — 233 Tests / 842 Assertions, Exit-Code 0 bei Grün (nur JDK + `kotlinc`);
* `gradle :app:testDebugUnitTest` — App-Unit-Tests auf der JVM (JSON-Ablage, Tag-Lesen, Export-Logik);
  läuft in der CI vor dem APK-Bau;
  die Netzwerktests laufen gegen einen lokalen `FakeHttpServer` (HTTP, ICY, Redirects, 4xx/5xx,
  Listen, Verbindungsabbrüche). `./tools/run-demo.sh` — nimmt einen synthetischen Sender auf und
  zeigt Dateien, Tags und Flags.
* Gegenprobe mit echten MP3-Dateien (MPEG-1/2/2.5, ID3v1/v2, Xing) und mit **mutagen** als
  unabhängiger ID3-Referenz: Tags und Frame-Struktur werden korrekt gelesen.

Was noch fehlt, ist die Android-Hülle (Transport, Decoder-Brücke, Speicherort, Dienste) — siehe
Roadmap in [`docs/10-roadmap.md`](docs/10-roadmap.md) und die Lückenliste in
[`core-capture/README.md`](core-capture/README.md).

## Android-App (M1b, im Aufbau)

Seit dem M1b-Schnitt gibt es ein echtes Gradle-Projekt mit zwei Modulen:

```
:core-capture   Kotlin/JVM, keine Android-Abhängigkeit (Aufnahme-Kern, Katalog, Metadaten)
:app            Android-App (Compose), nutzt den Kern direkt
```

Gebaut wird **auf GitHub Actions** (`.github/workflows/android.yml`): JDK 21, Android-SDK des
Runners, Kern-Selbsttest (`gradle :core-capture:coreSelfTest`), dann `:app:assembleDebug`. Das APK
liegt als Artefakt `radiograb-debug-apk` am Lauf. Fehler werden zusätzlich als Annotation
ausgegeben, damit man sie ohne Log-Download sieht.

Was die App in diesem Schnitt kann:

* **Sender suchen** (radio-browser über den Kern), Ergebnisliste mit Name/URL, Offline-Rückfall auf
  eingebaute Beispiel-Sender.
* **Aufnehmen** über einen `dataSync`-Vordergrunddienst (`CaptureService`) mit Benachrichtigung
  (Stop-Aktion) — die Arbeit macht `CaptureSupervisor` im Worker-Thread, also derselbe Code, der
  im Kern getestet ist.
* **Favoriten & eigene URL**: Sender mit dem Stern merken; die Liste steht in Aufnahme- und
  Live-Tab ganz oben und ist **ohne Netz** da (kleines JSON in den Einstellungen, bis die
  Room-Datenbank kommt). Streams, die der Katalog nicht kennt, lassen sich als `http(s)`-Adresse
  direkt eingeben („Eigene URL“) — mit oder ohne Favoriten-Stern. Zeigt die Adresse auf eine
  **Wiedergabeliste** (`.pls`/`.m3u`/`.xspf`/`.asx`), wird sie vor dem Aufnehmen über
  `PlaylistResolver` aufgelöst; HLS (`.m3u8`) wird klar abgelehnt statt still eine Textdatei
  aufzunehmen. Ganze Senderlisten kommen über **„Liste“** herein: eine `.m3u`/`.m3u8`/`.pls`-Datei
  auswählen, die App liest Namen und Adressen (`#EXTINF`, `FileN`), überspringt Dubletten und
  relative Pfade und legt die Sender in die Favoriten — ohne Netzzugriff, ohne Konto.
* **Live hören** (`mediaPlayback`-Dienst, Media3 `MediaSessionService`): Sender aus dem Katalog
  antippen und zuhören — mit Benachrichtigung, Lockscreen- und Kopfhörertasten; läuft weiter, wenn
  die App im Hintergrund ist. Aufnehmen und Mithören sind getrennte Dienste, also gleichzeitig
  möglich. **Mini-Leiste** über der Navigation (Titel, Play/Pause, Stop), **Sleep-Timer**
  (15/30/60/90 min — die Uhr läuft im Dienst, nicht in der Oberfläche) und **Tempo** (1,25×/1,5×/2×
  für Talk-Sender, Tonhöhe bleibt gleich).
* **Im WLAN am PC**: Die Bibliothek kann einen kleinen HTTP-Server starten (`LanServer`,
  Standardport 8080) — Adresse im Browser öffnen, Dateiliste mit `Range`-Support und **„alles als
  ZIP“**, ohne Kabel, Cloud oder Konto. Läuft nur, solange die App läuft. Dazu **je Tag** ein eigenes
  ZIP und eine **M3U-Playlist** (im PC-Player öffnen, ganze Sendung am Stück) sowie
  `/manifest.json`. **Zugriffsschutz** optional:
  ein zufälliger Code steckt dann in der Adresse (oder kommt als `X-RadioGrab-Token`), ohne Code
  antwortet der Server nur mit `401`.
* **Absturz-Rettung**: bleibt nach einem Prozess-Kill oder dem Android-15-Zeitbudget (6 h) eine
  `*.part`-Datei liegen, wird sie beim nächsten Start zu einem abspielbaren Track
  (`RadioGrab/_recovered/…`); die unterbrochene Sitzung erscheint als Karte mit „Fortsetzen“.
* **Status live**: Verbindung, aktueller Titel, erkannte Sendung, fertige Dateien/Bytes.
* **Bibliothek**: Aufnahmen auflisten — Titel, Künstler und **Cover** aus dem **ID3-Tag** (nicht aus
  dem Dateinamen), Etikett `MIX`/`SHOW` bei Sendungen — abspielen/pausieren (Media3/ExoPlayer),
  exportieren, löschen, in **Android Auto** durchblättern („Zuletzt gehört“, „Alle Aufnahmen“),
  **weiterhören** an der letzten Stelle („ab 12:30“, Knopf „Von vorn“).
  **Suche** über Titel/Künstler/Sender/Dateiname und **Sortierung** (neueste, älteste, meist
  gehört, größte). **Dubletten** werden erkannt (gleicher Titel + Künstler, Versionszusätze zählen
  nicht) und die schlechtere Kopie markiert — Bitrate und geschätzte Dauer dafür kommen aus dem
  MPEG-Kopf, nicht aus dem Tag. Die Verlierer lassen sich mit „Dubletten aufräumen“ in einem Rutsch
  aus dem Bestand nehmen — nach Rückfrage, nur die markierten, und **ohne Löschen**: sie wandern
  in die Quarantäne und lassen sich zurückholen. **Gruppieren** nach Künstler,
  Album, Sender, Tag oder **Genre** (Gruppe antippen = danach gefilterte Liste; Tag und Genre sind
  auch Suchbegriffe — das Genre kommt aus `icy-genre` bzw. `TCON`).
  **Lange Aufnahmen** (Android 14+, Schalter in den Einstellungen): Statt eines
  `dataSync`-Dienstes mit 6-Stunden-Budget läuft die Aufnahme als *lange Aufnahme* (user-initiated
  Job); die Karte zeigt, welcher Weg genommen wurde, und ein nicht angenommener Job fällt sichtbar
  auf den Dienst zurück.
  **Cover-Suche bei MusicBrainz** (optional, standardmäßig aus): Wenn die Stations-API kein Bild
  liefert, sucht die App im Cover-Art-Archive — Interpret und Titel gehen dabei an einen fremden
  Dienst, deshalb ist der Schalter aus, bis du ihn einschaltest.
  **Zeitpläne** direkt aus dem Sender-Detail („Info“ → „Zeitplan“) oder in den Einstellungen, mit
  Startzeit, Dauer, Wochentagen, einmaligem Datum und **Ausnahmedaten**
  (Feiertage/Urlaub: „nicht am 25.12.2026“) — die App rät keine Feiertage, sie nimmt die Daten, die
  du einträgt.
  **Katalog-Suche mit Kurzzeit-Cache** (10 Minuten, dateibasiert): Tippfehler korrigieren oder
  zwischen Filtern wechseln kostet kein Netz; Fehlversuche werden nie gespeichert, damit ein kurzer
  Ausfall nicht nachwirkt.
  **Sender-Detail** („Info“): Codec, Bitrate, HLS-Kennzeichnung, Land/Sprache/Tags, Aufrufe,
  Stimmen und Homepage — mit Warnung, wenn der Katalog den Sender zuletzt nicht erreicht hat.
  HLS-Sender lassen sich **live hören** (media3-HLS-Modul), aber nicht aufnehmen: Der Knopf sagt
  das („Nur live“), statt eine Aufnahme zu starten, die nur eine Fehlermeldung erzeugt.
  **Quarantäne statt Löschen**: Eine verdächtige Aufnahme lässt sich in ein eigenes Fach
  verschieben (`_quarantine/…`, Ordnerstruktur bleibt) und von dort zurückholen — Wiedergabezähler
  und Export-Zeitpunkt wandern mit.
  **Wiedergabeleiste** mit Regler, Zeitangabe und −15 s/+30 s (für Sendungen und Podcasts).
  **Tags bearbeiten**: Titel,
  Künstler und Album werden in den ID3-Tag der Datei geschrieben (Cover, Sender und Aufnahmezeit
  bleiben, Audiodaten unangetastet, Austausch atomar).
* **Zeitpläne**: „Mo–Fr 7:30 für 90 Minuten Sender X“ oder „einmalig am 31.12. um 22:00“ — Sender
  aus den Favoriten, Wochentage oder Datum, Dauer; der Wecker (`setAlarmClock`) weckt die Aufnahme auch aus dem Standby, nach der geplanten
  Zeit stoppt sie selbst. Alles landet im Verlauf, auch ein von Android blockierter Start.
* **Datenbank (Room)**: Metadaten-Cache plus Zustand je Aufnahme — schon exportiert?, wie oft
  gehört, „prüfen“ — abgeglichen mit dem Dateisystem bei jedem Aktualisieren. Dazu der
  **Verlauf der Sitzungen** („letzte Sitzungen“ im Aufnahme-Tab): Sender, Dauer, Dateien/Bytes,
  Grund — auch bei Sitzungen, die nichts geschrieben haben, und mit dem **Zeitplan** davor, wenn
  sie von einem Plan gestartet wurden („Zeitplan: Mo–Fr 07:30, 1 h 30 min · 3 Dateien …“). Die
  Dateien bleiben die Wahrheit, die Datenbank ist abgeleitet.
* **Kapitel bei Sendungen**: `…​.tracklist.json` neben der Datei wird gelesen; „Kapitel“ öffnet die
  Titelliste, ein Tipp springt an die Stelle (Setzen der Startposition, kein hörbarer Sprung).
* **Export**: jede fertige Datei geht (abschaltbar) in **zwei** mögliche Ziele, beide idempotent —
  nichts wird doppelt kopiert, die Arbeitsdatei bleibt in der App.
  * **Musikordner** `Music/RadioGrab/<Datum>/` — API 29+ über `MediaStore` mit `IS_PENDING`-Trick,
    API 26–28 in den app-eigenen Musikordner plus `MediaScannerConnection`.
  * **Eigener Ordner** (SAF, `docs/07` § 3) — einmal `Syncthing/RadioGrab` oder
    `Nextcloud/auto-upload` wählen, danach legt die App dort Tagesordner an: „Cloud ohne Cloud“,
    ohne Konto und ohne SDK.
* **Cover**: aus der Stations-API vorgeladen, auf 500 px / ≤ 48 kB verkleinert und in den ID3-Tag
  eingebettet (`APIC`) — die Bibliothek zeigt es neben dem Titel. Zu große Bilder werden
  weggelassen statt die Aufnahme zu gefährden.
* **Einstellungen**: Schnittmodus (Titel+Stille / nur Titel / feste Intervalle), „DJ-Sets als eine
  Datei“, „Nachlauf abtrennen“, „Stations-API abfragen“, „Cover einbetten“, „Ablage“ (Musikordner,
  eigener SAF-Ordner) — die Schnittregeln wirken ab der nächsten Aufnahme.

Noch nicht drin (Reihenfolge siehe `docs/10`): Alben/Künstler-Ansicht als **eigene Seite**
(die Gruppierung gibt es), QR-Code im LAN-Server (Zugriffsschutz und Tagesauslieferung sind da),
AAC/Ogg-Transcode, Sammel-Benachrichtigung für parallel laufende Aufnahmen.

## Tests

* **Kern (JVM, ohne Android):** `gradle :core-capture:coreSelfTest` — 233 Tests, 842 Zusicherungen:
  MP3/ICY-Demux, ID3-Writer und Tag-Rewriter, Playlist-Auflösung, Senderlisten-Import, Katalog-Cache,
  Quarantäne, `.part`-Reparatur, dazu die Randpfade (Einzelabruf per UUID, „Danke“-Zählung,
  Abstands-Wächter pro Host, verworfenes `abort`, `reset` im Frame-Assembler).
* **App-Logik (JVM):** `gradle :app:testDebugUnitTest` — Bibliothek (Suche, Gruppen, Filter),
  Zeitpläne samt Ausnahmedaten, LAN-Server über echte Sockets, Wahl des Aufnahme-Hosts.
  Dazu **Robolectric** (zusammen 208 Tests in 34 Klassen): Room-DAOs (Upsert, Abspielzähler, Position,
  Quarantäne-Verschiebung, Verlauf), die Einstellungen samt Klemmgrenzen, die
  Aufnahme-Benachrichtigung (Kanal, „Stop“-Broadcast, Antippen öffnet die App) und den
  Android-Auto-Baum (Media-IDs, Cover-Cache), der Musikordner-Export (API 29+ und 26–28),
  der „Fortsetzen?“-Marker nach einem Prozess-Tod, der Senderlisten-Import über SAF, die
  Verlaufs-Beschriftungen, die Cover-Verkleinerung (≤ 48 KB, ≤ 500 px), die gemerkte
  Aufnahme-Anfrage für den langen Job, die SAF-Freigabe des Zielordners, die Zeitplan-Ablage samt
  Ersetzen/Abschalten/Löschen, den Wecker (ein Alarm pro Plan, `cancel`, `armAll`), den Feuer-Pfad
  (Dienststart mit Stop-Zeit und Zeitplan-Kurzform, Abschalten einmaliger Termine, Neu-Stellen nach
  Boot/Update), das Einlesen des Aufnahmeordners samt Anzeige-Feldern und Kapiteln aus der
  Titelliste und den Aufnahmezustand, den Dienst und Oberfläche teilen.
* **Gerät (`src/androidTest`, Emulator in der CI):** 18 Tests — Compose-Smoke über die vier Bereiche,
  Navigation (Live-Tab, Bibliothek, Zeitplan-Hinweis, Tab über einen Activity-Neuaufbau), der Verlauf
  mit echtem Datenbank-Eintrag („Zeitplan: …“), die Wiederaufnahme-Karte nach einem Abbruch und vier LAN-Server-Läufe mit echtem `HttpURLConnection`
  (Datei, Manifest, Tages-M3U, ZIP, `401` ohne Code). Der Job **`instrumented`** in `.github/workflows/android.yml` bootet
  dafür einen API-34-Emulator (KVM) und zählt die Ergebnisse; er läuft bei `workflow_dispatch`,
  auf `main` und **montags 04:00 UTC** — damit die Gerätetests nicht unbemerkt verrotten.
* **Statische Prüfung:** `gradle :app:lintDebug` läuft in der CI als **Gate** — ein neuer Lint-Fehler
  macht den Lauf rot. Bestand: **0 Fehler, 0 Warnungen** (Versionshinweise sind in `app/lint.xml`
  abgeschaltet, sie hängen an fremden Releases). Was Lint beim Einbau gefunden hat — falscher
  Media3-Fehlercode, fehlender MediaBrowser-Filter, ein Dienst-Kontext im statischen Aufnahme-Runner,
  ein fehlendes App-Symbol — steht in `docs/12`.
* **Abdeckung:** `gradle :app:coverageReport` (JaCoCo) misst die Zeilenabdeckung der JVM-Tests je
  Paket; die CI meldet Kennzahl und die größten ungetesteten Klassen als Annotation. Stand: **33,6 %**
  der App-Zeilen (1402/4449) — Compose-Oberfläche eingerechnet, die auf L1 nicht erreichbar ist.
  Siehe `docs/12` für die Einordnung.
* **Statische Prüfung, zweite Schranke:** `gradle :app:detekt :core-capture:detekt` prüft die
  Kotlin-Quellen auf Korrektheit (verschluckte Ausnahmen, zu breite `catch`, falsch benutzte
  Nebenläufigkeit) und toten Code (ungenutzte Importe, private Funktionen, Parameter). Bestand:
  **0 Befunde über 92 Quelldateien**. Die Regeldatei (`config/detekt/detekt.yml`) lässt Namens- und
  Formatregeln bewusst aus, von `style` sind nur die `Unused*`-Regeln an; jeder Befund blockiert.
  Auf dem eigenen Gerät: `gradle :app:connectedDebugAndroidTest` oder `tools/device-acceptance.sh`
  (Gerät prüfen, bauen, installieren, Tests, Abnahmeliste). Was nur auf Hardware geht, steht als
  Abnahmetabelle in `docs/11` § 4b — jede Zeile dort ist derzeit noch **offen**, jetzt mit der
  Spalte „Ebene“ (was vorher schon L0–L2 abnimmt, siehe `docs/12`).

## Kurzfassung in fünf Sätzen

1. **Aufnehmen heißt nicht encodieren.** Über 90 % der relevanten Sender liefern MP3 über
   HTTP/ICY; dann werden die Audio-Bytes **unverändert** in die Zieldatei kopiert (verlustfrei,
   < 1 % CPU). Nur AAC/HE-AAC-, Ogg- und HLS-Streams brauchen eine Umkodierung (LAME im NDK).
2. **Geschnitten wird an MP3-Frames, nicht an Byte-Positionen**, und die Wahrheit über den
   Titelwechsel kommt aus dem ICY-`StreamTitle` – verfeinert durch eine Stille-Suche im
   ±2-s-Fenster (Algorithmus wie Streamripper, inklusive wählbarem Vor-/Nachlauf).
3. **Hintergrundarbeit ist der riskanteste Teil.** `dataSync`- und `mediaProcessing`-Vordergrund-
   dienste sind ab Android 15 auf **6 h pro 24 h** begrenzt; nur `mediaPlayback` ist unbegrenzt.
   Lösung: Aufnahme als *user-initiated data transfer job* (API 34+), Fallback-Kette dokumentiert.
4. **Für Tags und Cover** reichen ICY + Stations-APIs + MusicBrainz/Cover Art Archive; iTunes
   nur eingeschränkt (promotional use), Fingerprinting (Chromaprint/AcoustID) als optionale Stufe 2.
5. **Aufwand:** ~10–14 Personenwochen für einen Entwickler bis zu einer polierten v1
   (MVP in ~4 Wochen), ohne Store-Review-Iterationen.

## Lizenz, Signatur, Veröffentlichung

**Lizenz:** Apache-2.0 (`LICENSE`), Copyright 2026 AndrexTheDev; Hinweise zu eingebundenen
Komponenten und Quellen in `NOTICE`. Kein Copyleft — der Quellcode darf auch in abgewandelter Form
weitergegeben werden, solange Lizenz- und Urheberhinweise bleiben (siehe `docs/09` § 3).

**Release bauen** (Signatur kommt ausschließlich aus der Umgebung, nie aus dem Repo):

```bash
export RADIOGRAB_KEYSTORE=/pfad/zum/keystore.jks
export RADIOGRAB_KEYSTORE_PASSWORD=…
export RADIOGRAB_KEY_ALIAS=…
export RADIOGRAB_KEY_PASSWORD=…
./gradlew :app:assembleRelease      # app/build/outputs/apk/release/
```

Ohne diese Variablen entsteht ein **unsigniertes** Release-APK — das ist der Weg für F-Droid, das
selbst signiert. R8/Minify ist bewusst noch aus: Ohne Gerätetest wären Regeln für Room, Media3 und
Compose blind geraten (`docs/10`, M6).

**F-Droid:** Die Metadaten liegen unter `fastlane/metadata/android/{de-DE,en-US}/` (Titel,
Kurzbeschreibung, ausführliche Beschreibung). Was noch fehlt, steht ehrlich in `docs/10` § M6:
Signatur-Workflow mit Keystore, Lizenz-Screen in der App („Open source licenses“), A11y-Pass,
Performance-Messung.
