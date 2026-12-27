#!/usr/bin/env bash
# Run without fetching dependencies. See README.md for the class path layout.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK directory}"
: "${ROBO_HOME:?Set ROBO_HOME to the Robolectric dependencies directory}"
bt="${BUILD_TOOLS:-$ANDROID_HOME/build-tools/35.0.1}"
sdk="$ANDROID_HOME/platforms/android-35/android.jar"
src="$PWD/app/src/main"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
mkdir -p "$out/classes/com/android/tools"
"$bt/aapt2" compile --dir "$src/res" -o "$out/res.zip"
"$bt/aapt2" link -I "$sdk" --manifest "$src/AndroidManifest.xml" -A "$src/assets" -o "$out/test.apk" "$out/res.zip"
cat > "$out/classes/com/android/tools/test_config.properties" <<CFG
android_merged_manifest=$src/AndroidManifest.xml
android_merged_resources=$src/res
android_merged_assets=$src/assets
android_resource_apk=$out/test.apk
android_custom_package=free.rewind
CFG
javac --release 8 -proc:none -encoding UTF-8 -cp "$sdk:$ROBO_HOME/lib/*" -d "$out/classes" "$src"/java/free/rewind/*.java tests/*.java
java -Xmx24m -cp "$out/classes:$sdk" free.rewind.VaultTest
java --add-opens=java.base/java.io=ALL-UNNAMED -Drobolectric.offline=true \
  -Drobolectric.dependency.dir="$ROBO_HOME/sdk" \
  -cp "$out/classes:$ROBO_HOME/lib/*:$ROBO_HOME/sdk/*" org.junit.runner.JUnitCore \
  free.rewind.ImportRobo free.rewind.IntegrationTest free.rewind.RecapTest free.rewind.LaunchTest
