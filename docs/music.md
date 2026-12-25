# Musik-Bots

Cerberus TS stellt mit `MusicService` mehrere unabhängige Voice-Clients bereit.
Das optionale Paper-artige Plugin `examples/music-plugin` steuert diese über `!music`, `!musik` oder seine Seite im Webinterface.
Die Kotlin-Implementierung verwendet TS3J für UDP/Handshake, FFmpeg für das Decoding
und Concentus für 48-kHz-Stereo-Opus in 20-ms-Paketen. Es wird keine Soundkarte benötigt.
Der Encoder übernimmt `VoiceConnection.maxOpusPacketSize`: bei TS3J 483 Byte Opus,
weil dessen nicht fragmentierbare Voice-Datagramme mit 13 Byte Client-Header,
3 Byte Voice-Header und optional 1 Byte Startkennzeichen höchstens 500 Byte groß sein dürfen.
Opus passt die variable Bitrate an dieses Budget an; kodierte Pakete werden niemals abgeschnitten.
Eigene Voice-Plugins sollten dieses Limit ebenfalls als maximale Encoder-Ausgabe verwenden.
`sendOpus` lehnt zu große Pakete synchron ab, bevor sie die Sendewarteschlange erreichen.

Transportwarnungen nennen eine lokale Verbindungsnummer, TeamSpeak-Client-ID, Zustand,
Pufferfüllung und Pause-Status. Stacktraces behalten Exception-Typen und Aufrufstellen,
verwerfen aber freie Exception-Nachrichten einschließlich Causes und unterdrückter Exceptions.
Nur das exakt bekannte TS3J-Format für übergroße Voice-Pakete liefert zusätzlich Pakettyp und Byteanzahl.
Gleiche Fehler werden pro Verbindung höchstens alle 30 Sekunden mit einem Zähler ausgelassener Meldungen protokolliert.


## Installation

Auf dem Rechner beziehungsweise im Container **des Frameworks** müssen `ffmpeg`, `yt-dlp`
und für YouTube eine von yt-dlp unterstützte JavaScript-Runtime installiert sein (Standard: Node.js).
Aktuelle Versionen verwenden; bei YouTube-Problemen zuerst yt-dlp und die Runtime aktualisieren.
Diese Programme laufen außerhalb der JVM und werden nicht in das Framework-JAR eingebettet.
Die Pfade können über Properties oder entsprechende `CERBERUS_*`-Variablen gesetzt werden:

```properties
music.ffmpeg=ffmpeg
music.ytdlp=yt-dlp
music.js.runtime=node
music.max.bots=4
music.max.queue=100
```

```sh
./gradlew build :examples:music-plugin:build installDist
cp examples/music-plugin/build/libs/music-plugin.jar plugins/
build/install/cerberus-ts/bin/cerberus-ts --console
```

Im lokalen Bot-Terminal einem Benutzer gezielt die Steuerung erlauben:

```text
grant <TeamSpeak-UID> cerberus.music.control 1
```

Die UID lässt sich mit `!whoami` beim Query-Bot abfragen. Alle Musikbefehle benötigen
`cerberus.music.control`; die lokale Konsole darf sie ebenfalls ausführen.
Private Chatbefehle an den **Query-Bot** senden. Dieser steuert die getrennten Voice-Clients.
Private Nachrichten direkt an einen Voice-Musik-Bot werden bislang nicht als Befehle verarbeitet.

## Musik-Bot-Limit

Unter **Musik-Bots → Musik-Bot-Limit** sehen alle angemeldeten Benutzer das aktuelle Limit und die belegten Plätze. Administratoren können eine ganze Zahl von **1 bis 32** eingeben und mit **Limit speichern** sofort anwenden; die Webrollen „Musik“ und „Betrachter“ haben nur Lesezugriff. Für API-Token ist ein expliziter Schreib-Scope für den Core-Endpunkt erforderlich.

Das Limit zählt alle im gemeinsamen `MusicService` angelegten Audio-Bots: temporäre und permanente Bots, Hauptserver und externe Server sowie Bots anderer Plugins, sofern sie diesen Dienst verwenden. Auch ein getrennter Bot behält seinen Platz bis zum Entfernen. Gespeicherte Profile, die noch keinen Bot starten konnten, belegen keinen Platz. Videobots behalten ihre bisherige eigene Grenze. Plugins mit einem **privaten `MusicService`**, etwa ein Quizdienst, haben weiterhin ihre eigene Begrenzung; das Weblimit verändert sie auch bei gemeinsamem Medienverzeichnis nicht.

**Senken trennt keinen vorhandenen Bot und unterbricht keine Wiedergabe.** Bei erreichtem oder überschrittenem Limit werden weitere Verbindungen abgelehnt. Nach Entfernen müssen weniger Plätze als das Limit belegt sein, bevor ein neuer Bot starten kann. Bei überschrittenem Limit wird auch „Erneut verbinden“ vor dem Trennen abgelehnt. Nach einem späteren Neustart starten permanente Profile in ihrer gespeicherten Reihenfolge bis zum Limit; übrige Profile bleiben mit einer verständlichen Limitmeldung erhalten und lassen sich nach einer Erhöhung erneut verbinden.

Der Startwert kommt unverändert aus `music.max.bots` beziehungsweise `CERBERUS_MUSIC_MAX_BOTS` (Standard 4). Nach dem ersten Speichern hat `<data.directory>/music/settings.json` Vorrang, auch vor der Umgebungsvariable. Änderungen werden atomar gespeichert; bei einem Schreibfehler bleibt das bisherige Laufzeitlimit gültig. Das Datenverzeichnis muss bei Container-Updates erhalten bleiben. Eine beschädigte Einstellungsdatei wird beim Start abgelehnt und muss korrigiert werden. Zum Rücksetzen auf den Startwert die Datei bei gestopptem Framework entfernen.

`GET /api/web/music/settings` liefert `maxBots`, `allocatedBots`, `minBots` und `upperBound`. `PUT /api/web/music/settings` akzeptiert ausschließlich `{ "maxBots": 8 }` mit einer ganzen JSON-Zahl von 1 bis 32. Ungültige Eingaben liefern HTTP 400, Schreibfehler HTTP 500. Cookie-Sitzungen benötigen die Rolle `ADMIN` und einen CSRF-Token; API-Token benötigen `PUT /api/web/music/settings` (oder einen passenden Core-Scope). Ein Schreib-Scope für `/api/plugins/music/*` reicht nicht aus. Die Kotlin-API ergänzt `music.limits()` und `music.setMaxBots(8)`; die initiale `MusicConfig` bleibt unverändert. Der gemeinsame Framework-Dienst erhält explizit eine Einstellungsdatei über den neuen vierten Konstruktorparameter `settingsFile`. Die bisherige Drei-Parameter-Konstruktor-API bleibt binär kompatibel und übernimmt keine Web-Einstellungen. Bei privaten Diensten ohne `settingsFile` ändert `setMaxBots` nur das Laufzeitlimit.

## Steuerung im Webinterface

Das `music`-Plugin registriert bei aktiviertem Webinterface die Seite **Musik-Bots** in der Navigation.
Einmalig mit `web-setup` aus der Framework-/Pelikan-Konsole ein Admin-Konto einrichten und danach mit Benutzername und Passwort anmelden.
Das gebündelte Pelican-Image enthält Plugin und Oberfläche; `CERBERUS_BUNDLED_PLUGINS` muss `music` enthalten.

1. Unter **Bot verbinden** eine Bot-ID, optional einen Anzeigenamen und den Start-Channel wählen.
   Für geschützte Channels lässt sich ein Channel-Passwort angeben. Unter **Lebensdauer** zwischen temporär und permanent wählen; eine optionale **Startquelle** wird beim Verbinden abgespielt.
2. Den gewünschten Bot auswählen. Einen YouTube-Link, einen direkten Radio-/Audio-Link oder den Namen
   einer Datei unter `data/music/files/` als **Musikquelle** eingeben.
3. **Jetzt abspielen** ersetzt Wiedergabe und Queue; **Zur Queue hinzufügen** stellt die Quelle hinten an.
4. Pause/Fortsetzen, nächster Titel, Stoppen mit Leeren der Queue, Lautstärke, Channelwechsel und
   Trennen des ausgewählten Bots lassen sich auf derselben Seite bedienen.

Das Bild beim Musikplayer zeigt bevorzugt das verfügbare HTTPS-Titelcover. Fehlt es oder kann es nicht geladen werden, erscheint der zuletzt erfolgreich vom Bot hochgeladene **TeamSpeak-Avatar**, einschließlich seiner Titelkarte bei Radiosendern ohne Cover. Nur wenn beides fehlt, bleibt die Schallplatte als Platzhalter sichtbar. Das Bild wechselt automatisch mit dem Titel und dem ausgewählten Bot. Der Avatar wird authentifiziert aus dem Framework-Cache gelesen; dafür ist kein zusätzlicher TeamSpeak-Dateitransfer nötig.

Titel, Künstler, Radiosender, Wiedergabe- und Anzeigefehler sowie die Warteschlange werden alle vier Sekunden
aktualisiert. Ungesendete Formulareingaben bleiben dabei erhalten. Eine angenommene Wiedergabeaktion bedeutet,
dass die Quelle im Hintergrund geladen wird; Fehler bei FFmpeg oder YouTube erscheinen anschließend beim Bot.

Webzugriff verwendet die Web-Kontorolle beziehungsweise die Bearer-Scopes eines API-Tokens, unabhängig von TeamSpeak-UID und `cerberus.music.control`. Die Rollen Administrator und Musiksteuerung erlauben die Bedienung. Das lokale `web-token` bleibt für bestehende API-Zugänge verfügbar. Ein Token mit ausschließlich GET-Scopes darf Status und Channels
lesen, erhält bei Änderungen aber HTTP 401. Gleichzeitige Web-/Chat-Schreibaktionen erhalten HTTP 409;
es gibt keine unbegrenzte Befehlswarteschlange. Beim Entladen des Plugins verschwinden Seite und API,
und die von diesem Plugin erstellten Bots werden getrennt.

Die Plugin-API liegt unter `/api/plugins/music`:

| Methode | Pfad | Inhalt |
| --- | --- | --- |
| GET | `/bots` | Status aller Musik-Bots dieser Instanz, einschließlich `avatarRevision` |
| GET | `/bots/{id}/avatar` | Letzter hochgeladener Avatar als `{ "revision": "…", "dataUrl": "data:image/jpeg;base64,…" }`; 404, wenn noch keiner verfügbar ist |
| GET | `/channels` | Aktuelle Channel-Auswahl des TeamSpeak-Servers |
| POST | `/bots` | `{ "id": "radio", "channelId": 1, "nickname": "Cerberus Music" }`, optional `channelPassword` |
| POST | `/bots/{id}/actions` | `action`: `play`, `enqueue`, `pause`, `resume`, `skip`, `stop`, `volume` oder `move`; dazu `source`, `volume` oder `channelId` und optional `channelPassword` |
| POST | `/bots/{id}/settings` | Lebensdauer und Startquelle speichern |
| DELETE | `/bots/{id}` | Voice-Client trennen, Queue und gespeichertes Profil entfernen |

### Temporäre und permanente Bots

Neue Bots sind standardmäßig **temporär**: Beim Beenden des Frameworks oder Entladen des Musik-Plugins werden sie getrennt und nicht erneut erstellt. Ihre Identitätsdateien bleiben erhalten.

**Permanente** Audio- und Videobots werden beim Start des Frameworks beziehungsweise beim erneuten Aktivieren des Musik-Plugins automatisch wieder verbunden. Gespeichert werden ID, Anzeigename, der zuletzt über Webinterface oder Musikbefehl gesetzte Channel samt Channel-Passwort, Lautstärke und die ausdrücklich konfigurierte **Startquelle**. YouTube-Links werden bei jedem Start frisch aufgelöst. Die Startquelle darf auch leer sein; dann verbindet sich der Bot ohne Wiedergabe.

Bei vorhandenen Bots **Verbindung verwalten** öffnen, **Lebensdauer** und **Startquelle** setzen und **Startverhalten speichern** anklicken. Das unterbricht die aktuelle Wiedergabe nicht. Pause, Stoppen, die aktuelle Wiedergabe und die Queue verändern die Startquelle nicht; laufende Queues und Positionen werden nicht wiederhergestellt. **Bot entfernen** löscht auch das gespeicherte Profil. **Temporär** entfernt den Bot aus dem Autostart, ohne ihn sofort zu trennen.

### Musikbots auf externen Servern

Unter **Bot verbinden → TeamSpeak-Server → Externer Server** die Server-Adresse, den **Voice-Port (UDP)** und gegebenenfalls das Server-Passwort eintragen. Adresse und Port werden getrennt angegeben; es werden kein Query-Port und kein Query-Konto benötigt. Der Voice-Client unterstützt TS3- und TS6-Server.

Die **Start-Channel-ID** bezieht sich auf den externen Server: **0** lässt den Bot im beim Login ausgewählten Standardchannel. Für einen bestimmten, gegebenenfalls geschützten Channel seine positive ID und sein Channel-Passwort angeben. Unter **Verbindung verwalten** lässt sich der Bot über die Ziel-Channel-ID innerhalb dieses Servers verschieben. Die Channel-Auswahlliste des Hauptservers wird dafür nicht verwendet. Das Ziel steht beim ausgewählten Bot; externe Bots sind in der Liste als **Extern** markiert.

Bei **Permanent** werden das externe Serverziel und seine Zugangsdaten zusammen mit Channel, Lautstärke und Startquelle gespeichert. **Erneut verbinden** verwendet dieselben Daten. Die externe Verbindung funktioniert unabhängig vom ServerQuery-Zugang des Hauptservers. Zum Wechsel auf einen anderen Server den Bot entfernen und mit dem neuen Ziel anlegen. Videobots verwenden weiterhin den Hauptserver.

Die API akzeptiert bei `POST /bots` zusätzlich `externalServer`, beispielsweise:

```json
{
  "id": "remote_radio",
  "nickname": "Cerberus Radio",
  "channelId": 0,
  "externalServer": { "host": "ts.example.org", "port": 9987 },
  "permanent": true,
  "startSource": "https://example.org/radio-stream"
}
```

Das optionale Feld `externalServer.password` enthält das Server-Passwort. Ohne `externalServer` bleibt das bisherige Hauptserver-Verhalten erhalten. `GET /bots` ergänzt `external` sowie bei externen Bots `server.host`, `server.port` und `server.passwordConfigured`; Passwörter werden nicht zurückgegeben. Beim späteren Verschieben muss `channelId` positiv sein.

Profile liegen unter `<data.directory>/plugins/music/bots.json` und bleiben bei Plugin- oder Container-Updates erhalten, solange das Datenverzeichnis erhalten bleibt. Die Datei enthält gegebenenfalls Server- und Channel-Passwörter und hat auf POSIX-Systemen nur Lese-/Schreibrechte für den Eigentümer. Die HTTP-Statusantworten geben keine Passwörter aus. Für den Hauptserver stammt das Server-Passwort weiterhin aus `CERBERUS_VOICE_PASSWORD`; externe Bots verwenden ausschließlich ihr eigenes Server-Passwort.

Ein fehlgeschlagener automatischer Verbindungsaufbau löscht das Profil nicht und verhindert nicht den Start anderer Bots. Der Bot bleibt mit Fehlerstatus sichtbar; nach Korrektur von Channel, Server oder Rechten lässt er sich mit **Erneut verbinden** starten. Ist das Musik-Plugin deaktiviert, werden auch seine permanenten Bots nicht gestartet.

Die Erstellungsaufrufe für `/bots` und `/video` akzeptieren zusätzlich `permanent` (Standard `false`), `startSource` und `volume`. `GET /bots` und `GET /video` enthalten auch gespeicherte, noch nicht verbundene Bots mit `permanent`, `startSource`, `channelId` und `nickname`. Änderungen erfolgen über `POST /bots/{id}/settings` beziehungsweise `POST /video/{id}/settings` mit `{ "permanent": true, "startSource": "https://example.org/radio-stream" }`. Die Aktion `connect` verbindet ein gespeichertes Profil erneut.

## Bedienung im TeamSpeak-Chat

```text
!music create lounge 1 Cerberus Music
!music play lounge song.mp3
!music play lounge https://example.org/radio-stream
!music play lounge https://youtu.be/VIDEO_ID
!music add lounge next.flac
!music queue lounge
!music pause lounge
!music resume lounge
!music volume lounge 25
!music skip lounge
!music stop lounge
!music move lounge 2
!music status lounge
!music remove lounge
!music list
```

`create` nimmt eine frei wählbare Bot-ID, die numerische Channel-ID und optional den Namen.
Der Name muss zwischen 3 und 30 Zeichen lang sein. Der Voice-Port wird über `serverinfo` ermittelt;
auf dem bisherigen Testserver ist dies UDP `24871`. Der Query-Port bleibt TCP `24873`.
Für mehrere Bots unterschiedliche IDs verwenden. Jeder Bot belegt einen normalen Server-Slot.
`play` ersetzt den laufenden Titel und leert die Warteschlange; `add` reiht einen Titel ein.
`skip` überspringt den aktuellen Titel; `stop` beendet die Wiedergabe und leert die Warteschlange.
Lautstärke: 0–100 %, zunächst 50 %. Änderungen wirken nach dem kleinen Audiopuffer.
Die Auflösung und Wiedergabe laufen im Hintergrund. Ladefehler stehen bei `status`.

Lokale Audiodateien liegen unter `<data.directory>/music/files/`.
Erlaubt sind MP3, WAV, FLAC, Ogg/Opus, M4A, AAC, WebM und MP4; Pfade außerhalb dieses
Verzeichnisses und ausbrechende Symlinks werden abgelehnt. Leerzeichen können zitiert werden.
Direkte HTTP-/HTTPS-Audio- und Radiostreams werden von FFmpeg gelesen. YouTube-Links
werden beim Abspielen über yt-dlp aufgelöst; Playlists werden nicht automatisch eingereiht.

## Beschreibung und Avatar

Jeder Musik-Bot aktualisiert seine eigene Beschreibung und seinen Avatar automatisch.
Die Beschreibung enthält Wiedergabestatus, Titel, Künstler, gegebenenfalls Radiosender und Lautstärke.
Der Avatar zeigt das mitgelieferte Cover mit Titelbeschriftung; ohne Cover entsteht eine goldene 300×300-Pixel-Titelkarte.
Pause, Laden, Werbung und Leerlauf werden ebenfalls angezeigt. Updates werden im Hintergrund zusammengefasst;
unveränderte Bilder werden nicht erneut hochgeladen. Anzeigefehler stehen getrennt von Audiofehlern bei `!music status`.

Für die Bot-Identität müssen auf dem TeamSpeak-Server diese Rechte erlaubt sein:

| Recht | Wert |
| --- | --- |
| `b_client_modify_own_description` | `1` |
| `i_client_max_avatar_filesize` | mindestens `64000` |

Diese Rechte gezielt der jeweiligen Identität oder einer dafür angelegten Musik-Bot-Gruppe geben.
Der Framework-Code verändert Serverrechte nicht automatisch. Der vom Server ausgehandelte Datei-Port
muss erreichbar sein (beim Testserver TCP `24872`). Beschreibung und Avatar werden über die eigene
Voice-Identität gesetzt: `clientedit`, `ftinitupload` in Channel `0`, anschließend `client_flag_avatar` mit der Datei-MD5.
Im Voice-Protokoll wird dazu die mit `clientftfid` zugeordnete `notifystartupload` abgewartet;
der Dateiinhalt läuft anschließend über die separate TCP-Verbindung. Eine abgelehnte Aushandlung veröffentlicht keinen Avatar-Hash.
Datei- und Hash-Format wurden gegen TS6 beta14 geprüft; TS3-Client-Kompatibilität ist separat zu prüfen.

Bei ICY-Radios kommen Titelinformationen aus **derselben Verbindung wie die Audiodaten**.
ICY-Blöcke werden vor der Weitergabe an FFmpeg entfernt. Titelwechsel aktualisieren Beschreibung und Titelkarte;
bei erkannter Vorschaltwerbung wird kein alter Songtitel weiter angezeigt. Liefert der Sender kein Cover,
wird keines erfunden. YouTube liefert Titel, Künstler beziehungsweise Kanal und Vorschaubild über yt-dlp;
lokale Dateien verwenden derzeit ihren Dateinamen.

Identitäten liegen unter `<data.directory>/music/identities/<id>.ini` und bleiben bei
`remove` erhalten. Beim erneuten Verbinden mit gleicher ID erhält der Bot dieselbe Identität.
Diese Dateien enthalten private Schlüssel und gehören nicht in Git. Permanente Bot-Profile werden
beim Framework-Neustart wieder verbunden; temporäre Bots und laufende Queues bleiben sitzungsgebunden.
Ein Verbindungsabbruch wird im Status sichtbar; im Webinterface **Erneut verbinden** verwenden.
Zum Beenden stoppt `stop` im lokalen Framework-Terminal alle Bots und Decoder.

Ein optionales Serverpasswort wird über `CERBERUS_VOICE_PASSWORD` gesetzt und ist vom Query-Passwort getrennt.
Passwortgeschützte Channels können über die Kotlin-API mit `channelPassword` verbunden werden;
der Chatbefehl unterstützt bislang nur Channels ohne Passwort.

## Kotlin-API

```kotlin
val music = getService(MusicService::class.java)
music.create("lounge", "ts.example.org", 24871, channelId = 1)
music.bot("lounge").play("song.mp3")
music.bot("lounge").enqueue("https://youtu.be/VIDEO_ID")
music.bot("lounge").volume(25)
music.bot("lounge").pause()
music.bot("lounge").resume()
music.remove("lounge")
```

Verbindungsaufbau kann blockieren und gehört in einen Hintergrund-Task. Der Musikdienst
wird beim Framework-Shutdown geschlossen; Plugins müssen eigene Bots beim Deaktivieren freigeben.

## Protokoll und Abhängigkeiten

- [TS3J](https://github.com/Manevolent/ts3j), fest auf Commit `db57d60c989e399626aa16d921390f5033e6cdeb` gepinnt:
  enthält den TS5-/TS6-Lizenzhandshake. Die Bibliothek wird über das auf dieses Modul begrenzte JitPack-Repository bezogen.
- [Bouncy Castle](https://www.bouncycastle.org/download/bouncy-castle-java/) 1.87 ersetzt die alte transitive 1.67.
  `PacketAead` verwendet pro Datagramm eine eigene EAX-Operation und behält TS3Js Schlüsselableitung und Wire-Format bei.
  Identische UDP-Wiederholungen und MAC-Manipulationen sind durch einen Regressionstest abgedeckt.
- [Concentus](https://github.com/jaredmdobson/concentus) 1.0.2: portabler Opus-Encoder in der JVM.
- [FFmpeg](https://ffmpeg.org/ffmpeg.html) für Stereo-PCM und [yt-dlp](https://github.com/yt-dlp/yt-dlp) für YouTube.

Audio-Decoding, Opus-Rundlauf und Queue-/Abbruchverhalten werden in `MusicTest` geprüft.
Mit `CERBERUS_TEST_FFMPEG=/pfad/zu/ffmpeg ./gradlew test` wird auch der echte Decoder geprüft.
`MusicLiveTest` ist standardmäßig deaktiviert. Mit explizit gesetzten `CERBERUS_LIVE_HOST`,
`CERBERUS_LIVE_VOICE_PORT`, `CERBERUS_LIVE_CHANNEL`, `CERBERUS_LIVE_YOUTUBE`,
`CERBERUS_TEST_FFMPEG` und `CERBERUS_TEST_YTDLP` öffnet er zwei Voice-Verbindungen,
spielt den angegebenen Link kurz ab, dekodiert die empfangenen Pakete und prüft Pause/Fortsetzen.
Der Test schließt beide Verbindungen anschließend. Das fertige Musik-Plugin-JAR wird separat
mit einem simulierten Transport auf Command-Ausführung und Ressourcenfreigabe geprüft.
Den tatsächlich geprüften Live-Umfang dokumentiert [validation.md](validation.md).

Der aktuelle Funktions-, Container- und Darstellungsnachweis steht in [Musik-Webprüfung](music-web-validation.md).

Video mit synchronem Ton ist als optionaler Vorschau-Modus im selben Musik-Webbereich verfügbar. Einrichtung, zusätzliche Pelican-UDP-Allocations und Grenzen: [Video-Bots](video.md).
