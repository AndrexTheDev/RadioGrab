#!/usr/bin/env bash
# RadioGrab — Geräte-Abnahme (`docs/11` § 4b).
#
# Was die CI nicht kann: Berechtigungen, Vordergrunddienst-Timeouts, Benachrichtigungen,
# Media3-Wiedergabe, echter Akkuverbrauch. Dieses Skript macht den Geräteteil so mechanisch wie
# möglich: Gerät prüfen, Debug-APK bauen und installieren, Instrumented-Tests laufen lassen und
# danach die Punkte ausgeben, die nur ein Mensch beurteilen kann.
#
#   GRADLE      überschreibt den Gradle-Aufruf      (Default: gradle)
#   ADB         überschreibt adb                    (Default: adb)
#   SKIP_TESTS=1 nur bauen/installieren, keine Instrumented-Tests
#
# Exit-Code 0 = Gerät vorhanden, APK installiert, Instrumented-Tests grün.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GRADLE="${GRADLE:-gradle}"
ADB="${ADB:-adb}"
PKG="app.radiograb"
TEST_PKG="app.radiograb.test"

step() { printf '\n==> %s\n' "$*"; }
fail() { printf 'FEHLER: %s\n' "$*" >&2; exit 1; }

command -v "$ADB" >/dev/null || fail "adb nicht gefunden (ADB=/pfad/zu/adb setzen)"
command -v "$GRADLE" >/dev/null || fail "gradle nicht gefunden (GRADLE=/pfad/zu/gradle setzen)"

step "Gerät prüfen"
DEVICES="$("$ADB" devices | awk 'NR>1 && $2 == "device" {print $1}')"
[[ -n "$DEVICES" ]] || fail "kein Gerät/Emulator im Zustand 'device' (adb devices)"
printf 'verbunden: %s\n' "$DEVICES"
SDK="$("$ADB" shell getprop ro.build.version.sdk | tr -d '\r')"
printf 'API-Level: %s (Ziel ist 34+/35 — UIDT-Pfad und FGS-Timeout brauchen das)\n' "$SDK"

step "Debug-APK bauen"
(cd "$ROOT" && "$GRADLE" --console=plain :app:assembleDebug)

step "Installieren"
(cd "$ROOT" && "$GRADLE" --console=plain :app:installDebug)

if [[ "${SKIP_TESTS:-0}" != "1" ]]; then
  step "Instrumented-Tests (Compose-Smoke + LAN-Server am echten Socket)"
  (cd "$ROOT" && "$GRADLE" --console=plain :app:connectedDebugAndroidTest) || {
    echo "Instrumented-Tests rot. Bericht: app/build/reports/androidTests/connected/index.html" >&2
    "$ADB" shell pm list packages | grep -F "$PKG" || true
    exit 1
  }
fi

step "Danach von Hand (nur ein Mensch kann das beurteilen)"
cat <<'TXT'
  1. Aufnahme 20 min, Bildschirm aus, WLAN an  -> Statuszeile: keine Lücke, Datei spielbar.
  2. Flugmodus 60 s mitten in der Aufnahme     -> danach Fortsetzung ohne zweite Datei.
  3. Android 14+: Einstellungen "Lange Aufnahmen" an, Aufnahme starten -> Benachrichtigung
     erscheint, Karte zeigt "lange Aufnahme" (UIDT), kein 6-h-Abbruch.
  4. Zeitplan auf in 2 Minuten, App schließen  -> startet ±60 s; mit Ausnahmedatum: startet nicht.
  5. Sender-Detail -> "Zeitplan"               -> Sender ist vorausgewählt, Eintrag landet in den
     Einstellungen.
  6. Cover-Schalter aus/an                     -> ohne Schalter kein Netz zu musicbrainz.org
     (z. B. `adb shell dumpsys netstats` oder Wireshark im WLAN), mit Schalter Cover in der Datei.
  7. LAN-Server starten, Adresse im PC-Browser -> Tagesliste, ZIP je Tag, M3U im Player.
     Mit Zugriffsschutz: Adresse ohne Code -> 401, Adresse aus der App -> 200.
  8. TalkBack-Durchlauf: Aufnahme starten/stoppen ohne Hinsehen.
  9. Schrift 200 %: keine abgeschnittenen Knöpfe in Aufnahme, Bibliothek, Einstellungen.
 10. R8-Release auf dem Gerät starten         -> kein Crash beim Start, Aufnahme läuft.
TXT

printf '\nFertig. Die Ergebnisse in `docs/11` § 4b abhaken.\n'
