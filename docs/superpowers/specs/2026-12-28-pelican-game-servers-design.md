# Gameserver über das Webinterface

**Auftrag:** Ein mitgeliefertes Plugin, mit dem berechtigte Personen Gameserver erstellen und verwalten. Alles läuft über das Webinterface des Frameworks, niemand davon braucht Zugang zum Pelican-Panel.

**Wofür:** Freunde und Community bekommen eigene Server, ohne dass der Betreiber sie selbst anlegen oder das Panel öffnen muss.

## Entscheidungen

- **Der Browser spricht nur mit dem Framework.** Das Plugin ruft Panel und Node auf. Adresse und Schlüssel des Panels sieht nur der Administrator, die Schlüssel selbst gibt die API nie zurück. Auch Konsole, Uploads und Downloads laufen durch das Framework.
- **Zwei Schlüssel.** Alle Server gehören einem eigenen Panel-Benutzer ohne Adminrechte. Sein Client-Schlüssel reicht für Betrieb, Dateien und Backups und erreicht nur diese Server. Ein Benutzer mit Adminrechten wird abgelehnt. Der Application-Schlüssel legt an und löscht.
- **Gelöscht wird nur Eigenes.** Vor dem Löschen muss das Panel dieselbe `external_id` und denselben Besitzer melden, die das Plugin beim Anlegen vergeben hat. Von Hand übergebene Server lassen sich verwalten, aber nicht löschen.
- **Berechtigte sind Web-Konten.** Der Administrator legt pro Konto fest, wie viele Server und wie viel RAM zusammen erlaubt sind. Die neue Rolle „Gameserver“ sieht nur diese Seite und das eigene Konto; Konten mit anderen Rollen können zusätzlich freigeschaltet werden. Administratoren haben keine Grenze.
- **Vorlagen** bestimmen Egg, Docker-Image, RAM, CPU, Speicher, Backups, Portbereich und welche Einstellungen änderbar sind. Änderbar sind höchstens die Variablen, die auch das Egg freigibt. Verlangt das Egg einen Wert, den weder Vorlage noch Besitzer liefern können, lässt sie sich nicht speichern. Eine Vorlage mit Servern lässt sich nicht löschen, nur nicht mehr anbieten.
- **Portbereich ist Pflicht.** Ohne ihn legt das Panel Server ganz ohne Port an.
- **Fremde Server gibt es nicht.** Jede Anfrage prüft den Besitzer. Ein fremder Server antwortet wie ein unbekannter mit 404.
- **Konsole:** eine Verbindung pro Server zur Node, geteilt von allen Zuschauern, getrennt nach einer Minute ohne Zuschauer. Der Browser fragt im Sekundentakt nach neuen Zeilen.
- **Minecraft-EULA:** Meldet die Konsole die fehlende Zustimmung, erscheint ein Knopf. Er schreibt `eula.txt` und startet neu.
- **Große Dateien:** Uploads und Downloads werden durchgereicht statt zwischengespeichert. Die Größe begrenzt das Upload-Limit der Node.
- **Unklarer Ausgang beim Anlegen:** Antwortet das Panel nicht, fragt das Plugin mit der `external_id` nach, bevor es den Platz wieder freigibt. So entsteht kein vergessener Server.
- **Protokoll:** Erstellen, Löschen, Neuinstallieren, Zuweisen, Backups wiederherstellen und löschen sowie Änderungen an Verbindung, Vorlagen und Berechtigten. Konsolenbefehle, Start und Stopp nicht, sie würden alles andere verdecken.
- **Gelöschtes Konto:** Seine Server bleiben bestehen und lassen sich neu zuweisen.
- **Aktivierung:** `CERBERUS_BUNDLED_PLUGINS` um `pelican` ergänzen. Standard bleibt `welcome,music`.

## Was das Framework dafür lernt

Alles davon steht auch anderen Plugins offen.

- Ein Plugin erfährt über `request.webUser`, welches Web-Konto anfragt, und kann Seiten nur bestimmten Konten zeigen.
- Ein Plugin kann Einträge ins Protokoll schreiben (`request.audit`).
- Routen, die Daten durchreichen, statt sie im Speicher zu halten (`streamRoute`, `StreamBody`), und `api.upload` mit Fortschritt im Browser.

## Wege

- **Gewählt: Plugin mit eigener API vor Panel und Node.** Braucht die Erweiterungen oben, dafür bleibt das Panel verborgen und jede Aktion wird geprüft.
- **Verworfen: ein Panel-Benutzer pro Web-Konto.** Das Panel würde die Trennung übernehmen, aber für jede Person wäre ein eigener Client-Schlüssel nötig, und den kann die API nicht für andere erstellen.
- **Verworfen: Browser direkt mit der Node verbinden.** Spart das Durchreichen, zeigt aber die Adresse der Node und erfordert eine Freigabe in jeder Wings-Konfiguration.

## Nicht enthalten

Mehrere Ports pro Server, Datenbanken, Zeitpläne, SFTP, gemeinsame Verwaltung eines Servers durch mehrere Konten, Umzug zwischen Nodes, Zugriff mit API-Tokens.
