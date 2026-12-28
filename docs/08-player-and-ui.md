# 08 — Player und Benutzeroberfläche (komplett englisch)

## 1. Player: Media3 als Fundament

### 1.1 MediaSessionService (Standard-Architektur)

```kotlin
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setLoadControl(radioLoadControl())          // siehe 1.2
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply { setWakeMode(C.WAKE_MODE_NETWORK) }

        session = MediaSession.Builder(this, player)
            .setSessionActivity(openAppIntent())
            .setCallback(NoiseControlCallback())          // Sleep-Timer/Pause-Logik
            .build()
        setMediaNotificationProvider(defaultNotificationProvider())
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session
    override fun onTaskRemoved(rootIntent: Intent?) {
        // Nur stoppen, wenn nichts läuft (sonst weiter im Hintergrund)
        session?.player?.let { if (!it.playWhenReady) stopSelf() }
    }
    override fun onDestroy() { session?.run { player.release(); release() }; session = null; super.onDestroy() }
}
```

Damit bekommt man gratis: Notification, Lockscreen-Controls, Bluetooth/AVRCP, Android Auto,
Audio-Fokus, „Audio becoming noisy“, Media3-Handling der Android-17-Härtung.

### 1.2 LoadControl für Live-Streams (nicht für VoD)

```kotlin
fun radioLoadControl() = DefaultLoadControl.Builder()
    .setBufferDurationsMs(
        /* minBufferMs = */ 15_000,
        /* maxBufferMs = */ 60_000,
        /* bufferForPlaybackMs = */ 800,      // Radio: schnell starten
        /* bufferForPlaybackAfterRebufferMs = */ 1_500
    )
    .setPrioritizeTimeOverSizeThresholds(true)
    .build()
```

Live-Streams sind nicht seekbar → kein großes Pre-Buffering nötig; 15 s Rebuffer deckt
Netz-Einbrüche, ohne 30 s Verzögerung aufzubauen. `setWakeMode(C.WAKE_MODE_NETWORK)` sorgt für
WLAN-Stabilität bei Screen-off.

### 1.3 ICY-Metadaten im Player

Media3 entfernt die Metadatenblöcke selbst (`IcyDataSource`) und liefert sie als `IcyInfo`:

```kotlin
player.addListener(object : Player.Listener {
    override fun onMetadata(metadata: Metadata) {
        val icy = metadata.get(0) as? IcyInfo ?: return
        nowPlaying.updateRaw(icy.title)     // "Artist - Title"
    }
})
```

→ Anzeige „Artist · Title“ im Player; derselbe Parser (`StreamTitleParser`) wie im Recorder,
damit UI und Tags konsistent sind.

### 1.4 Wiedergabe von Aufnahmen

`MediaItem.Builder().setUri(fileUri).setMediaMetadata(...)`; bei MediaStore-URIs das
`artworkUri` aus dem Cover-Cache setzen. Queue = Tagesliste, „Play all songs from today“.
Für Talk-Sendungen: `setPlaybackParameters(PlaybackParameters(1.25f))` (Speed) — bei Musik
deaktiviert.

### 1.5 Gleichzeitig hören und aufnehmen (ein Socket)

```
Socket ─► IcyDemuxer ─┬─► FileSink (Aufnahme)
                      └─► RingBuffer (30 s) ─► RelayDataSource ─► ExoPlayer
```

* `RelayDataSource` implementiert `androidx.media3.datasource.DataSource`, liest aus dem
  Ringpuffer, blockiert bis Daten da sind, meldet `C.LENGTH_UNSET` (live).
* Vorteil: **eine** Verbindung, halber Traffic, perfekt synchronisierte Anzeige.
* Zusatzfeature fast gratis: „Skip back 30 s“ (Timeshift im Ringpuffer) und „Pause live radio“
  (Puffer wächst nicht unbegrenzt; Resume springt an die Live-Kante).

## 2. Informationsarchitektur (Bottom Navigation, 4 Ziele)

```
[ Listen ]   [ Record ]   [ Library ]   [ Stations ]        (Settings via Zahnrad oben rechts)
```

| Screen | Inhalt | Englische Kern-Copy |
|---|---|---|
| **Listen** | zuletzt gehört, laufende Aufnahmen, „Continue listening“, Mini-Player | „Live radio and your recordings“ |
| **Record** | aktive Aufnahmen (Karten mit Sender, Dauer, Größe, Song-Titel), „+ New recording“, geplante Aufnahmen | „Recording 2 stations · 42:13“ / „Stop all“ |
| **Library** | Segmented: **Days · Artists · Albums · Genres**; Suche; Filter „Unreviewed/Duplicates“ | „Today · 37 songs“ |
| **Stations** | Katalog (Land/Sprache/Genre/Bitrate), Favoriten, „Add stream URL…“, QR/Import | „50,000+ stations worldwide“ |

### 2.1 „Record“-Flow (3 Taps bis zur Aufnahme)

1. **Sender wählen** (Suche, Favorit, „Nearby“) → Karte mit Codec/Bitrate/HLS-Badge.
2. **Aufnahmeoptionen** (Defaults vorbelegt, aufklappbar):
   * `Split by song title` (Default) · `Split every 15 minutes` · `One file`
   * `Output: MP3 (keep original quality)` · `M4A (original AAC)` · `MP3 (convert on Wi-Fi)`
   * `Stop after: 1 h / 2 h / 4 h / until I stop`
   * `Store in: Music/RadioGrab` (Default)
3. **„Start recording“** → sofortiger Übergang in „Now recording“ mit Live-Titel; Toast/Snackbar:
   „Recording started — you can leave the app.“

### 2.2 „Days“-Ansicht (der Kern des Nutzerwunsches)

```
Today · Thursday, 26 Dec                        37 songs · 2 h 14 min · 132 MB
├─ 13:45  Radio Example        3 songs  · 11 min      ▸
├─ 15:02  Jazz FM              9 songs  · 38 min      ▸
└─ 19:00  Bayern 3            25 songs  · 1 h 25 min  ▸
```
Tap auf Senderzeile → Songliste (Sendereihenfolge), Long-press → Multi-Select (Export, Delete,
Re-tag). Swipe auf Song → „Edit tags“, „Show on station“, „Delete“.

### 2.3 Song-Edit-Dialog (nur die Felder, die zählen)

```
Title [ So What            ]     Artist [ Miles Davis     ]
Album [ Kind of Blue       ]     Year   [ 1959 ]
[x] Embed cover    (cover thumbnail, "Find cover" button)
Source: MusicBrainz · confidence 0.87        [ Re-lookup ]
```
Alles andere (Genre, Station, Roh-Titel) unter „Advanced“.

## 3. Onboarding (5 Screens, überspringbar)

1. **Welcome** — „Record any internet radio station. Keep the songs you like, tagged and
   organized.“ + Rechtstext-Kurzfassung (privat, nicht teilen).
2. **Notifications** — „Android needs a notification to keep recording while your screen is off.“
   → Permission-Request mit Kontext.
3. **Battery** — „Some phones stop background work. Allow RadioGrab to run without battery
   restrictions.“ → Button „Open battery settings“ + „Test background recording for 2 minutes“
   (Selbsttest, der wirklich prüft, ob nach 2 min Screen-off weiter Bytes fließen).
4. **Pick stations** — Land/Sprache aus Geräteeinstellungen vorbelegt, 3 Genres-Chips, „Add
   sample favourites“.
5. **First recording** — Demo mit einem freien Sender (z. B. SomaFM), erklärt Titel-Erkennung
   live: „Watch the title change — each song becomes its own file.“

## 4. Fehler- und Leerzustände (English, konkret, ohne Schuldzuweisung)

| Situation | Copy |
|---|---|
| Sender down | „This station isn’t responding. It may be offline — try again later.“ [Retry] [Open station page] |
| Keine Metadaten | „This station doesn’t send song titles. Recordings are split every 15 minutes — you can change that in Settings.“ |
| Kein Album gefunden | „Album unknown — saved under the station name.“ [Fix manually] |
| Kein WLAN | „Paused: waiting for Wi-Fi (mobile data is off for recordings).“ [Use mobile data once] |
| Akku-Optimierung | „Recording stopped in the background. This phone restricts background apps.“ [How to fix] |
| Speicher voll | „Not enough storage to continue. Free up space or change the save location.“ |
| Rechte entzogen | „RadioGrab can no longer write to your folder. Choose it again.“ |

## 5. Design-System

* **Material 3 Expressive**, dynamische Farbe (Android 12+) + Fallback-Palette.
* Dunkles Theme als Default-Option („Pure black“ für OLED), Light, System.
* Typografie: 1 Display, 3 Headline, 2 Body, 1 Label — nicht mehr.
* Komponenten: `LargeTopAppBar`, `SegmentedButtonRow`, `ListItem` mit Leading-Cover,
  `AssistChip` für Genres, `Snackbar` mit Undo, `BottomSheet` für Player-Details.
* Status nie nur über Farbe: Aufnahme = Icon + Text + pulsierender Punkt + Zeit.
* Ladezustände: Skeleton statt Spinner für Listen; Spinner nur für Aktionen < 2 s.
* Haptik: kurze Vibration bei Start/Stop (abschaltbar).

## 6. Accessibility & Internationalisierung

* Ziel: **TalkBack-vollständig**, 48 dp Mindestgröße, `contentDescription` für Icon-Buttons,
  sinnvolle Fokus-Reihenfolge, `Modifier.semantics { heading() }` für Abschnitte.
* **Umgesetzt (ohne Gerätetest):** Abschnittstitel in den Einstellungen und der Aufnahmestatus sind
  Überschriften (`heading()`); der Positionsregler heißt „Position in der Aufnahme“; die
  Knopfreihe der Wiedergabeleiste bricht bei großer Schrift um (`FlowRow` statt `Row`); Cover haben
  Beschreibungen. Die App benutzt keine Icon-Buttons ohne Text — es gibt deshalb nichts zu
  beschriften, was nicht schon Text ist. **Offen und nur am Gerät prüfbar:** TalkBack-Durchlauf
  aller Flows, 200 %-Schrift in jeder Ansicht, Kontrastmessung.
* Kontrast ≥ 4,5:1; Schriftskalierung bis 200 % ohne Abschneiden (Test!).
* Strings **nur** aus `strings.xml`, `values/` = Englisch (Default). Weitere Sprachen später ohne
  Codeänderung; Datum/Zeit über `DateTimeFormatter.ofLocalized…`.
* Keine Anglizismen-Kollisionen: „Recording“ (Vorgang) vs. „Recording“ (Datei) → in der UI
  „Recorder“ (Tab und Vorgang) und „Recordings“ (Dateien).

## 7. Performance der UI

* Bibliothek mit **Paging 3** (`PagingSource` auf Room-Query), Seiten à 50 — 100 000 Tracks
  bleiben flüssig.
* Coil mit `memoryCachePolicy` + 200-px-Thumbnails statt Original-Cover.
* Fortschritt der Aufnahme: `StateFlow` mit 1 Hz, `collectAsStateWithLifecycle` — kein
  Recomposition-Sturm.
* Baseline Profile für Kaltstart (Jetpack Compose + Room + Media3 initialisieren).
* Kein `Flow` im Capture-Hot-Path; UI liest nur aggregierte Werte.

## 7a. Umsetzungsstand des ersten UI-Schnitts

Vier Tabs; jeder ist ein eigener Bildschirm (`LivePlayerScreen`, `RecordScreen`, `LibraryScreen`,
`SettingsScreen`), die Navigation ist eine `NavigationBar` über einem `Scaffold` — darüber eine
**Mini-Leiste** (`MiniPlayer`), die erscheint, sobald ein Sender live läuft und man einen anderen
Tab ansieht.

| Tab | Inhalt | Stand |
|---|---|---|
| **Live** | Sender suchen/antippen, Favoriten oben, „Live hören“ (MediaController → `PlaybackService`), Statuszeile (verbindet/puffert/läuft/pausiert), Abspielen/Pause, Stop, **Sleep-Timer** 15/30/60/90 min, **Tempo** 1,0/1,25/1,5/2,0× | implementiert (MediaSession: Benachrichtigung, Lockscreen, Kopfhörertasten) |
| **Aufnehmen** | Senderzeilen mit **Qualitätszeile** samt „Zeitplan“-Knopf im Info-Dialog (Codec · Bitrate · HLS) und Knopf „Info“ (Dialog: Land/Sprache/Tags, Aufrufe/Stimmen, Homepage, Warnung bei „zuletzt nicht erreichbar“, HLS-Hinweis), „Nur live“ statt „Aufnehmen“ bei HLS, Statuskarte (läuft/bereit, Sender, Titel, Meldung, Dateien/Bytes, **Host der Aufnahme**), „Liste“ (Import einer `.m3u`/`.pls`-Datei über SAF), „Letzte Sitzungen“ (Verlauf aus Room, mit Zeitplan-Hinweis, wenn ein Plan gestartet hat), Suchfeld + Ergebnisliste aus dem Katalog (mit „☆/★“ für Favoriten), Favoriten ganz oben, „Eigene URL“ (Dialog, HTTP/HTTPS, Playlist-Auflösung), „Aufnehmen“/„Stoppen“ | implementiert |
| **Bibliothek** | Fach **„Quarantäne (n)“** (verschobene Aufnahmen mit „Zurückholen“/„Endgültig löschen“, `Quarantine` im Kern), Wiedergabeleiste (Regler, Zeitangabe, −15 s/+30 s, Pause/Stop), „Tag“-Dialog (Titel/Künstler/Album neu schreiben), Gruppierung nach Tag/Künstler/Album/Sender/**Genre** (`LibraryQuery.groups`; Genre stammt aus `TCON`, bei Einzeltiteln aus dem `icy-genre`-Header, bei Sendungen „Spoken Word“/„DJ Mix“), Dauer/Bitrate je Aufnahme (`Mp3Probe`), Filter „prüfen“/**„Dubletten“**, Etikett „Duplikat“, „weiterhören“ (Position aus Room, Etikett „ab 12:30“, Knopf „Von vorn“, `ResumePolicy`), Suchfeld + Sortierung (Neueste/Älteste/Gespielt/Größte, `LibraryQuery`), oben „Im WLAN am PC“ (LAN-Server starten/stoppen, Adresse, ZIP-Download im Browser), dann Aufnahmen (neueste zuerst) mit **Cover** und Titel/Künstler **aus dem ID3-Tag**, `MIX`/`SHOW`-Etikett, Zeit/Größe/Kapitelzahl, Abspielen/Pause (Media3), „Kapitel“ (Dialog, Tipp springt an die Stelle), „Exportieren“ (einzeln und alle), Löschen mit Rückfrage | implementiert |
| **Einstellungen** | „Über“ (Version, Lizenztext, Quellen, Datenschutz), Schnittmodus (Titel+Stille / nur Titel / feste Intervalle), **Stille-Suche**: Vorlauf/Nachlauf in ms (0–2000), „DJ-Sets als eine Datei“, „Nachlauf abtrennen“, „Stations-API abfragen“, „Cover einbetten“, „Ablage“: Musikordner + eigener SAF-Ordner (mit „Ordner wählen“/„Entfernen“), **Zeitpläne** (Liste mit An/Aus/Löschen, „nächster: Mo 07:30“, Dialog: Sender aus Favoriten, `HH:mm`, Dauer, Wochentage, Hinweis + Knopf für `SCHEDULE_EXACT_ALARM`) | implementiert (Schnitt ab der nächsten Aufnahme, Kopier-Schalter sofort) |

Offen (Reihenfolge in `docs/10`): Vollbild-Player mit Slider, Tempo-Regler für Talk,
Auto-Browsing (`MediaLibraryService`), Cover aus MusicBrainz/CAA (zweite Quelle),
eigene Sendungs-Detailseite, Verlauf und Bibliotheks-DB (Room), „Needs review“, Widgets.

## 7b. DJ-Mixe und Sendungen in der Oberfläche (English Copy)

Sendungen sind **keine** Songs und werden auch nicht so angezeigt:

* **Library-Tabs:** `Tracks` · `Shows & mixes` · `Stations`. Sendungen zeigen Dauer (1:58:12),
  Sender, Datum und die Anzahl der Kapitel, kein Cover-Raster aus 40 Covern.
* **Detailseite einer Sendung:** Kapitelliste aus der Titelliste (`00:00 Intro`, `06:12 Artist —
  Track`, …), Tap springt im Player an die Stelle, „Export cue sheet“.
  **Umsetzungsstand:** Kapitel-Dialog in der Bibliothek **implementiert** (liest
  `…​.tracklist.json`, `MediaItem` wird direkt mit Startposition gesetzt); eine eigene Detailseite
  und „Export cue sheet“ aus der App fehlen noch (das Cue-Sheet schreibt der Kern neben die Datei).
* **Badges in der Tagesansicht:** `MIX`, `SHOW`, `JINGLE`, `TRUNCATED` — mit Tooltip
  („One continuous set — kept as a single file“).
* **Einstellungen:** `Keep DJ sets as one file` (Default an) mit Unterzeile
  „Titles announced inside a set become chapters instead of separate files.“ und
  `Show detection sensitivity` (Conservative / Balanced / Aggressive).
* **Warum ist das eine Datei?** Ein Info-Dialog nennt die auslösenden Signale
  (z. B. „No silence between titles · Show name: Essential Mix“) — die Automatik bleibt erklärbar
  und mit einem Tap überstimmbar („Split this show into tracks“).

## 8. Was bewusst NICHT in v1 kommt

* Social/Sharing von Aufnahmen (rechtlich heikel, siehe Kap. 01).
* Cloud-Konto/Login.
* Chromecast (optionaler „play“-Flavor, GPL-/Blob-Frage).
* Aufnahme von Spotify/YouTube (kein Stream-Zugriff, rechtlich unzulässig).
* Automatische Playlist-Erzeugung „wie ein DJ“ (später, nice-to-have).
