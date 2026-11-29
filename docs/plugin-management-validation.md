# Plugin-Verwaltung: Prüfung vom 29. November 2026

Die Verwaltung verwendet den echten PluginManager und die bestehenden Bearer-Rechte. Die Tests kompilieren eigene Java-Plugins zu JARs, statt Zustände oder Upload-Ergebnisse im Browser vorzutäuschen. Netzwerkzugriffe auf TeamSpeak sind in der lokalen Testumgebung isoliert.

## Ergebnis

- Vollständiger Gradle-Build einschließlich aller drei Beispiel-Plugins und separater Distribution erfolgreich: 174 JVM-Tests, keine Fehler, ein übersprungener Test. Zusätzlich 20 Node-Medientests erfolgreich.
- Fünf neue JVM-/HTTP-Integrationstests prüfen direkte Aktivierung, Befehle, Listener, Tasks, Web-Routen und Web-Seiten, erneutes Aktivieren mit frischer Instanz, Ersetzen von Klassen nach Löschen, unabhängige Plugins und erhaltene Konfigurationen.
- Persistenztest über mehrere Manager-Neustarts einschließlich erneuter Bereitstellung einer gelöschten gebündelten JAR durch das Panel.
- Abhängigkeiten, fehlgeschlagene Aktivierung ohne verbleibende Registrierungen, neue ORM-Mappings und Datenbank-Neustartgrenze geprüft.
- HTTP-Prüfung: GET-Tokens und unangemeldete Nutzer können nicht schreiben; normale Routen behalten 1 MiB, ein gültiges Plugin-JAR oberhalb von 1 MiB wird angenommen, oberhalb von 32 MiB abgewiesen. Traversal, ungültige Archive, doppelte IDs und Überschreiben bestehender Dateien werden abgewiesen.
- [16 Browser-Prüfungen](validation/plugin-management-browser.json) erfolgreich: Upload mit sofortiger Aktivierung, neue Web-Seite direkt aufrufen, Deaktivieren/Aktivieren, Dateiauswahl während Statusabfragen, Löschbestätigung/Abbrechen, echte neue Klassen-Version, sichtbare Startfehler ohne Beeinträchtigung anderer Plugins und verweigerte Aktionen mit Lesetoken.
- Layout bei 1440, 1024, 768, 390 und 320 Pixeln auf Überlauf und Bedienflächen geprüft; Desktop- und Mobil-Screenshots visuell kontrolliert. Keine unbehandelten Browser-Ausnahmen.

## Wiederholen

```sh
./gradlew build :examples:welcome-plugin:build :examples:music-plugin:build \
  :examples:server-setup-plugin:build installDist \
  -Pcerberus.install.dir=build/install/cerberus-ts-web-preview
```

`ManagedPluginJarFixture` aus den Testklassen erzeugt die drei unabhängigen Browser-Test-JARs:

```sh
java -cp 'build/classes/kotlin/test:build/install/cerberus-ts-web-preview/lib/*' \
  labs.cerberus.ts.ManagedPluginJarFixture /tmp/cerberus-plugin-fixtures
```

`tools/WebPreview.java` gegen die Distribution und Testklassen kompilieren und als `WebPreview fixture` starten. Die private Metadatendatei enthält Test-Tokens und darf nicht veröffentlicht werden. Im Verzeichnis `web`:

```sh
CERBERUS_BROWSER=/pfad/zu/chromium \
node scripts/plugin-management-check.mjs /pfad/metadata.json /tmp/cerberus-plugin-fixtures
```

Der Browser-Test ist auf `mode=fixture` beschränkt und entfernt ausschließlich seine eigenen Test-Plugins. Er deaktiviert keine produktiven Musik- oder Video-Bots. Die Pelikan-Instanz wurde zur Betriebsprüfung nur gelesen; dort lief zum Prüfzeitpunkt ein Video.
