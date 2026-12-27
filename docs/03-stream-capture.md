# 03 — Stream-Capture: Protokoll, Bytes, Schnittpunkte

Dieses Kapitel ist der Kern des Produkts. Wer es beherrscht, hat die App zu 80 % gebaut.

## 1. Der ICY-/SHOUTcast-Datenstrom

### 1.1 Handshake

```
GET /stream HTTP/1.1
Host: stream.example.com
User-Agent: RadioGrab/1.0 (+https://example.org/radiograb)
Icy-MetaData: 1
Accept: */*
Connection: close
```

Antwort (zwei Varianten — **beide müssen unterstützt werden**):

```
ICY 200 OK                      ← SHOUTcast v1, kein gültiges HTTP!
icy-name: Radio Example
icy-genre: Jazz
icy-br: 128
icy-url: https://example.com
icy-pub: 1
icy-metaint: 8192               ← Metadaten-Intervall in Bytes
Content-Type: audio/mpeg
```
```
HTTP/1.0 200 OK                 ← Icecast, SHOUTcast v2, moderne Server
Server: Icecast 2.4.4
Content-Type: audio/aacp        ← bei AAC-Sendern (ADTS)
icy-metaint: 16384
```

> **Fallstrick `ICY 200 OK`:** Die Statuszeile ist kein gültiges HTTP. HTTP-Clients, die strikt
> parsen (Plattform-`HttpURLConnection`, in vielen Versionen auch OkHttp), antworten mit
> `ProtocolException: Unexpected status line: ICY 200 OK` — genau das sieht man in alten
> ExoPlayer-/Shoutcast-Tickets ([Beispiel](https://github.com/google/ExoPlayer/issues/2368)).
> Ob ein Client damit umgeht, ist versions- und serverabhängig: ein Test gegen drei Shoutcast-v1-
> Sender genügt, um das zu entscheiden. Für den Recorder empfehlen wir deshalb **keinen**
> HTTP-Stack, sondern einen **schlanken eigenen Client über `Socket`/`SSLSocketFactory`**
> (~150 Zeilen). Vorteile: beide Statuszeilen, keine Puffer-Kopien, exakte Byte-Kontrolle, TLS mit
> Standard-Trust-Manager, testbar gegen Fixtures.
> Für den *Player* darf Media3/ExoPlayer die Verbindung übernehmen — es sendet immer
> `Icy-MetaData: 1` und entfernt die Metadatenblöcke selbst (`IcyDataSource`,
> `IcyDecoder`/`IcyHeaders` in `media3-extractor`).

### 1.2 Metadatenblock (der Trick hinter der Titel-Erkennung)

```
[ 8192 Byte Audio ][ 1 Byte L ][ L*16 Byte Metadaten ][ 8192 Byte Audio ][ 1 Byte L ] ...
```

* `L == 0` → keine Änderung, kein Block.
* `L > 0` → `L*16` Bytes lesen, mit `\0` gepolstert.
* Inhalt: `StreamTitle='Artist - Title';StreamUrl='https://...';`
* Zeichensatz: in der Praxis UTF-8 oder ISO-8859-1 — beide versuchen
  (`bytes.toString(UTF_8)` validieren, sonst `ISO_8859_1`).

Quelle: [Streamripper FAQ](https://streamripper.sourceforge.net/faq.php),
[How it works](https://streamripper.sourceforge.net/howitworks.php).

### 1.3 Weiterleitungen, Playlists, Varianten

| Eingabe | Vorgehen |
|---|---|
| `http(s)://…/stream` (ICY) | direkt lesen |
| `.m3u` / `.m3u8` (nicht HLS) | Datei laden, erste `#EXTINF`/URL-Zeile nehmen |
| `.pls` | `File1=http://…` parsen |
| `…:8000/` (Icecast-Verzeichnis) | `status-json.xsl` lesen, Mount wählen |
| HLS (`#EXT-X-…` in m3u8) | HLS-Pfad (Abschnitt 6) |
| Redirect 301/302/307 | bis 5 Hops folgen, URL cachen (`resolved_url`) |

Wichtig: **`icy-metaint` fehlt** bei manchen Sendern (z. B. einige öffentlich-rechtliche
AAC-Streams) → dann gibt es keinen Titel im Stream; siehe Kapitel 05 (Stations-APIs) und
Kapitel 6 (Feste Intervalle).

## 2. MP3-Bytestrom: Frames verstehen

Ein MP3-Frame ist selbstbeschreibend. Das brauchen wir, um **nie mitten im Frame** zu schneiden
(Sonst „knackt“ der Anfang der nächsten Datei und viele Player zeigen 0:00 an).

Header (4 Byte, Big Endian), Bit-Layout `AAAAAAAABBCCDEEEEFFGHIIJJKLMM`:

| Feld | Bits | Bedeutung |
|---|---|---|
| Sync | 11 | alle 1 |
| Version | 2 | `00`=MPEG2.5, `10`=MPEG2, `11`=MPEG1 |
| Layer | 2 | `01`=Layer III |
| Protection | 1 | 0 = 16-bit CRC folgt |
| Bitrate-Index | 4 | s. Tabelle (0 = free, 15 = ungültig) |
| Samplerate-Index | 2 | s. Tabelle (3 = ungültig) |
| Padding | 1 | +1 Byte Frame-Länge |
| ChannelMode | 2 | 3 = mono |

```kotlin
object Mp3Header {
    private val BITRATE_V1_L3 = intArrayOf(0,32,40,48,56,64,80,96,112,128,160,192,224,256,320,0)
    private val BITRATE_V2_L3 = intArrayOf(0,8,16,24,32,40,48,56,64,80,96,112,128,144,160,0)
    private val RATE_V1 = intArrayOf(44100,48000,32000,0)
    private val RATE_V2 = intArrayOf(22050,24000,16000,0)   // MPEG2
    private val RATE_V25 = intArrayOf(11025,12000,8000,0)   // MPEG2.5

    fun frameLength(h: Int): Int {          // h = 4 Byte als Int
        val ver = (h ushr 19) and 0x3
        val brIdx = (h ushr 12) and 0xF
        val srIdx = (h ushr 10) and 0x3
        val pad = (h ushr 9) and 0x1
        val v1 = ver == 3
        val br = (if (v1) BITRATE_V1_L3 else BITRATE_V2_L3)[brIdx] * 1000
        val sr = when (ver) { 3 -> RATE_V1[srIdx]; 2 -> RATE_V2[srIdx]; 0 -> RATE_V25[srIdx]; else -> 0 }
        if (br == 0 || sr == 0) return 0
        return (if (v1) 144 * br / sr else 72 * br / sr) + pad
    }
    fun samplesPerFrame(h: Int): Int = if (((h ushr 19) and 0x3) == 3) 1152 else 576
    fun isSync(h: Int): Boolean = (h and 0xFFE00000.toInt()) == 0xFFE00000.toInt()
}
```

### 2.1 „Junk“ im Strom

Realität: ICY-Sender liefern manchmal ID3v2-Blöcke mitten im Strom (besonders AAC-Sender senden
ID3 für Titel), Nullen, oder der erste Block ist ein `ID3`-Tag. Der **JunkFilter** vor dem
Frame-Splitter:

1. Beginnt der Strom mit `"ID3"` → Größe aus Synchsafe-Integer (28 Bit) lesen und Block
   überspringen (Inhalt als Metadaten-Quelle nutzen!).
2. Sonst: auf Sync-Wort scannen, bis zwei **aufeinanderfolgende** Frames plausibel sind
   (`header.frameLength > 0` und nächster Frame an genau dieser Position hat wieder Sync).
   Das ist die gleiche Heuristik, die ExoPlayers `Mp3Extractor` verwendet, und sie kostet nichts,
   weil sie nur einmal am Anfang bzw. nach Aussetzern läuft.
3. Bytes, die kein Frame sind, werden verworfen (und in ein Debug-Log geschrieben).

## 3. Der Titelwechsel: Wo genau wird geschnitten?

### 3.1 Ausgangslage

Der Metadatenblock sagt „Titel hat gewechselt“, aber der Block steht **an einer willkürlichen
Byte-Position** innerhalb des laufenden Titels (das Intervall ist fest, der Titelwechsel nicht).
Der echte Wechsel liegt irgendwo zwischen dem letzten und dem aktuellen Metadatenblock. Der
Fehler ist ohne weitere Maßnahme etwa `metaint / bitrate` Sekunden groß — bei 8192 Byte und
128 kbit/s ≈ **0,5 s**, bei 24576 Byte ≈ 1,5 s. In der Praxis (Sender puffert, Titel wird erst
beim Umschalten gesetzt) sind es oft 1–5 s.

### 3.2 Zweistufiger Algorithmus (empfohlen)

**Stufe A — Frame-genauer Standardschnitt.**
Wir halten im Recorder einen Ringpuffer der letzten `pre_roll = 30 s` **Audio-Bytes** (ohne
Metadaten!) vor. Bei einem neuen Titel:

1. Schneide an der Position des aktuellen Frames (= letzter vollständiger Frame im Puffer).
2. Eröffne die neue Datei an genau dieser Stelle.

**Stufe B — Stille-Suche („silence refinement“).**
Wenn der Sender keine Crossfades nutzt (Mehrheit der Jazz-/Klassik-/Talk-Sender), liegt zwischen
zwei Titeln Stille. Also:

1. Dekodiere den Bereich `[cut − 2 s, cut + 2 s]` in PCM (MediaCodec MP3-Decoder, ~4 s Audio
   ≈ 700 kB RAM, < 20 ms CPU). **Implementiert:** `MediaCodecPcmDecoder` (Android) + `PcmMixdown`
   (Kern, getestet) — der Dekoder wird pro Aufnahme einmal erzeugt, zwischen zwei Fenstern
   `flush()`t er; fehlt der System-Dekoder, schneidet die Engine weiter auf Metadaten.
2. Berechne RMS in 20-ms-Fenstern.
3. Finde das **längste zusammenhängende Fenster** unter der Schwelle (−45 dBFS Default).
4. Schneide in dessen **Mitte**, aber auf Frame-Grenzen gerundet.
5. Finde nichts → bei Stufe A bleiben (oder `xs_offset` aus den Settings anwenden).

Das ist im Kern Streamrippers `--xs_*`-Mechanik inklusive `prepad`/`postpad` (Standard: 0 s/0 s;
wer keine Anfänge verlieren will, nimmt 0,3 s Prepad und akzeptiert 0,3 s Überlappung).
**Implementiert:** `SplitPolicy.silencePrepadMs`/`silencePostpadMs` (0–2000 ms, in den Einstellungen
unter „Stille-Suche“) verschieben den Schnittpunkt; der Refiner klemmt das Ergebnis auf das
Suchfenster, damit ein großer Wert nichts kaputt macht (`SilenceTests`).

```kotlin
class SilenceRefiner(private val decoder: Mp3Decoder) {
    fun refine(frames: List<Frame>, nominalCutMs: Long, cfg: SilenceCfg): Long {
        val pcm = decoder.decode(frames, fromMs = nominalCutMs - cfg.searchBeforeMs,
                                        toMs   = nominalCutMs + cfg.searchAfterMs)
        val windows = rmsWindows(pcm, frameMs = 20)
        val silent = longestRunBelow(windows, cfg.thresholdDbfs)
        return silent?.centerMs ?: nominalCutMs
    }
}
```

### 3.3 Falschmeldungen (Werbespots, Jingles, „Now playing“)

Regeln, in dieser Reihenfolge:

1. **Mindestdauer:** Titel < `min_track_seconds` (Default 45 s) → Datei bleibt, wird aber als
   `ad`/`jingle` geflaggt und im UI standardmäßig ausgeblendet (nicht löschen, der Nutzer will
   vielleicht den Moderationsteil).
2. **Sender-Präfixe** (`"Radio Example: "`, `"Now playing: "`) entfernen.
3. **Wiederholung:** identischer `StreamTitle` wie vorher → kein Schnitt (nur Metadaten-Update).
4. **Regex-Blocklist** je Sender (`^(Werbung|Ads?|Jingle)\b`) → als `ad` markieren.
5. **Titel ohne Trenner** → als `title` speichern, `artist` leer, Confidence niedrig.

### 3.4 Tagesgrenze und Mitternacht

Der Nutzerwunsch „je nach Tag einordnen“ heißt: **kein Track über Mitternacht**. Also
zusätzlicher Schnittpunkt bei `00:00:00` Lokalzeit (Frame-genau, Stille-Suche deaktiviert).
Der neue Track beginnt mit `raw_title = <letzter Titel> (cont.)`, Flag `incomplete`.

## 4. Ausgabeformate und Pfade

| Stream-Codec | Aufnahme-Default | Datei | Anmerkung |
|---|---|---|---|
| MP3 (die Mehrheit) | **Byte-Copy** | `.mp3` | verlustfrei, ~0 % CPU, ID3v2.3 nachträglich davorsetzen |
| AAC / HE-AAC (ADTS) | ADTS-Copy → **M4A-Remux** (verlustfrei) | `.m4a` | `MediaExtractor`+`MediaMuxer`, ~2 % CPU |
| dito, Setting `always_mp3` | Transcode nach MP3 (LAME) | `.mp3` | im `mediaProcessing`-Dienst nachgelagert |
| Ogg/Opus/FLAC | Ogg-Copy (eine Datei) oder Transcode | `.ogg`/`.mp3` | Titelschnitt nur per Neumuxen, s. Kap. 6 |
| HLS (TS/fMP4) | Segment-Download → AAC-Remux | `.m4a` | kein ICY, Schnitt per Zeit/ID3 |

### 4.1 ADTS → M4A ohne Re-Encode

1. ADTS-Frames sammeln, Header validieren (13-Bit `frame_length`), Frames in `.aac`-Datei
   schreiben (ADTS ist selbsttragend und direkt abspielbar).
2. `MediaExtractor.setDataSource(tempAac)` → erstes Audio-Track-Format enthält `csd-0`
   (AudioSpecificConfig, aus dem ADTS-Header abgeleitet).
3. `MediaMuxer(out, MUXER_OUTPUT_MPEG_4)` + `addTrack(format)` + Samples kopieren
   (`readSampleData`/`writeSampleData`) → `.m4a`.
4. `MediaMetadataRetriever` zur Kontrolle (Dauer, SampleRate, Channels).
5. Alternativ (schneller, aber mehr Code): CSD selbst aus dem ADTS-Header bauen.

## 5. Dateinamen und Ordner

```
Music/RadioGrab/2026-12-26/13-45 Radio Example - Miles Davis - So What.mp3
```

* Sanitisierung: `\ / : * ? " < > |` → `_`; führende/abschließende Punkte/Leerzeichen entfernen;
  UTF-8-NFC; max. 120 Zeichen pro Segment (255-Byte-Grenze bei ext4/FAT beachten).
* Windows-Reserved-Namen (`CON`, `PRN`, `AUX`, `NUL`, `COM1…`) entschärfen.
* Kollisionen: ` (2)`, ` (3)` … (RadioDroid nutzt `_1`, `_2`).
* Template ist konfigurierbar (`{yyyy-MM-dd}`, `{HH-mm}`, `{station}`, `{artist}`, `{title}`,
  `{album}`); ein **Umschalten des Templates** darf bestehende Dateien nicht verschieben
  (nur neue).

## 6. Sonderfälle

### 6.1 Kein ICY-Metadatenblock

* **Feste Intervalle:** alle N Minuten (Default 15) schneiden, zusätzlich Tagesgrenze.
  Dateiname dann `… - unknown - HH-mm.mp3`.
* **Stations-API:** viele Server liefern Titel separat (`/status-json.xsl`, `/api/nowplaying`,
  `/stats?sid=1&json=1`) — dann Polling (10–20 s) als Titelquelle und Schnitt wie in 3.2.
  Siehe Kapitel 05.
* **Fingerprinting:** alle N Minuten einen 15-s-Ausschnitt durch Chromaprint/AcoustID schicken
  (Opt-in, siehe Kap. 05.6).

### 6.2 HLS

```
GET /live/index.m3u8            → #EXT-X-STREAM-INF → variant.m3u8
GET variant.m3u8                → #EXTINF Segmente, #EXT-X-MEDIA-SEQUENCE
GET seg_000123.ts               → MPEG-TS (AAC)
```
* Segmente der Reihe nach laden (Sliding Window, `#EXT-X-DISCONTINUITY` beachten).
* MP3-in-HLS ist selten; AAC-in-TS ist der Normalfall → Pfad 4.1.
* Titel: in TS können ID3-`TIT2`-artige Metadaten stecken; Media3 liefert sie über
  `Player.addMetadataOutput`/`MetadataOutput` — für den Recorder reicht meist die Zeitaufteilung.
* Fallback: Wenn die Segmentliste 404/403 liefert (Token), Sender als „nicht unterstützt“
  markieren, kein Retry-Sturm.

### 6.3 Ogg / Opus / FLAC

* Ogg ist ein Container mit Seiten; ein Titelschnitt erfordert neue Seiten + Header
  (Codec-Headers) → **nicht** mit Byte-Copy machbar.
* Praxis: eine Datei pro Aufnahme-Session, Song-Marker in `.cue`/DB; optional Transcode
  (MediaCodec-Decoder + LAME) im Nachlauf.

### 6.4 Mehrere Sender parallel

* Pro Sender ein Capture-Thread + eigener Socket; Limit `max_parallel_recordings` (Default 3,
  Setting bis 6). Bandbreite: 3 × 128 kbit/s ≈ 0,4 Mbit/s, unkritisch.
* Ein gemeinsamer `FileSink`-Pool; Schreiblast ~50 kB/s pro Stream — irrelevant.
* Notification zeigt pro Stream eine Zeile, eine gemeinsame „Stop all“-Action.

### 6.5 Netzwerkwechsel, Aussetzer, Captive Portals

* `ConnectivityManager.NetworkCallback` → bei Wechsel `ERROR_BACKOFF` und neu verbinden.
* Bei „unmetered only“ (Default) und Wechsel auf Mobilfunk: Aufnahme pausieren, Notification
  „Paused — waiting for Wi-Fi“, State persistieren, bei Rückkehr automatisch fortsetzen.
* 5 × 30 s ohne Daten = Ende mit `PARTIAL`.

## 7. Testbarkeit (ohne echtes Radio)

Alles oben ist gegen **Byte-Fixtures** testbar:

```
testdata/
  icy_mp3_8192.bin          # 3 Titelwechsel, inkl. Werbeblock
  icy_aac_16384.bin         # ADTS + ID3-Metadaten
  icy_junk.id3.bin          # ID3-Block mitten im Strom
  icy_no_meta.bin           # Stream ohne icy-metaint
  hls/                      # kleine m3u8 + 3 Segmente
```

Der `CaptureEngine` bekommt einen `StreamSource`-Port (`read(buf): Int`, `metadata(): String?`),
den im Test ein `FixtureSource` implementiert. Erwartete Ausgaben (Dateien, Dauer, Tags) liegen als
Golden-Tests bei — dadurch ist der riskanteste Code ohne Gerät und ohne Netz prüfbar.

## 8. Durchgehende Sendungen (DJ-Mixe): anderer Schnitt

Ein Titelwechsel im `StreamTitle` bedeutet **nicht** automatisch „neuer Track“. Bei einem DJ-Set ist
er ein Eintrag in der Titelliste des Sets. Die Erkennung (Signale und Gewichte) steht in
[`docs/05`](05-metadata-and-tagging.md) § 12; hier nur die Folgen für den Schnitt:

| Situation | Schnittverhalten |
|---|---|
| Einzeltitel (Standard) | Schnitt bei Titelwechsel, verfeinert in die Stille (±2 s) |
| **Sendung erkannt** | **kein** Schnitt bei Titelwechsel; Ansagen werden Zeitmarken in der Datei |
| Sicherheitsgrenze | `maxTrackMs` (6 min) bei Tracks, `showMaxTrackMs` (3 h) bei Sendungen |
| Tagesgrenze | gilt weiterhin (kein Mix über Mitternacht) |
| Sendungsende | erst bei positivem Gegenbeweis (Stille zwischen Titeln, schnelle Wechsel) und erst nach `showMinDurationMs` (5 min) |
| Nutzerstopp | Datei wird geschlossen, `STOPPED_BY_USER`, kein `TRUNCATED` |
| Nachlauf nach dem Set | Rutscht der Folgetitel noch in die Datei (Austritt braucht Gegensignal), wird er beim Schließen an der letzten Frame-Grenze abgetrennt — beide Teile byte-identisch (`MixTailSplitter`) |

Warum die Tagesgrenze bleibt: Der Nutzer will „je Tag“ sortierte Dateien; ein 3-Stunden-Set über
Mitternacht würde sonst in zwei Tagesordnern liegen. Die Teilung ist minimal (ein Schnitt) und die
Titelliste bleibt erhalten.

**Offline-Testbarkeit:** Ein Mix-Fixture besteht aus Ansagen ohne Stille dazwischen (Crossfades) und
wird gegen ein „Song-Fixture“ mit Stille an den Übergängen geprüft — beides deterministisch, ohne
echten Sender (`core-capture/src/test/.../MixTests.kt`). Die Nachlauf-Trennung hängt an genau dieser
Messung (`TracklistEntry.silentBefore`) und wird in `TailSplitTests.kt` auf Byte-Ebene geprüft.

## 9. Umsetzungsstand (2026-12-26)

Der hier beschriebene Pfad ist implementiert und getestet in
[`core-capture/`](../core-capture/README.md) — ohne OkHttp, ohne Gradle, ohne Netz in den Tests:

* **Transport:** `IcyHttpClient` spricht HTTP/1.1 über `Socket`/`SSLSocket`, akzeptiert `ICY 200 OK`
  und `HTTP/1.x`, folgt Weiterleitungen (relativ/absolut, mit Schleifenerkennung) und schickt
  `Icy-MetaData: 1`. Genau die Fälle, an denen fremde Stacks scheitern, sind hier Tests.
* **Sender-URL → Strom:** `PlaylistResolver` + `StreamOpener` lösen `.pls`, `.m3u`/`.m3u8`, XSPF,
  ASX und reine URL-Antworten auf. HLS (`#EXT-X-…`) wird **erkannt und abgelehnt** — besser ein
  klarer Fehler als eine stille 0-Byte-Aufnahme. Die zum Erkennen gelesenen Bytes werden dem Strom
  wieder vorangestellt, es geht also kein Frame verloren.
* **Schnitt:** `Mp3FrameAssembler` resynchronisiert auf Frame-Grenzen, `CaptureEngine` schneidet
  ausschließlich dort; `SilenceRefiner` setzt den Punkt im ±2-s-Fenster in die Stille zurück.
* **Störungen:** `CaptureSupervisor` verbindet nach Abbrüchen mit Backoff neu, gibt bei 404/403/HLS
  sofort auf und beendet auf `stop()` sauber (`STOPPED_BY_USER`, kein `TRUNCATED`).

Noch offen: AAC/ADTS-Remux, HLS-Segmente, Ogg — siehe Lückenliste in
[`core-capture/README.md`](../core-capture/README.md).
