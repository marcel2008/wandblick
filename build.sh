#!/usr/bin/env bash
# Builds and signs the APK without Gradle.
# Ubuntu/Debian: apt install default-jdk aapt zipalign apksigner dalvik-exchange android-sdk-platform-23
set -euo pipefail
cd "$(dirname "$0")"
JAR=${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}
KEY=signing/wandblick.jks
PASS=$(cat signing/password.txt)
VERSION=$(sed -n 's/.*versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml)
rm -rf build && mkdir -p build/{gen,stubs,classes,dex} dist

aapt package -f -m -J build/gen -M AndroidManifest.xml -S res -I "$JAR" -F build/res.apk
javac -nowarn -source 8 -target 8 -encoding UTF-8 -bootclasspath "$JAR" -d build/stubs $(find stubs -name '*.java')
javac -nowarn -source 8 -target 8 -encoding UTF-8 -bootclasspath "$JAR" -cp build/stubs -d build/classes \
  $(find src build/gen -name '*.java')
dalvik-exchange --dex --min-sdk-version=23 --output=build/dex/classes.dex build/classes
cp build/res.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
zipalign -f 4 build/unsigned.apk build/aligned.apk
apksigner sign --ks "$KEY" --ks-pass "pass:$PASS" --min-sdk-version 23 --out "dist/Wandblick-$VERSION.apk" build/aligned.apk
rm -f dist/*.idsig

# Upload folder: put both files at the update address, the APK first.
CODE=$(sed -n 's/.*versionCode="\([^"]*\)".*/\1/p' AndroidManifest.xml)
rm -rf dist/update && mkdir -p dist/update
cp "dist/Wandblick-$VERSION.apk" dist/update/
SHA=$(sha256sum "dist/Wandblick-$VERSION.apk" | cut -d' ' -f1)
NOTES="${1:-}" CODE=$CODE VERSION=$VERSION SHA=$SHA python3 - > dist/update/version.json <<'PY'
import json, os
e = os.environ
print(json.dumps({"versionCode": int(e["CODE"]), "versionName": e["VERSION"],
                  "file": f"Wandblick-{e['VERSION']}.apk", "sha256": e["SHA"], "notes": e["NOTES"]},
                 ensure_ascii=False, indent=2))
PY
ls -l dist/*.apk dist/update
