# Musik- und Video-Player: Prüfung vom 29. November 2026

Die überarbeitete Plugin-Seite zeigt Audio- und Video-Bots in einer gemeinsamen Player-Ansicht. Der Video-Player zeigt den aufgelösten Titel und empfängt über authentifizierte Signalisierung dieselben VP8-/Opus-Pakete wie die TeamSpeak-Zuschauer. Es wird kein zusätzlicher YouTube-Player und kein zweiter Encoder gestartet.

## Automatisierte Prüfung

- Vollständiger Gradle-Build einschließlich aller drei Beispiel-Plugins und separater Testdistribution: erfolgreich. JVM: 169 Tests, keine Fehler, ein übersprungener Test. Node: 20 Tests erfolgreich, darunter Sitzungsbesitz, Kapazität, Ablauf und langsame ICE-Kandidaten ohne blockierte Wiedergabesteuerung.
- [Player-Browsertest](validation/player-browser.json): 16 Prüfungen erfolgreich. Echter Kotlin-HTTP-Dienst, Plugin-JAR, Worker-IPC, Produktions-Publisher und FFmpeg; ausschließlich TeamSpeak-Signalisierung und Client-Verbindung sind isolierte Fixtures. Der Test prüft gerenderte Bilder, decodierten Ton, Stummschaltung, Vollbild, Fortbestand nach dem Verbindungs-Timeout, globale Pause/Fortsetzen, Titelwechsel, Stoppen und Breiten von 390 bis 1440 Pixeln.
- [Audio-Browsertest](validation/music-web-browser.json): 16 Prüfungen erfolgreich, mit echter WAV-Verarbeitung und isolierter Voice-Verbindung. Wiedergabe, Queue, Lautstärke, Verschieben, Fehleranzeige, Token-Rechte, Trennen, Navigation und Breiten von 320 bis 1440 Pixeln.
- [Video-Verwaltungstest](validation/video-browser.json): 17 Prüfungen erfolgreich, darunter Verbindung, Titelanzeige, Channelwechsel, Lautstärke, Löschen und Bedienung bei 320 bis 1440 Pixeln. Dieser Test verwendet einen deterministischen IPC-Worker ohne Netzwerk.
- Desktop- und Mobil-Screenshots beider Player visuell geprüft. Eingabefokus und ungesendete Quellen bleiben während der Statusabfrage erhalten.

Diese Prüfung verwendet eigene Testmedien und keine YouTube-Anmeldung. Der vorhandene Live-Bot war bei der Pelican-Prüfung ausgeschaltet. Der neue Webempfänger ist deshalb hier noch nicht gegen dessen öffentliche UDP-Weiterleitung geprüft; die frühere Prüfung des TeamSpeak-Video-Streams ersetzt diese Prüfung nicht.

## Wiederholen

`tools/WebPreview.java` gegen die fertige Distribution und Testklassen kompilieren. Für den Medien-Test `CERBERUS_VIDEO_HELPER` auf `video/test/media-worker.mjs` und `CERBERUS_VIDEO_TEST_FIXTURE=1` setzen; FFmpeg, ffprobe und Node bereitstellen. `WebPreview fixture` startet den isolierten HTTP-Dienst und schreibt die Zugriffstoken ausschließlich in eine private temporäre Metadatendatei.

Im Verzeichnis `web`:

```sh
CERBERUS_BROWSER=/pfad/zu/chromium node scripts/player-check.mjs /pfad/metadata.json
CERBERUS_BROWSER=/pfad/zu/chromium node scripts/music-check.mjs /pfad/metadata.json
```

Für den bestehenden Video-Verwaltungstest stattdessen `video/test/fixture-worker.mjs` verwenden und `node scripts/video-check.mjs /pfad/metadata.json` ausführen. Die Medien-Fixture ist ausschließlich für lokale Tests freigegeben und wird nicht in die Distribution übernommen.

## Bedienung und Grenzen

Live-Vorschau manuell öffnen; Ton separat einschalten. Pause und Stoppen gelten für den Bot und alle Zuschauer. Stoppen, Titelwechsel und Verlassen des Video-Bereichs schließen die Browser-Verbindung. Maximal zwei Webvorschauen je Bot, zusätzlich zu den vier TeamSpeak-Zuschauern. Bestehende UDP-Allocations und eine direkte WebRTC-Verbindung werden benötigt; TURN ist nicht enthalten. Weitere Details und API-Routen stehen in [video.md](video.md#live-vorschau-im-webinterface).
