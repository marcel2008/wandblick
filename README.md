# Wandblick

Kiosk-Browser für Android-Tablets (ab Android 6) mit Bewegungserkennung über die Kamera. Reines Java, keine externen Bibliotheken.

## Menü öffnen

Die eingestellte Ecke (ab Werk unten rechts) 5-mal innerhalb von 3 Sekunden antippen. Alternativ 5-mal schnell „Zurück“ drücken oder die Benachrichtigung „Wandblick läuft“ antippen. Die Ecke lässt sich unter Einstellungen > Kiosk-Modus ändern.

## Bauen

Benötigt JDK, zip, python3 und das Android SDK (`ANDROID_HOME`):

    sdkmanager "platforms;android-35" "build-tools;35.0.0"
    ./build.sh

Ergebnis: `dist/Wandblick-<Version>.apk`. Für ein Update `versionCode` und `versionName` in `AndroidManifest.xml` erhöhen.

**Den Ordner `signing/` sichern und nicht veröffentlichen** (er steht in `.gitignore`). Nur mit demselben Schlüssel lassen sich Updates über die installierte App installieren.

## Update veröffentlichen

`versionCode` und `versionName` in `AndroidManifest.xml` erhöhen und auf `main` pushen. GitHub baut, signiert und veröffentlicht die Version. Die Tablets prüfen alle sechs Stunden.

Einmalig nötig: das Repository muss öffentlich sein und zwei Secrets haben (Settings > Secrets and variables > Actions):

| Secret | Inhalt |
|---|---|
| `SIGNING_KEY` | Ausgabe von `base64 -i signing/wandblick.jks` |
| `SIGNING_PASSWORD` | Inhalt von `signing/password.txt` |

## Updates ganz ohne Nachfrage

Dafür muss die App Geräteinhaber sein. Auf dem Tablet dürfen dabei keine Konten eingerichtet sein:

    adb shell dpm set-device-owner media.btgn.wandblick/.AdminReceiver

Aufheben: Einstellungen > Einrichtung > Display abschalten.

## Aufbau

| Datei | Aufgabe |
|---|---|
| `MainActivity` | Browser, Display-Zeit, Menü, Kiosk-Funktionen |
| `MotionService` | Vordergrunddienst: Kamera, Aufwecken, Ende der Nachtruhe |
| `MotionDetector` | Bildvergleich (reines Java, Test in `test/`) |
| `Updater`, `UpdateInfo` | Updates suchen, prüfen und installieren |
| `SettingsActivity`, `res/xml/page_*.xml` | Einstellungen und Standardwerte |

`targetSdkVersion` ist 35. Seit Android 14 darf der Kamera-Dienst nur starten, während die App sichtbar ist. Deshalb startet `MainActivity` ihn, nicht der `BootReceiver`.

## Entwickler

Marcel ([marcel2008](https://github.com/marcel2008))
