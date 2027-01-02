# 12 — Hardwarenähe Tests ohne eigenes Gerät

Was von den Geräte-Risiken (docs/11 § 4b, G1–G15) ohne physisches Telefon prüfbar ist, und wo
Schluss ist. Stand: beide CI-Jobs grün — Kern **233 Tests** mit 842 Zusicherungen, JVM **208 Tests** in 34 Klassen,
**18 Gerätetests** (Läufe `53310114313`, `53289745476`).
Der Gerätejob läuft bei `workflow_dispatch`, auf `main` und **montags 04:00 UTC** (Cron) — ohne festen
Lauf verrotten Gerätetests unbemerkt.

| Ebene | Was | Kosten | Grenze |
|---|---|---|---|
| **L0 JVM** (`coreSelfTest`, `testDebugUnitTest`) | Kern, Dedup, Zeitpläne, Summary | 0, Sekunden | kein Android |
| **L1 Robolectric 4.18** | **vorhanden:** `RoomDatabaseTest` (6 Tests) — Upsert, Abspielzähler, Position, Quarantäne-Verschiebung, Verlauf + `prune`, DB-Version 4; `ScheduleStoreTest` (9), `ScheduleAlarmsTest` (7), `ScheduleReceiverTest` (9) und `CaptureStatusTest` (7) für Ablage, Wecker, Feuern und Aufnahmezustand | 0 | kein Audio, kein FGS, Compose nur teilweise |
| **L2 Emulator in Actions** (`instrumented`-Job, API 34, KVM) | **18 Tests:** Compose-Smoke, Navigation inkl. Activity-Neuaufbau, Zeitplan-Hinweis ohne Favoriten, Verlauf mit echtem DB-Eintrag, Wiederaufnahme-Karte, Berechtigungen, LAN-Server inkl. Tagesauslieferung und Zugriffsschutz | 0 bei öffentlichen Repos | kein echter Tuner-Ton, keine Doze-/OEM-Eigenheiten |
| **L3 Cloud-Geräte** | echte Geräte, echte Funk-Chips | BrowserStack Open Source: frei für öffentliche Repos; Firebase Test Lab läuft **2027-09-30** aus | Datenschutz, Aufwärmzeit |
| **L4 eigenes Gerät** (`tools/device-acceptance.sh`) | G1–G15: Dauerlauf, exakte Alarme, Screen-off, TalkBack | — | einzige Quelle für diese Fälle |

## Was auf der JVM läuft (L1)

`app/src/test/kotlin/…/data/RoomDatabaseTest.kt` (6 Tests) startet die echte Datenbank in einer
In-Memory-Variante unter Robolectric (`sdk=34`, `robolectric.properties`). Das deckt die Lücke, die
bisher niemand gesehen hätte: eine falsche `@Query` oder eine vergessene Entity-Änderung fällt jetzt
als Testfehler auf, nicht als Absturz beim ersten Start. Dazu kommen `SettingsRepositoryTest` (Standardwerte, Persistenz über eine neue Instanz,
Klemmgrenzen 1–180 min / 0–2 s, unbekannter Schnittmodus fällt auf den Standard zurück, Übersetzung
in die `SplitPolicy`), `CaptureNotificationsTest` (Kanal leise und ohne Badge, `ongoing`,
„Stop“-Knopf schickt den Broadcast an `StopCaptureReceiver`, Antippen öffnet `MainActivity`).
Dazu `AutoLibraryTest` (Media-IDs für Android Auto, abspielbar/aufklappbar, Cover als Cache-Datei
inklusive Aufräumen) und `MediaStoreExportTest` (Musikordner-Export: Tagesordner aus dem Dateidatum,
API 29+ über MediaStore, API 26–28 über den app-eigenen Musikordner inklusive Idempotenz — der alte
Weg lässt sich auf einem aktuellen Emulator sonst nie auslösen). Die CI zählt die JVM-Tests **und** verlangt, dass `RoomDatabaseTest` namentlich dabei ist — sonst gilt der Lauf als rot, weil Robolectric still
nichts getan hätte. Die Test-JVM bekommt 1,5 GB Heap — mit den 512 MB von Gradle brach ein Lauf ohne
eigentliche Testfehler ab.

## Lint als Gate

`gradle :app:lintDebug` läuft in der CI und **blockiert**; der Bestand ist inzwischen **0 Fehler,
0 Warnungen**. Versionshinweise („es gibt eine neuere Version von X“) sind in `app/lint.xml`
abgeschaltet — sie hängen an fremden Veröffentlichungen, nicht am Code, und hatten 51 der 62
Warnungen ausgemacht. Beim Einbau hatte Lint echte Befunde, die kein Test gesehen hätte:

* `PlaybackService` gab als Fehlercode eine Konstante aus dem falschen Namensraum zurück
  (`LibraryResult.RESULT_ERROR_BAD_VALUE` → `SessionError.ERROR_BAD_VALUE`) — Media3 erwartet
  `SessionError`-Codes;
* dem `PlaybackService` fehlte der klassische `android.media.browse.MediaBrowserService`-Filter,
  über den Head-Units und ältere Auto-Browser den Dienst suchen — ohne ihn bleibt der Auto-Browser
  leer, obwohl die Bibliothek da ist;
* die Autosuche (`MEDIA_PLAY_FROM_SEARCH`) wird bewusst **nicht** unterstützt; der Filter ist mit
  Begründung abgeschaltet statt als Attrappe eingebaut;
* `StaticFieldLeak` zeigte auf den prozessweiten `CaptureRunner`: Er hielt den **Dienst**-Kontext.
  Jetzt hält er nur den Anwendungskontext — sonst lebt ein beendeter Dienst samt Benachrichtigung
  weiter;
* die App hatte **kein eigenes Symbol** (`MissingApplicationIcon`) — jetzt ein Vektor,
* ein doppeltes Activity-Label, ein unbenutzter String und ein toter Versionscheck (unter `minSdk`)
  sind weg.

## detekt als zweite Schranke

Lint sieht das Manifest und die Android-APIs, aber nicht, *wie* Fehler behandelt werden. Dafür läuft
`detekt` über `app` und `core-capture` (`config/detekt/detekt.yml`, Standardregeln gezielt
beschnitten: `style`, `naming` und `complexity` bleiben aus, jeder Befund blockiert).

Der erste Lauf fand **17 Befunde über 92 Quelldateien**, alle aus drei Regeln:

* `SwallowedException` — gefangene Ausnahme ohne Spur. An vier Stellen war das ein echter Verlust:
  `IcyHttpException` umhüllte Socket- und URL-Fehler und warf die Ursache weg — im Fehlerbericht
  blieb nur ein Text ohne Herkunft. Sie trägt jetzt `cause`.
* `TooGenericExceptionCaught` — `catch (Exception)`. Wo das Absicht ist (Mirror-Failover, Reparatur
  einer `.part`, Aufräumen einer halb geschriebenen MediaStore-Datei), steht jetzt eine
  begründete `@Suppress`-Annotation; wo nicht, wurde der Fang präzisiert
  (`URISyntaxException`/`IllegalArgumentException`/`IOException`).
* Benannte Ignorier-Fänge: `catch (ignored: …)` statt `catch (e: …)` macht im Code sichtbar, dass
  das Weglassen gewollt ist.

### Zweite Stufe: toter Code

Danach wurde `style` als Regelsatz eingeschaltet, aber **nur die fünf `Unused*`-Regeln** (`UnusedImports`,
`UnusedPrivateClass`, `UnusedPrivateMember`, `UnusedPrivateProperty`, `UnusedParameter`);
die übrigen 82 Regeln des Satzes stehen einzeln auf `false`. Grund: Formatierungs- und Namensregeln
hätten hunderte Hinweise erzeugt und das Gate unglaubwürdig gemacht — toter Code dagegen ist ein
echter Befund, den keine Testsuite sieht.

Acht Befunde, alle behoben:

* sechs ungenutzte Importe (u. a. `StationRef` und `java.time.LocalDate` in `SettingsScreen`);
* `CaptureSupervisor.attemptOnce(… attempt: Int)` — der Zähler gehört dem Aufrufer, nicht der Funktion;
* `StationQuality.recordable(codec, hls)` — der `codec`-Parameter wurde nie gelesen, die Entscheidung
  hängt allein an HLS. Der Parameter ist weg; er hat nur den Eindruck erzeugt, AAC würde geprüft.
  Die Kern-Selbsttests rufen die Funktion mit der neuen Signatur.

Damit die Schranke nicht leer sein *kann*, wurde sie mit einer absichtlich eingebauten leeren
`catch`-Klausel geprüft: Der Lauf wurde rot und meldete beide Regeln (Selbsttest wieder entfernt).

## Nachtrag: Lücken im Kern geschlossen

Nach der statischen Runde blieben Pfade ohne Test, die man leicht übersieht, weil sie **nicht** im
Hauptfluss liegen. Sie sind jetzt abgedeckt (216 → **233 Tests**, 842 Zusicherungen):

| Pfad | Was der Test festhält |
|---|---|
| `RadioBrowserClient.byUuid` | Der Einzelabruf liefert nur den Sender mit **dieser** UUID — antwortet der Spiegel mit einem anderen, gibt es keinen Treffer statt eines falschen. Leere UUID fragt gar nicht erst. |
| `RadioBrowserClient.reportClick` | Der „Danke“-Zähler trifft `/json/url/<uuid>` und meldet Erfolg; ein **500** wird geschluckt (`false`), weil er im Hintergrund läuft und nie die Wiedergabe stören darf. |
| `HostRateLimiter.intervalFor` | Subdomains erben die Grenze ihres Eltern-Hosts (`api.musicbrainz.org` → 1 s), der genaueste Eintrag gewinnt, fremde Hosts bekommen den Standard. |
| `HostRateLimiter.acquire` | Es wird **genau** die fehlende Zeit gewartet (Uhr und `sleep` injiziert), nie mehr — und der Aufruf wird gemerkt. |
| `FileTrackWriter.abort` | Ein verworfener Lauf hinterlässt **keine** Datei: keine `.part`, kein Track, keine Cue-/JSON-Datei, auch nicht über einen späten `finish`. Zweimal abbrechen ist harmlos. |
| `Mp3FrameAssembler.reset` | Ein angefangener Frame aus dem abgebrochenen Abschnitt rutscht nicht in die nächste Datei; die Reste landen in `discardedBytes`. |

Nebenbefund aus dem ersten Lauf: Der Assembler gibt einen Frame erst heraus, wenn er den **Folge-Sync**
gesehen hat (Schutz vor Fehlsync) — der Test füttert deshalb zwei Frames. Das ist genau die Art
Verhalten, die ein Test festschreiben soll, statt sie beim nächsten Umbau zu verlieren.

## Nachtrag: Zeitpläne und Aufnahmezustand (L1)

Die Zeitplan-Pfade hatten eine Lücke: `ScheduleTest` prüfte die **Rechnung** (wann ist der nächste
Termin), aber nicht die drei Stellen, an denen ein Fehler eine verpasste Aufnahme bedeutet:

| Test | Was er festhält |
|---|---|
| `ScheduleStoreTest` | Ablage in `SharedPreferences`: Rundlauf, Ersetzen per ID, `setEnabled`, `delete`, Aufräumen beim Speichern (Klemmen, leerer Name → URL, sortierte Tage), einmaliger Termin und Ausnahmen. |
| `ScheduleAlarmsTest` | Der Wecker: **ein** Alarm pro aktivem Plan, Brennzeit = Uhrzeit des Plans, `cancel` räumt genau seinen eigenen weg, `armAll` stellt aktive und räumt abgeschaltete ab, ein vergangener Einmal-Termin erzeugt **keinen** Wecker. Dazu die Freigabe-Frage (`exactAlarmsAllowed`): unter API 31 lautet sie immer „ja“, ab 31 gibt sie die Antwort des `AlarmManager` weiter. |
| `ScheduleReceiverTest` | Der **Feuer-Pfad**: feuerte Wecker → Aufnahmedienst mit URL, Name, Stop-Zeit und Zeitplan-Kurzform; der nächste Termin wird **vor** dem Start gestellt; ein einmaliger Termin schaltet sich ab und stellt keinen neuen Wecker; ein abgeschalteter Plan startet nichts, unbekannte und fehlende IDs tun nichts; `BOOT_COMPLETED` und `MY_PACKAGE_REPLACED` stellen alle Pläne neu. |
| `CaptureStatusTest` | Der gemeinsame Zustand von Dienst und Oberfläche: `markStarted`/`markStopped`, „Titel im Strom“ vs. „ohne Titel“, `TrackFinished` zählt Dateien **und** Bytes hoch, die kurzen Zeilen für Benachrichtigung und Log. |

**Dabei gefunden und behoben:** `ScheduleStore.save` hängte einen bearbeiteten Plan ans **Ende** der
Liste (`current.filterNot{…} + schedule`). Im UI springt der Plan damit beim Bearbeiten nach unten —
der Test erwartete zuerst genau dieses Verhalten als „richtig“ und fiel auf, weil die Reihenfolge
kippte. Jetzt ersetzt `save` den Eintrag an seiner Stelle.

**Zweiter Befund:** Feuerte der Wecker eines **abgeschalteten** wiederholenden Plans (Nutzer schaltet
kurz vorher ab, oder ein alter Alarm liegt noch), stellte `ScheduleReceiver` den nächsten Termin
trotzdem wieder – der Plan hätte sich damit Woche für Woche selbst am Leben gehalten, ohne etwas zu
tun. Jetzt wird in diesem Fall aufgeräumt (`cancel`) statt neu gestellt.

Zwei Grenzen bleiben ehrlich benannt: Robolectric stellt den Wecker nur **nach**, ein echtes Wecken
aus dem Tiefschlaf (Doze, OEM-Eigenheiten) ist Hardware (G-Risiken in `docs/11` § 4b); und ein von Android blockierter Dienststart
(`ForegroundServiceStartNotAllowedException`, der Pfad mit dem Verlaufseintrag) lässt sich nicht
auslösen — dafür braucht es ein Gerät ohne Freigabe. Die
`SCHEDULE_EXACT_ALARM`-Freigabe lässt sich im Schatten nicht setzen — geprüft wird die
Weitergabe der Plattform-Antwort, nicht das Verhalten eines Telefons ohne Freigabe.

## Abdeckung: messen statt raten

Bis hierhin wurden Testlücken nach Augenschein gefüllt („welche Datei hat keinen Testbezug?“). Seit
dieser Runde wird gemessen: JaCoCo hängt an den JVM-Tests, `gradle :app:coverageReport` schreibt XML
und CSV, und die CI meldet die Zahlen als Annotation — kein Bericht zum Herunterladen nötig.

**Stand (`53310114313`): 33,6 % Zeilen (1494 von 4449)** in der App — nach der ersten Runde, die aus
der Zahl folgte (`LibraryScanTest`, siehe unten).

| Paket | Zeilen | davon abgedeckt |
|---|---|---|
| `app.radiograb.android.data` | 228 | 57 % |
| `app.radiograb.android.schedule` | 441 | 55 % |
| `app.radiograb.android` | 3780 | 30 % |

Was die Zahl **nicht** sagt: Ein großer Teil der 3780 Zeilen im `android`-Paket ist Compose-Oberfläche.
Die läuft im Test nicht „von allein“, sondern nur über eine echte Activity (L2, `instrumented`-Job)
oder ein Gerät. Eine Zeilenabdeckung von 31 % heißt hier also nicht „69 % ungetestet“, sondern
„69 % sieht kein JVM-Test“ — und ein Teil davon ist auf L1 grundsätzlich nicht erreichbar.

Die Liste der größten Klassen ohne einen einzigen abgedeckten Treffer (`53306432522`):

| Klasse | Zeilen | Einordnung |
|---|---|---|
| `LibraryScreenKt` | 181 | Compose-Oberfläche → L2 |
| `RecordScreenKt` | 162 | Compose-Oberfläche → L2 |
| **`LibraryViewModel`** | 158 | **Logik** (Suche, Filter, Favoriten, Paging, Offline-Rückfall) → L1, echte Lücke |
| `CaptureRunner` | 154 | Orchestrierung; Netz/Dateisystem über Fakes erreichbar → L1, teilweise |
| `SettingsScreenKt` | 118 | Compose-Oberfläche → L2 |
| `LivePlayerViewModel` | 75 | Media3-`Controller` nötig → Emulator |
| `MediaCodecPcmDecoder` | 70 | echte Codecs → Gerät |
| `PlaybackService` | 60 | Media3-Dienst → Emulator |

Der nächste Schritt folgt damit aus der Zahl und nicht aus dem Gefühl: `LibraryViewModel` und
`CaptureRunner` sind die beiden größten **logischen** Klassen ohne Abdeckung.

**Erste Runde daraus (`LibraryScanTest`, 10 Tests):** `LibraryViewModel.scan` und die Anzeige-Felder.
Geprüft wird gegen echte Dateien im Temporärordner (Tag schreiben, einlesen, vergleichen): Pfad
relativ zum Aufnahmeordner, Titel/Künstler/Sender **aus dem Tag** statt aus dem Dateinamen, Rückfall
auf den Dateinamen ohne Tag, Ignorieren von `.txt`/`.jpg`/`.part`, Sortierung „neueste zuerst“,
`sizeLabel`/`byline`/`durationLabel`/`bitrateLabel`/`chapterLabel`/`dayLabel`, die Zustands-Etiketten
(exportiert/prüfen/Duplikat/n× gehört/„ab 1:30“) und Kapitel samt Sendungstitel aus der
`…​.tracklist.json` — inklusive des Falls, dass diese Datei kaputt ist: Dann fehlen nur die Kapitel,
die Aufnahme bleibt sichtbar.

## Wer prüft was (Testmatrix)

Die Zuordnung ist wichtig, damit niemand einen grünen Lauf für eine Hardware-Abnahme hält.

| Testklasse | Ebene | Was sie abnimmt |
|---|---|---|
| `core-capture` `coreSelfTest` (233 Tests) | L0 | ICY/MP3-Demux, ID3-Writer, Playlist-Auflösung, Katalog-Cache, `.part`-Reparatur |
| `LibraryQueryTest`, `DuplicateScanTest`, `ScheduleTest`, `ResumePolicyTest`, `ReviewHeuristicTest`, `SessionSummaryTest` | L0 | Suche/Gruppen/Filter, Dubletten-Scan, Zeitplan-Termine, Weiterhören, Prüf-Heuristik, Verlaufstext |
| `LanServerHttpTest`, `LanServerTest`, `LanAccessTest`, `DayExportTest`, `ZipExportTest` | L0 | Heimnetz-Server über echte Sockets, Code-Schutz, Tagesauslieferung |
| `StreamResolverTest`, `StationJsonTest`, `TrackTagsTest`, `RecordingExportTest`, `CaptureBackendTest` | L0 | Stream-Auflösung, Sender-JSON, Tag-Schreiben, Export-Logik, Wahl des Aufnahme-Hosts |
| `RoomDatabaseTest` | L1 | Room-DAOs, Quarantäne-Verschiebung, Verlauf + `prune`, DB-Version 4 |
| `SettingsRepositoryTest` | L1 | Einstellungen, Persistenz, Klemmgrenzen, `SplitPolicy` |
| `CaptureNotificationsTest` | L1 | Aufnahme-Benachrichtigung, „Stop“-Broadcast, Antippen öffnet die App |
| `AutoLibraryTest` | L1 | Android-Auto-Baum, Media-IDs, Cover-Cache inkl. Aufräumen |
| `MediaStoreExportTest` | L1 | Musikordner-Export (API 29+ und 26–28), Idempotenz, Tagesordner |
| `SessionRowTextTest` | L0 | Verlaufs-Beschriftungen („2 h 5 min“, Zeitzone, Mitternacht) |
| `SessionMarkerTest` | L1 | „Fortsetzen?“ nach Prozess-Tod, sauberer Stop räumt ab |
| `CaptureRequestTest` | L1 | gemerkte Anfrage für den langen Job: einmal starten, Zeitplan-Label, Rücknahme |
| `SafExportTest` | L1 | Freigabe des Zielordners: gilt/gilt nicht mehr, Name, Vergessen |
| `CoverEncoderTest` | L1 | Cover auf ≤ 48 KB und ≤ 500 px, Vorschau, Müll bleibt Müll |
| `StationImportTest` | L1 | Senderlisten-Import über SAF: BOM, Obergrenze, HLS-Abweisung, Riesendatei |
| `AppSmokeTest` | L2 | Start, vier Tabs, Einstellungen, Bibliothek |
| `AppNavigationDeviceTest` | L2 | Live-Tab, leerer Bibliothekszustand, Zeitplan-Hinweis, Activity-Neuaufbau |
| `LanServerDeviceTest` | L2 | LAN-Server im Android-Prozess: Liste, Datei, Pfad-Ausbruch, Manifest, Tages-M3U, ZIP, `401` ohne Code |
| `SessionHistoryDeviceTest` | L2 | Verlauf mit echtem DB-Eintrag: „Zeitplan: …“, Sender, Dauer, Grund (G6 sichtbar) |
| `RecoveryDeviceTest` | L2 | Karte „Aufnahme unterbrochen“ mit Sender/Zeitpunkt; „Verwerfen“ räumt Karte **und** Marker ab (G4) |
| `tools/device-acceptance.sh` G1–G15 | L4 | Dauerlauf, exakte Alarme, Doze/OEM-Killer, TalkBack, 200 %-Schrift, R8 |

## Was der Emulator-Job wirklich prüft

`reactivecircus/android-emulator-runner@v2`, API 34 (`google_apis`, x86_64), `connectedDebugAndroidTest`
mit `AppSmokeTest` (Start, vier Tabs, Einstellungen) und `LanServerDeviceTest` (HTTP gegen den
Heimnetz-Server). Danach wird **gezählt** (XML), damit „0 Tests grün“ nicht als Erfolg durchgeht, und
bei Rot erscheint eine kompakte Fehlerannotation inklusive logcat-Auszug — die vollen Logs liegen im
Artefakt `instrumented-reports`.

Erkenntnisse aus dem Aufbau (teuer erkauft, deshalb hier):

- `gradle … | tee log` **verschluckt den Exit-Code** — immer `> log 2>&1; status=$?`.
- Klartext-HTTP zu `127.0.0.1` ist seit API 28 verboten; Debug-Overlay
  (`app/src/debug/res/xml/network_security_config.xml`) erlaubt es nur für localhost.
- Der Berechtigungsdialog für `POST_NOTIFICATIONS` legt sich über den Start → im Test vorab per
  `GrantPermissionRule` erteilen und auf den ersten Frame warten.
- Mehrdeutige Texte („Aufnehmen“ mehrfach) brauchen `onAllNodesWithText(...)[0]`;
  `assertExists` ist ein Member, `onFirst` gibt es hier nicht.
- Die Emulator-Action meldet **rot, obwohl alle Tests liefen** („Tests 6/6 completed, BUILD SUCCESSFUL“)
  — offenbar hakt nur das Herunterfahren. Deshalb `continue-on-error` auf dem Emulator-Schritt und das
  Urteil aus der XML/Log-Zeile im Zähl-Schritt.
- GitHub behält nur wenige Annotationen pro Lauf: eine Meldung statt vieler Zeilen, und kein
  verschachteltes Heredoc im `run:`-Block (das brach mit Exit 2 ab).
- Ein Patch an der Workflow-Datei hatte den Gerätejob versehentlich mitgelöscht; der Lauf war grün,
  ohne dass ein Test lief. Seitdem prüft ein Schritt „Gerätejob ist noch da“.
- Robolectric zieht eigene Artefakte nach (`nativeruntime-dist-compat`, Android-Jars in `~/.m2`) —
  ein Download-Aussetzer hat Läufe rot gemacht, obwohl kein Test falsch war („`classMethod FAILED`“).
  Deshalb: `~/.m2/repository` im CI-Cache und drei Versuche für die JVM-Tests.
- Im grünen Gerätejob steht gelegentlich noch eine Annotation „Process completed with exit code 2“.
  Sie stammt aus dem Inneren der Emulator-Action (Herunterfahren), alle Schritte sind `success` —
  das Urteil kommt aus dem Zähl-Schritt, nicht aus dieser Meldung.
