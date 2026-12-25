# Webinterface und Plugin-Seiten

Das Webinterface wird mit dem Framework gebaut und aus dessen JAR ausgeliefert. Es verwendet React und shadcn-Komponenten. Es zeigt die Daten der jeweiligen Bot-Instanz: Verbindung, Clients, Channels, Musikbots und geladene Plugins. Eine zweite Bot-Instanz hat ihren eigenen Zustand.

## Start und Anmeldung

Die geladene Standardkonfiguration aktiviert die Oberfläche auf `127.0.0.1:24875`. `web.enabled=false` schaltet sie aus. `web.host` und `web.port` bestimmen den Listener; ein explizites `rest.port` verwendet stattdessen den gemeinsamen REST-Listener samt `rest.host`.

### Benutzerkonten einrichten

1. In der lokalen Framework- oder Pelikan-Konsole einmalig **`web-setup`** eingeben. Der Einrichtungscode gilt 15 Minuten und lässt sich nur erstellen, solange noch kein Web-Konto existiert. Jedes erneute `web-setup` ersetzt den vorherigen Code; nach einem Framework-Neustart ist ebenfalls ein neuer Code nötig.
2. Die Oberfläche öffnen und unter **Admin-Konto einrichten** Benutzername, Passwort (mindestens 12 Zeichen), Passwortwiederholung und Einrichtungscode eingeben. Der reine Code oder die vollständige Zeile `Einrichtungscode (15 Minuten gültig): …` kann kopiert werden; Leerzeichen, Umbrüche, Konsolenfarben und unsichtbare Kopierzeichen werden ignoriert. Groß-/Kleinschreibung und alle eigentlichen Codezeichen bleiben relevant. Dieses Konto erhält Administratorrechte. Der Code wird verbraucht. Fehlermeldungen unterscheiden fehlende, abgelaufene und nicht übereinstimmende Codes.
3. Danach mit Benutzername und Passwort anmelden. **Angemeldet bleiben** ist standardmäßig aktiv und speichert eine Sitzung für maximal 30 Tage. Neuladen und Framework-Neustarts erhalten diese Anmeldung. Ohne diese Auswahl gilt eine Browser-Sitzung mit höchstens zwölf Stunden Laufzeit.

Weitere Nutzer können **Noch kein Konto? Registrieren** auswählen. Neue Konten warten auf Freigabe und haben vorher keinen API-Zugriff. Unter **Benutzer & Konto** können Administratoren sie aktivieren, ihre Rolle setzen, deaktivieren oder löschen. Es gibt folgende Rollen:

| Rolle | Rechte |
| --- | --- |
| Administrator | Server, Gruppen, Plugins, Musik-/Videobots und Web-Benutzer verwalten |
| Musiksteuerung | Web-/Plugin-Daten lesen und die Audio-/Videobots des Musik-Plugins vollständig steuern; keine Server-, Plugin- oder Benutzerverwaltung |
| Lesen | Ausschließlich GET-/HEAD-Aufrufe der Web-/Plugin-APIs; keine Schreibaktionen oder neue Video-Vorschau-Sitzungen |

Rechteänderungen, Deaktivierung und Löschung widerrufen alle Sitzungen des betroffenen Kontos. Der letzte aktive Administrator kann weder entfernt noch herabgestuft werden. Jeder aktive Nutzer kann unter **Konto** sein eigenes Passwort ändern; dabei werden alle alten Sitzungen beendet und die aktuelle durch eine neue ersetzt. Eine vergessene Anmeldung lässt sich in der lokalen Konsole mit **`web-reset-password <Benutzername>`** zurücksetzen. Das neue Passwort wird nur dort ausgegeben; anschließend kann es im Webinterface geändert werden.

Web-Konten und Sitzungen liegen unter `<data.directory>/web/accounts.json` und gehören zur Datensicherung. Passwörter werden mit Argon2id (19 MiB, zwei Durchläufe, eine Lane) und individuellen Salts gespeichert; Session-IDs werden ausschließlich gehasht gespeichert. Die Datei erhält auf POSIX-Systemen Modus `0600`. Im Browser liegt die zufällige Sitzungs-ID in einem Host-Cookie mit `HttpOnly`, `SameSite=Lax` und `Path=/`, nie in LocalStorage, SessionStorage oder der URL. CSRF-Prüfungen schützen Cookie-Schreibzugriffe; Rollenprüfungen gelten auch für Plugin-APIs. Anmeldeversuche und gleichzeitige Passwortprüfungen sind begrenzt. Die Parameter orientieren sich an den [OWASP-Hinweisen zur Passwortspeicherung](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html) und [Sitzungsverwaltung](https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html).

Für externen Zugriff einen **HTTPS-Reverse-Proxy** verwenden. Bei einem Proxy kann **`CERBERUS_WEB_PUBLIC_URL=https://bot.example.org`** auf die öffentliche Herkunft gesetzt werden (ohne Unterpfad). Damit prüft die Anmeldung diese Herkunft und setzt `Secure` für das Cookie, auch wenn intern HTTP verwendet wird. Ohne diese Variable muss der Proxy den ursprünglichen Host beibehalten; HTTPS-Ursprünge bei Login-/Schreibaufrufen setzen ebenfalls `Secure`. Weitergereichte IP-/Proto-Header werden nicht ungeprüft vertraut. Rate-Limits zählen die tatsächliche TCP-Gegenstelle, bei einem Proxy also dessen gemeinsame Adresse.

### Bestehende API-Tokens

Programmierschnittstellen unterstützen weiterhin die bisherigen Bearer-Scopes. `web-token` in der lokalen Konsole erzeugt wie bisher einen auf 24 Stunden begrenzten API-Zugang; er wird nicht benötigt, um sich mit einem Benutzerkonto anzumelden. Die eingeklappte Option **Bestehenden API-Token verwenden** dient vorhandenen Zugängen und hält den Token weiterhin nur im Arbeitsspeicher. Diese alternative Anmeldung endet beim Reload.

Die HTML-Seite und registrierte Assets sind öffentlich. Geschützte Web-/Plugin-APIs akzeptieren eine berechtigte Sitzung oder passende Bearer-Scopes. Ein reines Lesetoken kann mit `TokenService.generate(setOf("GET /api/web/*", "GET /api/plugins/*"), duration)` erstellt werden. API-Tokens sind eigenständige Zugänge und nicht an Web-Konten gebunden. Konfigurationspasswörter werden nicht ausgeliefert. Cookiesitzungen geben nur die Rechte ihrer aktuellen Rolle weiter; ein ausdrücklich gesendeter Bearer-Header wird separat geprüft und fällt bei einem Fehler nicht auf eine möglicherweise vorhandene Cookie-Sitzung zurück.

Oben rechts lässt sich das **Farbschema** auf **Hell**, **Dunkel** oder **System** setzen, auch auf der Anmeldeseite. Die Auswahl wird im jeweiligen Browser gespeichert. **System** folgt dem Farbschema des Betriebssystems; Musik-/Videoplayer, Plugin-Verwaltung und Servereditoren verwenden dasselbe Schema.

Das gebündelte Musik-Plugin ergänzt die Seite **Musik-Bots** mit Bot-Verbindungen, Wiedergabe, Queue, Lautstärke und Channelwechsel. Die Bedienung und API stehen in [Musik-Bots](music.md#steuerung-im-webinterface).

## Channels und Gruppen verwalten

**Channels** zeigt die aktuelle Hierarchie. Nach Auswahl lassen sich Name, Thema, Beschreibung,
Channel-Typ, Client-Limit, Audio-Codec, Qualität, benötigte Talk-Power und Passwort bearbeiten.
Mit **Neuer Channel** wird ein Channel angelegt; Position und Vorgänger werden über das eigene
Formular **Channel verschieben** geändert. −1 beim Client-Limit bedeutet unbegrenzt.
Passwörter werden niemals zurückgegeben. Nur **Passwort ändern** setzt ein neues Passwort;
ein dann leeres Feld entfernt es. Belegte Channels und Channels mit Unterchannels werden nicht gelöscht.

Unter **Gruppen** gibt es Server- und Channelgruppen. Normale Gruppen lassen sich erstellen,
umbenennen, kopieren und löschen. Neue Gruppen erhalten die Servervorgaben von TeamSpeak.
Vorlagen- und Query-Gruppen sind schreibgeschützt; Vorlagen dürfen als Kopierquelle dienen.
Gesetzte Rechte lassen sich suchen, ändern oder entfernen. Das Formular zum Setzen verwendet
Namen oder IDs aus dem aktuellen Rechtekatalog. Negated und Skip stehen nur bei Servergruppen zur Verfügung.

Mitglieder werden über ihre **Client-Datenbank-ID** zugewiesen, einschließlich Offline-Clients.
Die Liste bietet IDs der verbundenen Clients an. Channelgruppen benötigen zusätzlich einen Channel;
**Zurücksetzen** setzt eine explizite Zuweisung auf die Standard-Channelgruppe des Servers zurück.
Gruppen mit Zuweisungen werden nur gelöscht, wenn **Auch vorhandene Zuweisungen entfernen** gewählt wurde.

Webzugriff verwendet die Rolle des angemeldeten Kontos beziehungsweise die Bearer-Scopes eines API-Tokens. Administratoren dürfen Verwaltungsaktionen ausführen; Lesekonten erhalten bei Schreibzugriffen HTTP 403, reine GET-Tokens wie bisher HTTP 401.
Zusätzlich gelten alle TeamSpeak-Rechte der Query-Verbindung. Fehlende Query-Rechte ergeben HTTP 403.
Gleichzeitige Verwaltungsaktionen, veraltete Channel-Entwürfe und serverseitige Konflikte ergeben HTTP 409.
Formularentwürfe bleiben beim Polling erhalten; **Daten aktualisieren** lädt sie ausdrücklich neu.

Falls das `server-setup`-Plugin ein Objekt verwaltet, muss seine Konfiguration ebenfalls angepasst werden:
sein nächster Abgleich kann manuelle Webänderungen sonst zurücksetzen oder gelöschte Objekte wieder anlegen.
Diese Oberfläche ändert die YAML-Konfiguration des Setup-Plugins nicht.

Die geschützte API liegt unter `/api/web`:

| Methode | Pfad | Wirkung |
| --- | --- | --- |
| GET | `/channels/{id}` | Bearbeitbare Channel-Details und Revision, ohne Passwort |
| POST | `/channels` | Channel erstellen: `name`, optional `parentId`, `order` und Einstellungen |
| PUT | `/channels/{id}` | Angegebene Einstellungen ändern, optional `expectedRevision` prüfen |
| POST | `/channels/{id}/move` | `parentId` und `order` (Vorgänger-ID oder 0) setzen |
| DELETE | `/channels/{id}` | Leeren Channel löschen; Body mit `expectedName` erforderlich |
| GET / POST | `/groups/{kind}` | Gruppen lesen / normale Gruppe erstellen; `kind`: `server` oder `channel` |
| PUT / DELETE | `/groups/{kind}/{id}` | Umbenennen / löschen; Umbenennen unterstützt `expectedName`, Löschen verlangt es und optional `force` |
| GET | `/permission-catalog` | Aktuelle Permission-IDs, Namen und Beschreibungen |
| GET | `/permissions/{kind}/{id}` | Gesetzte Rechte; `kind`: `channel`, `server-group`, `channel-group` |
| PUT / DELETE | `/permissions/{kind}/{id}/{permissionId}` | Recht setzen / entfernen; Setzen: `value`, für Servergruppen optional `negated`, `skip` |
| GET / POST | `/groups/{kind}/{id}/members` | Zuweisungen lesen / `databaseId` zuweisen, bei Channelgruppen zusätzlich `channelId` |
| DELETE | `/groups/server/{id}/members/{databaseId}` | Servergruppen-Mitglied entfernen |
| DELETE | `/groups/channel/{id}/members/{databaseId}/{channelId}` | Explizite Channelgruppen-Zuweisung auf Serverstandard zurücksetzen |

Channel-Einstellungen: `name`, `topic`, `description`, `lifetime` (`permanent`, `semi`, `temporary`),
`maxClients`, `codec`, `codecQuality`, `neededTalkPower`, `newPassword`.
Gruppen-Erstellung: `name`, optional `copyFrom`; Kopien erzeugen ausschließlich neue normale Gruppen.
Es gibt keinen freien Query-Befehl oder allgemeine Parameterweiterleitung in dieser API.

## Seite aus einem Paper-artigen Plugin registrieren

Das vollständige Beispiel ist das [Welcome-Plugin](../examples/welcome-plugin). Es liefert eine Einstellungsseite samt tatsächlich speichernder API aus.

```kotlin
override fun onEnable() {
    if (!server.web.isAvailable) return
    server.web.registerPage(
        WebPage(
            id = "settings", title = "Einstellungen",
            description = "Begrüßungstext für dieses Plugin.",
            module = "index.js", stylesheet = "style.css"
        ),
        mapOf("index.js" to "web/index.js", "style.css" to "web/style.css")
    )
    server.web.route("GET", "/settings") {
        RestResponse(body = mapOf("greeting" to config.getString("greeting", "Hallo")))
    }
}
```

`WebPage` kommt aus `labs.cerberus.ts.web`, `RestResponse` aus `labs.cerberus.ts.service`. Ressourcen liegen im Plugin-JAR, etwa `src/main/resources/web/index.js`. Die Map ist eine ausdrückliche Asset-Liste; andere JAR-Dateien werden nicht veröffentlicht. Module dürfen ausschließlich lokale `.js`-/`.mjs`-Einstiegspunkte verwenden. Relative Importe müssen ebenfalls in der Liste stehen. Bis zu 128 Assets, 16 MiB pro Datei und 64 MiB pro Seite sind erlaubt. URLs enthalten einen Hash des Bundles, damit geänderte Plugin-Dateien einen neuen Moduleinstieg erhalten.

`server.web.route` stellt automatisch den Plugin-Namensraum `/api/plugins/<plugin-id>` voran. Alternativ registriert `server.web.registerController(controller)` annotierte REST-Controller in diesem Namensraum. Authentifizierung, Method-/Pfad-Scopes und Eingabevalidierung gelten auch dort. Das Plugin muss schreibende Requests und ihre fachlichen Berechtigungen selbst definieren. Registrierungshandles gehören automatisch zum Plugin; beim Entladen verschwinden Seiten, Assets und APIs.

## JavaScript-Vertrag

```javascript
export async function mount(root, api) {
  const settings = await api.request('/settings')
  const text = document.createElement('p')
  text.textContent = settings.greeting
  root.append(text)
  return () => { /* eigene Timer, Listener und andere Ressourcen freigeben */ }
}
```

`mount(root, api)` darf asynchron sein und eine Cleanup-Funktion zurückgeben. `api.version` ist `1`. `api.request(path, options)` ergänzt den eigenen API-Namensraum und das Zugriffstoken, liefert JSON und wirft bei HTTP-Fehlern einen Fehler mit lesbarer Meldung. `api.notify(text, "success" | "error")` zeigt eine Meldung im gemeinsamen Rahmen; `api.navigate("/clients")` navigiert innerhalb der Anwendung.

Jede Einbindung erhält einen eigenen DOM-Host. Beim Seitenwechsel werden ihre Requests abgebrochen, auch wenn das Plugin zusätzlich ein eigenes AbortSignal übergibt. Ein verspätetes `mount` kann den Host der nächsten Seite nicht überschreiben; sein zurückgegebenes Cleanup wird nachgeholt. Cleanup-Fehler werden protokolliert und blockieren die Navigation nicht. Fehler beim Laden eines Stylesheets oder beim Einbinden einer Seite werden mit einer Wiederholungsaktion angezeigt. „Daten aktualisieren“ bindet auch die aktuelle Plugin-Seite neu ein.

Ein Plugin muss Ressourcen, die es bereits vor einem fehlgeschlagenen `mount` angelegt hat, selbst freigeben. CSS sollte unter `[data-plugin-page="<plugin-id>/<page-id>"]` begrenzt werden. Plugins führen JavaScript im selben Browserkontext aus und sind vertrauenswürdiger Code; dieses SDK ist keine Sandbox für fremde oder unvertrauenswürdige Erweiterungen.

## Aussehen einer Plugin-Seite

Der Rahmen stellt CSS-Variablen für beide Farbschemata bereit. Wer sie verwendet, passt ohne eigene Farben und ohne eigene Regel für das dunkle Schema:

| Variable | Zweck |
| --- | --- |
| `--foreground`, `--muted-ink` | Text und Nebentext |
| `--card`, `--surface`, `--hover` | Karteikarte, abgesetzte Fläche, Zeiger darüber |
| `--border`, `--input-border` | Trennlinie, Rand eines Eingabefelds |
| `--primary`, `--primary-hover`, `--primary-ink` | Hauptaktion und ihr Text |
| `--selection`, `--selection-ink` | ausgewählter Eintrag |
| `--gold`, `--gold-light`, `--ink`, `--gold-ink` | Gold, helles Gold, Schwarz, Verweise |
| `--stage`, `--stage-muted` | schwarze Bühne und ihr Nebentext |
| `--danger-…`, `--success-…` | jeweils `bg`, `border`, `ink` |
| `--ring` | Fokusmarkierung |

Die Klasse `panel` ergibt eine abgesetzte Fläche. Die älteren Namen `--p-bg`, `--p-surface`, `--p-ink`, `--p-muted`, `--p-accent`, `--p-accent-ink`, `--p-action` und `--p-action-ink` gelten weiter.

**`--primary` ist im hellen Schema schwarz und im dunklen gold.** Text darauf muss `--primary-ink` verwenden. Plugins, die dort fest Weiß eintragen, sind im dunklen Schema schlecht lesbar.

## Reproduzierbare Bedienprüfung

`tools/WebPreview.java` startet die gebaute Distribution mit echten HTTP-APIs und entweder einem lokalen Query-Fixture (`fixture`) oder einer ausschließlich lesenden TS6-Verbindung ohne Plugins (`live`). Die tatsächlichen Welcome- und Musik-JARs werden nur im Fixture-Modus geladen. Die Voice-Verbindungen des Musikdienstes werden dort durch lokale Testverbindungen ersetzt; FFmpeg und die HTTP-APIs bleiben echt. Der Fixture-Modus lädt `AdministrationFixture` aus den Testklassen; seine Channels, Gruppen und Rechte bleiben vollständig lokal. Der Harness schreibt seine auf acht Stunden begrenzten Testtokens in eine private temporäre Datei und gibt ausschließlich deren Pfad aus.

`web/scripts/browser-check.mjs <metadata.json> <report.json>` prüft die Anmeldung, Suche, Navigation, Fehlerwiederholung und Abmeldung bei 1440, 1024, 820, 768, 390 und 320 Pixeln. Im Fixture-Modus prüft es zusätzlich Speichern, eingeschränkte Tokens, asynchrones Einbinden, Stylesheet-Fehler, Cleanup-Fehler und Request-Abbruch. Es benötigt `npm ci` sowie einen Playwright-Browser oder `CERBERUS_BROWSER` mit einem Chromium-Pfad. Berichte enthalten keine Tokens.

Vom Repository-Verzeichnis aus lässt sich der lokale Harness so starten:

```sh
./gradlew testClasses :examples:welcome-plugin:jar :examples:music-plugin:jar installDist -Pcerberus.install.dir=build/install/cerberus-ts-web-preview
javac -cp 'build/install/cerberus-ts-web-preview/lib/*' -d /private/tmp tools/WebPreview.java
java -cp '/private/tmp:build/classes/java/test:build/install/cerberus-ts-web-preview/lib/*' WebPreview fixture
```

Die Harness-Konsole mit `stop` beenden. Der ausgegebene Metadatenpfad ist das erste Argument des Browserprüfers, der aus `web/` ausgeführt wird. `live` statt `fixture` verwendet die lokale, nicht versionierte Datei `config/music-live.properties`; dieser Modus verbindet eine zusätzliche lesende Query-Sitzung und lädt keine Plugins. Die normale laufende Musik-Instanz wird dadurch nicht ersetzt.

Für angemeldete Taste-Aufnahmen hängt sich `web/scripts/shoot-auth.mjs` ausschließlich an den vom unveränderten Taste-Skript gestarteten Browser und bedient das normale Loginformular. Ein frisches Profil pro Aufnahme verhindert Verwechslungen mit wiederhergestellten Tabs. Nach gespeicherter PNG schließt der Helfer ausschließlich diesen Browser. Dessen PID stammt aus seiner eigenen CDP-Sitzung; ein beim Abschluss hängender Prozess wird nach fünf Sekunden gezielt beendet. Erst nach bestätigtem Browserende wird gegebenenfalls der zurückgebliebene zugehörige Nodeprozess beendet. Er verändert weder Anwendung noch Prüftool und startet keinen zweiten Browser. Metadaten, Browserprofile und Aufnahmen bleiben lokale QA-Artefakte.

Diese Funktionstests ersetzen weder visuelle Prüfung noch die Prüfung jeder künftigen Plugin-Seite. Gestaltungsregeln stehen in [web/DESIGN.md](../web/DESIGN.md), Bilder und Ergebnisse im [Nachweis](web-gold-redesign-validation.md).

`web/scripts/music-check.mjs <metadata.json> <report.json>` prüft zusätzlich die Musiksteuerung mit tatsächlicher lokaler WAV-Dekodierung, Bot-Lebenszyklus, Lesetoken, Polling und sechs Bildschirmbreiten. Dieser mutierende Test akzeptiert ausschließlich den Fixture-Modus. FFmpeg muss im PATH der Vorschau liegen.

`web/scripts/administration-check.mjs <metadata.json> <report.json>` prüft Channel-/Gruppenformulare, Rechte, Zuweisungen, Speicherkonflikte, Lesetokens und sechs Bildschirmbreiten gegen das lokale Fixture. Der mutierende Prüfer lehnt den Live-Modus ab.

Für einen ausdrücklich freigegebenen TS6-Testserver lässt sich der Probeaufruf aus `tools/WebAdministrationLive.java` reproduzieren:

```sh
javac -cp 'build/install/cerberus-ts-web-preview/lib/*' -d /private/tmp tools/WebAdministrationLive.java
java -cp '/private/tmp:build/install/cerberus-ts-web-preview/lib/*' WebAdministrationLive --allow-live config/music-live.properties
```

Ohne `--allow-live` startet der Prüfer nicht. Er erstellt ausschließlich eindeutig benannte eigene Testchannels und -gruppen, prüft CRUD/Kopien/Rechte und entfernt sie wieder ohne Force. Er ändert keine Mitgliedschaften echter Clients. Die Konfiguration muss auf den vorgesehenen Testserver zeigen und einen verifizierten SSH-Host-Key verwenden. Zugangsdaten und Webtoken werden nicht ausgegeben.

Der aktuelle Funktions-, TS6-, Container- und Darstellungsnachweis steht in [Webverwaltungs-Prüfung](web-administration-validation.md).


### Bot-Profile und Farbschema im Browser prüfen

`web/scripts/persistence-theme-check.mjs <metadata.json> <report.json>` prüft permanente Audio-/Videoprofile, Plugin-Deaktivierung und erneutes Aktivieren, temporäre Bots, erhaltene Formulareingaben, GET-Token und die Farbschemata bei 320 bis 1440 Pixeln. Dafür den normalen `tools/WebPreview.java` im Modus `fixture` mit `CERBERUS_VIDEO_HELPER="$PWD/video/test/fixtures/profile-worker.mjs"` starten. `./gradlew videoInstall` stellt zuvor die Verfügbarkeitserkennung bereit; Node und FFmpeg müssen im PATH liegen (oder `CERBERUS_MUSIC_FFMPEG` setzen). Der Test erzeugt selbst eine lokale WAV-Datei.

Der Video-Fixture sendet nur simulierten Status über die echte Worker-IPC und baut keine TeamSpeak-Verbindung auf. Der Browsertest prüft damit Profilverwaltung und Bedienung, keine Videoübertragung. Screenshots liegen standardmäßig unter `/private/tmp/cerberus-persistence-qa`, alternativ im Verzeichnis `CERBERUS_QA_SHOTS`. Die JVM-Tests `MusicPersistenceTest` prüfen zusätzlich vollständige neue Service-Instanzen nach einem Neustart, tatsächlich dekodiertes Audio, gespeicherte Channel-Passwörter und Lautstärke sowie fehlgeschlagene Starts mit Channel-Korrektur und erneutem Verbinden.


### Registrierung und Sitzungen prüfen

`web/scripts/auth-check.mjs <metadata.json> <report.json>` prüft die erste Admin-Einrichtung, Selbstregistrierung mit Freigabe, Rollen, Cookie-Anmeldung an Plugin-APIs, Reload einer Plugin-Seite, Passwortänderung mit Sitzungswiderruf, Deaktivierung und Abmeldung sowie mobile helle/dunkle Formulare. Es akzeptiert ausschließlich den isolierten Fixture-Modus und verwendet den einmaligen Einrichtungscode `setup` aus der privaten Metadatei des aktuellen `tools/WebPreview.java`. Nur auf einem frischen Fixture ohne vorhandene Konten ausführen. Die JVM-Tests `WebAuthTest` prüfen zudem neue Service-Instanzen nach Neustart, Ablaufzeiten, CSRF, Herkunftsprüfungen, Request-Limits und Bearer-Kompatibilität. Berichte enthalten keine Zugangsdaten.
