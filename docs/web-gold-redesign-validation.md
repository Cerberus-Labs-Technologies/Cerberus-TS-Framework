# Neugestaltung in Gold: Bilder und Prüfungen

Stand 25.12.2026. Alle Bilder zeigen das lokale Fixture mit denselben Daten in beiden Fassungen. Einträge wie „Fehler beim Laden“ in der Navigation sind Testseiten des Fixtures.

## Vorher und nachher

| Vorher | Nachher |
| --- | --- |
| ![Übersicht hell, vorher](validation/gold-redesign/uebersicht-hell-vorher.png) | ![Übersicht hell, nachher](validation/gold-redesign/uebersicht-hell-nachher.png) |
| ![Übersicht dunkel, vorher](validation/gold-redesign/uebersicht-dunkel-vorher.png) | ![Übersicht dunkel, nachher](validation/gold-redesign/uebersicht-dunkel-nachher.png) |
| ![Channels, vorher](validation/gold-redesign/channels-hell-vorher.png) | ![Channels, nachher](validation/gold-redesign/channels-hell-nachher.png) |
| ![Musik dunkel, vorher](validation/gold-redesign/musik-dunkel-vorher.png) | ![Musik dunkel, nachher](validation/gold-redesign/musik-dunkel-nachher.png) |
| ![Anmeldung, vorher](validation/gold-redesign/anmeldung-hell-vorher.png) | ![Anmeldung, nachher](validation/gold-redesign/anmeldung-hell-nachher.png) |
| ![Übersicht auf dem Telefon, vorher](validation/gold-redesign/uebersicht-telefon-vorher.png) | ![Übersicht auf dem Telefon, nachher](validation/gold-redesign/uebersicht-telefon-nachher.png) |
| ![Clients auf dem Telefon, vorher](validation/gold-redesign/clients-telefon-vorher.png) | ![Clients auf dem Telefon, nachher](validation/gold-redesign/clients-telefon-nachher.png) |

## Browserprüfungen

Gegen die gebaute Distribution mit echten HTTP-APIs und lokalem Fixture, jede Prüfung mit eigenem, frischem Fixture:

| Prüfung | Bestanden |
| --- | --- |
| `web/scripts/browser-check.mjs` | 22 |
| `web/scripts/administration-check.mjs` | 24 |
| `web/scripts/auth-check.mjs` | 10 |
| `web/scripts/music-check.mjs` | 17 |
| `web/scripts/persistence-theme-check.mjs` | 8 |
| `web/scripts/plugin-management-check.mjs` | 16 |
| `web/scripts/video-check.mjs` | 17 |
| `web/scripts/player-check.mjs` | 16 |
| `tools/check_music_artwork.mjs` | 6 |
| `tools/check_music_external.mjs` | 5 |
| `tools/check_music_limit.mjs` | 8 |

Neu geprüft werden: Entwürfe überleben den Wechsel zwischen Editor-Bereichen, Pause und Fortsetzen aus der Übersicht wirken auf denselben Bot, ein Lesezugang wird dabei abgelehnt, der Sprung zum Inhalt behält die Seite, und jede Seite öffnet auf dem Telefon am Anfang.

`player-check.mjs` braucht eine WebRTC-Verbindung zwischen Browser und Worker. Auf der Prüfmaschine mit sehr vielen Netzwerkschnittstellen kam sie mit der alten wie der neuen Oberfläche nicht zustande. Fixture und Browser liefen dafür gemeinsam in einem eigenen Netzwerk-Namensraum mit einer einzigen Schnittstelle, dort bestehen alle 16 Prüfungen.

## Darstellung

- Kontrast: 1014 Texte auf Anmeldung, Übersicht, Clients, Channels, Gruppen, Plugins, Musik, Video und Begrüßung in beiden Schemata gemessen. Keiner liegt unter 4,5 : 1, bei großer Schrift 3 : 1. Gemessen wird die berechnete Text- gegen die Flächenfarbe; Text direkt über den Bändern wurde angesehen.
- Breiten 1920, 1440, 1024, 390 und 320 Pixel ohne seitliches Scrollen des Dokuments.
- Von den früheren Blautönen ist in Webinterface, Plugin-Seiten und Titelkarte keiner übrig.

## JVM-Tests

`./gradlew test` mit FFmpeg: 255 Tests, keiner fehlgeschlagen, einer übersprungen (`MusicLiveTest` braucht einen echten TeamSpeak-Server).

## Nicht geprüft

- Kein Lauf gegen einen echten TeamSpeak-Server; am Verbindungsteil wurde nichts geändert.
- Nur Chromium, nicht Firefox oder Safari.
- Plugins außerhalb dieses Repositories. Für sie gilt der Hinweis zu `--primary-ink` in [Webinterface](web.md#aussehen-einer-plugin-seite).
