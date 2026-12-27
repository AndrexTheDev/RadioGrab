#!/usr/bin/env bash
# RadioGrab — Selbsttest des Capture-Kerns (M0).
#
# Braucht nur ein JDK (11+) und `kotlinc`; kein Gradle, kein Maven, kein Netzzugriff.
#   JAVA_HOME   überschreibt die JVM
#   KOTLINC     überschreibt den Compiler (Default: kotlinc)
#   OUT         Zielverzeichnis für das Jar (Default: build/selftest)
#
# Exit-Code 0 = alle Tests grün.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KOTLINC="${KOTLINC:-kotlinc}"
if [[ -n "${JAVA_HOME:-}" ]]; then JAVA="$JAVA_HOME/bin/java"; else JAVA="${JAVA:-java}"; fi
OUT="${OUT:-$ROOT/build/selftest}"

command -v "$KOTLINC" >/dev/null || { echo "kotlinc not found — set KOTLINC=/path/to/kotlinc" >&2; exit 127; }
mkdir -p "$OUT"

echo "==> compiling capture-core + tests"
"$KOTLINC" \
  "$ROOT/core-capture/src/main/kotlin" \
  "$ROOT/core-capture/src/test/kotlin" \
  -include-runtime -jvm-target 11 \
  -d "$OUT/capture-selftest.jar"

echo "==> running self test"
"$JAVA" -jar "$OUT/capture-selftest.jar"
