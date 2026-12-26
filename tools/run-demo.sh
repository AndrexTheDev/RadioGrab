#!/usr/bin/env bash
# RadioGrab — Offline-Demo des Capture-Kerns.
#
# Baut einen synthetischen ICY-Sender (drei „Songs" mit Titelwechseln), nimmt ihn in
# `build/demo/` auf und zeigt anschließend Dateien, Tags und Flags. Kein Netz, kein Android.
#
#   ./tools/run-demo.sh [zielverzeichnis]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KOTLINC="${KOTLINC:-kotlinc}"
if [[ -n "${JAVA_HOME:-}" ]]; then JAVA="$JAVA_HOME/bin/java"; else JAVA="${JAVA:-java}"; fi
OUT="${OUT:-$ROOT/build/demo-jar}"
TARGET="${1:-$ROOT/build/demo}"

command -v "$KOTLINC" >/dev/null || { echo "kotlinc not found — set KOTLINC=/path/to/kotlinc" >&2; exit 127; }
mkdir -p "$OUT"

echo "==> compiling demo"
"$KOTLINC" \
  "$ROOT/core-capture/src/main/kotlin" \
  "$ROOT/core-capture/src/demo/kotlin" \
  -include-runtime -jvm-target 11 \
  -d "$OUT/demo.jar"

echo "==> recording synthetic station into $TARGET"
"$JAVA" -jar "$OUT/demo.jar" "$TARGET"
