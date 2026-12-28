# Wandblick

**English** · [Deutsch](README.de.md)

Free kiosk browser for wall-mounted Android tablets (Android 6 and later), made mainly for Home Assistant. The display switches off when nobody is there and back on when something moves in front of the camera.

- Full-screen browser with automatic reload, PIN and autostart
- Light, dark or same as the system, also for websites with a dark mode
- Display on and off by motion detection, quiet hours, clock
- Home Assistant without MQTT: battery, charging, motion and display as sensors, plus commands to the tablet
- Updates straight from this repository
- No ads, no tracking, no external libraries: [privacy](PRIVACY.md)

**Status:** hobby project, tried on only a few devices so far. Please report problems under [Issues](https://github.com/marcel2008/wandblick/issues) with your tablet model and Android version. Do not post access tokens or private addresses.

## Install

1. Download the APK from the [latest release](https://github.com/marcel2008/wandblick/releases/latest) on the tablet and open it.
2. Android asks for permission to install apps from this source. Play Protect may warn because the app does not come from the Play Store.
3. On first start, enter the start address under “Website” and grant the permissions under “Setup”.

If Wandblick cannot be uninstalled later: first deactivate the device admin under Setup > Switch off the display.

## Open the menu

Tap the chosen corner (bottom right by default) 5 times within 3 seconds. Or press Back 5 times quickly, or tap the notification “Wandblick is running”. You can change the corner under Settings > Kiosk mode.

## Home Assistant

Wandblick registers directly with Home Assistant, without MQTT or an extra integration (it uses the built-in `mobile_app`).

1. In Home Assistant, tap your name, then Security > Long-lived access tokens > Create token. This is easiest on the tablet itself, so that you can copy it.
2. In Wandblick, switch on Settings > Home Assistant and paste the token. The address is only needed if your start page is not Home Assistant.
3. Exempt the app from battery optimisation under Setup, otherwise Android may stop reporting while on battery.

You then get a device “Wandblick” with battery level, charging, motion and display. Changes arrive within a few seconds, with a sign of life every five minutes. The sensor names follow the language of the tablet. Motion is unknown while the camera is not running, for example during quiet hours.

Switch a plug for charging (30 to 80 %). If the tablet is silent for 20 minutes, the plug is switched on to be safe:

```yaml
alias: Charge wall tablet
triggers:
  - trigger: state
    entity_id: sensor.wandblick_battery_level
  - trigger: time_pattern
    minutes: "/5"
actions:
  - variables:
      level: "{{ states('sensor.wandblick_battery_level') | int(0) }}"
      silent: "{{ now() - states.sensor.wandblick_battery_level.last_reported > timedelta(minutes=20) }}"
  - choose:
      - conditions: "{{ silent or level < 30 }}"
        sequence:
          - action: switch.turn_on
            target:
              entity_id: switch.tablet_plug
      - conditions: "{{ level > 80 }}"
        sequence:
          - action: switch.turn_off
            target:
              entity_id: switch.tablet_plug
mode: single
```

### Commands to the tablet

Use the action `notify.mobile_app_wandblick` (the last part is the device name):

| `message` | `data` | Effect |
|---|---|---|
| `command_screen_on` | | Switch the display on |
| `command_screen_off` | | Switch the display off. Motion switches it on again |
| `command_brightness` | `command: 40` | Brightness in percent, 0 = system setting. Is kept |
| `command_webview` | `command: /lovelace/camera` | Open a page: path on the server of the start page or full address, empty = start page |
| `TTS` | `tts_text: Someone is at the door` | Read a text aloud |
| any other text | | Show briefly on the display |

```yaml
actions:
  - action: notify.mobile_app_wandblick
    data:
      message: command_webview
      data:
        command: /lovelace/camera
```

If the tablet is not connected, Home Assistant reports an error; commands are not repeated later.

## Build

Needs a JDK, zip, python3 and the Android SDK (`ANDROID_HOME`), plus your own signing key in `signing/wandblick.jks` with its password in `signing/password.txt`:

    sdkmanager "platforms;android-35" "build-tools;35.0.0"
    ./build.sh

An APK signed with your own key cannot update an installed official version. If you publish your own version, change the package name and the default update address in `res/xml/page_update.xml`.

More for developers (release process, code structure, updates without confirmation): [README.de.md](README.de.md#bauen).

## Licence and developer

Developed by Marcel Bütgenbach ([marcel2008](https://github.com/marcel2008)). Free software under the [GPL-3.0](LICENSE), without any warranty.

Wandblick is an independent project and is not affiliated with Fully Kiosk Browser, Home Assistant or Google.
