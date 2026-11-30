# Client-, Channel- und Server-Events

Die Events liegen unter `labs.cerberus.ts.event` und funktionieren mit `Listener`, `@EventHandler`, Prioritäten und der automatischen Bereinigung beim Deaktivieren eines Plugins. Sie beschreiben bereits geschehene Änderungen und sind deshalb nicht `Cancellable`.

```kotlin
class CommunityListener : Listener {
    @EventHandler
    fun onJoin(event: ClientJoinEvent) {
        if (event.client.isQueryClient) return
        event.server.privateMessage(event.clientId, "Hallo ${event.client.nickname}!")
    }

    @EventHandler
    fun onMove(event: ClientMoveEvent) {
        println("${event.clientId}: ${event.fromChannelId} → ${event.toChannelId}")
    }

    @EventHandler
    fun onChannel(event: ChannelCreateEvent) {
        println("Neuer Channel: ${event.channelId}")
    }

    @EventHandler
    fun onServer(event: ServerEditEvent) {
        println("Server ${event.serverId}: ${event.changes.keys}")
    }
}
```

In `onEnable()` registrieren:

```kotlin
server.pluginManager.registerEvents(CommunityListener(), this)
```

## Event-Übersicht

| Bereich | Event | Inhalt / Bedeutung |
| --- | --- | --- |
| Clients | `ClientJoinEvent` | Serverbeitritt, vollständiger Snapshot der Join-Benachrichtigung unter `client` |
| Clients | `ClientQuitEvent` | Server verlassen, einschließlich Timeout, Server-Kick und Ban |
| Clients | `ClientMoveEvent` | Channel gewechselt; `fromChannelId`, `toChannelId`, Grund und optionaler Verursacher |
| Clients | `ClientKickEvent` | Channel- oder Server-Kick; `fromServer` unterscheidet beides |
| Clients | `ClientBanEvent` | Client gebannt; `durationSeconds` ist bei permanenten Bans 0, bei fehlender Angabe null |
| Clients | `ClientEnterViewEvent`, `ClientLeaveViewEvent` | Einschließlich Sichtbarkeits-/Abo-Änderungen; diese sind nicht automatisch Join/Quit |
| Chat | `ClientTextMessageEvent` | Nachricht, Absender und Zielmodus 1/2/3; `targetId` nur, wenn mitgesendet |
| Clients | `ClientUpdateEvent` | Geänderte Client-Felder sowie vorheriger und aktueller Snapshot |
| Clients | `ClientNicknameChangeEvent` | Alter und neuer Nickname |
| Clients | `ClientAwayChangeEvent` | Away-Status und Nachricht |
| Clients | `ClientMuteChangeEvent` | Eingangs-/Ausgangsmute, einschließlich vorheriger Werte |
| Gruppen | `ClientServerGroupsChangeEvent` | Vorherige/aktuelle Mitgliedschaften, `addedGroups` und `removedGroups` |
| Gruppen | `ClientChannelGroupChangeEvent` | Channel und Channelgruppe; vorherige Gruppe nur, wenn sie für denselben Channel bekannt ist |
| Channels | `ChannelCreateEvent`, `ChannelEditEvent` | Erstellung bzw. mitgesendete geänderte Eigenschaften |
| Channels | `ChannelMoveEvent` | Vorheriger/aktueller Parent und Reihenfolge |
| Channels | `ChannelDeleteEvent` | Channel-ID und letzter bekannter Snapshot |
| Channels | `ChannelDescriptionChangeEvent`, `ChannelPasswordChangeEvent` | Änderungshinweis; der neue Inhalt bzw. ein Passwort wird nicht vorausgesetzt |
| Server | `ServerEditEvent` | Virtuelle Server-ID, mitgesendete geänderte Eigenschaften |
| Server | `ServerConnectedEvent` | Nach Aktivierung der Plugins und bei Wiederverbindung; `reconnect` unterscheidet den ersten Aufbau |
| Server | `ServerDisconnectedEvent` | Verbindungsverlust oder bewusstes Schließen; `intentional`, optionale Ursache |
| Bans | `BanUpdateEvent` | TS6-Banlistenänderung; `operation`, optionale `banId` und unveränderte Protokollfelder |
| Erweiterungen | `ClientPokeEvent` | Wird dekodiert, wenn der Transport `notifyclientpoke` liefert; normale Query-Clients empfangen keine Pokes |

`ServerConnectedEvent` wird vom Bot nach dem Aktivieren der Plugins veröffentlicht; ein direkt verwendeter `TeamSpeakServer.connect()` hat keinen Plugin-Lebenszyklus. Beim regulären Bot-Shutdown werden Plugin-Listener zuerst deaktiviert; zum Aufräumen eigener Ressourcen `onDisable()` verwenden.

Ein Channel-Kick erzeugt Move + Kick, ein Server-Kick Quit + Kick und ein Ban Quit + Ban. Die allgemeinen View-Events werden zusätzlich zu Join/Quit veröffentlicht. Wer nur Serverbeitritte benötigt, hört auf `ClientJoinEvent`, nicht zusätzlich auf `ClientEnterViewEvent`.

## Herkunft, optionale Felder und Snapshots

Jedes Event implementiert `TeamSpeakEvent` und enthält:

- `server`: Zugriff auf den TeamSpeak-Dienst.
- `source`: `NOTIFICATION`, `OBSERVATION` oder `LIFECYCLE`.
- `properties`: unveränderliche Kopie der tatsächlich empfangenen Felder.
- `invoker`: optional ID, UID und Name des Verursachers, ausschließlich wenn der Server diese Felder gesendet hat.

Client-/Channel-Snapshots werden nicht nachträglich verändert. Ein Quit kann bereits vor der ersten Clientliste eintreffen; dann ist `client` null und `clientId` trotzdem vorhanden. Beim TS3-Move kann `fromChannelId` fehlen; Cerberus verwendet den letzten bekannten Channel, sonst null. Ein fehlendes `reasonid` bleibt null; unbekannte zukünftige Werte bleiben als Zahl erhalten. Snapshots sind Beobachtungen, keine verlässliche Grundlage zur Autorisierung: IDs können wiederverwendet werden. Dafür weiterhin `server.identity(clientId)` mit frischen Daten verwenden.

Es werden beim Dekodieren keine zusätzlichen Query-Abfragen ausgeführt. Listener können Query-Befehle ausführen; der Transport liest Antworten auf einem separaten Thread. Events können gleichzeitig mit Scheduler-Aufgaben eintreffen. Eigene gemeinsam verwendete Daten entsprechend synchronisieren und lange Arbeiten auf eigene zugeordnete Tasks auslagern.

## Ergänzende Client-Änderungen beobachten

ServerQuery meldet auf den geprüften TS3-/TS6-Ständen keine Nickname-/Away-/Mute- und Gruppenänderungen anderer Clients als Push-Events. Deshalb gibt es einen optionalen, standardmäßig ausgeschalteten Zustandsabgleich:

```properties
events.poll.interval.ms=5000
```

Alternativ `CERBERUS_EVENTS_POLL_INTERVAL_MS=5000`. Ein Neustart übernimmt die Einstellung. 0 deaktiviert den Abgleich; eingeschaltet sind mindestens 1000 ms erforderlich. Pro Intervall wird `clientlist -uid -groups -away -voice` abgefragt. Der Account benötigt die entsprechenden Clientlisten-/Sichtbarkeitsrechte. Die erste erfolgreiche Abfrage ist eine stille Ausgangsbasis. Danach werden Update-, Nickname-, Away-, Mute- und Gruppen-Events für Änderungen zwischen sichtbaren Snapshots ausgelöst. Auch auf WebQuery stehen damit diese Beobachtungen zur Verfügung; WebQuery erhält dadurch keinen echten Push-Eventkanal.

Diese Events haben `source == EventSource.OBSERVATION` und keinen erfundenen Verursacher. Sie melden einen beobachteten Unterschied, keine lückenlose Historie: Änderungen zwischen zwei Abfragen können unbemerkt bleiben. Es werden keine Joins, Quits, Kicks, Zeitpunkte oder Ban-Gründe aus einer Liste erfunden. Gruppenrechte und Gruppen-Metadaten selbst werden nicht überwacht. Die Channelgruppe bezieht sich auf den aktuellen Channel des Clients.

Unveränderte Snapshots, reine Gruppenreihenfolge und fortlaufende Idle-Zeit erzeugen keine Events. Wiederverbindung, geänderte/fehlende UID und konkurrierende Query-Benachrichtigungen verhindern, dass veraltete oder wiederverwendete IDs miteinander verglichen werden.

## Protokoll und Kompatibilität

Die bestehenden `QueryEvent`, `TextMessage`, `StateChanged` und `ConnectionLost` bleiben erhalten. Pro Benachrichtigung gibt es ein Raw-Event; mehrzeilige/batchweise Daten werden zusätzlich zeilenweise dekodiert. Unbekannte Benachrichtigungen bleiben über `QueryEvent.notification` zugänglich. Ungültige erforderliche IDs überspringen nur das betreffende typisierte Event, nicht die Verbindung und nicht folgende Zeilen. Eigene Textnachrichten des Query-Clients werden wie bisher nicht als eingehender Command veröffentlicht.

TS6 registriert zusätzlich die optionale Kategorie `bans`. Fehlende Berechtigung oder fehlende Unterstützung verhindern den Verbindungsaufbau nicht; `server.supportsBanNotifications` zeigt die Verfügbarkeit. TS3 erhält weiterhin die fünf Standardkategorien. Eine Beschreibung, die nur abgefragt wurde (`notifychanneledited reasonid=9` ohne Invoker), wird nicht als Channel-Edit veröffentlicht.

Quellen: mit TS6 beta14 ausgelieferte `serverquerydocs/servernotifyregister.txt` und `clientlist.txt`, [offizielles Serverrelease](https://github.com/teamspeak/teamspeak6-server/releases/tag/v6.0.0-beta14), [TeamSpeak-Beispiel für Ban-/Quit-Benachrichtigungen](https://community.teamspeak.com/t/subscribing-to-server-events-as-serverquery/63785), [Protokollmessungen und Parser des verwendeten TS6-Clients](https://honeybbq.github.io/teamspeak-js/documents/serverquery-responses.html). Weitere Transportdetails: [protocols.md](protocols.md).

## Prüfungen

[Prüfprotokoll](validation/events.json): 23 Event-Tests, darunter echter Query-Datenstrom, Query-Befehle aus Event-Callbacks und ein geladener/deaktivierter/erneut aktivierter Paper-Listener. Der vollständige Build umfasst 182 Framework-JVM-Tests (181 erfolgreich, ein ausdrücklich nicht aktivierter Live-Audio-Test), 15 Setup-Plugin-Tests und 20 Video-Worker-Tests.
