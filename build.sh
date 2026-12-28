#!/usr/bin/env bash
# Builds and signs the APK without Gradle. Needs a JDK, zip, python3 and the Android SDK:
# sdkmanager "platforms;android-35" "build-tools;35.0.0"
set -euo pipefail
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:?ANDROID_HOME must point to the Android SDK}
JAR=$SDK/platforms/android-35/android.jar
export PATH="$SDK/build-tools/35.0.0:$PATH"
KEY=signing/wandblick.jks
PASS=$(cat signing/password.txt)
VERSION=$(sed -n 's/.*versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml)
rm -rf build && mkdir -p build/{gen,classes,dex} dist

aapt2 compile --dir res -o build/res.zip
aapt2 link -I "$JAR" --manifest AndroidManifest.xml --java build/gen -o build/unsigned.apk build/res.zip
javac -nowarn -source 8 -target 8 -encoding UTF-8 -bootclasspath "$JAR" -d build/classes $(find src build/gen -name '*.java')
(cd build/classes && zip -q -r ../classes.jar .)
d8 --release --min-api 23 --lib "$JAR" --output build/dex build/classes.jar
(cd build/dex && zip -q ../unsigned.apk classes.dex)
zipalign -f 4 build/unsigned.apk build/aligned.apk
apksigner sign --ks "$KEY" --ks-pass "pass:$PASS" --min-sdk-version 23 --out "dist/Wandblick-$VERSION.apk" build/aligned.apk
rm -f dist/*.idsig
zipalign -c 4 "dist/Wandblick-$VERSION.apk"
apksigner verify --verbose --print-certs "dist/Wandblick-$VERSION.apk"
aapt2 dump badging "dist/Wandblick-$VERSION.apk" | sed -n 1,4p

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
