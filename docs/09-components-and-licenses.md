# 09 — Free Components: Matrix, Lizenzen, Fallstricke

## 1. Komponenten-Matrix

### 1.1 App-Fundament

| Komponente | Rolle | Lizenz | Reifegrad/Hinweis |
|---|---|---|---|
| Kotlin 2.x | Sprache | Apache-2.0 | – |
| Jetpack Compose + Material 3 | UI | Apache-2.0 | Expressive-Komponenten ab Material3 1.4 |
| **Media3** 1.11.2 (`exoplayer`, `session`, `ui`, `datasource-okhttp`) | Wiedergabe, Session, Notification | Apache-2.0 | aktuelle stabile Version (12/2026) |
| Room, Paging 3, DataStore, WorkManager, Hilt | Persistenz/DI/Jobs | Apache-2.0 | – |
| OkHttp 5.x | HTTP (Metadaten, Cover, Katalog) | Apache-2.0 | für ICY-Capture **nicht** geeignet (s. Kap. 03) |
| kotlinx.serialization / coroutines | JSON/Async | Apache-2.0 | – |
| Coil 3.x | Bildladen | Apache-2.0 | – |
| Timber (optional) | Logging | Apache-2.0 | – |

### 1.2 Capture & Audio

| Komponente | Rolle | Lizenz | Hinweis |
|---|---|---|---|
| Eigener ICY-Client + Frame-Splitter | Kern der Aufnahme | Apache-2.0 (unser Code) | ~600 LOC, vollständig testbar |
| **LAME 3.100** | MP3-Encoder (nur Transcode) | **LGPL-2.1** | als eigene `libmp3lame.so` dynamisch linken, Quellen + Build-Skript ausliefern; LAME nicht verändern |
| Shine (Alternative) | MP3-Encoder | LGPL-2.1 | schneller, schlechter; Fallback für schwache Geräte |
| `MediaCodec` (AAC-Decoder) | AAC→PCM | Plattform | kein Lizenzaufwand für den App-Entwickler |
| `MediaExtractor`/`MediaMuxer` | ADTS→M4A, TS-Demux | Plattform | verlustfrei, kein Encoder |
| **Streamripper** (nur als Referenz) | Algorithmus Stille-Suche | GPL-2.0 | **nicht** Code kopieren, nur Verfahren nachbauen |
| **Chromaprint** | Fingerprint | **LGPL-2.1** | optional, NDK; Referenz-Port: `QuickLyric/fpcalc-android` |
| `fpcalc`-Binary | CLI | je nach Build LGPL/GPL (mit FFmpeg GPL) | **nicht** mitliefern — nur die Library per JNI nutzen |

### 1.3 Datenquellen

| Quelle | Rolle | Lizenz/Terms | Pflichten |
|---|---|---|---|
| **radio-browser.info** | Senderkatalog (~50 000) | Daten gemeinfrei, API frei | aussagekräftiger User-Agent, kein Key, Spiegel nutzen, „click“-Report optional |
| **MusicBrainz** | Album/Jahr/MBID | Kern-Daten **CC0**, Teile **CC BY-NC-SA 3.0** | **1 Request/s**, User-Agent mit Kontakt, Attribution in der App, keine kommerzielle Nutzung der NC-Teile |
| **Cover Art Archive** | Cover | Bilder: Rechte unklar | kein dokumentiertes Limit, aber höflich cachen, nur privat nutzen |
| **Deezer API** | Album/Cover | Terms der Deezer-API | kein Key für Suche, 50 req/5 s; Nutzung für Massen-Lookups vorab klären → Default aus |
| **iTunes Search** | Cover/Treffer | Apple Terms: „promotional use“ | **nicht** zum dauerhaften Einbetten von Covern verwenden, ~20 Calls/min |
| **AcoustID** | Fingerprint-Lookup | frei für **nicht-kommerziell** | 3 req/s; ab **01.01.2027** zusätzlich User-Key des Nutzers; Opt-in |
| **AudD / ACRCloud** | kommerzielle Erkennung | kommerziell (AudD: 5 USD/1000, 300 frei) | nur mit Kostenmodell |
| Stations-APIs (AzuraCast, Icecast, SHOUTcast, Spinitron, NPR, SomaFM …) | Now-Playing inkl. Album | öffentliche Endpunkte | Rate-Limits, kein Login, kein Scraping |

### 1.4 Transfer & Sonstiges

| Komponente | Rolle | Lizenz |
|---|---|---|
| NanoHTTPD 2.3.1 | LAN-HTTP-Server | BSD-3-Clause |
| oder Ktor Server CIO | LAN/WebDAV | Apache-2.0 |
| `DocumentFile` (AndroidX) | SAF | Apache-2.0 |
| Barcode/QR (ZXing-Core) | QR-Code für LAN-URL | Apache-2.0 |

## 2. Was **nicht** verwendet werden sollte (und warum)

| Kandidat | Problem |
|---|---|
| **FFmpegKit** | am 06.01.2025 eingestellt, Prebuilts von Maven/GitHub entfernt → Builds brechen; Nachfolger nur als Source. Für unseren Scope unnötig. |
| FFmpeg mit `--enable-gpl --enable-libmp3lame` | GPL → App müsste GPL sein; APK +8–15 MB |
| **iTunes-Artwork dauerhaft einbetten** | Terms of Use verletzt (promotional use, Badge-Pflicht) |
| Spotify/Apple-Music-APIs | keine dauerhafte Speicherung von Covern, OAuth-Aufwand, rechtlich unpassend |
| `USE_EXACT_ALARM` | Play-Policy: nur Wecker/Kalender |
| MediaProjection-/AudioPlayback-Capture | funktioniert nur mit Nutzer-Dialog pro Session, klaut Ton anderer Apps, liefert nur PCM → Re-Encode nötig, hoher Akkuverbrauch. Nur als „Notfall-Feature“ für Sender, die ICY blockieren — nicht in v1. |
| Shazam(Kit) | Android-SDK erfordert Apple-Developer-Account + private Key-Signierung; Overkill |

## 3. Lizenzpflichten-Checkliste (Release)

- [x] `Einstellungen → Über` mit Lizenztext (Apache-2.0, vollständig aus `assets/LICENSE.txt`),
      Quellen/Komponenten und Datenschutz-Kurzfassung (`AboutInfo`). Einzelne Fremdlizenztexte
      (MIT/BSD der transitiv eingebundenen Bibliotheken) fehlen noch — Apache-2.0-Teil ist da.
- [ ] LAME: Quellen (unverändert) + Build-Skript im Release-Archiv; Hinweis „LAME is licensed under
      the GNU LGPL v2.1“; dynamisches Linken nachweisen (separate `.so`).
- [ ] Chromaprint (falls aktiviert): gleiche LGPL-Pflichten.
- [x] MusicBrainz-Attribution: „Metadata provided by MusicBrainz (CC0 / CC BY-NC-SA)“ + Link
      (in `NOTICE` und in der App unter „Quellen“).
- [x] radio-browser-Hinweis: „Station directory by radio-browser.info“ (ebenda).
- [ ] Keine GPL-Komponenten, wenn die App nicht GPL sein soll (sonst kompletter Quellcode).
- [x] Marken-Hinweis: „Station names and logos are trademarks of their respective owners.“
- [x] Keine Analytics/Tracking → Datenschutzerklärung kurz und ehrlich (in der App unter
      „Datenschutz“).

## 4. Variante „GPL-Fork“ (Alternative zur Neuentwicklung)

| Aspekt | Fork von `morckx/RadioDroid` (GPL-3.0) bzw. `dazzlejacket/RadioDroid-Slop-Edition` | Neuentwicklung (Apache-2.0) |
|---|---|---|
| Time-to-Market | **3–5 Wochen** bis „funktioniert wie gewünscht“ | 10–14 Wochen |
| Vorhanden | Katalog, Player, Aufnahme, Recordings-UI, ICY-Handling; im Slop-Fork sogar Recognition + ~119 Metadaten-Connectoren, Schedules | – |
| Lizenz | GPL-3.0 → **gesamter** Quellcode offen, keine proprietäre Distribution, PlayStore möglich, aber Copyleft | frei (Apache-2.0), auch closed-source möglich |
| Architektur | Java/Kotlin-Mix, historisch gewachsen (minSdk 23, Glide, Media3 1.11) | sauber, Compose, testbar |
| Aufwand für „per-Day-Bibliothek + ID3-Album/Cover + PC-Transfer“ | mittel (Umbau in bestehender Struktur) | hoch, aber kontrolliert |
| Empfehlung | wenn das Ziel „schnell ein super Werkzeug für mich“ ist | wenn ein Produkt mit eigener Lizenz/Store-Strategie entsteht |

**Empfehlung dieses Dossiers:** Neuentwicklung, aber **RadioDroid als Referenz** für
Player-/ICY-Details und **radio-recorder** für Verzeichnis-/Dedup-Logik. Wenn nach zwei Wochen
M0/M1 stehen, ist der riskanteste Teil abgehakt und der Fork-Vorteil schmilzt.

## 5. App-Größe (Schätzung Release-APK, arm64 only)

| Posten | Größe |
|---|---|
| Compose + AndroidX + Media3 | 6–8 MB |
| Kotlin-Stdlib/Coroutines/Serialization | 1,5 MB |
| `libmp3lame.so` (arm64) | ~0,3 MB |
| Ressourcen/Fonts/Icons | 0,7 MB |
| Unser Code | 0,5 MB |
| **Σ** | **~9–11 MB** |

Mit `armeabi-v7a` zusätzlich +0,3 MB; mit FFmpeg wären es +8–15 MB → weiterer Grund gegen FFmpeg.
