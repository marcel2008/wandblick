# Wandblick

[English](README.md) · **Deutsch**

Freier Kiosk-Browser für Wandtablets mit Android (ab Android 6), gedacht vor allem für Home Assistant. Das Display geht aus, wenn niemand da ist, und bei Bewegung vor der Kamera wieder an.

- Vollbild-Browser mit automatischem Neuladen, PIN und Autostart
- Hell, dunkel oder wie das System, auch für Webseiten mit dunklem Modus
- Display ein und aus per Bewegungserkennung, Nachtruhe, Uhr
- Home Assistant ohne MQTT: Akkustand, Laden, Bewegung und Display als Sensoren, dazu Befehle ans Tablet
- Updates direkt aus diesem Repository
- Keine Werbung, kein Tracking, keine externen Bibliotheken: [Datenschutz](PRIVACY.md#deutsch)

**Stand:** Hobbyprojekt, bisher auf wenigen Geräten erprobt. Fehler bitte unter [Issues](https://github.com/marcel2008/wandblick/issues) melden, mit Tablet-Modell und Android-Version. Dabei keine Zugriffstoken und keine privaten Adressen mitschicken.

## Installieren

1. Die APK aus dem [neuesten Release](https://github.com/marcel2008/wandblick/releases/latest) auf dem Tablet laden und öffnen.
2. Android fragt nach der Erlaubnis, Apps aus dieser Quelle zu installieren. Play Protect kann warnen, weil die App nicht aus dem Play Store kommt.
3. Beim ersten Start unter „Webseite“ die Startadresse eintragen und unter „Einrichtung“ die Berechtigungen erteilen.

Lässt sich Wandblick später nicht deinstallieren: zuerst unter Einrichtung > Display abschalten den Geräteadministrator deaktivieren.

## Menü öffnen

Die eingestellte Ecke (ab Werk unten rechts) 5-mal innerhalb von 3 Sekunden antippen. Alternativ 5-mal schnell „Zurück“ drücken oder die Benachrichtigung „Wandblick läuft“ antippen. Die Ecke lässt sich unter Einstellungen > Kiosk-Modus ändern.

## Home Assistant

Wandblick meldet sich direkt bei Home Assistant an, ohne MQTT und ohne Zusatz-Integration (genutzt wird das eingebaute `mobile_app`).

1. In Home Assistant auf den eigenen Namen tippen, dann Sicherheit > Langlebige Zugriffstoken > Token erstellen. Am einfachsten direkt auf dem Tablet, dann lässt es sich kopieren.
2. In Wandblick unter Einstellungen > Home Assistant einschalten und das Token einfügen. Die Adresse ist nur nötig, wenn die Startseite nicht Home Assistant ist.
3. Unter Einrichtung die Akku-Optimierung ausnehmen, sonst kann Android das Senden im Akkubetrieb anhalten.

Danach gibt es ein Gerät „Wandblick“ mit Akkustand, Lädt, Bewegung und Display. Änderungen kommen nach wenigen Sekunden an, ein Lebenszeichen alle fünf Minuten. Die Sensornamen richten sich nach der Sprache des Tablets. Bewegung ist unbekannt, solange die Kamera nicht läuft (z. B. in der Nachtruhe).

Steckdose zum Laden schalten (30 bis 80 %). Meldet sich das Tablet 20 Minuten nicht, geht sie zur Sicherheit an:

```yaml
alias: Wandtablet laden
triggers:
  - trigger: state
    entity_id: sensor.wandblick_akkustand
  - trigger: time_pattern
    minutes: "/5"
actions:
  - variables:
      akku: "{{ states('sensor.wandblick_akkustand') | int(0) }}"
      still: "{{ now() - states.sensor.wandblick_akkustand.last_reported > timedelta(minutes=20) }}"
  - choose:
      - conditions: "{{ still or akku < 30 }}"
        sequence:
          - action: switch.turn_on
            target:
              entity_id: switch.steckdose_tablet
      - conditions: "{{ akku > 80 }}"
        sequence:
          - action: switch.turn_off
            target:
              entity_id: switch.steckdose_tablet
mode: single
```

### Befehle ans Tablet

Über die Aktion `notify.mobile_app_wandblick` (der letzte Teil ist der Name des Geräts):

| `message` | `data` | Wirkung |
|---|---|---|
| `command_screen_on` | | Display einschalten |
| `command_screen_off` | | Display ausschalten. Bewegung schaltet es wieder ein |
| `command_brightness` | `command: 40` | Helligkeit in Prozent, 0 = Systemeinstellung. Bleibt gespeichert |
| `command_webview` | `command: /lovelace/kamera` | Seite öffnen: Pfad auf dem Server der Startseite oder ganze Adresse, leer = Startseite |
| `TTS` | `tts_text: Es hat geklingelt` | Text vorlesen |
| anderer Text | | Kurz auf dem Display einblenden |

```yaml
actions:
  - action: notify.mobile_app_wandblick
    data:
      message: command_screen_on
  - action: notify.mobile_app_wandblick
    data:
      message: command_webview
      data:
        command: /lovelace/kamera
  - action: notify.mobile_app_wandblick
    data:
      message: TTS
      data:
        tts_text: Es hat geklingelt
```

Ist das Tablet nicht verbunden, meldet Home Assistant einen Fehler; Befehle werden nicht nachgeholt.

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
| `HaReporter`, `HaClient` | Sensoren an Home Assistant melden (Test in `test/HaTest.java`) |
| `HaCommands`, `HaSocket` | Befehle von Home Assistant empfangen und ausführen |
| `SettingsActivity`, `res/xml/page_*.xml` | Einstellungen und Standardwerte |
| `res/values/strings.xml`, `res/values-de/strings.xml` | Texte auf Englisch und Deutsch |

`targetSdkVersion` ist 35. Seit Android 14 darf der Kamera-Dienst nur starten, während die App sichtbar ist. Deshalb startet `MainActivity` ihn, nicht der `BootReceiver`.

## Lizenz und Entwickler

Entwickelt von Marcel Bütgenbach ([marcel2008](https://github.com/marcel2008)). Freie Software unter der [GPL-3.0](LICENSE), ohne Gewährleistung.

Wandblick ist ein unabhängiges Projekt und steht in keiner Verbindung zu Fully Kiosk Browser, Home Assistant oder Google.
