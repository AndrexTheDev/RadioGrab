# 12 — Hardwarenähe Tests ohne eigenes Gerät

Was von den Geräte-Risiken (docs/11 § 4b, G1–G15) ohne physisches Telefon prüfbar ist, und wo
Schluss ist. Stand: Emulator-Job **grün** — 6 Tests, 0 Fehler (Lauf `52401183819`).

| Ebene | Was | Kosten | Grenze |
|---|---|---|---|
| **L0 JVM** (`coreSelfTest`, `testDebugUnitTest`) | Kern, Dedup, Zeitpläne, Summary | 0, Sekunden | kein Android |
| **L1 Robolectric 4.18** | Room-DAO, Migrationen, einfache Screens | 0 | kein Audio, kein FGS, Compose nur teilweise |
| **L2 Emulator in Actions** (`instrumented`-Job, API 34, KVM) | Compose-Smoke, Permissions, LAN-Socket, Intents | 0 bei öffentlichen Repos | kein echter Tuner-Ton, keine Doze-/OEM-Eigenheiten |
| **L3 Cloud-Geräte** | echte Geräte, echte Funk-Chips | BrowserStack Open Source: frei für öffentliche Repos; Firebase Test Lab läuft **2027-09-30** aus | Datenschutz, Aufwärmzeit |
| **L4 eigenes Gerät** (`tools/device-acceptance.sh`) | G1–G15: Dauerlauf, exakte Alarme, Screen-off, TalkBack | — | einzige Quelle für diese Fälle |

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
