# Gameserver über das Webinterface

Mit dem Plugin `pelican` erstellen und verwalten berechtigte Personen eigene Gameserver im Webinterface des Frameworks. Die Server laufen auf einem vorhandenen [Pelican-Panel](https://pelican.dev/). Zugang zum Panel braucht nur, wer es betreibt: Der Browser spricht ausschließlich mit dem Framework, und außer Administratoren sieht niemand die Adresse des Panels.

Geprüft mit Pelican 1.0.0-rc.2 und Wings 1.0.0-rc.1.

## Einrichten

### 1. Plugin aktivieren

Unter Pelican `CERBERUS_BUNDLED_PLUGINS` um `pelican` ergänzen, zum Beispiel `welcome,music,pelican`, und den Container neu starten. Ohne das mitgelieferte Image:

```sh
./gradlew :examples:pelican-plugin:jar
cp examples/pelican-plugin/build/libs/pelican-plugin.jar plugins/
```

Danach erscheint für Administratoren die Seite **Gameserver**.

### 2. Panel vorbereiten

1. Im Adminbereich des Panels einen **eigenen Benutzer** anlegen, zum Beispiel `gameserver`, **ohne Rolle**. Ihm gehören später alle Server des Frameworks. Ein Benutzer mit Administratorrechten wird abgelehnt, weil sein Schlüssel alle Server im Panel erreichen würde.
2. Als dieser Benutzer anmelden und im Profil unter **API Keys** einen Schlüssel erstellen. Er beginnt mit `pacc_`.
3. Als Administrator unter **API Keys** im Adminbereich einen Application-Schlüssel erstellen. Er beginnt mit `papp_` und braucht genau diese Rechte: **Server** lesen und schreiben, **Egg** lesen, **User** lesen.
4. Auf der Node **Allocations** für den Portbereich anlegen, aus dem neue Server ihren Port bekommen.

Sind bei einem Schlüssel erlaubte IP-Adressen eingetragen, muss die Adresse des Frameworks dabei sein.

### 3. Verbinden

Auf der Seite **Gameserver** die Adresse des Panels und beide Schlüssel eintragen. **Prüfen und speichern** testet jedes nötige Recht einzeln und nennt, was fehlt. Gespeichert wird erst, wenn alles passt.

Als Adresse gehört hier die, unter der die Nodes das Panel kennen (`remote` in der Konfiguration von Wings), üblicherweise die öffentliche. Mit einer anderen Adresse verweigert die Node die Konsole, alles Übrige funktioniert.

### 4. Vorlagen anlegen

Eine Vorlage legt Spiel (Egg), Laufzeitumgebung, RAM, CPU, Speicher, Zahl der Backups und Ports fest. Für jede Einstellung des Spiels steht der Startwert darin und ob Besitzer ihn ändern dürfen. Freigeben lässt sich nur, was auch das Egg freigibt.

- **Pflichtwerte:** Manche Eggs verlangen Werte, die sie nicht vorgeben. Beim Egg „Paper“ ist das der **User Agent**, mit dem sich der Server beim Download ausweist, etwa `mein-server/1.0 (kontakt@example.org)`.
- **Ports:** einzelne Ports oder Bereiche, zum Beispiel `25565-25600`. Jeder Server bekommt genau einen freien Port daraus.
- **Node-Tags:** Nur Nodes mit einem dieser Tags kommen infrage. Leer heißt: alle öffentlichen Nodes.

Änderungen gelten für neue Server. Eine Vorlage, aus der noch Server bestehen, lässt sich nicht löschen, aber mit **Zum Erstellen anbieten** ausblenden.

### 5. Personen freischalten

Unter **Berechtigte** pro Web-Konto festlegen, wie viele Server und wie viel RAM zusammen erlaubt sind. Für Personen, die sonst nichts sehen sollen, gibt es unter **Benutzer & Konto** die Rolle **Gameserver**: Sie zeigt nur diese Seite und das eigene Konto. Konten mit den Rollen Lesen und Musiksteuerung lassen sich zusätzlich freischalten. Administratoren haben keine Grenze.

## Server erstellen und verwalten

Wer freigeschaltet ist, wählt eine Vorlage, vergibt einen Namen und füllt die freigegebenen Einstellungen aus. Das Panel richtet den Server ein und startet ihn. Die Adresse zum Verbinden steht an der Karte; ein Alias der Allocation im Panel ersetzt dort die IP-Adresse.

| Bereich | Was dort geht |
| --- | --- |
| Konsole | Ausgabe mitlesen, Befehle senden, starten, stoppen, neu starten. Hängt ein Server beim Stoppen, erscheint **Sofort beenden**. |
| Dateien | Textdateien bis 4 MB bearbeiten, hochladen, herunterladen, umbenennen, verschieben, packen, entpacken, löschen |
| Backups | erstellen, herunterladen, wiederherstellen, löschen, bis zur Zahl aus der Vorlage |
| Einstellungen | Name, Laufzeitumgebung und freigegebene Einstellungen, neu installieren |

**Minecraft-EULA:** Der erste Start eines Minecraft-Servers endet an der fehlenden Zustimmung zur EULA von Mojang. Die Konsole zeigt dann **Zustimmen und starten**. War beim ersten Start niemand auf der Seite, erscheint die Frage nach einem Klick auf **Starten**.

**Einstellungen** gelten ab dem nächsten Start. Bei den meisten Eggs lädt aber nur die Installation das Spiel herunter; eine andere Spielversion braucht dann zusätzlich **Neu installieren**. Das führt das Installationsskript des Eggs erneut aus und kann Dateien überschreiben. Danach muss der Server von Hand gestartet werden.

**Wiederherstellen** stoppt den Server ebenfalls. Auf Wunsch löscht es vorher alle Dateien, sonst bleiben solche stehen, die nicht im Backup sind.

**Server löschen** steht an jeder Karte neben Starten und Stoppen. Es entfernt Server, Dateien und Backups endgültig und verlangt den genauen Namen.

## Als Administrator

Administratoren sehen alle Server des Frameworks samt Besitzer und können sie anderen Konten zuweisen. Unter **Einstellungen** eines Servers erscheinen für sie auch Werte, die in der Vorlage gesperrt sind.

- **Server aus dem Panel übernehmen:** Wird ein Server im Panel dem eigenen Benutzer aus Schritt 2 übertragen, taucht er hier als nicht zugewiesen auf. Übernommene Server lassen sich voll verwalten, aber nur im Panel löschen. Das Framework löscht nur, was es selbst angelegt hat.
- **Gelöschte Web-Konten:** Ihre Server laufen weiter und warten auf eine neue Zuweisung.
- **Im Panel gelöschte Server** geben ihren Platz frei. Der Eintrag bleibt stehen, bis ihn ein Administrator entfernt.
- **Mehr RAM für einen Server:** im Panel ändern. Die Grenze des Kontos rechnet mit dem Wert aus dem Panel.

Das **Protokoll** unter **Moderation** nennt, wer Server erstellt, gelöscht, neu installiert oder zugewiesen, Backups gelöscht oder eingespielt und Vorlagen, Berechtigte oder die Verbindung geändert hat. Konsolenbefehle, Dateien, Start und Stopp stehen nicht darin.

## Schutz und Daten

- Beide Schlüssel liegen in `<data.directory>/plugins/pelican/servers.json`, auf POSIX-Systemen mit Modus `0600`. Die API gibt sie nie zurück. Die Datei enthält auch Vorlagen, Berechtigte und die Zuordnung der Server und gehört zur Datensicherung. **Wer Dateien des Bots lesen kann, kann auch die Schlüssel lesen.**
- Wird eine andere Panel-Adresse eingetragen, sind beide Schlüssel neu einzugeben. So gelangt ein gespeicherter Schlüssel nie an eine fremde Adresse.
- Jede Anfrage prüft den Besitzer. Ein fremder Server antwortet wie einer, den es nicht gibt.
- API-Tokens haben keinen Zugriff auf Gameserver, weil zu ihnen kein Konto gehört.
- Heruntergeladene Dateien werden nie im Browser angezeigt, sondern immer gespeichert.
- Läuft der Bot selbst auf diesem Panel, sollte sein Server nicht dem Benutzer aus Schritt 2 gehören. Sonst ließe er sich hier wie ein Gameserver verwalten.

## Grenzen

- Ein Port pro Server; keine Datenbanken, Zeitpläne, SFTP-Zugänge und kein Umzug zwischen Nodes.
- Ein Server gehört genau einem Konto.
- Uploads bis zum Limit der Node (**Upload Size** im Panel) und höchstens 8 GB. Steht das Webinterface hinter einem Reverse Proxy, muss auch er so große Anfragen durchlassen. Ordner vorher als ZIP packen.
- Höchstens acht Übertragungen gleichzeitig, sie laufen alle durch das Framework.
- Das Panel erlaubt standardmäßig zwei neue Backups in zehn Minuten.

## Fehlersuche

| Meldung oder Beobachtung | Ursache |
| --- | --- |
| „Die Panel-Adresse leitet auf eine andere um“ | `http` statt `https` oder eine alte Adresse. Die eintragen, die im Browser stehen bleibt. |
| „Dem hinterlegten Schlüssel fehlt im Panel ein Recht“ | Rechte des Application-Schlüssels oder die erlaubten IP-Adressen prüfen. |
| „Im Portbereich dieser Vorlage ist kein Port mehr frei“ | Auf der Node weitere Allocations anlegen oder den Bereich der Vorlage erweitern. |
| „Auf keiner Node ist genug Platz“ | Die eingetragenen Grenzen der Nodes reichen nicht, oder keine Node trägt den Tag der Vorlage. |
| „Einrichtung fehlgeschlagen“ | Das Installationsskript des Eggs ist gescheitert. Das Protokoll der Installation steht im Panel. **Noch einmal einrichten** wiederholt sie. |
| Konsole meldet, der Server-Node sei nicht erreichbar | Der Bot muss die Node unter der Adresse aus dem Panel erreichen (Port 8080 oder 443), und die Panel-Adresse muss zu `remote` in Wings passen. |
| „Das Panel ist gerade nicht erreichbar“ | Die Liste bleibt sichtbar, Aktionen sind solange nicht möglich. |

## Prüfen

`PelicanPluginTest` prüft das Plugin gegen ein nachgebautes Panel samt Node und WebSocket. `web/scripts/pelican-check.mjs <metadata.json> <report.json>` bedient dieselbe Nachbildung im Browser, siehe [Bedienprüfung](web.md#reproduzierbare-bedienprüfung). Beide brauchen kein echtes Panel.
