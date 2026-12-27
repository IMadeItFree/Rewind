#!/usr/bin/env bash
# Linux, Bash, JDK 21. The build uses only local dependencies.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK directory}"
bt="${BUILD_TOOLS:-$ANDROID_HOME/build-tools/35.0.1}"
sdk="$ANDROID_HOME/platforms/android-35/android.jar"
src=app/src/main
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
mkdir "$out/classes"
"$bt/aapt2" compile --dir "$src/res" -o "$out/res.zip"
"$bt/aapt2" link -I "$sdk" --manifest "$src/AndroidManifest.xml" -A "$src/assets" -o "$out/app.apk" "$out/res.zip"
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath "$bt/core-lambda-stubs.jar:$sdk" -d "$out/classes" "$src"/java/free/rewind/*.java
(cd "$out/classes" && zip -qr ../main.jar .)
"$bt/d8" --release --min-api 30 --lib "$sdk" --output "$out" "$out/main.jar"
(cd "$out" && zip -q app.apk classes.dex)
"$bt/zipalign" -f 4 "$out/app.apk" "$out/aligned.apk"
keys="${REWIND_KEYS:-$HOME/.local/share/rewind/signing}"
if [[ ! -f "$keys/rewind.p12" ]]; then
    (umask 077; mkdir -p "$keys"
     openssl rand -base64 32 > "$keys/pw"
     keytool -genkeypair -keystore "$keys/rewind.p12" -storepass:file "$keys/pw" -keyalg RSA -keysize 3072 -validity 10000 -alias rewind -dname 'CN=Rewind Android')
fi
"$bt/apksigner" sign --ks "$keys/rewind.p12" --ks-pass "file:$keys/pw" --out Rewind.apk "$out/aligned.apk"
"$bt/apksigner" verify --verbose Rewind.apk
"$bt/zipalign" -c 4 Rewind.apk
