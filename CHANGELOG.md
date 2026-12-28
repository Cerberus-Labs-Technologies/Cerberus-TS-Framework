# Cerberus TS – Änderungen

## 2.0.0-SNAPSHOT

- Gameserver im Webinterface: Das neue gebündelte Plugin `pelican` lässt freigeschaltete Web-Konten eigene Gameserver erstellen und verwalten, mit Konsole, Dateien, Backups und Einstellungen. Die Server laufen auf einem vorhandenen Pelican-Panel, zu dem niemand sonst Zugang braucht. Administratoren legen Vorlagen und Grenzen pro Konto fest. Das Plugin ist standardmäßig aus; Einrichtung in `docs/game-servers.md`.

- Neue Rolle „Gameserver“ für Web-Konten, die nur diese Seite und das eigene Konto sehen.

- Für Plugins: Eine Route erfährt, welches Web-Konto anfragt (`request.webUser`), und kann ins Protokoll schreiben (`request.audit`). Seiten lassen sich auf bestimmte Konten beschränken, `streamRoute` und `StreamBody` reichen große Dateien durch, im Browser gibt es `api.upload` und `api.url`. Beschrieben in `docs/web.md`.

- Das Webinterface bleibt auch auf Rechnern mit wenigen Prozessorkernen erreichbar. Bisher konnten einige gleichzeitige Anfragen, die auf eine Sperre warteten, alle übrigen aufhalten, im ungünstigsten Fall bis zum nächsten Neustart.

- Bibliotheken aktualisiert: jsch 2.28.10, Jackson 2.23.1, Hibernate 7.4.18 und Angus Mail 2.0.5. jsch prüft den SSH-Host-Key des Servers strenger und beachtet in `known_hosts` jetzt auch Ausschlüsse (`!name`) und `@revoked` mit Platzhaltern. Übliche Einträge gelten unverändert.

- Clients im Webinterface moderieren: anstupsen, verschieben, kicken und bannen, auch nachdem jemand den Server verlassen hat. Die neue Seite „Moderation“ zeigt die Bannliste und ein Protokoll, welches Web-Konto wann was geändert hat (`<data.directory>/web/audit.jsonl`). Alles davon ist Administratoren vorbehalten. API-Tokens mit `GET /api/web/*` können Bannliste und Protokoll lesen. API und nötige Query-Rechte stehen in `docs/web.md`.

- Webinterface neu gestaltet: goldener Grund mit schrägen Bändern, Arbeitsfläche als Karteikarte, deren Reiter den Seitentitel trägt, dazu ein eigenes dunkles Schema in Anthrazit. Die Übersicht zeigt, wer in welchem Channel ist, und steuert laufende Musik direkt. Channel- und Gruppeneditoren sind in Bereiche geteilt, die Clientliste ist auf dem Telefon ohne seitliches Scrollen lesbar. Adressen, APIs und Rechte sind unverändert.

- Für Plugin-Seiten: `--primary` ist im hellen Schema schwarz, im dunklen gold; Text darauf muss `--primary-ink` verwenden. Neue Variablen stehen in `docs/web.md`, die bisherigen gelten weiter.

- Die automatisch erzeugte Titelkarte der Musik-Bots ist gold statt dunkelblau, auch als Avatar in TeamSpeak.

- Musikseite: Formulare reagieren ab dem ersten Moment. Ein sehr früher Klick auf „Bot verbinden“ konnte das Formular bisher am Plugin vorbei absenden und eingegebene Passwörter in die Adresszeile schreiben.

- Webinterface: Jede Seite öffnet am Anfang. Bisher blieb auf dem Telefon die Scrollposition der vorigen Seite oder des Anmeldeformulars stehen.

- Wiederverbindung trotz belegtem Query-Nickname: Hält der Server nach einem Verbindungsabbruch noch die alte Sitzung (Fehler 513, bis `query_timeout`, Standard 300 Sekunden), läuft der Bot als `<Name> (2)` bis `(9)` weiter und übernimmt den konfigurierten Namen automatisch, sobald er frei ist. Bisher beendete sich der Bot nach den erlaubten Fehlversuchen.

- Gespeicherte, rotierende Logdateien unter `<data.directory>/logs` mit Trennungsgrund, TeamSpeak-Fehlercode, abgelehntem Anmeldeschritt, Stacktraces, unbehandelten Fehlern und Grund des Beendens. Query-Passwort, API-Key und Voice-Passwort werden maskiert. Einstellbar über `log.directory`, `log.max.file.mb` und `log.max.files`. Die Konsole zeigt weiterhin nur kurze Meldungen.

- Musikencoder berücksichtigt das Voice-Datagrammlimit: TS3J erlaubt maximal 483 Byte Opus einschließlich Platz für Header und Startkennzeichen. Zu große Pakete scheitern vor der Warteschlange. Transportwarnungen enthalten Verbindungskennung, Zustand und bereinigte Stacktraces; identische Fehler werden auf eine Meldung je 30 Sekunden begrenzt.

- Optionale Voice-Sprecher-API: sichtbare Client-Nicknames als begrenzte Momentaufnahme und ausschließlich eigenen Voice-Nickname ändern. Grundlage für die Sprecheranzeige der Discord-Brücke; Audio-Callbacks und fremde Bots bleiben unabhängig.

- Musik-Bot-Limit im Webinterface für Administratoren ändern (1–32): sofortige Anwendung, atomare Speicherung und Anzeige belegter Plätze. Senken trennt keine vorhandenen Bots; permanente und externe Bots teilen das Limit, private Plugin-Musikdienste bleiben unabhängig.

- Voice-Identitäten vor dem Beitritt auf mindestens Sicherheitsstufe 20 aufwerten und atomar speichern; Schlüssel, UID und bestehende Rechte bleiben erhalten. Bekannte Server-Ablehnungen als feste Fehlercodes statt pauschalem Verbindungs-Timeout melden.

- Client-Strukturaufnahme drosselt jede Leseanfrage; bei TS 524 mit begrenzten Pausen wiederholen und spätere Anfragen verlangsamen. Dauerhafte Flood-Sperren brechen die Aufnahme ab. Gegen einen passwortgeschützten TS3-Server mit 45 Channels und je vier Gruppen geprüft.

- Passwortgeschützte Voice-Verbindungen: Server-Passwörter vor der TS3J-Anmeldung korrekt für das Client-Protokoll kodieren. Fehler beim Aufräumen verdecken den ursprünglichen Verbindungsfehler nicht mehr.

- Optionale Client-Struktur-API: sichtbare Channels, Beschreibungen und Gruppen per echtem TS3/TS6-Client lesen; asynchrone Antworten, Rechte-Lücken und Permission-Namen berücksichtigen. Grundlage für das eigenständige Server-Copy-Plugin mit gespeicherten Vorlagen.

- Admin-Einrichtung akzeptiert kopierte Konsolenzeilen einschließlich Umbrüchen und unsichtbaren Kopierzeichen. Konkrete Hinweise bei abgelaufenen oder nach Neustart fehlenden Codes; automatische Textkorrektur im Codefeld deaktiviert.

- Web-Benutzerkonten mit Registrierung, einmaliger Admin-Einrichtung über `web-setup`, Admin-Freigabe und Rollen. HttpOnly-Cookie-Sitzungen erhalten die Anmeldung bei Reload und Neustart; Passwortänderung, Konto-Deaktivierung, CSRF- und Herkunftsprüfungen, Argon2id und begrenzte Anmeldeversuche. Bestehende Bearer-APIs bleiben kompatibel.

- Audio- und Videobots wahlweise temporär oder permanent: gespeicherte Profile mit Channel, Lautstärke und eigener Startquelle; automatischer Start, nachträglicher Wechsel, sichtbare Fehler und erneutes Verbinden im Webinterface.
- Gespeichertes Farbschema Hell/Dunkel/System für das gesamte Webinterface einschließlich Musik- und Videoplayern und Servereditoren; Anwendung vor dem ersten Seitenaufbau.

- Query-Client nach Channel-Erstellung automatisch im tatsächlichen Default-Channel parken; eigene Move-/Default-Änderungen werden außerhalb der Event-Callbacks korrigiert. Erfolg und Channel-ID einer Erstellung bleiben auch bei fehlgeschlagener Rückkehr erhalten; Wiederholungen bei Rechtefehlern sind begrenzt. Voice-Musik-/Videobots bleiben unabhängig.

- YouTube-Fehler bei großen Metadaten behoben: Audio-/Video-Bots fragen nur Wiedergabefelder ab. Video-Fehler unterscheiden Größenlimit, Werkzeug, Netzwerk und YouTube-Ablehnung; keine rohen Stream-URLs in Fehlermeldungen. Offline-Regressionstest im non-root Pelican-Runtime.

- Optionale TS6-Video-Bots im Musik-Webinterface: YouTube, HTTP-Video und lokale Dateien mit VP8/Opus, synchronen Medien aus einem Decoder, Queue und Wiedergabesteuerung. Vorschau mit Channel-Freigabe, vier Zuschauern, persistenten Identitäten und Pelican-UDP-Konfiguration.

- Webverwaltung für Channels, Server-/Channelgruppen, Rechtekatalog und Client-Zuweisungen; Revisionen schützen Channel-Entwürfe vor unbemerktem Überschreiben. TS6-CRUD separat an eigenen Testobjekten geprüft.

- Musiksteuerung als Plugin-Seite im Webinterface: Bots verbinden/trennen, Wiedergabe und Queue, Pause/Skip/Stop, Lautstärke, Channelwechsel und Titel-/Fehlerstatus; geschützte HTTP-API mit Plugin-Lebenszyklus.

- Pelican-Eggs für PLCN_v3/PTDL_v2, Container-Image mit Musik-Werkzeugen und GitHub-Packages-Workflow; persistente Serverdaten und konsolenunabhängiges Bereitschaftssignal.

- Cerberus Labs übernimmt die Entwicklung und Wartung der Kotlin-Neufassung unter dem Namen Cerberus TS.
- Packages und Maven-Gruppe auf `labs.cerberus`, Artefakte und Startprogramm auf `cerberus-ts` umgestellt.
- Konfiguration auf `cerberus.properties`, Umgebungsvariablen auf `CERBERUS_` und Framework-Rechte auf `cerberus.*` umgestellt.
- Paper-artige Plugin-API mit `JavaPlugin`, `plugin.yml`, Listenern, Commands, YAML-Konfiguration und Scheduler.
- TeamSpeak-Query-Unterstützung über SSH, TS3 Raw und HTTP/HTTPS-WebQuery mit dokumentiertem TS6-Abgleich.
- Musikdienst mit mehreren Voice-Bots, persistenten Identitäten, Stereo-Opus, FFmpeg, YouTube über yt-dlp und Paper-artigem `music`-Plugin.
- Queue, Pause/Fortsetzen, Skip, Stop, Kanalwechsel und Lautstärke; gezieltes Recht `cerberus.music.control`.
- ICY-Radio-Metadaten aus derselben Audioverbindung; dynamische Beschreibung und Avatar mit Cover oder generierter Titelkarte, einschließlich Werbung/Pause/Leerlauf.
- Paper-artiges Server-Setup-Plugin: deklarative Channels, Server-/Channelgruppen, Vorlagenkopien, Rechteabgleich, Planmodus und persistente Objektverwaltung mit Löschschutz.

Bekannte Grenzen und Migrationshinweise stehen in [docs/migration.md](docs/migration.md).
Die ursprüngliche Projekthistorie liegt unverändert unter `legacy/CHANGELOG`.

## Typisierte TeamSpeak-Events

- Client-Join/Quit/Move/Kick/Ban und Textnachrichten, Channel-Lebenszyklus, Server- und optionale TS6-Banlistenänderungen für `@EventHandler`.
- Unveränderliche Snapshots, unbekannte Gründe und optionale Invoker ohne zusätzliche Abfragen beim Dekodieren; Raw-/Command-Events bleiben kompatibel.
- Optionaler Client-Zustandsabgleich für Nickname, Away, Mute und Gruppenmitgliedschaften; Wiederverbindung und wiederverwendete IDs werden berücksichtigt.
- Welcome-Beispiel begrüßt jetzt auch später beitretende Clients.
