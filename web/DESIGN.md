# Cerberus TS – Weboberfläche

Software: operative TeamSpeak-Verwaltung für den Serverbetreiber und dessen Plugins.

## Leitidee

Gold ist der Raum, in dem die Anwendung steht, nicht der Akzent auf Knöpfen. Auf dem goldenen Grund liegen schräge Bänder und eine Karteikarte. Die Karte ist die Arbeitsfläche: weiß im hellen, anthrazit im dunklen Farbschema. Ihr Reiter trägt den Seitentitel und sitzt dort, wo die Seite in der Navigation steht. Beim Seitenwechsel wandert er. Das ist das eine auffällige Element, alles andere bleibt ruhig.

Bezug: [d320-dev.cerberus-labs.tech](https://d320-dev.cerberus-labs.tech/), übernommen sind Gold, Schwarz und die Schrägen, nicht das Layout. Entwurf und Abwägung: [Entwurfsdokument](../docs/superpowers/specs/2026-12-25-gold-web-redesign-design.md).

## Regeln

- Text auf Gold ist immer schwarz (`--ink`). Gold ist nie Textfarbe auf Weiß; Verweise nutzen `--gold-ink`.
- Hell ist die Hauptaktion schwarz, dunkel ist sie gold. Deshalb gehört zu `--primary` immer `--primary-ink`.
- Alle Schrägen haben 45 Grad: Die Schräge des Reiters ist so breit wie der Reiter hoch, die Bänder sind diagonal geschnittene Quadrate.
- Eine Schrift, Schibsted Grotesk, lokal ausgeliefert. IBM Plex Mono steht nur bei Konsolenbefehlen und Codes.
- Keine Versalzeilen über Überschriften, keine Mittelpunkte zwischen Angaben, keine Verläufe und keine Schlagschatten als Dekoration.
- Jede Angabe steht einmal. Der Verbindungszustand steht nur im Kopf der Karte.
- Statusfarben haben immer auch einen Text.
- Bewegung erklärt etwas: den Reiter beim Seitenwechsel, die Bänder einmalig bei der Anmeldung. Bei reduzierter Bewegung entfällt beides.

Stimme: technisch und direkt. Formulare nennen Aktion und Ergebnis, Fehler den fehlgeschlagenen Schritt.

## Farben

| Variable | Hell | Dunkel | Zweck |
| --- | --- | --- | --- |
| `--ground` / `--on-ground` | `#dfac34` / `#1d1d1b` | `#1d1d1b` / `#f5f5f2` | Grund mit Navigation |
| `--band-1` bis `--band-3` | `#efc75f`, `#c08a1a`, `#1d1d1b` | `#3a3a36`, `#c08a1a`, `#dfac34` | schräge Bänder |
| `--card` | `#ffffff` | `#2d2d2a` | Karteikarte |
| `--surface` | `#f3f3f1` | `#383834` | Ablagen für Formulare |
| `--primary` / `--primary-ink` | `#1d1d1b` / `#ffffff` | `#dfac34` / `#1d1d1b` | Hauptaktion |
| `--selection` / `--selection-ink` | `#dfac34` / `#1d1d1b` | `#dfac34` / `#1d1d1b` | Auswahl in Listen |
| `--gold-ink` | `#7d5400` | `#eac25c` | Verweise |
| `--stage` | `#1d1d1b` | `#1d1d1b` | Musikbühne |

Alle Werte stehen in [`src/index.css`](src/index.css). Plugin-Seiten verwenden dieselben Variablen, siehe [Webinterface](../docs/web.md#aussehen-einer-plugin-seite).

## Ansichten

- **Anmeldung:** eine Karteikarte vor großen Bändern. Der Reiter trägt Zeichen und Name.
- **Übersicht:** „N von M online“, darunter wer in welchem Channel ist. Daneben die laufende Musik mit Pause und Nächster Titel, darunter Serverangaben oder der ausgewählte Channel.
- **Clients:** Suche und Tabelle; auf dem Telefon einzelne Einträge statt einer seitlich scrollenden Tabelle. „Verwalten“ öffnet rechts den Editor mit Anstupsen, Verschieben, Kicken und Bannen, von mild nach streng. Servergruppen und Client-ID wandern dann aus der Tabelle in den Editor.
- **Bot-Rechte:** Personen und Gruppen als zwei Bereiche, jeweils Liste links und Editor rechts. Neben dem, was eingetragen ist, steht immer, was es bewirkt.
- **Gameserver:** eine Karte pro Server mit Zustand, Adresse und Auslastung. Aufgeklappt erscheinen darunter Konsole, Dateien, Backups und Einstellungen; die Konsole ist eine schwarze Bühne. Rückfragen öffnen sich an Ort und Stelle, Löschen verlangt den Namen. Administratoren sehen zusätzlich Vorlagen, Berechtigte und Verbindung.
- **Moderation:** Bannliste und Protokoll als zwei Bereiche, beide mit Suche. Was zusammen gebannt wurde, steht in einer Zeile.
- **Channels und Gruppen:** Liste links, Editor rechts. Der Editor ist in Bereiche geteilt (Allgemein, Position, Rechte; bei Gruppen Allgemein, Rechte, Mitglieder oder Zuweisungen). Beim Wechsel des Bereichs bleiben Entwürfe erhalten. Löschen liegt in einem aufklappbaren Bereich mit benannten Folgen.
- **Plugins:** zuerst die installierten Plugins, daneben das Hochladen.
- **Musik und Video:** Bots links, rechts die schwarze Bühne mit Titel, Cover und Steuerung, darunter Quelle und Warteschlange.

Unter 1280 px stehen Liste und Editor untereinander, eine Auswahl rückt den Editor ins Bild. Unter 1024 px liegt die Navigation in einem per Tastatur bedienbaren Panel. Geprüft wird bis 320 px.

Bilder vorher und nachher sowie die Prüfergebnisse: [Nachweis](../docs/web-gold-redesign-validation.md). Die Prüfberichte unter `docs/web-visual-validation.md`, `docs/web-administration-validation.md` und `docs/music-web-validation.md` beschreiben noch die frühere weiß-blaue Oberfläche.
