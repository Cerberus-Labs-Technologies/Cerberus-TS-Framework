# Plugins schreiben wie bei Paper

Cerberus TS verwendet die vertraute klassische Paper-Struktur: Hauptklasse, `plugin.yml`, Listener, Executors und YAML-Konfiguration.
Die Imports stammen aus `labs.cerberus.ts`. Es gibt keine Bukkit-Abhängigkeit und keine Binärkompatibilität zu Minecraft-Plugins.
Vorbild sind die offiziellen Paper-Dokumentationen zu [Lebenszyklus](https://docs.papermc.io/paper/dev/how-do-plugins-work/),
[plugin.yml](https://docs.papermc.io/paper/dev/plugin-yml/) und [Listenern](https://docs.papermc.io/paper/dev/event-listeners/).

## Projektstruktur

```text
src/main/kotlin/example/WelcomePlugin.kt
src/main/resources/plugin.yml
src/main/resources/config.yml
```

Das ausführbare Beispiel befindet sich in `examples/welcome-plugin`. Im Repository genügt `compileOnly(project(":"))`.
Für neue eigenständige Projekte steht das [Plugin-Template](https://github.com/Cerberus-Labs-Technologies/Cerberus-TS-Framework-Plugin-Template) mit fest versionierter API und automatischen Builds bereit.
Alternativ kann die gebaute `build/libs/cerberus-ts-2.0.0-SNAPSHOT.jar` nach `libs/` kopiert werden:

```kotlin
plugins { kotlin("jvm") version "2.4.21" }
repositories { mavenCentral() }
kotlin { jvmToolchain(21) }
dependencies { compileOnly(files("libs/cerberus-ts-2.0.0-SNAPSHOT.jar")) }
```

Cerberus TS selbst bringt Kotlin und die Framework-Abhängigkeiten zur Laufzeit mit. Andere Plugin-Bibliotheken gegebenenfalls schattieren.
Mit `./gradlew build` entsteht das Plugin-JAR; es wird in Cerberus TS’ `plugins/`-Verzeichnis kopiert.

## Hauptklasse und Listener

```kotlin
package example

import labs.cerberus.ts.plugin.JavaPlugin
import labs.cerberus.ts.event.EventHandler
import labs.cerberus.ts.event.Listener
import labs.cerberus.ts.event.StateChanged

class WelcomePlugin : JavaPlugin(), Listener {
    override fun onEnable() {
        saveDefaultConfig()
        server.pluginManager.registerEvents(this, this)
        getCommand("hello")!!.setExecutor { sender, _, _, args ->
            val greeting = config.getString("greeting", "Hallo")
            sender.sendMessage("$greeting ${args.firstOrNull() ?: "Welt"}!")
            true
        }
        logger.info("Plugin aktiviert")
    }

    @EventHandler
    fun onStateChanged(event: StateChanged) {
        logger.info("Bot-Status: ${event.current}")
    }

    override fun onDisable() {
        logger.info("Plugin deaktiviert")
    }
}
```

`onLoad()` läuft ohne Parameter. Dienste, Metadaten, `dataFolder` und deklarierte Commands sind dann verfügbar;
die Serververbindung wird erst danach hergestellt. Listener und Tasks in `onEnable()` registrieren.
Im Konstruktor noch keine Framework-Zugriffe ausführen.
`onEnable()` läuft beim Bot-Start nach der ersten erfolgreichen Verbindung. Erneutes Aktivieren im Webinterface erzeugt eine neue Plugin-Instanz und ruft `onLoad()` und `onEnable()` erneut auf. Wiederverbindungen melden `StateChanged`.
Das ausführbare Beispiel begrüßt in `onEnable()` alle bereits verbundenen Benutzer privat mit `hallo <Name>`.
Es fragt die aktuelle Clientliste ab und überspringt Query-Clients. Später beitretende Benutzer begrüßt der zusätzliche `ClientJoinEvent`-Listener; Query-Clients werden auch dort übersprungen.
Eine Übersicht aller Client-, Channel- und Server-Events mit Listener-Beispielen steht in [events.md](events.md).
`onDisable()` läuft auch beim Aufräumen nach teilweise fehlgeschlagenem Laden; eigene Initialisierung kann deshalb unvollständig sein.

`isEnabled`, `description`, `name`, `logger`, `dataFolder` und `server` sind Eigenschaften der Basisklasse.
TeamSpeak-Abfragen laufen über `server.teamSpeak`, weitere Dienste über `getService(SomeService::class.java)`.
`own(AutoCloseable)` weist eigene Ressourcen dem Plugin zu. Registrierte Commands, Listener und Tasks werden automatisch entfernt.

## plugin.yml

```yaml
name: welcome
version: '2.0.0'
main: example.WelcomePlugin
api-version: '2.0'
author: Anna
description: Mein TeamSpeak-Plugin
commands:
  hello:
    description: Begrüßung
    usage: '<command> [name]'
    aliases: [hi]
```

`name`, `version`, `main` sind erforderlich. `api-version` ist Cerberus TS’ API-Version; unterstützt wird `2` bzw. `2.0`.
Plugin-Namen werden für Abhängigkeiten und Datenverzeichnisse ohne Beachtung der Groß-/Kleinschreibung verarbeitet.
Commands und Aliase verwenden Kleinbuchstaben. Zusätzliche Metadaten: `authors`, `website`.

`depend: [BasePlugin]` verlangt ein anderes Plugin. `softdepend: [OptionalPlugin]` lädt vorhandene optionale Plugins zuerst;
`loadbefore: [OtherPlugin]` bevorzugt die umgekehrte Reihenfolge. Harte Zyklen sind Fehler; optionale Kanten, die Zyklen erzeugen würden, werden ignoriert.

Bei einem geschützten Command ergänzen:

```yaml
    permission: welcome.hello
    permission-message: 'Dafür fehlt dir die Berechtigung.'
```

Cerberus TS’ vorhandener Rechte-Dienst überprüft diese Permission auch bei Aliasaufrufen. `sender.hasPermission("welcome.hello")`
ermöglicht weitere Prüfungen im Handler. Es gibt kein Minecraft-`op`; Konsole und explizite Cerberus TS-Rechte sind maßgeblich.
Nicht implementierte Paper-Felder wie `permissions`, `libraries`, `load` oder `provides` werden mit einer Fehlermeldung abgewiesen.
Dadurch können nicht unterstützte Berechtigungsregeln nicht unbemerkt ignoriert werden.

## CommandExecutor

Statt Lambda kann eine eigene Klasse verwendet werden:

```kotlin
class HelloCommand : CommandExecutor {
    override fun onCommand(
        sender: CommandSender, command: Command, label: String, args: Array<String>
    ): Boolean {
        if (args.size != 1) return false
        sender.sendMessage("Hallo ${args[0]}!")
        return true
    }
}
```

Registrierung: `getCommand("hello")!!.setExecutor(HelloCommand())`.
Alternativ `onCommand(...)` direkt in der Hauptklasse überschreiben; diese ist der Standardexecutor.
`false` zeigt die YAML-`usage` an. `<command>` wird durch das konfigurierte Präfix und den tatsächlich verwendeten Alias ersetzt,
z. B. `!hi`. `label` ist der aufgerufene Name, `command.name` der Hauptname.
`args` enthält auch Argumente wie `--loud` und `-12`; Quotes werden aufgelöst.
TeamSpeak-Nutzer sind `ClientCommandSender` mit `clientId` und `uniqueId`, die Konsole ist `ConsoleCommandSender`.

## Prioritäten und abgebrochene Events

```kotlin
@EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
fun onEvent(event: MyCancellableEvent) { /* ... */ }
```

Reihenfolge: `LOWEST`, `LOW`, `NORMAL`, `HIGH`, `HIGHEST`, `MONITOR`.
Ohne `ignoreCancelled = true` wird der Handler auch bei bereits abgebrochenen Events aufgerufen.
`MONITOR` dient wie bei Paper der Beobachtung. Eigene Events können `Cancellable` implementieren und `cancelled` setzen.
Ein Event lässt sich mit `server.pluginManager.callEvent(event)` veröffentlichen.
Query-Benachrichtigungen beschreiben bereits geschehene Serveraktionen; deren Empfang macht Aktionen nicht nachträglich abbrechbar.

## config.yml und Tasks

```yaml
greeting: Hallo
```

`saveDefaultConfig()` kopiert die gebündelte Datei einmal in das Plugin-Datenverzeichnis unter `data/plugins/<id>/`.
Bestehende Betreiberwerte werden dabei erhalten. `config.getString`, `getInt`, `getBoolean`, `getStringList` und `set`
arbeiten mit Pfaden wie `messages.greeting`. `saveConfig()` speichert, `reloadConfig()` lädt neu;
fehlende Werte fallen auf die gebündelte Konfiguration zurück.

```kotlin
val task = server.scheduler.runTaskTimer(this, Runnable {
    logger.info("Alle fünf Sekunden")
}, 20L, 100L)
task.cancel()
```

`runTask`, `runTaskLater` und `runTaskTimer` verwenden zur vertrauten Schreibweise 20 Ticks pro Sekunde.
Cerberus TS hat keinen Minecraft-Tick-Loop: Tasks laufen auf dem Hintergrund-Scheduler; Events können auf Query- bzw. Verbindungsthreads eintreffen.
Gemeinsam veränderliche Daten entsprechend synchronisieren. Alle zugeordneten Tasks werden beim Deaktivieren abgebrochen.

Die Low-Level-API `CerberusPlugin`/`PluginContext` ist ebenfalls verfügbar. Pro JAR entweder `plugin.yml` oder
`META-INF/cerberus.properties` verwenden. Es gibt keine Abhängigkeit zu `org.bukkit` oder `io.papermc.paper`.


Query-Abfragen aus Tasks können bis zu einige Sekunden auf einen freien Platz warten, siehe [Flood-Limit](protocols.md#flood-limit-und-vorrang-für-chat-befehle). Deshalb während einer Abfrage keine Sperre (`synchronized`) halten, die auch ein Chat-Befehl braucht: erst abfragen, dann unter der Sperre auswerten.

## Plugins im Webinterface verwalten

Unter **Plugins** werden alle installierten JARs mit Status, Version, Dateiname und Abhängigkeiten angezeigt. Die Verwaltung gehört zum Framework und bleibt verfügbar, wenn ein Plugin seine eigenen Web-Seiten entfernt.

- **Plugin-JAR** auswählen und **Hochladen & aktivieren** wählen. Das Plugin wird ohne Bot-Neustart geladen; seine Befehle und registrierten Web-Seiten sind danach direkt verfügbar. Ohne den Haken **Nach dem Upload direkt aktivieren** wird es zunächst nur installiert.
- **Deaktivieren** ruft `onDisable()` auf und schließt die zugeordneten Ressourcen: Befehle, Listener, Tasks, Web-Routen und Web-Seiten. Bei Musik werden die vom Plugin angelegten Audio- und Video-Bots getrennt.
- **Aktivieren** erstellt eine neue Instanz mit neuem Ressourcenscope. Executor, Worker und andere Initialisierung können dadurch sauber neu angelegt werden. Eigene Ressourcen über `own(...)` verwalten und in `onDisable()` aufräumen; laufende eigene Threads müssen den Abbruch unterstützen.
- **Löschen** nach Bestätigung deaktiviert das Plugin und entfernt seine JAR-Datei. `data/plugins/<id>/` und andere Plugin-Daten bleiben erhalten. Ein Update ist durch Löschen des alten JARs und Hochladen der neuen Version möglich; vorhandene Konfigurationen werden weiterverwendet.

Harte Abhängigkeiten müssen vor dem Aktivieren vorhanden und aktiv sein. Ein noch benötigtes Plugin kann nicht deaktiviert werden, solange abhängige Plugins geladen sind; vor dem Löschen müssen auch deaktivierte abhängige Plugins entfernt werden. Fehlende Abhängigkeiten verhindern nicht den Bot-Start: das betroffene Plugin bleibt inaktiv und sichtbar. Zyklen werden abgewiesen. Fehlgeschlagene Aktivierungen räumen ihre Registrierungen auf und lassen die anderen Plugins weiterlaufen.

Upload-Grenze: **32 MiB** pro JAR; Dateinamen dürfen Buchstaben, Ziffern, Punkt, Unterstrich und Bindestrich enthalten. Dateipfade, symbolische Links, ungültige Archive, inkompatible API-Versionen, fehlende Hauptklassen und doppelte Plugin-IDs werden abgewiesen. Bestehende Dateien werden nicht überschrieben. Die JAR-Datei wird zunächst geprüft und erst anschließend installiert. Plugins führen Code mit den Rechten des Bot-Prozesses aus; nur vertrauenswürdige Cerberus-Plugins installieren.

Zustände liegen persistent in `data/plugins/.manager-state.json`. Diese Datei mit den Plugin-Konfigurationen sichern. Auch gelöschte mitgelieferte Plugins bleiben nach einem Pelikan-Neustart entfernt, obwohl das Startskript seine ausgewählten JARs erneut bereitstellt. Die reservierten Dateinamen `cerberus-bundled-*.jar` gehören weiter dem Startskript; eigene Uploads verwenden andere Namen. Wiederherstellung eines gelöschten mitgelieferten Plugins ist durch Upload seiner JAR unter einem eigenen Dateinamen möglich.

Neue JPA-Entitäten, Embeddables, MappedSuperclasses oder Converter können nicht nachträglich in eine bereits geöffnete Hibernate-Persistenzeinheit eingetragen werden. Solche Uploads werden als **Neustart nötig** installiert; nach dem Bot-Neustart können sie aktiviert werden. Übliche Plugins ohne neue ORM-Mappings können unmittelbar geladen werden. Bestehende Mappings bleiben beim Deaktivieren erhalten.

### Verwaltungs-API

Die vorhandenen Bearer-Pfad-/Methodenrechte gelten:

- `GET /api/web/plugins`: installierte Plugins einschließlich `enabled`, `loaded`, `state`, `dependencies`, `requiredBy`, `bundled`, `restartRequired` und `error`.
- `POST /api/web/plugins/upload?filename=mein-plugin.jar`: rohe JAR-Bytes mit `Content-Type: application/java-archive` (alternativ `application/octet-stream` oder `application/zip`); Antwort `201`. Installiert zunächst inaktiv.
- `POST /api/web/plugins/{id}/enable`: direkt laden/aktivieren.
- `POST /api/web/plugins/{id}/disable`: deaktivieren und Ressourcen entfernen.
- `DELETE /api/web/plugins/{id}`: deaktivieren und JAR entfernen; Daten bleiben erhalten.

Reine GET-Tokens können keine dieser Änderungen auslösen. Die Upload-Route hat ihr eigenes Größenlimit; normale REST-Routen behalten ihr bisheriges Limit von 1 MiB. Reproduzierbare Prüfungen stehen in [plugin-management-validation.md](plugin-management-validation.md).

## Strukturen mit einem echten TeamSpeak-Client lesen

`VoiceService.provider("ts3j").connect(host, voicePort, identityPath, nickname, password)` erzeugt eine gewöhnliche Clientverbindung. `VoiceConnection.readServerStructure()` liefert `VoiceServerStructure` mit der beim Beitritt sichtbaren Channel-Liste, lesbaren Beschreibungen, normalen Server-/Channelgruppen und verfügbaren Gruppenrechten. Ein Query-Zugang auf der Quelle ist dafür nicht nötig. Die Verbindung anschließend mit `use`/`close` schließen; langsame Leseoperationen gehören auf einen Plugin-Worker.

Identitäten werden vor dem Beitritt auf mindestens Sicherheitsstufe 20 aufgewertet und atomar gespeichert. Schlüssel, UID und vorhandene Gruppenzuweisungen bleiben erhalten. Server-Passwörter werden im Klartext an die API übergeben; der Provider kodiert sie für das Voice-Protokoll. Bekannte Ablehnungen liefern feste `VOICE_*_REJECTED`-Fehlercodes statt eines irreführenden Timeouts.

Leseanfragen werden einzeln gedrosselt. Bei TS 524 wartet der Client und verlangsamt weitere Anfragen; nach begrenzten Wiederholungen bricht er ab. Eine umfangreiche Aufnahme kann deshalb einige Minuten benötigen.

Die Client-API berücksichtigt asynchrone Protokollbenachrichtigungen und leere Wire-Felder. Nicht lesbare Informationen und nicht auflösbare Permission-Namen stehen unter `warnings`; numerische Permission-IDs dürfen beim Kopieren nicht ungeprüft auf einen anderen Server angewandt werden. Server-/Channelpasswörter werden nicht in der Struktur zurückgegeben. Andere Voice-Provider können die optionale Methode unterstützen oder `UnsupportedOperationException` werfen.

Das [Server-Copy-Plugin](https://github.com/Cerberus-Labs-Technologies/Cerberus-TS-Framework-Plugin-Server-Copy) speichert Vorlagen und überträgt sie mit Vorschau in einen neuen Zielbereich. Es benötigt einen Framework-Build mit dieser API.


## Sprechernamen in Voice-Plugins

`VoiceConnection.supportsSpeakerNames` meldet die optionale Unterstützung für `participantNames()` und `setNickname(nickname)`. Der TS3J-Provider liefert eine unveränderliche Momentaufnahme der für diesen normalen Client sichtbaren Client-IDs und Nicknames. Beitritte, Umbenennungen und Austritte aktualisieren den begrenzten Cache; fehlende Sichtbarkeit liefert keinen Namen. Die Liste enthält keine Query-Daten, Passwörter oder Identitätsschlüssel.

`setNickname` ändert ausschließlich den eigenen Voice-Client per `clientupdate`; 3–30 Unicode-Codepoints ohne Steuerzeichen sind erlaubt. Der Aufruf kann bis zur Serverantwort blockieren und gehört auf einen separaten Worker. Plugins müssen Änderungen zusammenfassen, Server-Flood-Limits beachten und Namensfehler unabhängig vom Audiotransport behandeln. Andere Voice-Provider bleiben durch Standardimplementierungen kompatibel und melden die Unterstützung standardmäßig als `false`.

Die Discord-Bridge nutzt diese API, um den Discord-Sprecher im TS-Botnamen und den TS-Sprecher im Discord-Botnamen zu zeigen. Audio bleibt je Seite eine einzelne Botverbindung; die API erzeugt keine virtuellen Teilnehmer.
