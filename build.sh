#!/usr/bin/env bash
# Compila o TV Cast sem Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner
# Saída: TVCast.apk na raiz do projeto.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
# As ferramentas ficam num caminho SEM espaços: os .bat do Android SDK quebram com espaço no caminho.
T="${TVCAST_TOOLS:-/d/tvcast-tools}"
SDK="$T/sdk"
BT="$SDK/build-tools/34.0.0"
PLAT="$SDK/platforms/android-34/android.jar"
JDK="$(ls -d "$T"/jdk/jdk-17* | head -n1)"
export JAVA_HOME="$(cygpath -w "$JDK")"
export PATH="$JDK/bin:$PATH"

VERSION_NAME="$(sed -n "s/^name=//p" "$ROOT/version.properties" | tr -d '\r')"
VERSION_CODE="$(sed -n "s/^code=//p" "$ROOT/version.properties" | tr -d '\r')"
echo "== TV Cast $VERSION_NAME ($VERSION_CODE)"

OUT="$ROOT/build"
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/gen" "$OUT/dex"

echo "== aapt2"
"$BT/aapt2.exe" compile --dir "$ROOT/app/res" -o "$OUT/res.zip"
"$BT/aapt2.exe" link -o "$OUT/unsigned.apk" -I "$PLAT" \
  --manifest "$ROOT/app/AndroidManifest.xml" -A "$ROOT/app/assets" --java "$OUT/gen" \
  --min-sdk-version 21 --target-sdk-version 29 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  "$OUT/res.zip"

echo "== javac"
find "$ROOT/app/src" "$OUT/gen" -name '*.java' | while read -r f; do echo "\"$(cygpath -m "$f")\""; done > "$OUT/sources.txt"
BOOTCP="$(cygpath -m "$PLAT");$(cygpath -m "$BT/core-lambda-stubs.jar")"
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath "$BOOTCP" \
  -d "$OUT/classes" @"$(cygpath -m "$OUT/sources.txt")"

echo "== d8"
jar cf "$OUT/classes.jar" -C "$OUT/classes" .
"$BT/d8.bat" --release --min-api 21 --lib "$PLAT" --output "$OUT/dex" "$OUT/classes.jar"

echo "== empacotando"
(cd "$OUT/dex" && "$BT/aapt.exe" add "$OUT/unsigned.apk" classes.dex >/dev/null)
"$BT/zipalign.exe" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

# A chave de assinatura e a senha ficam FORA do repositório (em $T). Guarde as duas:
# sem elas, versões novas não instalam por cima da antiga (nem pela atualização automática).
KS="$T/tvcast.keystore"
PASSF="$T/keystore.pass"
if [ ! -f "$KS" ]; then
  head -c 64 /dev/urandom | base64 | tr -dc "A-Za-z0-9" | head -c 24 > "$PASSF"
  PASS="$(cat "$PASSF")"
  keytool -genkeypair -keystore "$KS" -storepass "$PASS" -keypass "$PASS" -alias tvcast     -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=TV Cast" >/dev/null 2>&1
fi
PASSW="file:$(cygpath -w "$PASSF")"
"$BT/apksigner.bat" sign --ks "$KS" --ks-pass "$PASSW"   --out "$ROOT/TVCast.apk" "$OUT/aligned.apk"
"$BT/apksigner.bat" verify "$ROOT/TVCast.apk"
echo "OK -> $ROOT/TVCast.apk"
