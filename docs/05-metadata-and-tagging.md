# 05 — Metadaten, Tagging, Cover

Ziel: aus einem Stream-Titel wie `"Miles Davis - So What (Remastered)"` einen Datensatz
`Artist=Miles Davis, Title=So What, Album=Kind of Blue, Year=1959, Cover=<JPEG>` machen — mit
nachvollziehbarer Confidence und ohne den Recorder je zu blockieren.

## 1. Quellen-Hierarchie (mit Confidence)

| Stufe | Quelle | Liefert | Confidence | Kosten |
|---|---|---|---|---|
| 1 | ICY `StreamTitle` | Artist, Title (Rohformat) | 0,55–0,90 (nach Parsing) | 0 |
| 2 | Stations-API (JSON/XML) | Artist, Title, **Album**, Dauer, Cover-URL | 0,90–0,98 | 1 Request/15–20 s |
| 3 | Embedded ID3 im Stream (AAC-Sender) | Artist, Title, Album, Cover (!) | 0,95 | 0 |
| 4 | MusicBrainz (artist+title) | Album, Year, MBIDs | 0,80–0,95 (Score) | 1 req/s |
| 5 | Cover Art Archive / Deezer | Cover 500–1000 px | – | frei |
| 6 | AcoustID (Chromaprint-Fingerprint) | Recording-MBID → Album | 0,85 | Opt-in, 3 req/s |
| 7 | Nutzer-Edit | alles | 1,0 | – |

Regel: **die höchste verfügbare Stufe gewinnt**, niedrigere Stufen füllen nur Lücken. Alles wird
mit `source` und `confidence` gespeichert, damit die Bibliothek „Low confidence“ filtern kann.

## 2. Stufe 1: `StreamTitle` parsen

Rohformen aus der Praxis:

```
"Miles Davis - So What"
"ARTIST: Miles Davis  TITLE: So What"          (manche Automationen)
"Now playing: Miles Davis – So What (Remastered)"
"Bill Evans & Tony Bennett - Waltz for Debby"
"Depeche Mode - Personal Jesus (2006 Remaster) [Live]"
"https://example.com/song/1234"                (böse Überraschung)
"Werder Bremen gegen Bayern"                   (Talk, kein Musikformat)
```

Parser-Regeln (in dieser Reihenfolge):

1. Trimmen, Nullbytes entfernen, Unicode NFC, Mehrfach-Leerzeichen kollabieren, mojibake-Reparatur
   (UTF-8-doppelt-kodiert erkennen).
2. Key-Value-Form erkennen: `ARTIST:`/`TITLE:`/`SONG:` → direkt zuordnen.
3. Trenner-Suche mit Priorität `" - "` `" – "` `" — "` `" | "`; der **letzte** Trenner ist der
   wahrscheinliche Artist/Titel-Trenner (Interpreten enthalten oft „-“, Titel selten).
4. Präfixe entfernen (`Now playing:`, `On air:`, Sendername + `:`).
5. Suffixe nicht abschneiden, aber separat speichern: `(...)`/`[...]` als `version`-Feld
   (nützlich fürs Matching: MusicBrainz findet „So What“ besser als „So What (Remastered)“).
6. Kein Trenner gefunden → `title = raw`, `artist = null`, Confidence 0,4.
7. URL oder komplett leer → als `unknown` markieren (dann Stufe 2/6).

```kotlin
data class ParsedTitle(val artist: String?, val title: String, val version: String?, val confidence: Double)

object StreamTitleParser {
    private val kv = Regex("""(?i)\b(artist|title|song)\s*:\s*""")
    private val seps = listOf(" - ", " – ", " — ", " | ")
    fun parse(raw: String, stationName: String?): ParsedTitle { /* siehe Regeln 1–7 */ }
}
```

## 3. Stufe 2: Stations-APIs (der größte Qualitätsgewinn)

Viele Sender liefern strukturierte Daten inklusive Album — viel besser als jedes Rate-Spiel.
Die App braucht dafür eine kleine **Connector-Bibliothek** mit Auto-Detect über URL/Hostname:

| System | Endpunkt | Felder |
|---|---|---|
| **AzuraCast** | `GET /api/nowplaying/{shortcode}` oder `…_static/{id}.json` | `now_playing.song.{artist,title,album,art}`, `elapsed`, `duration` |
| **Icecast 2.4+** | `GET /status-json.xsl` | `icestats.source.title`, `server_name`, `bitrate` |
| **SHOUTcast DNAS 2** | `GET /stats?sid=1&json=1` | `songtitle`, `servertitle` |
| **Spinitron** | `GET /api/spin?song=` (38 College-Sender) | `artist`, `song`, `release`, `label`, `image` |
| **NPR Cadence/Composer** | `GET /v1/station/{id}/playlist?…` | `track.artistName`, `track.title`, `track.albumName` |
| **Live365 / Radio.co / RadioKing / TuneGenie** | je eigene JSON-Endpunkte | Titel, teils Cover |
| **SomaFM** | `GET /songs/{channel}.json` | `title`, `artist`, `album` |
| **BBC** | `/programmes/…/playlist` | Titel/Artist |
| **Custom** | Nutzer trägt URL + Pfad-Ausdrücke ein (JSON/XML/TEXT) | frei |

Implementierung:

```kotlin
interface NowPlayingConnector {
    fun matches(host: String, streamUrl: String): Boolean
    suspend fun fetch(station: Station): NowPlaying?
}
data class NowPlaying(
    val artist: String?, val title: String?, val album: String?,
    val coverUrl: String?, val startedAtEpochMs: Long?, val durationMs: Long?)
```

* **Polling-Intervall:** 15 s (Radio-Songs sind ≥ 2 min; schneller ist Traffic-Verschwendung).
  Bei 3 parallelen Aufnahmen: 12 Requests/min — freundlich.
* **Fehler:** 5xx/Timeout → Intervall exponentiell auf 60 s erhöhen, dann zurück.
* **Abbruch:** nur während einer aktiven Aufnahme des Senders.
* **Robustheit:** JSON mit `kotlinx.serialization` + `ignoreUnknownKeys`, XML mit einem
  toleranten Pull-Parser; niemals crashen, wenn ein Feld fehlt.
* **Rechtliches:** nur öffentliche Now-Playing-Endpunkte, kein Login, keine Katalog-Scrapes,
  Rate-Limits respektieren.

### 3.1 Umsetzungsstand Stufe 2 (JVM-Kern, 2026-12-26)

Implementiert in `app.radiograb.metadata` (kein Android, keine Fremdbibliothek — JSON kommt aus
dem eigenen Parser in `app.radiograb.json`, HTTP aus dem vorhandenen Client):

| System | Zustand | Anmerkung |
|---|---|---|
| **AzuraCast** | `AzuraCastConnector` | `/api/nowplaying[/{shortcode}]`; Shortcode aus `/listen/{code}`; `artist/title/album/art` + `elapsed`/`duration`/`played_at` ⇒ `startedAtEpochMs`, `durationMs` |
| **Icecast 2.4+** | `IcecastConnector` | `/status-json.xsl`; `icestats.source` als Objekt **oder** Array; Quelle wird über `listenurl`-Host gewählt (mehrere Streams je Instanz) |
| **SHOUTcast DNAS 2** | `ShoutcastConnector` | `/stats?sid=1&json=1`, Fallback `/currentsong?…`; `songtitle` oben, in `streams[0]` oder `currentsong` |
| **SomaFM** | `SomaFmConnector` | Host-Erkennung (`somafm.com`), Kanal aus `…/groovesalad-128-mp3` ⇒ `/songs/groovesalad.json` |
| **Custom** | `CustomJsonConnector` | URL + Pfade (`data.songs.0.track.artist`) für alle Sender, die hier nicht stehen |
| Spinitron / NPR / Live365 / BBC | **offen** | brauchen Token bzw. Stations-IDs ⇒ in der App als Custom-Connector abbildbar; XML-Endpunkte folgen mit tolerantem Pull-Parser |

Drumherum:

* `ConnectorRegistry.defaults()` — Reihenfolge: erst Connectoren, deren **Host** das System verrät
  (SomaFM), dann die Probanden (AzuraCast, Icecast, SHOUTcast). `NowPlayingService` merkt sich je
  Sender den Connector, der geantwortet hat, und fragt den zuerst.
* `NowPlayingService.pollIntervalMs()` — 15 s im Normalfall, je Fehler verdoppelt bis **60 s**,
  `forget()` nach Senderwechsel.
* `HostRateLimiter` — Mindestabstand **pro Host** (`docs/05` § 11), injizierbare Uhr.
* `MetadataMerge` — die Regel aus § 1: Die API gewinnt, wenn sie Artist **und** Titel kennt; sonst
  bleibt der ICY-Interpret; Album/Cover/Dauer kommen nur von der API; nichts wird erfunden.
  `replacedIcy` unterscheidet „API sagt dasselbe“ von „API hat den Titel ersetzt“.
* **In der Aufnahme:** `FileTrackWriter(nowPlaying = { info -> … })` fragt beim Schließen der Datei
  ab und schreibt `TALB`/`TPE1`/`TIT2` aus der API — nur bei Einzeltiteln, Sendungen behalten ihren
  Sendungsnamen. Die asynchrone Poll-Schleife (15 s) gehört in den Android-Dienst (M1b), der Kern
  kennt nur den Abfragepunkt.

Noch offen (Stufe 2): Cover-Download/Cache (MediaCodec/BitmapFactory auf dem Gerät), XML-Endpunkte,
Spinitron-Token, Persistenz der `confidence` (Room).

## 4. Stufe 4: MusicBrainz + Cover Art Archive

Empfohlen als Standard-Lookup (kein Key, offene Daten, klare Regeln):

```
GET https://musicbrainz.org/ws/2/recording/?query=recording:"So What" AND artist:"Miles Davis"&fmt=json&limit=3
User-Agent: RadioGrab/1.0 ( https://example.org/radiograb )
```

Regeln (ToS): **max. 1 Request/Sekunde**, aussagekräftiger User-Agent, Caching
([Rate limiting](https://musicbrainz.org/doc/MusicBrainz_API/Rate_Limiting)).

Auswahl-Logik:
1. `score >= 80` **und** Artist-String ähnlich (normalisiert, Levenshtein ≤ 2 für kurze Namen).
2. Wenn Dauer des Mitschnitts bekannt: Kandidat mit `length` ±10 s bevorzugen.
3. Release wählen: bevorzugt `release-group` mit `primary-type=Album`, `status=Official`,
   früheste `first-release-date` → liefert `album`, `year`, `mb_release_id`.
4. Cover: `GET https://coverartarchive.org/release/{mbid}` → `images[0].thumbnails.large`
   (404 = kein Cover, **normaler** Fall). Cover Art Archive hat kein dokumentiertes Rate-Limit,
   die Bildrechte liegen aber beim Rechteinhaber — nur für private Nutzung einbetten.

Datensparsamkeit: nur Artist/Titel senden, nie Aufnahme-Dateien, nie Senderdaten.

**Umsetzungsstand (JVM-Kern):** `MusicBrainzClient` (`app.radiograb.metadata`).

* Anfrage: `GET /ws/2/recording/?query=recording:"…" AND artist:"…"&fmt=json&limit=n`, Header
  `User-Agent: RadioGrab/0.1 ( … )`, gedrosselt über [`HostRateLimiter`] (1/s).
* Auswahl (`pick`, ohne Netz testbar): `score >= 80`, Artist ähnlich (normalisiert; bei kurzen
  Namen Levenshtein ≤ 2, „The Beatles“ = „Beatles“), dann Dauer ± 10 s, dann Score, dann
  Release-Qualität (`Album`+`Official` > `Album` > `Official` > sonst; frühestes
  `first-release-date` liefert das Jahr).
* Cover: `coverartarchive.org/release/{mbid}` → `images[0].thumbnails.large` (500 px);
  **404 ist der Normalfall** und ergibt `null`, keinen Fehler.
* Kein Treffer, 5xx, kaputtes JSON ⇒ `null` — die Aufnahme läuft weiter, `album` bleibt der Sender
  (`docs/05` § 7.4).

## 5. Stufe 5b: Deezer / iTunes (Abwägung)

| API | Vorteil | Nachteil | Empfehlung |
|---|---|---|---|
| **Deezer** `api.deezer.com/search?q=` | kein Key, `album.title`, `cover_xl` (1000 px), 50 req/5 s | keine offiziellen Nutzungszusagen für Massen-Lookups → zurückhaltend cachen | optional, Default aus |
| **iTunes Search** | sehr gute Treffer, `artworkUrl100` | **~20 Calls/min** und vertraglich „promotional use“: Artwork nur neben iTunes-Badge, nicht dauerhaft speichern | **nicht** zum Einbetten von Covern nutzen |
| **Discogs** | vollständig | Token pro Nutzer nötig, 25/min unauthentifiziert | nein |
| **Spotify** | bester Katalog | OAuth, keine dauerhafte Cover-Speicherung erlaubt | nein |

Konsequenz: **MusicBrainz/CAA als Default**, Deezer als Opt-in, iTunes gar nicht (oder nur zur
Anzeige mit Badge — zusätzlicher UI-Aufwand, kein Mehrwert).

## 6. Stufe 6: Fingerprinting (optional, für Sender ohne Metadaten)

* **Chromaprint** (LGPL-2.1) + **AcoustID** (Web-Service). Chromaprint erzeugt aus 120 s Audio
  ~2,5 kB Fingerprint; AcoustID antwortet mit Recording-MBID(s) inkl. Score.
  Der Android-Port existiert als Referenz ([fpcalc-android](https://github.com/QuickLyric/fpcalc-android)).
* **Kosten/Regeln:** kostenlos für nicht-kommerzielle Nutzung, **3 Requests/s**, und ab
  **1. Januar 2027** verlangt der Lookup zusätzlich einen *User-Key*, den der Nutzer im Browser
  freischaltet ([AcoustID Web Service](https://acoustid.org/webservice)). Das ist ein zusätzlicher
  Onboarding-Schritt — deshalb **Opt-in** und nicht Default.
* **Alternative:** AudD (300 freie Requests, danach 5 USD/1000) oder ACRCloud (Angebot). Nur
  wenn ein kommerzielles Produkt geplant ist.
* **Ablauf:** alle N Minuten (Default 5) 15-s-Fenster → PCM 8 kHz mono → Fingerprint → Lookup →
  Treffer mit Score ≥ 0,8 und Dauer-Plausibilität → Titel setzen, Datei-Split an dieser Zeitachse.
* **Datenschutz:** Es geht ein Fingerprint (kein Audio) an einen Dritten → explizite Einwilligung,
  in den Settings abschaltbar, nie im Hintergrund ohne Zustimmung.

## 7. Tagging: ID3v2.3 schreiben

Warum ID3v2.3 und nicht 2.4? Maximale Kompatibilität (Windows Explorer, ältere Autoradios,
Android-MediaScanner). ID3v2.4 nur, wenn man `TDRC`/UTF-8 braucht.

### 7.1 Frame-Mapping

| Inhalt | Frame (v2.3) | Beispiel |
|---|---|---|
| Titel | `TIT2` | `So What` |
| Interpret | `TPE1` | `Miles Davis` |
| Album | `TALB` | `Kind of Blue` |
| Album-Interpret | `TPE2` | `Miles Davis` (bei Compilation: `Various Artists`) |
| Jahr | `TYER` (v2.4: `TDRC`) | `1959` |
| Track-Nr. | `TRCK` | `3/5` (Position in der Session) |
| Genre | `TCON` | `Jazz` (aus Sender-Tags) |
| Kommentar | `COMM` | `Recorded from Radio Example, 2026-12-26 13:45` |
| Sender | `TXXX` (Desc `RADIO_STATION`) | `Radio Example` |
| Stream-URL | `TXXX` (Desc `STREAM_URL`) | `http://…` |
| Roh-Titel | `TXXX` (Desc `RAW_STREAM_TITLE`) | exakt wie gesendet |
| Sender-Homepage | `WORS` (v2.4; in v2.3 toleriert) | `https://…` |
| Cover | `APIC` | `image/jpeg`, Typ 3 (Front Cover), 600×600 |

`COMM`-Sprache `eng`, kurze Beschreibung `""`. Alles UTF-16 mit BOM (`encoding=0x01`), weil
v2.3 kein UTF-8 kennt — Umlaute und Kyrillisch funktionieren dann überall.

### 7.2 Warum ein eigener Writer statt mp3agic/jaudiotagger?

* **mp3agic** (MIT) ist gut, aber `Mp3File.save()` schreibt die **ganze Datei neu** (Tag vorne
  einfügen + Audio kopieren). Bei 8 Dateien/Minute und 5 MB ist das unnötige I/O und Strom.
* **jaudiotagger** ist LGPL (zusätzliche Lizenzpflicht) und der Android-Fork ist alt.
* Ein ID3v2.3-Writer für 6 Textframes + 1 Bildframe sind **~120 Zeilen**, vollständig testbar,
  ohne Abhängigkeit. Wir schreiben den Tag **beim Anlegen** der Datei (Header reservieren!) —
  Vorteil: keine Rewrite-Operation, und die Datei ist ab Sekunde 1 gültig.

**Reservierungs-Trick:** Beim Öffnen der Datei einen ID3v2-Header mit gepufferter Größe (z. B.
64 kB Padding) schreiben; am Ende den echten Tag hineinschreiben (gleiche oder kleinere Größe) und
Rest als Padding belassen. Kein zweiter Dateidurchlauf.

### 7.3 Cover-Handling

1. URL aus Stufe 2/3/5.
2. Download über OkHttp (max. 3 MB, `image/*`, Timeout 10 s, kein Redirect-Chain-Missbrauch).
3. Mit `BitmapFactory` (`inSampleSize`) auf max. 600×600 skalieren, JPEG q=80 → 30–60 kB.
4. Cache: `filesDir/covers/<sha1(url)>.jpg` mit LRU (max. 300 MB) und DB-Verweis.
5. Einbetten optional (`embed_cover`), sonst nur als separate Datei + MediaStore-`albumart`.
6. Kein Cover für geflaggte Ads/Jingles (spart 15 % Dateigröße bei Jingles).

**Umsetzungsstand (JVM-Kern):** `CoverStore` — Dateiname = SHA-1 der URL (`covers/<hash>.jpg`),
Download über den vorhandenen HTTP-Client mit `User-Agent` (max. 3 MB), **nur JPEG** (`FF D8`, eine
HTML-Fehlerseite wird verworfen), atomar über `.tmp` + Umbenennen, LRU-Ausbau bei 300 MB
(`lastModified`), `get()` bedient die Bibliothek auch offline.

**Umsetzungsstand (App, M4):** Die Kette läuft jetzt durch —
1. `CaptureService` lädt beim `SessionStarted`/`TrackStarted` das `NowPlaying` der Station und damit
   die Cover-URL **im Voraus** (`backgroundExecutor`, nie im Aufnahme-Thread) in den `CoverStore`.
2. `CoverEncoder` skaliert mit `BitmapFactory` (`inSampleSize`) auf max. **500 px** und senkt die
   JPEG-Qualität (85→45), bis das Bild ≤ **48 kB** ist — verkleinert wird schon beim Vorladen
   abgelegt, damit der Tag-Writer nichts rechnen muss.
3. Beim Schließen der Datei liest der `coverProvider` **nur aus dem Cache** (kein Netzverkehr im
   Aufnahme-Thread) und der Kern schreibt `APIC`. Passt das Bild nicht in die 64-kB-Reserve, wird
   der Tag **ohne** Bild gebaut — die Aufnahme geht nie verloren (`FileTrackWriter`, Test
   „zu großes Cover kostet die Aufnahme nicht“).
4. Schalter: „Cover einbetten“ (Default an) + „Stations-API abfragen“; ohne Stations-API gibt es
   keine Bild-URL (MusicBrainz/CAA als zweite Quelle bleibt offen).
5. Bibliothek: das Cover kommt aus dem `APIC`-Frame der Datei (`TrackTags`) und wird als
   Thumbnail (≤ 160 px) neben dem Titel angezeigt.

### 7.4 Wenn nichts gefunden wird

* Album unbekannt → `album = station.name` (so macht es DK1MI/radio-recorder) **oder** leer +
  `album_artist = "Various Artists"`. Default: Sender als Album, das gruppiert sinnvoll.
* Alles unbekannt → Dateiname `2026-12-26 13-45 Radio Example - unknown - 13-45.mp3`,
  Flag `low_conf`, landet im UI unter „Needs review“.

## 8. Bibliotheks- und Tageslogik

* `local_day` wird **beim Schnitt** gesetzt (nicht beim Export), DST-sicher über
  `java.time.ZonedDateTime`.
* UI-Gruppierung: **Day → Station → Track** (Standard), alternativ **Artist → Album**,
  **Genre**, **Station → Day**.
* Zusätzliche virtuelle Sammlungen: „Today“, „Last 7 days“, „Unreviewed“, „Duplicates“.
* Sortierung innerhalb eines Tages: `recorded_at` aufsteigend (Sendereihenfolge) — so lässt sich
  ein Mitschnitt wie eine Playlist hören.

## 9. Dedup und Qualitätswahl

```
normalized_key = lowercase(trim(artist)) + "|" + lowercase(trim(title_without_version))
```

* Bei gleichem Key in der DB: Qualitätsvergleich
  1. `incomplete == false` schlägt `true`
  2. höhere `bitrate` gewinnt
  3. ≥ 3 s längere Dauer gewinnt (mehr Song, weniger Schnittfehler)
  4. sonst: neuere Kopie verwerfen, Flag `duplicate`, Datei in Quarantäne (nicht löschen)
* Abschaltbar (`keep_best_copy=false`), weil bei Nachrichten/Talk die gleiche „Titel“-Zeile
  unterschiedlichen Inhalt hat.

**Umsetzungsstand (JVM-Kern):** `Dedup` — `keyOf()` (Version-Zusätze wie `(Remastered)`,
`[Extended Mix]` zählen nicht), `Copy.isBetterThan()` (vollständig → Bitrate → +3 s Dauer → ältere
Kopie) und `duplicatesOf()` (markiert die Verlierer; gelöscht wird nichts).

## 10. Confidence-Modell (Formel)

```
confidence = clamp(0.45*titleMatch + 0.25*artistMatch + 0.20*albumSource + 0.10*durationPlausibility)
```

* `titleMatch/artistMatch`: 0/0,5/1 je nach exakt/normalisiert/fehlend.
* `albumSource`: 1,0 (Stations-API/ID3) … 0,6 (MusicBrainz) … 0 (keine).
* `< 0,55` → `NEEDS_REVIEW` (UI: „Verify“-Button, ein Tap bestätigt).

**Umsetzungsstand (JVM-Kern):** `Confidence.score()` mit denselben Gewichten, `Match`
(exakt/normalisiert/fehlend), `AlbumSource` (Stations-API/ID3 = 1,0 · MusicBrainz = 0,6 ·
Sender-Annahme = 0), Ergebnis auf drei Stellen gerundet (sonst wäre „alles exakt“ 0,9999…), und
`needsReview()` mit der Schwelle 0,55.

## 11. Rate-Limiting & Offline-Fähigkeit

* Ein `HostRateLimiter` (Mindestabstand pro Host: musicbrainz 1/s, deezer 50/5 s, acoustid 3/s,
  radio-browser 1/s) sitzt **vor** jedem Client — implementiert (`app.radiograb.metadata`),
  Subdomains erben die Grenze ihres Eltern-Hosts (`api.musicbrainz.org` ⇒ 1/s).
* Alle Lookups laufen über eine persistente Queue (Room-Tabelle `meta_job`), damit ein
  Netzwechsel oder App-Tod nichts verliert. Abarbeitung im `WorkManager` mit
  `NetworkType.UNMETERED` (Default) — Tags dürfen auch später entstehen.
* Negativ-Cache: „kein Cover für diesen Key“ 30 Tage, „kein MB-Match“ 7 Tage.
* Single-Flight: gleicher Song auf 3 Sendern gleichzeitig → **ein** Lookup (Mutex per Key).

## 12. DJ-Mixe und durchgehende Sendungen

Manche Sender spielen keine Einzeltitel, sondern **komplette DJ-Sets, Mix-Shows, Podcasts oder
Live-Übertragungen aus dem Club**. Ein 2-Stunden-Set besteht aus 25–40 Titeln, die ineinander
gemischt sind. Wer jede angesagte Nummer als eigenen Track schneidet, zerstört genau das, was der
Nutzer haben will: Es entstehen 40 Schnipsel mit Crossfade-Resten, und der Übergang (die eigentliche
Kunst) ist zerschnitten. Umgekehrt darf ein normaler Musiksender nicht zur Riesendatei werden, nur
weil zwei Titel zufällig lang sind.

**Produktentscheidung:** Wird eine Sendung erkannt, entsteht **eine Datei** (der Mix) plus eine
**Titelliste mit Zeitmarken** (Tracklist/Cue-Sheet). Der Nutzer kann im Player in die Titel springen,
hat aber den Mix als Ganzes. Ein Knopf in den Einstellungen erlaubt „Sendungen trotzdem in Einzeltitel
zerlegen“ (Opt-out, weil die Automatik nie perfekt ist).

### 12.1 Signale (alle aus dem Strom, keine Cloud nötig)

| Signal | Richtung | Gewicht | Warum |
|---|---|---|---|
| Sendungs-Schlüsselwort im `StreamTitle` (`Essential Mix`, `DJ Set`, `Podcast`, `Residency`, `Takeover`, `B2B`, `Hour 1` …) | **MIX/SHOW** | +0,60 | Sender benennen ihre Sendung selbst; ein Treffer genügt |
| `Live at/from …` (kann auch ein Songtitel sein) | MIX | +0,40 | starker Hinweis, aber kein Beweis |
| **Keine Stille** an den Übergängen (Crossfades) | MIX | +0,35 | ein Set wird gemischt, ein Musiksender legt Pausen ein |
| Lange Abstände zwischen Ansagen (Median ≥ 6 min) | MIX | +0,25 | Sendungsblöcke statt 3-Minuten-Titel |
| Titel läuft ≥ 20 min unverändert | MIX | +0,30 | der Sender meldet die Sendung, nicht den Titel |
| … **ohne** jeden Übergang in dieser Zeit | MIX | +0,30 | verhält sich nicht wie ein Musiksender |
| Tracklist-Format in der Ansage (`00:12:34 Artist - Track`, `[03] …`) | MIX | +0,30 | manche Sender senden ihre eigene Titelliste |
| **Stille** zwischen den letzten Übergängen | SONGS | −0,30 | Titeltrenner; beendet eine laufende Sendung |
| ≥ 2 Stille-Übergänge in Folge | SONGS | −0,20 | sicheres Gegenzeichen |
| ≥ 6 Ansagen in 20 min | SONGS | −0,35 | normaler Musiksender |
| Track-Version im Titel (`Extended Mix`, `Club Mix`, `Remix`, `Radio Edit`) | SONGS | −0,35 | „Mix“ im Songtitel ist **kein** Set |

Summe auf 0…1 begrenzt; `score ≥ 0,6` ⇒ Sendung. Die Konfidenz ist immer ≥ 0,5, und jedes Signal wird
im Ergebnis mitgeliefert (`ShowVerdict.signals`) — die App zeigt sie im UI („Why is this one file?“)
und der Nutzer kann überstimmen.

### 12.2 Entscheidungsregeln in der Engine

1. **Eintritt** in den Sendungsmodus: bei einer Ansage mit `verdict.isShow && confidence ≥ 0,6`
   → kein Schnitt, laufende Datei wird `TrackFlags.SHOW`, Grenze wechselt von `maxTrackMs` (6 min)
   auf `showMaxTrackMs` (3 h, Sicherheitsnetz).
2. **Innerhalb** der Sendung: jede Ansage wird zur Zeitmarke (`TracklistEntry`), nicht zum Schnitt.
   Die Engine liefert `CaptureEvent.TracklistEntryAdded`.
3. **Austritt** nur mit *positivem* Gegenbeweis (Stille zwischen Titeln, viele schnelle Wechsel,
   Track-Version) **und** `showMinDurationMs` (Default 5 min) erreicht. „Kein Schlüsselwort mehr“ ist
   ausdrücklich **kein** Grund — sonst würde ein Set beim ersten Titel ohne Sendungsnamen enden.
4. **Rückwirkende Trennung** (implementiert, `MixTailSplitter`): Der erste Titel nach dem Set landet
   manchmal noch in der Mix-Datei — der Austritt braucht ein positives Gegensignal und
   `showMinDurationMs`. Beim Schließen der Datei wird der Nachlauf deshalb abgetrennt:
   Kriterium ist nicht geraten, sondern gemessen — die Engine merkt sich an jedem
   (`TracklistEntry.silentBefore`), ob davor eine **Stille** lag (Titeltrenner) statt eines
   Crossfades. Getrennt wird nur der **letzte** solche Eintrag, nur wenn er mindestens 20 s lang ist
   und mindestens ein Kapitel im Set bleibt; beide Teile bleiben byte-identisch (Schnitt auf
   Frame-Grenze, nichts wird neu encodiert). Die Mix-Datei bekommt einen neuen Tag (Dauer,
   Kapitelzahl), Cue-Sheet und JSON werden mit der kürzeren Dauer neu geschrieben, der Nachlauf ist
   ein normaler Einzeltitel ohne Cue-Sheet. Abschaltbar mit `SplitPolicy.splitShowTail = false`,
   Schwelle `showTailMinMs`.

### 12.3 Tagging einer Sendung

| Inhalt | Frame | Beispiel |
|---|---|---|
| Titel | `TIT2` | `Essential Mix - Pete Tong` (der Sendungsname, **nicht** ein Songtitel) |
| Interpret | `TPE1` | *leer* — bei einer Sendung gibt es keinen „Artist“; nicht raten |
| Album | `TALB` | Sender (wie bei Tracks) |
| Track-Nr. | `TRCK` | *leer* |
| Genre | `TCON` | `DJ Mix` (Mix) bzw. `Spoken Word` (Podcast/Wortsendung) |
| Art | `TXXX` `RADIOGRAB_KIND` | `mix` / `show` |
| Kommentar | `COMM` | `Recorded show from Radio Example on 2026-12-26 20:00 (1:58:12)` |
| Titelliste | Sidecar `…​.cue` + `…​.tracklist.json`, `TXXX:RADIOGRAB_TRACKLIST_COUNT` | 27 Einträge, `INDEX 01 mm:ss:ff`, Zähler = Kapitel |

Dateiname (Template-Erweiterung): `2026-12-26/20-00 Radio Example - Essential Mix - Pete Tong.mp3`
— die Vorlage `{station} - {artist} - {title}` bleibt, aber `{artist}` ist bei Sendungen leer und
wird nicht doppelt gesetzt. Optionaler Sammelordner `Mixes/` für Sendungen (`show_folder` in den
Einstellungen).

### 12.4 Grenzen der Automatik

* Ein **Talk-Sender** mit langen Wortstrecken sieht ähnlich aus wie eine Musiksendung; die
  Unterscheidung MIX vs. SHOW ist deshalb nur eine Genre-/Tag-Frage, nicht eine des Schnitts.
* Sender, die **gar keine** Metadaten liefern (`metaInt = 0`), können nicht erkannt werden — dort
  bleibt es beim festen Intervall (`FIXED_INTERVAL`); das ist im UI klar benannt.
* Sendungen, die der Sender selbst in „Titel pro 3 Minuten“ zerlegt (selten), werden als Einzeltitel
  aufgenommen. Kein Fehler, nur eine andere Erwartung.
* Ein einzelner langer Titel („20 min Ambient“) wird als Sendung behandelt — bewusst: das Ergebnis
  (eine Datei) ist dasselbe, das der Nutzer erwartet.

### 12.5 Umsetzungsstand (M4b, `core-capture`)

**Fertig und getestet** (JVM, ohne Android):

* `MixDetector` — Signale, Gewichte, Schwelle 0,6, erklärende `signals`, `ShowVerdict`.
* Engine — `TrackFlags.SHOW`, `TracklistEntry` je Ansage, 3-h-Grenze, Austritt nur mit positivem
  Gegenbeweis nach `showMinDurationMs`; `MixTests` vergleicht dasselbe Material mit und ohne
  Erkennung (1 Datei vs. n Dateien, gleiche Frame-Summe).
* **Export** (`TracklistExport.kt`): neben der MP3 entsteht

  ```
  20-00 Radio Example - Essential Mix - Pete Tong.mp3
  20-00 Radio Example - Essential Mix - Pete Tong.cue
  20-00 Radio Example - Essential Mix - Pete Tong.tracklist.json
  ```

  Das Cue-Sheet ist ISO-8859-1 mit CRLF (Spec-konform, damit alte Player es lesen):

  ```
  REM GENRE "DJ Mix"
  REM DATE 2026-12-26
  REM COMMENT "Recorded from Radio Example with RadioGrab"
  PERFORMER "Pete Tong"
  TITLE "Essential Mix - Pete Tong"
  FILE "20-00 Radio Example - Essential Mix - Pete Tong.mp3" MP3
    TRACK 01 AUDIO
      TITLE "Baby"
      PERFORMER "Four Tet"
      INDEX 01 00:10:37
  ```

  Regeln: `REM GENRE` ist `DJ Mix` bzw. `Spoken Word`; `PERFORMER` auf Sendungsebene ist der
  geschnittene Interpret (DJ), sonst der Sender; `TITLE` ist der Sendungsname; Zeitmarken
  `MM:SS:FF` mit **75 fps**; Anführungszeichen im Text werden zu `'`. Die JSON-Variante enthält
  `station, streamUrl, kind (mix|show|songs), show, startedAt, durationMs, tracks[]` mit
  `index/offsetMs/timecode/artist/title/raw` — bewusst von Hand geschrieben (keine
  JSON-Abhängigkeit im Kern). Dazu im Tag `TXXX:RADIOGRAB_TRACKLIST_COUNT` (Kapitelzahl, wie im
  Cue-Sheet; Einzeltitel bekommen den Frame nicht).
  **Der erste Eintrag ist kein Kapitel**, wenn er auf `0 ms` steht und dem Sendungsnamen entspricht
  (Sender melden die Sendung selbst als laufenden Titel); Einträge hinter dem Dateiende werden
  verworfen. Einzeltitel bekommen kein Cue-Sheet.

* Nachlauf-Trennung (`MixTailSplitter`, 12.2 Punkt 4) — Entscheidung und Datei-Schnitt getrennt
  testbar (`TailSplitTests`): Byte-Treue (Set + Nachlauf = geschriebene Frames), neue Dauer im Tag
  und JSON, keine Kapitel für den abgetrennten Titel.

**Offen:** Player-Kapitel und der UI-Umschalter (Kap. 08 § 7b).
