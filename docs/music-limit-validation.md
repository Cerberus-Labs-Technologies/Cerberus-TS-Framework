# Prüfung des Musik-Bot-Limits

Geprüft am 5. Dezember 2026 in einer isolierten lokalen Instanz. Keine produktiven Konfigurationsänderungen, Bot-Verbindungen oder Framework-Neustarts.

## Verhalten

Das Webinterface zeigt die aktuelle Grenze und belegte Plätze im Musikbereich. Nur Administratoren dürfen sie ändern; API-Bearer benötigen einen passenden Schreib-Scope für den Core-Endpunkt. Werte von 1 bis 32 werden atomar unter `<data.directory>/music/settings.json` gespeichert und sofort im gemeinsamen Musikdienst angewendet. Der gespeicherte Wert hat beim nächsten Start Vorrang vor Properties und Umgebungsvariablen.

Senken lässt alle bestehenden Bots samt Wiedergabe bestehen. Neue Verbindungen werden bei erreichtem Limit abgewiesen. Bei überschrittenem Limit wird eine Wiederverbindung vor dem Entfernen des vorhandenen Bots abgelehnt; die Prüfung teilt die Dienstsperre mit Limitänderungen und Bot-Erstellung. Nach Neustart bleiben überzählige permanente Profile mit einer Limitmeldung erneut verbindbar. Temporäre, permanente und externe Audio-Bots des gemeinsamen Dienstes zählen zusammen. Private Plugin-Musikdienste und Videobots behalten ihre eigene Grenze. Guess the Year verwendet laut geprüftem Plugin-Quellcode einen privaten Dienst mit `maxBots = 1` und teilt das Medienverzeichnis mit dem Framework. Deshalb aktiviert nur der explizite vierte Konstruktorparameter die Limit-Persistenz; der bestehende Drei-Parameter-Konstruktor lädt keine Web-Einstellungen. Diese Isolation ist auch bei gemeinsamem Verzeichnis getestet.

## Automatisierte Prüfung

- Vollständiger Gradle-Build einschließlich aller drei Beispiel-Plugins: erfolgreich. Framework: 218 Tests, davon 215 erfolgreich und 3 vorgesehene Live-Tests übersprungen; Server-Setup-Plugin: 15 erfolgreich.
- `MusicLimitTest`: sofortige Erhöhung/Senkung, externe und getrennte Bot-Allokationen, private Dienste, dauerhafter Override vor dem Startwert, ungültige Werte, fehlgeschlagene atomare Speicherung und konkurrierende Erstellungsaufrufe. HTTP prüft fehlende Anmeldung, Read-only-/Plugin-Scopes, Ganzzahlen, Grenzen, Null, String, Boolean, Dezimalwerte, Überlauf, Zusatzfelder und nachfolgendes JSON.
- `MusicPersistenceTest`: laufende permanente Hauptserver- und externe Bots bleiben beim Senken verbunden und spielen weiter. Wiederverbinden bei Überschreitung trennt keinen Bot. Nach vollständigem Dienst-/Plugin-Neustart startet nur die erlaubte Anzahl; übrige Profile bleiben erhalten und starten nach Limit-Erhöhung ohne weiteren Neustart.
- `WebAuthTest`: Administrator mit CSRF darf schreiben; ohne CSRF sowie als MUSIC oder VIEWER abgewiesen, Lesezugriff bleibt möglich.
- Webbuild einschließlich TypeScript und Vite: erfolgreich. Distribution-Smoke-Test: Start, Query-Fixture, Plugin-Befehl und sauberes Beenden erfolgreich.
- Videoworker-Suite unverändert mitgeprüft: 17 erfolgreich, 3 optionale Live-/Medientests übersprungen.

## Browserprüfung

`tools/check_music_limit.mjs` prüft die tatsächliche gebaute Oberfläche und HTTP-API mit `tools/WebPreview.java` im Fixture-Modus. TeamSpeak-Voice-Verbindungen sind simuliert. Acht Prüfgruppen erfolgreich, keine unbehandelten Browserfehler:

1. Anzeige des Startlimits, unveränderte und ungültige Eingaben.
2. Entwurf und Tastaturfokus bleiben beim Polling erhalten.
3. Speichern mit Cookie-/CSRF-Sitzung, tatsächliche JSON-Datei und Seitenneuladen.
4. Laufende permanente Hauptserver-/externe Bots bleiben verbunden; zusätzliche Verbindung und Wiederverbindung werden korrekt abgewiesen.
5. Echter Dateischreibfehler liefert eine sichtbare Meldung, erhält Eingabe und Laufzeitlimit; anschließender Versuch erfolgreich.
6. Hell-/Dunkelmodus bei 1440, 390 und 320 Pixeln ohne horizontales Scrollen.
7. Tatsächliche MUSIC-/VIEWER-Konten sehen einen schreibgeschützten Bereich und erhalten HTTP 403 auf direkte Schreibversuche.
8. Navigation beendet das Einstellungs-Polling.

Der maschinenlesbare Nachweis liegt unter [validation/music-limit-browser.json](validation/music-limit-browser.json). Screenshots wurden separat visuell geprüft.

## Wiederholen

```sh
CERBERUS_TEST_FFMPEG=/pfad/zu/ffmpeg ./gradlew build :examples:welcome-plugin:build :examples:music-plugin:build :examples:server-setup-plugin:build installDist
python3 tools/smoke_distribution.py
# Frische WebPreview-Fixture gegen die Distribution und Testklassen starten, dann:
CERBERUS_BROWSER=/pfad/zu/chromium node tools/check_music_limit.mjs /pfad/zur/privaten/metadata.json /pfad/zur/ausgabe
```

Fixture-Metadaten enthalten ausschließlich lokale Testzugänge und dürfen nicht veröffentlicht werden. Der neue Code wurde nicht produktiv ausgerollt; echte TeamSpeak-Verbindungen und ein produktiver Neustart waren für diese Änderung nicht Teil der Prüfung.
