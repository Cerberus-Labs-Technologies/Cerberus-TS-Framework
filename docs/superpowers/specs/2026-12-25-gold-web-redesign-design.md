# Weboberfläche in Gold

Freigegeben am 25. Dezember 2026 („Variante A umsetzen (Gold als Raum)“).

## Absicht

Die bisherige Oberfläche ist weiß-blau und austauschbar. Sie soll zur Marke Cerberus Labs passen: Primärfarbe Gold, Vorbild ist die Anmeldeseite von D320. Benutzt wird sie von Betreibern eines TeamSpeak-Servers, die nachsehen, wer wo ist, Channels und Rechte pflegen und Musik steuern.

## Ansätze

- **A, Gold als Raum (gewählt):** Die Navigation liegt auf einer goldenen Fläche mit den schrägen Bahnen aus D320. Die Arbeitsfläche ist eine weiße Karteikarte mit Lasche. Eigenständig und nah am Vorbild, dafür mehr Umbau am Seitengerüst.
- **B, Gold als Akzent:** Weiße Oberfläche, nur Knöpfe und Auswahl in Gold. Weniger Aufwand, bleibt aber eine umgefärbte Standardoberfläche.

## Was gebaut wird

- **Lasche:** trägt den Seitentitel und wandert beim Seitenwechsel wie der Reiter eines Registers. Sie ist das einzige auffällige Element.
- **Übersicht:** beginnt mit „2 von 16 online“, zeigt links, wer in welchem Channel ist, und daneben die laufende Musik mit Pause und Weiter. Der Verbindungszustand steht genau einmal da.
- **Channels:** Editor in Allgemein, Position und Rechte geteilt. **Gruppen:** Allgemein, Rechte und Mitglieder, weil Gruppen keine Position haben.
- **Musik- und Begrüßungsseite** bekommen dasselbe Aussehen, das Blau im Player verschwindet.
- **Schrift:** Schibsted Grotesk, lokal ausgeliefert. **Zeichen:** das vorhandene Doppel-C in Gold und Schwarz.
- **Hell, Dunkel und Telefon** sind je eigens gestaltet. Dunkel ist Anthrazit mit goldenen Bahnen.

## Grenzen

- Funktionen, URLs, Rechte und API bleiben gleich. Pause und Weiter in der Übersicht nutzen die vorhandene Musik-API und fehlen bei der Rolle „Lesen“.
- Text auf Gold ist immer schwarz; Weiß auf diesem Gold erreicht nur etwa 2:1.
- Ungespeicherte Eingaben überstehen den Wechsel zwischen den Bereichen eines Editors.
- Bestehende CSS-Variablen und die Klasse `.panel` bleiben für fremde Plugins erhalten.
- Strenge CSP, keine fremden Schriftserver, bedienbar ab 320 px, Tastatur und reduzierte Bewegung.

## Kein Ziel

Neue Verwaltungsfunktionen, Diagramme, Änderungen am Server.
