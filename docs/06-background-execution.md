# 06 — Hintergrundbetrieb, Android 14–17, Akku

Dies ist der Teil, an dem vergleichbare Apps scheitern. Die Regeln haben sich 2024–2026 dreimal
verschärft; das Design muss sie **einplanen**, nicht umgehen.

## 1. Die drei Regime im Überblick

| Frage | Antwort 2026 |
|---|---|
| Darf eine App stundenlang im Hintergrund Netz lesen und Dateien schreiben? | Ja, aber nur in einem **Vordergrunddienst (FGS)** mit passendem Typ. |
| Gibt es ein Zeitlimit? | `dataSync` und `mediaProcessing`: **6 h pro 24 h** (targetSdk ≥ 35). `mediaPlayback`: **kein** Limit. `shortService`: ~3 min. |
| Darf man den FGS aus dem Hintergrund starten? | Nur mit Ausnahme (Nutzeraktion, exakter Alarm, FCM, Boot bei manchen Typen **nicht**). |
| Was gilt ab Android 17 zusätzlich? | **Background-Audio-Hardening**: Audio-Wiedergabe/-Fokus/-Lautstärke im Hintergrund braucht sichtbare Activity oder FGS mit *while-in-use*-Fähigkeit; sonst **stille** Fehler. |

Belege: [FGS-Timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout),
[FGS-Typen](https://developer.android.com/develop/background-work/services/fgs/service-types),
[Android 15 Changes](https://developer.android.com/about/versions/15/changes/foreground-service-types),
[Android 17 Background-Audio](https://developer.android.com/about/versions/17/changes/bg-audio).

## 2. Typauswahl für unsere zwei Rollen

### 2.1 Player → `mediaPlayback`

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<service
    android:name=".playback.PlaybackService"
    android:foregroundServiceType="mediaPlayback"
    android:exported="true">
    <intent-filter>
        <action android:name="androidx.media3.session.MediaSessionService" />
    </intent-filter>
</service>
```

`MediaSessionService` übernimmt Start/Stop des FGS, Notification, MediaSession, Audio-Fokus. Damit
ist die Android-17-Härtung **strukturell erfüllt** (Google empfiehlt genau das).

**Umsetzungsstand (M3):** `app/…/PlaybackService.kt` — `MediaSessionService` mit `ExoPlayer`
(Audio-Fokus an, „Kopfhörer raus → Pause“), `MediaSession` ohne eigene Activity, Standard-
Benachrichtigung von Media3. `onTaskRemoved` beendet den Dienst **nur**, wenn nichts läuft (der
häufigste Fehler an dieser Stelle). Die Oberfläche hält keinen Player, sondern einen
`MediaController` (`LivePlayerViewModel`) — deshalb überlebt die Wiedergabe den Activity-Tod. Der
**Sleep-Timer** liegt aus demselben Grund im Dienst (`onStartCommand` → `Handler.postDelayed` →
`player.pause()`): ein Timer im ViewModel würde mit der Activity sterben.
Abweichung zur Skizze oben: die Klasse heißt `PlaybackService` (ohne `.playback.`-Paket), damit
Dienst, Session und UI in einem Paket liegen.

### 2.2 Aufnahme ohne Wiedergabe → Eskalationsleiter

```
1. UIDT-Job (API 34+)        JobInfo.Builder(...).setUserInitiated(true) + setNotification()
   └─ kein 6-h-FGS-Budget, sofortiger Start, System-verwaltete Wiederaufnahme
2. dataSync-FGS (alle API)   bis 6 h/24 h, onTimeout() sauber behandeln
3. mediaProcessing-FGS       nur für echte Transcodes (eigenes 6-h-Budget)
4. mediaPlayback-FGS         nur wenn tatsächlich Ton ausgegeben wird (nie „fake“)
```

```kotlin
// UIDT (API 34+)
val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, RecordJobService::class.java))
    .setUserInitiated(true)                       // <-- Kern
    .setRequiredNetwork(NetworkRequest.Builder()
        .addCapability(NET_CAPABILITY_INTERNET).build())
    .setEstimatedNetworkBytes(60L * 1024 * 1024, 60L * 1024 * 1024)  // ~1 h @128k
    .setPersisted(true)
    .build()
jobScheduler.schedule(job)

// im JobService: onStartJob -> engine.start(); setNotification(...) aktualisieren;
// jobFinished(params, false) erst am Ende.
```

Details siehe [User-initiated data transfer](https://developer.android.com/develop/background-work/background-tasks/uidt):
- nur planbar, solange die App sichtbar ist (bzw. Activity-Launch-Recht hat),
- Notification ist Pflicht (`JobService.setNotification`),
- System beendet den Job, wenn er „länger als nötig“ läuft → bei Dauerstrom-Aufnahme heißt das:
  Der Stream endet nie; deshalb **definieren wir Aufnahme-Sessions mit Ende** (Zeitfenster,
  z. B. 2 h) und starten die nächste Session neu. Das ist auch fachlich richtig (Tagesordner,
  Dateigrößen, Recovery).
- Quotas: unabhängig von App-Standby-Buckets; AOSP-Defaults ca. 12 h Laufzeit / 24 h kumulativ
  (per DeviceConfig änderbar). Also: eine 8-h-Nachtaufnahme ist unkritisch, eine 3-Tage-Dauerwelle
  nicht.

#### Umsetzung im Code (Stufe 1+2 gebaut, Job-Pfad ungetestet)

Die Aufnahme-Logik liegt seit diesem Schritt in **`CaptureRunner`** und kennt keinen Dienst mehr.
Zwei Hosts hängen denselben Runner ein:

| Host | Datei | Wann |
|---|---|---|
| `dataSync`-Vordergrunddienst | `CaptureService` | immer, außer: Schalter „Lange Aufnahmen“ **an** und Android ≥ 14 |
| user-initiated Job | `UserInitiatedTransferService` (Job-ID 4711) | Schalter an, Android ≥ 14, `JobScheduler.schedule` erfolgreich |

Entscheidung und Fallback-Kette an genau einer Stelle — `CaptureRuntime.start()`:

```
1. Schalter aus oder SDK < 34                → CaptureService (FGS)
2. Schalter an, schedule() == SUCCESS        → UserInitiatedTransferService (UIDT)
3. Schalter an, schedule() == FAILURE        → CaptureService (FGS)
   (typisch: Start aus dem Hintergrund, z. B. durch einen Zeitplan-Alarm)
4. Job läuft, System stoppt ihn              → Aufnahme endet, KEIN Auto-Neustart,
                                               SessionMarker bietet „Fortsetzen“ an
```

Die Wahl selbst ist eine reine Funktion (`CaptureBackend.choose`, in `CaptureBackendTest`
festgenagelt), damit sie ohne Gerät prüfbar ist. Was die App **anzeigt**: In der Aufnahmekarte steht
unter Dateien/Größe, wo die Aufnahme läuft — „Lange Aufnahme (Job ohne 6-h-Grenze)“ oder
„Job nicht angenommen – Vordergrunddienst (6-h-Grenze)“. Ein stiller Fallback wäre die schlechtere
Lösung, weil der Nutzer sonst nicht weiß, warum seine Nachtsendung abgeschnitten wurde.

Zwei Punkte, die den Rahmen ehrlich abstecken:

* **Der Job-Pfad ist auf keinem Gerät gelaufen** (kein Emulator in der CI, siehe `docs/11` § 2).
  Deshalb ist er ein Opt-in und nicht der Standard.
* **Absicht ohne Auto-Neustart:** Die Anfrage liegt in `CaptureRequest` auf der Platte (der Job kann
  später starten als geplant, auch nach einem Prozess-Tod), wird aber **einmalig** verbraucht.
  `onStopJob` gibt `false` zurück: Eine Aufnahme, die das System abgelehnt hat, soll nicht Stunden
  später von selbst beginnen.

Der „Stop“-Knopf der Benachrichtigung geht über einen expliziten Broadcast an
`StopCaptureReceiver` statt an den Dienst: Läuft die Aufnahme im Job, gibt es keinen
Vordergrunddienst, und `startService` aus dem Hintergrund wäre verboten.

### 2.3 Warum kein `specialUse`?

`specialUse` ist der Joker für Fälle, die kein Typ abdeckt; er verlangt eine
`PROPERTY_SPECIAL_USE_FGS_SUBTYPE`-Deklaration und wird im Play-Review einzeln geprüft. „Radio
aufnehmen“ ist Datenübertragung → `dataSync`/UIDT passt sachlich. Also: **nicht** nötig.

## 3. Startzeitpunkte (Background-Start-Regeln)

| Auslöser | FGS-Start erlaubt? | Konsequenz |
|---|---|---|
| Nutzer tippt „Record“ (App sichtbar) | ✅ | Standardfall, volle 6 h Datenbudget |
| Nutzer tippt in Notification/Widget | ✅ | ✅ (Nutzeraktion) |
| Exakter Alarm (`setAlarmClock`/`setExactAndAllowWhileIdle`) | ✅ | Planung von Aufnahmen; braucht `SCHEDULE_EXACT_ALARM` (Nutzerfreigabe) |
| `BOOT_COMPLETED` | ⚠️ **nein** für `dataSync`/`mediaPlayback` (targetSdk ≥ 35) | Nach Neustart: Notification „Recording was interrupted — tap to resume“ |
| WorkManager-Worker (regulär) | ✅ nur als `setForeground()` mit Typ | Für kurze Nacharbeiten, nicht für Daueraufnahme |
| Timer/Handler im Hintergrund | ❌ | – |

### 3.1 Zeitpläne korrekt bauen

```kotlin
val am = context.getSystemService(AlarmManager::class.java)
if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
    am.setAlarmClock(                       // darf FGS aus dem Hintergrund starten
        AlarmManager.AlarmClockInfo(triggerAt, showIntent),
        recordPendingIntent)
} else {
    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, recordPendingIntent)  // Fallback
}
```

* **Implementiert** (`schedule/ScheduleAlarms.kt`, `ScheduleReceiver.kt`): `setAlarmClock` mit
  `AlarmClockInfo` + App-Öffnen-PendingIntent, Fallback `setAndAllowWhileIdle`, Neuberechnung nach
  Boot/Update/Freigabe-Änderung, `stopAfterMs` beendet die Aufnahme nach der geplanten Dauer
  (Grund „Zeitplan beendet“ im Verlauf, `data/SessionEntity`).
* `USE_EXACT_ALARM` **nicht** deklarieren (Play-Policy: nur Wecker/Kalender).
* `SCHEDULE_EXACT_ALARM` deklarieren + `ACTION_REQUEST_SCHEDULE_EXACT_ALARM` anbieten +
  `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` behandeln (Alarme neu setzen).
* Nach jedem Boot/App-Update/Alarm alle Schedules neu berechnen (idempotent, `schedule_id`).

### 3.2 Android 17 und geplante Wiedergabe

Android 17 dämpft Audio-APIs im Hintergrund (still!). Für **Aufnahme** irrelevant (wir schreiben
Bytes, kein `AudioTrack`). Für **automatisches Abspielen** zu einer Uhrzeit heißt es: ohne
sichtbare Activity oder WIU-FGS kann der Ton ausbleiben. Lösung: geplante Aktionen sind
standardmäßig **Aufnahmen**; „Play at 7:00“ gibt es nur als Notification, die der Nutzer antippt
(und selbst dann ist der Start nutzerinitiiert).

## 4. Notification-Design (Pflicht und Chance)

```
┌───────────────────────────────────────────────┐
│ ● RadioGrab · Recording 3 streams             │
│   Radio Example — Miles Davis · So What       │
│   00:42:13 · 78 MB · 128 kbps                 │
│   [Pause]  [Stop all]  [Open library]         │
└───────────────────────────────────────────────┘
```

* Ein FGS = **eine** Notification; bei mehreren Streams eine Sammel-Notification
  (`NotificationCompat.InboxStyle` oder `setShortcutId`-Gruppe).
* Fortschritt/Bytes nur alle 5 s aktualisieren (Akku, `setOnlyAlertOnce`).
* `POST_NOTIFICATIONS` (API 33+) **vor** dem ersten Start erklären („So you can see and stop
  recordings from the lock screen“).
* Kanal niedrig (`IMPORTANCE_LOW`), kein Ton, kein Vibrieren; eigener Kanal für Fehler.

## 5. Doze, App Standby, OEM-Manager

| Mechanismus | Wirkung auf uns | Gegenmittel |
|---|---|---|
| **Doze** (Screen off, unbewegt, kein Netzteil) | Netz + Wake-Locks für Nicht-FGS-Apps aus; FGS-App gilt als „aktiv“ | FGS/UIDT läuft weiter; `onTimeout` + Reconnect decken Restrisiken |
| **App Standby Buckets** | Jobs seltener, Netz gedrosselt | UIDT ist von Buckets **ausgenommen** |
| **Battery Saver** | Drosselung von CPU/Netz | Aufnahme funktioniert, Transcode verschieben |
| **OEM „Battery Optimization“** (MIUI, ColorOS, One UI: „App in Standby versetzen“) | Dienst wird nach Minuten gekillt | Onboarding: Anleitung + `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`, Selbsttest („Record 10 min in background“) |
| **Android 17 Memory-Limiter** | Prozess-Tod bei RAM-Überschreitung (`ApplicationExitInfo` → `MemoryLimiter:AnonSwap`) | RAM-Budget einhalten (Kap. 11), Aufnahme-State persistieren |

**Wake-Locks:** Ein `PARTIAL_WAKE_LOCK` ist beim blockierenden Socket-Lesen **nicht** nötig (Daten
wecken die CPU). Ausnahmen: (a) `WifiLock(WIFI_MODE_FULL_HIGH_PERF)` nur während der Aufnahme,
wenn der Gerätetreiber sonst Strom spart und Aussetzer entstehen — messen, nicht raten;
(b) kurzer `PARTIAL_WAKE_LOCK` für die Finalisierung (Tag schreiben, Export) — max. 30 s.

**Nicht** verwenden: `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`-Dialog ohne Not (Play-Policy), endlose
`START_STICKY`-Wiederbelebung nach Nutzer-Stop (Respekt vor dem Nutzerwillen).

## 6. Recovery-State-Machine (das Netz auffangen)

```
App-Prozess tot / Dienst beendet / Gerät neu gestartet
        │
        ├─ Aufnahme war aktiv & Nutzer hat nicht gestoppt
        │     → Notification „Recording interrupted“ [Resume] [Discard]
        │     → Datei bleibt als PARTIAL, `.part` wird bei nächstem Start repariert
        └─ Aufnahme war geplant (Schedule)
              → nächster Alarm feuert normal; verpasste Fenster nicht „nachholen“
```

**Umsetzungsstand:** Der Aufnahme-Dienst existiert als `CaptureService` (`app`) mit
`foregroundServiceType="dataSync"`, gestartet aus einer Nutzeraktion (Button „Aufnehmen“), mit
Benachrichtigung (Stop-Aktion, Titel-Spiegelung).

Neu (M1b, Android-Seite der Recovery):
* **`onTimeout(startId, fgsType)`** (API 35) ist überschrieben: Läuft das `dataSync`-Budget ab,
  beendet sich die Aufnahme **selbst** und ordentlich (Datei schließen, Benachrichtigung
  aktualisieren) statt vom System gekillt zu werden.
* **`SessionMarker`** (JSON in `SharedPreferences`): merkt Sender und Startzeit, solange eine
  Aufnahme läuft, und ob sie sauber endete. Nach Prozess-Kill, Zeitbudget oder hartem Fehler bleibt
  der Marker „unrein“; bei normalem Stop/ Sitzungsende wird er abgeräumt.
* **`RecoveryViewModel`** räumt beim App-Start auf: `PartRecovery.scan()` rettet `*.part`-Dateien
  nach `RadioGrab/_recovered/…`, und eine unterbrochene Sitzung erscheint als Karte
  „Aufnahme unterbrochen“ mit **Fortsetzen**/**Verwerfen**. Bewusst **kein** Auto-Resume: Ein FGS
  darf nicht ohne Nutzeraktion aus dem Hintergrund starten.
* **Offen:** die `UIDT`-Variante (`RecordJobService`, API 34+) samt Fallback-Kette, und das
  Schreiben des Zustands in eine Datenbank (Room) — heute ist es `SharedPreferences`.

Regeln:
* **Nie** automatisch ohne Nutzerinteraktion einen FGS im Hintergrund neu starten (verboten).
* `.part`-Dateien reparieren: MP3-Frames scannen bis zum letzten vollständigen Frame, Header
  schreiben, Rest verwerfen. **Implementiert** (JVM): `PartRecovery` — Toleranz-Parser, neuer
  ID3-Tag aus dem Dateizeitstempel, Ablage unter `_recovered/<Tag>/… Recovered - unknown -
  unknown.mp3`, `.part` erst danach löschen. Reste unter ~1 s werden nur aufgeräumt (abgebrochene
  Verbindung, kein Song). Schlägt die Rettung fehl, bleibt die `.part` liegen — Daten schlagen
  Ordnung.
* `onTimeout` (API 35+) beendet die Aufnahme sauber; der Zustand liegt heute in
  `SharedPreferences` (synchron, ein `apply()`), ab M5 in einer kleinen Room-Transaktion (< 20 ms).

## 7. Ressourcenbudget (Zielwerte, messbar)

| Metrik | Ziel | Messmethode |
|---|---|---|
| CPU (1 Stream, Copy-Pfad) | < 1 % eines Kerns | `adb shell top -H`, Perfetto |
| CPU (1 Stream, AAC→MP3-Echtzeit) | 3–10 % eines Kerns | dito |
| RAM (PSS, 1 Stream + UI) | < 120 MB | `dumpsys meminfo` |
| RAM (Ringpuffer) | 2–8 MB (30 s @128k ≈ 0,5 MB; 3 Streams) | – |
| Akku (1 Stream, WLAN, Screen off) | ~0,5–1,5 %/h | `dumpsys batterystats`, Battery Historian |
| Akku (3 Streams, WLAN) | ~1,5–3 %/h | dito |
| Netz | 58 MB/h @128 kbit/s (Copy) | TrafficStats |
| Wakelock-Zeit | < 5 % der Aufnahmezeit | `dumpsys power` |
| Kaltstart | < 400 ms | Baseline Profile + Macrobenchmark |

## 8. Test-Kommandos (in die CI-Doku aufnehmen)

```bash
# Zeige alle laufenden FGS mit Typ und Laufzeit
adb shell dumpsys activity services <package> | grep -E "fgServiceType|fgRequired|startTime"

# 6-h-Limit der dataSync-FGS auf 60 s verkürzen (Android 15+, debuggable egal)
adb shell device_config put activity_manager data_sync_fgs_timeout_duration 60000
adb shell am compat enable FGS_INTRODUCE_TIME_LIMITS <package>

# UIDT-Job prüfen
adb shell dumpsys jobscheduler | grep -A5 <package>

# Doze erzwingen und Aufnahme prüfen
adb shell dumpsys deviceidle force-idle
adb shell dumpsys deviceidle unforce

# Audio-Hardening (Android 17) hart schalten
adb shell cmd audio set-enable-hardening enable

# Akku-Report
adb shell dumpsys batterystats --reset && sleep 3600 && adb shell dumpsys batterystats
```

## 9. Entscheidung (Kurzfassung)

* **Aufnahme:** UIDT-Job auf API 34+, sonst `dataSync`-FGS mit `onTimeout`-Behandlung.
* **Player:** Media3 `MediaSessionService` (`mediaPlayback`, unbegrenzt).
* **Transcode:** `mediaProcessing`-FGS **nur** im Nachlauf.
* **Schedules:** `setAlarmClock` mit `SCHEDULE_EXACT_ALARM`-Freigabe, Fallback `setAndAllowWhileIdle`.
* **Kein** Fake-Playback, **kein** `USE_EXACT_ALARM`, **kein** Boot-Autostart von FGS.
