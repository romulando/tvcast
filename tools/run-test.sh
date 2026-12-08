#!/usr/bin/env bash
# Roda no PC o receptor do botão "Transmitir" do YouTube (mesmo código do app), para testar sem a TV Box.
# Uso: bash tools/run-test.sh [porta]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
T="${TVCAST_TOOLS:-/d/tvcast-tools}"
JDK="$(ls -d "$T"/jdk/jdk-17* | head -n1)"
OUT="$ROOT/build/pctest"
SRC="$ROOT/app/src/br/tvcast/receiver"
rm -rf "$OUT" && mkdir -p "$OUT"
CP="$(cygpath -m "$T/lib/json.jar")"
"$JDK/bin/javac" -encoding UTF-8 -cp "$CP" -d "$(cygpath -m "$OUT")" \
  "$(cygpath -m "$SRC/Lounge.java")" "$(cygpath -m "$SRC/Dial.java")" "$(cygpath -m "$SRC/Store.java")" \
  "$(cygpath -m "$SRC/CastControl.java")" "$(cygpath -m "$ROOT/tools/LoungeTest.java")"
exec "$JDK/bin/java" -cp "$(cygpath -m "$OUT");$CP" br.tvcast.receiver.LoungeTest "${1:-8080}" "$(cygpath -m "$T/tvcast-test.properties")"
