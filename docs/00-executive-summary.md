# 00 — Executive Summary

## 1. Auftrag (Zielbild)

Eine Android-App, die

* **jeden** erreichbaren Internet-Radiosender aufnehmen kann (Katalog mit ~50 000 Sendern plus
  beliebige eigene Stream-URLs, `m3u`/`pls`, HLS),
* die Musik **pro Titel** als Datei ablegt, nach **Tag, Sender, Interpret, Album** sortiert,
* **ID3-Tags inkl. Cover** schreibt und die Dateien **als MP3** auf Telefon und PC bringt,
* **im Hintergrund** über Stunden zuverlässig läuft, **wenig Akku/CPU/RAM** braucht,
* **zugleich ein Player** ist (Radio live, Aufnahmen offline, Lockscreen/Bluetooth/Auto),
* **extrem benutzerfreundlich**, aufgeräumt und **komplett englisch** ist.

## 2. Kernaussagen (was die Recherche ergibt)

### 2.1 Der technische Kern ist ein Byte-Problem, kein Audio-Problem

Das SHOUTcast/Icecast-Protokoll („ICY“) schiebt den MP3-Bytestrom durch eine TCP-Verbindung und
streut alle `icy-metaint` Bytes einen Metadatenblock ein, der `StreamTitle='Artist - Title'`
enthält ([Streamripper-FAQ](https://streamripper.sourceforge.net/faq.php)). Wer diesen Block
herausfiltert und die Audiodaten an Frame-Grenzen schneidet, hat fertige MP3s — **ohne
Dekodieren, ohne Encoder, ohne Qualitätsverlust**. Deckt laut Katalog-Metadaten den größten Teil
der MP3-Sender ab; AAC/HE-AAC-Sender (viele öffentlich-rechtliche und Mobil-Streams) brauchen
einen zweiten Pfad.

### 2.2 Hintergrund-Laufzeit ist die eigentliche Ingenieursleistung

| FGS-Typ | Zeitlimit (targetSdk 35+) | Passt für |
|---|---|---|
| `mediaPlayback` | **kein Limit**, aber nur bei echter, nutzerinitiierter Wiedergabe | Player-Betrieb |
| `dataSync` | **6 h / 24 h** (geteilt, Reset bei App-Vordergrund) | reine Aufnahme (Daten-Transfer) |
| `mediaProcessing` | **6 h / 24 h** (eigenes Budget, Android 15+) | AAC→MP3-Transcoding |
| `shortService` | ~3 min | Notausstieg |

Quelle: [Foreground service timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout).
Für „ganze Nacht aufnehmen“ ist damit `dataSync` allein **nicht** ausreichend; die dokumentierte
Alternative für lange, nutzerinitiierte Transfers ist der **user-initiated data transfer job**
(JobScheduler, API 34+, kein 6-h-FGS-Budget, Notification über `setNotification()`):
[User-initiated data transfer](https://developer.android.com/develop/background-work/background-tasks/uidt).

### 2.3 Orientierung an bestehender freier Software ist sinnvoll — Kopieren nicht immer

* **RadioDroid** (GPL-3.0, `segler-alex`/`morckx`, aktiv gepflegt, Release 0.86.905 vom 09/2026)
  beweist den ganzen Stack: Radio-Browser-Katalog, ExoPlayer-ICY-Wiedergabe, Aufnahme,
  Aufnahmebibliothek. Der Fork *RadioDroid – Slop Edition* ergänzt Titel-Erkennung,
  Album-Artwork, Zeitpläne und ~119 Metadaten-Connectoren — **GPL-3.0**, d. h. ein Fork
  verpflichtet zur Quelloffenlegung.
* **DK1MI/radio-recorder** (Selfhosted, ffmpeg) ist die beste Referenz für Verzeichnislogik,
  Dedup, Tag-Schema und Zeitplanung serverseitig.
* **Streamripper** (GPL, C) ist die Referenz für die Schnittpunkt-Heuristik.

→ Empfehlung: **Neuentwicklung in Kotlin (Apache-2.0)** mit den genannten Projekten als
Referenz/Lesestoff, damit Lizenz- und Play-Freiheit erhalten bleiben; alternativ GPL-Fork, wenn
Time-to-Market vor Lizenzfreiheit geht (siehe [ADR-01](adr.md)).

## 3. Empfohlener Stack („free components“)

| Baustein | Wahl | Lizenz |
|---|---|---|
| Sprache/UI | Kotlin 2.x, Jetpack Compose, Material 3 | Apache-2.0 |
| Media/Wiedergabe | **Media3 1.11.2** (`media3-exoplayer`, `media3-session`, `media3-ui`) | Apache-2.0 |
| Aufnahme-Engine | **Eigenbau**: ICY-Demuxer (Kotlin/OkHttp) + MP3-Frame-Splitter + optional Silence-Suche | Apache-2.0 |
| MP3-Encoder (nur Transcode-Pfad) | **LAME 3.100** via NDK, dynamisch gelinkt | LGPL-2.1 (MP3-Patente abgelaufen) |
| AAC-Dekodierung | `MediaCodec` (Plattform, hardwarebeschleunigt) | Plattform-API |
| AAC-Remux (verlustfrei) | `MediaMuxer` (ADTS→M4A) | Plattform-API |
| ID3-Tags | eigener ID3v2.3-Writer (klein, testbar) **oder** mp3agic | MIT (mp3agic) |
| Persistenz | Room, DataStore, WorkManager | Apache-2.0 |
| Netzwerk | OkHttp | Apache-2.0 |
| Senderkatalog | **radio-browser.info** (~50 000 Sender, kein Key, User-Agent Pflicht) | Daten: Public Domain |
| Metadaten/Album | MusicBrainz + Cover Art Archive (1 req/s), Deezer (optional), iTunes nur eingeschränkt | CC0 / CC BY-NC-SA / API-Terms |
| Fingerprinting (optional) | Chromaprint (LGPL-2.1) + AcoustID (frei für nicht-kommerziell, 3 req/s) | LGPL-2.1 / Service-Terms |
| LAN-Transfer zum PC | NanoHTTPD (BSD) oder Ktor (Apache-2.0) | s. o. |
| Bilder | Coil 3.x | Apache-2.0 |

## 4. Harte Grenzen — ehrlich benannt

1. **Schnittgenauigkeit:** ICY-Titelwechsel kommen einige Sekunden zu früh/spät; mit
   Stille-Suche ±2 s werden typische Fälle gut, Crossfade-Sender bleiben unpräzise.
2. **Qualität = Streamqualität.** 128 kbit/s bleiben 128 kbit/s. Kein „Rip“ aus der Konserve.
3. **Kein DRM, keine Logins, keine Geo-Tricks.** Sender mit Token-/Geo-Gate werden nicht
   umgangen (rechtlich und technisch).
4. **Android-15/16/17-Limits** (6-h-Budgets, Background-Audio-Hardening, Memory-Limiter) sind
   Produktbedingungen, nicht Bugs: Sie bestimmen Notification-, Zeitplan- und Recovery-Design.
5. **Play Store** ist möglich, aber teurer als F-Droid: FGS-Erklärung mit Video, Verbot von
   `USE_EXACT_ALARM`, IP-Policy-Risiko. Empfehlung: F-Droid/APK zuerst.
6. **OEM-Akku-Manager** (Xiaomi, Oppo, Samsung, Huawei) killen Dienste unabhängig von Android-
   Regeln; Onboarding-Schritt „Akku-Optimierung deaktivieren“ ist Pflicht.

## 5. Empfohlene Produktentscheidungen (Defaults)

* **Ein Dienst, zwei Rollen:** `PlaybackService : MediaSessionService` (Player, `mediaPlayback`)
  + `RecordingService` (Aufnahme, `dataSync`/UIDT) — beide in **einem** Prozess, getrennter
  Zustand, gemeinsame Notification-Gruppe.
* **Eine Verbindung pro Zweck, aber teilbar:** Wer gleichzeitig hört *und* aufnimmt, nutzt einen
  Socket und einen Ringpuffer (Recorder schreibt Datei, Player liest Ringpuffer über eigene
  `DataSource`). Standard für „nur aufnehmen“: eine Verbindung, kein Audio-Output, kein Wakelock-
  Overhead.
* **Zwei Ausgabepfade:** MP3 direkt (MP3-Stream, Copy-Pfad) und M4A/AAC (verlustfrei) mit
  optionalem MP3-Transcode im `mediaProcessing`-Dienst (nachts, am Ladegerät).
* **Bibliothek = Ordner + DB:** Dateien zusätzlich in MediaStore (`Music/RadioGrab/<Datum>/…`),
  damit jeder Player/Fremd-App sie sieht; die App-eigene Ansicht gruppiert nach **Day → Station →
  Track** und zusätzlich nach Artist/Album/Genre.
* **Kein Fake-Playback:** Wir starten keinen stummen Player, nur um ein FGS-Limit zu umgehen.

## 5b. DJ-Mixe und Sendungen (neu aufgenommen)

Viele Sender senden keine Einzeltitel, sondern **komplette DJ-Sets, Mix-Shows und Podcasts**. Für die
App ist das kein Sonderfall am Rand, sondern eine eigene Betriebsart:

* **Erkennen ohne Cloud:** Der Aufnahme-Kern bewertet Sendungs-Schlüsselwörter („Essential Mix“,
  „DJ Set“, „Podcast“), Crossfades (keine Stille am Übergang), Abstände zwischen Ansagen, unverändert
  gemeldete Titel und Tracklist-Formate. Summe ≥ 0,6 ⇒ Sendung; jedes Signal wird mitgeliefert und
  ist im UI sichtbar. (Gegenprobe: `Extended Mix`/`Remix` im Songtitel ist **kein** Set.)
* **Schneiden:** Statt 40 Schnipsel entsteht **eine Datei** pro Sendung — plus **Titelliste mit
  Zeitmarken** (Cue-Sheet/Kapitel im Player). Erst bei positivem Gegenbeweis (Stille zwischen Titeln)
  oder an der Sicherheitsgrenze (3 h) wird wieder getrennt; ein normaler Musiksender bleibt unberührt.
* **Taggen:** `TIT2` = Sendungsname, kein erfundener Interpret, `TCON` = `DJ Mix`/`Spoken Word`,
  `TXXX:RADIOGRAB_KIND` = `mix`/`show`.
* **Aufwand:** 1 Woche (M4b) — Erkennung und Engine-Integration sind bereits implementiert und
  getestet, offen sind Cue-Export, Nachlauf-Trennung und der UI-Umschalter.

## 6. Aufwand (1 Senior-Android-Entwickler, inkl. Tests)

| Phase | Inhalt | Dauer |
|---|---|---|
| M0 | Projekt, CI, ICY-Reader + MP3-Splitter als Library mit Fixture-Tests | 1,5 Wo |
| M1 | Aufnahme-Service (dataSync/UIDT), Notification, Recovery, Dateiablage | 2 Wo |
| M2 | Katalog (radio-browser), Senderverwaltung, Favoriten, Suche | 1,5 Wo |
| M3 | Player (Media3, Session, Lockscreen, Auto), Sleep-Timer | 1,5 Wo |
| M4 | Metadaten/Tagging (ICY-Parsing, MusicBrainz/CAA, ID3, Cover), Bibliothek-UI | 2,5 Wo |
| M4b | DJ-Mixe/Sendungen: Erkennung, eine Datei + Titelliste, Cue-Sheet, UI-Umschalter | 1 Wo |
| M5 | Zeitpläne, PC-Transfer (LAN/SAF), Transcode-Pfad, Feinschliff, A11y | 2 Wo |
| — | Puffer/Store/Reviews | 1,5 Wo |
| **Σ** | | **~13,5 Wo** |

## 7. Nächster Schritt

Wenn dieses Dossier freigegeben ist: M0 starten (ICY-Reader + Splitter + Fixture-Korpus), weil
dort 80 % des Produktrisikos liegen und es ohne UI vollständig testbar ist.
