# Privacy

[Deutsch](#deutsch)

Wandblick has no server of its own, no ads, no analytics and no user account. The developer receives no data from the app.

**What leaves the tablet**

- **Your start page and the pages opened from it**, as in any browser. The HTTP user name and password are only sent to the start address.
- **Home Assistant**, only if you switch it on: device name, manufacturer, model, Android and app version, a random device ID, battery level, charging, motion (yes/no) and display (on/off). Only to the address you entered.
- **GitHub**, every six hours, if automatic updates are on: a request for the latest version. GitHub sees your IP address, see its [privacy statement](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement).
- **Android components**: pages are shown by Android System WebView and texts are read by the speech engine installed on the tablet. Both come from Google or the manufacturer and may contact their servers, for example to check for dangerous websites. Wandblick opts out of WebView usage statistics.

**What stays on the tablet**

- **Camera images** are only compared in memory for motion detection. They are never saved or sent. If you allow the start page to use the camera or microphone, that page receives them.
- **Settings**, including the PIN, HTTP password and Home Assistant token, are kept unencrypted in the app's private storage, which other apps cannot read. They are excluded from Android backups.
- **The last crash report** can be read under Setup and is not sent.

With an `http://` address, data travels unencrypted through your network. Use `https://` if others have access to it.

Uninstalling the app deletes its data. In Home Assistant, delete the device and the access token yourself.

Questions: [Issues](https://github.com/marcel2008/wandblick/issues) (public).

## Deutsch

Wandblick hat keinen eigenen Server, keine Werbung, keine Auswertung und kein Benutzerkonto. Der Entwickler erhält keine Daten aus der App.

**Was das Tablet verlässt**

- **Deine Startseite und die von dort geöffneten Seiten**, wie in jedem Browser. HTTP-Benutzername und -Passwort gehen nur an die Startadresse.
- **Home Assistant**, nur wenn du es einschaltest: Gerätename, Hersteller, Modell, Android- und App-Version, eine zufällige Gerätekennung, Akkustand, Laden, Bewegung (ja/nein) und Display (an/aus). Nur an die eingetragene Adresse.
- **GitHub**, alle sechs Stunden, wenn automatische Updates an sind: eine Anfrage nach der neuesten Version. GitHub sieht dabei deine IP-Adresse, siehe [Datenschutzerklärung von GitHub](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement).
- **Bausteine von Android**: Seiten zeigt Android System WebView an, Texte liest die installierte Sprachausgabe vor. Beide stammen von Google oder dem Hersteller und können deren Server ansprechen, etwa zur Prüfung auf gefährliche Webseiten. Die Nutzungsstatistik der WebView schaltet Wandblick ab.

**Was auf dem Tablet bleibt**

- **Kamerabilder** werden für die Bewegungserkennung nur im Speicher verglichen, nie gespeichert oder gesendet. Erlaubst du der Startseite Kamera oder Mikrofon, erhält diese Seite die Aufnahmen.
- **Einstellungen** samt PIN, HTTP-Passwort und Home-Assistant-Token liegen unverschlüsselt im privaten Speicher der App, den andere Apps nicht lesen können. Von Android-Backups sind sie ausgenommen.
- **Der letzte Absturzbericht** ist unter Einrichtung lesbar und wird nicht gesendet.

Bei einer Adresse mit `http://` gehen Daten unverschlüsselt durch dein Netz. Nutze `https://`, wenn andere darauf Zugriff haben.

Beim Deinstallieren werden die Daten der App gelöscht. In Home Assistant löschst du das Gerät und das Zugriffstoken selbst.

Fragen: [Issues](https://github.com/marcel2008/wandblick/issues) (öffentlich).
