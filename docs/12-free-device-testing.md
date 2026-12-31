# 12 — Hardwarenähe Tests ohne eigenes Gerät

Was von den Geräte-Risiken (docs/11 § 4b, G1–G15) ohne physisches Telefon prüfbar ist, und wo
Schluss ist. Stand: Emulator-Job **grün** — 9 Tests, 0 Fehler; JVM **134 Tests** in 23 Klassen, 10 Gerätetests (Läufe `53039041356`, `53037730837`).
Der Gerätejob läuft bei `workflow_dispatch`, auf `main` und **montags 04:00 UTC** (Cron) — ohne festen
Lauf verrotten Gerätetests unbemerkt.

| Ebene | Was | Kosten | Grenze |
|---|---|---|---|
| **L0 JVM** (`coreSelfTest`, `testDebugUnitTest`) | Kern, Dedup, Zeitpläne, Summary | 0, Sekunden | kein Android |
| **L1 Robolectric 4.18** | **vorhanden:** `RoomDatabaseTest` (6 Tests) — Upsert, Abspielzähler, Position, Quarantäne-Verschiebung, Verlauf + `prune`, DB-Version 4 | 0 | kein Audio, kein FGS, Compose nur teilweise |
| **L2 Emulator in Actions** (`instrumented`-Job, API 34, KVM) | **10 Tests:** Compose-Smoke, Navigation inkl. Activity-Neuaufbau, Zeitplan-Hinweis ohne Favoriten, Berechtigungen, LAN-Socket | 0 bei öffentlichen Repos | kein echter Tuner-Ton, keine Doze-/OEM-Eigenheiten |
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
