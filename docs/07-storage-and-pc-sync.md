# 07 — Speicher, Ablage, Transfer auf den PC

## 1. Drei Speicherorte, drei Zwecke

| Ort | Pfad | Zweck | Vor-/Nachteile |
|---|---|---|---|
| **App-intern** | `filesDir/recordings/…` oder `getExternalFilesDir("recordings")` | Arbeitsdatei während der Aufnahme | kein Permission-Prompt, atomare Writes, von anderen Apps unsichtbar, wird bei Deinstallation gelöscht |
| **MediaStore** | `Music/RadioGrab/<Datum>/…` | sichtbar für jeden Player, MTP/USB, Google-Fotos-fremd | Skoped Storage, `IS_PENDING`-Trick, Löschen braucht `createDeleteRequest` (API 30+) |
| **SAF-Baum** | vom Nutzer gewählter Ordner (z. B. Syncthing-, Nextcloud-, SD-Karten-Ordner) | automatischer Export in eine Sync-/Cloud-Struktur ohne Cloud-SDK | einmalige Freigabe (`takePersistableUriPermission`), Schreiben per `DocumentsContract` ist langsamer |

**Design:** Aufnahme **immer** in den App-internen Speicher (robust, keine Rechte-Fehler mitten in
der Nacht), danach **Export** in MediaStore und/oder SAF. Der Export ist idempotent und
wiederholbar (Queue in Room, `exported_at`).

## 2. MediaStore-Export (korrekt und absturzsicher)

```kotlin
suspend fun exportToMediaStore(ctx: Context, src: File, meta: TrackMeta): Uri = withContext(IO) {
    val rel = "Music/RadioGrab/${meta.day}/${meta.fileName}"
    val values = ContentValues().apply {
        put(MediaStore.Audio.Media.DISPLAY_NAME, meta.fileName)
        put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
        put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/RadioGrab/${meta.day}")
        put(MediaStore.Audio.Media.IS_PENDING, 1)                 // unsichtbar bis fertig
        put(MediaStore.Audio.Media.TITLE, meta.title)
        put(MediaStore.Audio.Media.ARTIST, meta.artist)
        put(MediaStore.Audio.Media.ALBUM, meta.album)
        put(MediaStore.Audio.Media.YEAR, meta.year)
        put(MediaStore.Audio.Media.IS_MUSIC, 1)
        put(MediaStore.Audio.Media.DATE_ADDED, meta.recordedAtSec)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
        ?: error("MediaStore insert failed")
    resolver.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out, 64 * 1024) } }
    values.clear().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
    resolver.update(uri, values, null, null)
    uri
}
```

Regeln:
* `IS_PENDING=1` → kein halbfertiger Track in der Player-App des Nutzers. (Nur API 29+; auf
  API 26–28 existiert die Spalte nicht.)
* Bei `SecurityException`/`RecoverableSecurityException` (API 29) → `MediaStore.createWriteRequest`
  bzw. `createDeleteRequest` (API 30+) mit `IntentSenderRequest` über die UI einholen.
* Ab API 29 ist `WRITE_EXTERNAL_STORAGE` für App-eigene Dateien weder nötig noch erlaubt. Für
  **API 26–28** gilt: entweder `WRITE_EXTERNAL_STORAGE` (maxSdkVersion=28) deklarieren, oder —
  sauberer — nur app-intern schreiben und per `MediaScannerConnection.scanFile()` bekanntmachen.
  Empfehlung: Legacy-Pfad nur app-intern + Scan, kein zusätzlicher Permission-Dialog.
* `YEAR`, `TRACK`, `GENRE` werden von manchen ROMs/MediaScannern ignoriert oder überschrieben —
  verbindlich sind die Werte im ID3-Tag der Datei. Der MediaStore-Eintrag ist Komfort
  (Sortierung/Anzeige), nicht die Quelle der Wahrheit.

### 1a. Datenbank (Room) — Zustand, den eine Datei nicht tragen kann

`app/…/data/` (Room 2.7, KSP): die Tabellen `recordings` und `sessions` (Verlauf, `version = 2`).

| Spalte | Zweck |
|---|---|
| `path` (PK) | Pfad **relativ** zu `filesDir/RadioGrab` — stabil über Backups/Restores |
| `title`/`artist`/`album`/`station`/`kind` | Metadaten-Cache aus dem ID3-Tag (die Liste muss nicht bei jedem Öffnen alle Tags lesen) |
| `sizeBytes`, `recordedAtMs` | Anzeige/Sortierung |
| `exportedAtMs` | wann zuletzt exportiert (MediaStore/SAF) — `null` = noch nicht |
| `playCount`, `lastPlayedAtMs` | wie oft gehört (Basis für „zuletzt gehört“/Verlauf) |
| `needsReview` | Platzhalter für „Needs review“ aus der Confidence-Logik |

Die Tabelle `sessions` schreibt der Aufnahme-Dienst beim Beenden (`recordSession`): Sender,
Start/Ende, Dateien/Bytes, Grund („Nutzer hat gestoppt“, „Beendet: …“, „Zeitbudget erschöpft“) und
`interrupted`. Damit erscheinen auch Läufe, die **keine** Datei erzeugt haben (Stream tot) — genau
der Fall, in dem der Nutzer wissen will, was los war. Der Aufnahme-Tab zeigt die letzten fünf
(`SessionsViewModel`), `prune()` hält die Tabelle bei 200 Zeilen.

Regeln: Die Datenbank ist **abgeleitet** — `refresh()` scannt den Ordner und gleicht ab
(`prune` löscht Zeilen ohne Datei, neue Dateien werden eingetragen, vorhandener Zustand bleibt).
Deshalb `fallbackToDestructiveMigration(true)`: Metadaten verlieren ist billiger als eine App, die
nach einem Update nicht startet. Verlauf/Dedup-Tabellen kommen mit eigener Migration (M5).

### 2a. Umsetzung in der App (Stand M1b/M4)

`app/…/MediaStoreExport.kt` setzt § 2 um — bewusst **nach** dem Schließen der Datei, nie während
der Aufnahme:

* **API 29+:** `resolver.insert(Audio.Media.EXTERNAL_CONTENT_URI)` mit `RELATIVE_PATH =
  Music/RadioGrab/<yyyy-MM-dd>`, `IS_PENDING=1`, Kopie in 64-kB-Blöcken, dann `IS_PENDING=0`.
  Schlägt etwas fehl, wird der Eintrag wieder gelöscht (keine ewig „pending“ Datei).
* **API 26–28:** weder `RELATIVE_PATH` noch `IS_PENDING` — deshalb Kopie nach
  `getExternalFilesDir(DIRECTORY_MUSIC)/RadioGrab/<Tag>/` plus `MediaScannerConnection.scanFile()`.
  Kein `WRITE_EXTERNAL_STORAGE`, kein Dialog (der in § 2 empfohlene Legacy-Weg).
* **Idempotent:** vor dem Kopieren wird per `DISPLAY_NAME` + `RELATIVE_PATH` gesucht; existiert der
  Eintrag, gilt er als „schon vorhanden“. „Alle exportieren“ in der Bibliothek darf also beliebig
  oft laufen.
* **Metadaten:** `TITLE`/`ARTIST`/`ALBUM`/`YEAR` kommen aus den ID3-Frames der Datei
  (`TrackTags` liest den Block, den der Kern geschrieben hat); `ALBUM` fällt auf den Sender zurück
  (§ 7.4 in `docs/05`). Verbindlich bleibt der Tag **in** der Datei.
* **Woher der Tag-Ordner kommt:** aus dem Dateidatum, nicht aus „jetzt“ — ein Nachtexport nach
  Mitternacht landet sonst im falschen Tag.
* **Auslöser:** Einstellung „In den Musikordner kopieren“ (Default **an**, Antwort auf die offene
  Frage in `docs/11` § 7); der Dienst exportiert jede fertige Datei auf einem eigenen Thread
  (`radiograb-export`), die Bibliothek bietet „Exportieren“ je Datei und für alle.
* **Offen:** SAF-Baum (§ 3) und eine persistente Export-Queue in Room (`exported_at`,
  Wiederholung nach Fehlern) — heute ist der Export best-effort und wird beim nächsten Lauf
  erneut versucht.

### 2b. LAN-Server in der App („Open on computer“)

`app/…/LanServer.kt` — ein kleiner HTTP-Server (ein Thread pro Verbindung, `Connection: close`),
der den Aufnahmeordner im Heimnetz lesbar macht: Dateiliste unter `/`, MP3s mit
`Range`-Unterstützung (206 + `Content-Range`), nichts anderes. Bewusst **nur lesen**, keine
Uploads, kein Löschen; `..`-Pfade werden aufgelöst und abgewiesen (`resolve()`), `GET`/`HEAD` sind
die einzigen Methoden. Der Server läuft, solange die App läuft (`LanServerViewModel`), Port 8080,
Anzeige der Adresse in der Bibliothek. **ZIP-Download implementiert:** `/zip` baut das Archiv über
`ZipExport` auf die Platte (nie in den Heap), Grenzen 2 000 Dateien / 2 GB (`413` statt Abbruch),
`Content-Disposition` mit Tagesdatum, Archiv wird nach dem Senden gelöscht.
**Zugriffsschutz implementiert:** Ist in den Einstellungen („Freigabe im WLAN“) ein Code gesetzt
(`LanAccess`, 16 Zeichen aus einem verwechslungsfreien Vorrat), beantwortet der Server jede Anfrage
ohne passenden Code mit `401` — geprüft **vor** der Pfadauflösung, damit auch die Existenz einer
Datei nicht verraten wird. Der Code darf in der Adresse stehen (`…?t=CODE`) oder als Kopfzeile
`X-RadioGrab-Token` kommen; die Adresse in der Bibliothek enthält ihn bereits, und die Links der
Dateiliste tragen ihn mit (sonst wäre jeder Klick ein `401`). Verglichen wird über
`MessageDigest.isEqual` (kein früher Abbruch).
**Tagesweise Auslieferung implementiert** (`DayExport`): `/zip/<tag>` (Archiv nur dieses Tages, Datei
`RadioGrab-<tag>.zip`), `/day/<tag>.m3u` (Playlist mit **absoluten** Adressen — ein PC-Player, der die
Liste als Datei bekommt, kann relative Pfade nicht auflösen; Beschriftung ist der Dateiname, es werden
keine Titel geraten; Cue/JSON bleiben draußen) und `/manifest.json` (Tage mit Datei- und Bytezahl,
von Hand geschrieben — der Kern hat bewusst keinen JSON-Encoder). Die Startseite listet die Tage mit
ZIP- und M3U-Link; ein unbekannter Tag ist `404` und kein leeres Archiv. Offen: QR-Code.

## 3. SAF-Auto-Export (der „Cloud ohne Cloud“-Trick)

**Umsetzungsstand (App):** `app/…/SafExport.kt` — `ActivityResultContracts.OpenDocumentTree` in den
Einstellungen, `takePersistableUriPermission` (Freigabe überlebt den Neustart), Schreiben über
`DocumentsContract` (kein `DocumentFile`-Paket): Tagesordner wird gesucht oder angelegt
(`<Tag>/<Dateiname>`), vorhandene Dateien werden **nicht** überschrieben (idempotent), eine
entzogene Freigabe räumt sich selbst ab. Beide Ziele (MediaStore, SAF) laufen über
`RecordingExport` — ein Ziel kann scheitern, ohne das andere zu verhindern. Kein SAF-SDK, kein
OAuth, kein Konto.

Der Nutzer wählt **einmal** einen Ordner (z. B. `Syncthing/RadioGrab` oder
`Nextcloud/auto-upload`). Danach schreibt die App jede Datei dorthin; die Sync-App des Nutzers
erledigt den Rest — kein OAuth, keine Server-Integration, keine Datenschutzfrage.

```kotlin
val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
             Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
             Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
}
// onActivityResult:
ctx.contentResolver.takePersistableUriPermission(uri, WRITE or READ)
```

Schreiben in Unterordner: `DocumentsContract.createDocument(...)` bzw.
`DocumentFile.fromTreeUri(ctx, tree).createDirectory(day)`; Datei-Kopien in 64-kB-Blöcken, im
`Dispatchers.IO`, mit Fortschritt und Retry. Vorher `DocumentFile.exists()` prüfen (Idempotenz).

Nachteile, die man kennen muss: SAF ist je nach Provider 2–10× langsamer als direktes Schreiben;
manche Provider unterstützen kein `rename`/`move`; `DocumentsContract` liefert keine verlässlichen
Größenangaben. Deshalb: Export im Hintergrund (Worker, `setForeground` nicht nötig), mit
`QuotaExceededException`-Behandlung.

## 4. Ordner- und Dateistruktur (identisch in allen Zielen)

```
Music/RadioGrab/
├── 2026-12-26/
│   ├── 13-45 Radio Example - Miles Davis - So What.mp3
│   ├── 13-50 Radio Example - Bill Evans - Waltz for Debby.mp3
│   ├── RadioGrab-2026-12-26.m3u        ← Tages-Playlist (PC-freundlich)
│   └── RadioGrab-2026-12-26.json       ← Manifest: Sender, Zeiten, Roh-Titel, Tags
├── 2026-12-27/…
└── _quarantine/          ← aus dem Bestand genommene Aufnahmen (Struktur darunter bleibt)
    └── 2026-12-26/13-45 Radio Example - ….mp3
```

`_recovered/` (aus `.part`-Resten gerettet) und `_quarantine/` (absichtlich weggeräumt) sind die
beiden Sonderordner: Beide erscheinen **nicht** im normalen Bestand, sondern in eigenen Fächern der
Bibliothek — nichts verschwindet still, nichts wird gelöscht, was man noch brauchen könnte.

* Die M3U macht den Tag auf dem PC in VLC sofort abspielbar.
* Das JSON-Manifest erlaubt Re-Import/Re-Tagging und dient als Beweis für den Nutzer
  („was habe ich wann aufgenommen“), ohne die DB zu exportieren.
* Eine Session-Datei `… .cue` optional, wenn der Nutzer kontinuierlich aufnimmt
  (`INDEX 01 mm:ss:ff` pro Titel) — kompatibel mit foobar2000/„Album Player“.

## 5. Transfer zum PC: Optionen im Vergleich

| Option | Aufwand | Nutzererlebnis | Unsere Bewertung |
|---|---|---|---|
| **USB/MTP** (MediaStore) | 0 (nichts zu bauen) | Dateien im Explorer unter `Music/RadioGrab` | Pflicht, weil gratis |
| **LAN-HTTP-Server in der App** + QR-Code (`http://192.168.x.y:8765`) | ~400 LOC (NanoHTTPD) | Browser öffnen, durch Tage browsen, Album als ZIP ziehen | **Empfehlung für v1** |
| **WebDAV-Server in der App** (gleicher Server, `PROPFIND`/`GET`) | +200 LOC | Windows/macOS mappen das Telefon als Netzlaufwerk | v1.1, „Power-Feature“ |
| **SAF-Ordner in Syncthing/Nextcloud** | ~150 LOC | automatisch, geräteübergreifend | **Empfehlung als Default für „automatisch auf den PC“** |
| Google Drive API (OAuth) | hoch (Konsolen-Setup, Review) | bequem | nur wenn Play-Zwang; Datenschutz schlechter |
| SFTP/FTP-Client | mittel | für NAS-Nutzer | optional v2 |
| `adb pull` / Termux-Skript | 0 | für Entwickler | dokumentieren |

### 5.1 LAN-Server: sicher und schlank

* Bindet auf `0.0.0.0:8765`, zeigt im UI die lokale IP + QR-Code.
* Nur im lokalen Netz: Prüfe `NetworkInterface`-IP-Bereiche, optional 4-stellige PIN
  (`Authorization: Bearer`-Header oder Cookie), Log der Zugriffe.
* Endpunkte: `GET /` (HTML-Liste, server-side gerendert), `GET /day/2026-12-26`, `GET /file/…`,
  `GET /zip/2026-12-26`, `GET /manifest.json`.
* Lifecycle: `dataSync`-FGS oder `shortService` nur solange das UI offen/aktiv ist; Auto-Stop nach
  10 min Inaktivität. **Nie** dauerhaft im Hintergrund.
* Cleartext-HTTP im LAN ist okay, muss aber in der `network_security_config` nur für das lokale
  Interface erlaubt werden (Client-Verbindungen zu lokalen Adressen sind unkritisch, aber Android
  blockt Cleartext per Default für alle Domains → Ausnahme definieren).

```xml
<!-- res/xml/network_security_config.xml -->
<network-security-config>
    <base-config cleartextTrafficPermitted="false" />
    <domain-config cleartextTrafficPermitted="true">
        <domain includeSubdomains="false">127.0.0.1</domain>
        <domain includeSubdomains="false">localhost</domain>
    </domain-config>
</network-security-config>
```

## 6. Aufräumen, Quoten, Lebenszyklus

* **Speicherwächter:** vor jedem Track-Start `StatFs` prüfen; < 500 MB → Aufnahme stoppen mit
  Notification („Storage almost full — recording stopped“).
* **Auto-Delete-Regel** (optional): „lösche Aufnahmen älter als N Tage, außer Favoriten/gepinnt“,
  als WorkManager-Job nächtlich, mit Vorschau („would delete 214 tracks, 3.1 GB“).
* **Papierkorb:** Löschen verschiebt in `trash/` mit 7 Tagen Aufbewahrung + Undo-Snackbar.
* **Backup:** `Settings → Export` schreibt ein JSON mit Sendern, Favoriten, Schedules, Settings
  (keine Audiodateien). Import validiert Version + Schema.
* **Deinstallation:** App-interner Speicher verschwindet — deshalb ist der MediaStore-/SAF-Export
  nicht optional, sondern Default `true` mit Hinweis im Onboarding.

## 7. Wiedergabe vom PC (ohne Sync)

Zwei Wege, die im UI erklärt werden sollten:

1. **„Open on computer“** → zeigt URL `http://<ip>:8765` + QR-Code, mit dem Hinweis, dass das
   Telefon im gleichen WLAN sein muss und die App geöffnet bleiben sollte.
2. **„Copy to computer“** → exportiert in MediaStore und zeigt „Connect via USB and open
   `Music/RadioGrab` on your computer“ (MTP).

## 8. Warum kein Cloud-Konto in v1

* Kein OAuth-Review, keine Token-Verwaltung, keine Serverkosten.
* Datenschutz: Aufnahmen bleiben lokal (wichtig für Radiomitschnitte mit personenbezogenen
  Beiträgen).
* Wer Cloud will, bekommt sie über SAF + Syncthing/Nextcloud/Drive-Desktop — bewährte, vom Nutzer
  kontrollierte Wege.
