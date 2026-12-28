# Bot-Rechte im Webinterface

**Auftrag:** Die Rechte des Frameworks (`permissions.json`) im Webinterface verwalten.

**Wofür:** Sie entscheiden, wer welchen Chat-Befehl nutzen darf. Bisher lassen sie sich nur per Chat vergeben, aber weder ansehen noch zurücknehmen.

## Entscheidungen

- **Eigene Seite „Bot-Rechte“**, getrennt von „Gruppen“ mit den TeamSpeak-Gruppen. Beides sind Rechte mit Gruppen, wirken aber unabhängig voneinander.
- **Zugriff:** nur Web-Administratoren, auch lesend. API-Tokens richten sich weiter nach ihrem Pfad.
- **Personen:** alle mit eigenen Rechten oder Gruppen, dazu wer gerade verbunden ist. Andere über ihre eindeutige ID. Sie muss dem TeamSpeak-Server bekannt sein, sonst bliebe ein Tippfehler unbemerkt.
- **Wirkung statt Eintrag:** Zu jeder Person steht, welche Befehle sie nutzen darf und welcher Eintrag das entscheidet, auch über TeamSpeak-Servergruppen und übernommene Gruppen. Die Antwort kommt aus derselben Auswertung wie im Chat.
- **Rechte:** Die Auswahl enthält, was geladene Befehle verlangen. Freie Eingabe bleibt möglich, weil Plugins beliebige Rechte prüfen können. Der Wert ist 1 für Erlauben und 0 für Verbieten; ein Zahlenfeld erscheint nur, wenn ein Befehl mehr als 1 verlangt oder das Recht unbekannt ist.
- **Admin aus der Konfiguration:** Er bekommt `*` bei jedem Start. Die API lehnt Änderungen an diesem Eintrag ab, weil sie nicht halten würden.
- **Servergruppe verknüpfen:** nur normale Gruppen. Vorlagen haben eigene IDs, in denen nie jemand Mitglied ist.
- **Gruppennamen** dürfen jetzt Großbuchstaben, Umlaute und Leerzeichen enthalten („Radio DJs“). Namen, die sich nur in der Schreibung unterscheiden, werden abgelehnt.
- **Protokoll:** Jede Änderung steht mit Person oder Gruppe im vorhandenen Protokoll.

## Wege

- **Gewählt: eigene Seite mit eigener API.** Der Rechtedienst wird um das ergänzt, was fehlt: Personen auflisten, Gruppen löschen, Übernahme zurücknehmen, Herkunft nennen.
- **Verworfen: in „Gruppen“ und „Clients“ einbauen.** Spart eine Seite, vermischt aber zwei Rechtesysteme, die leicht verwechselt werden.
- **Verworfen: `permissions.json` als Text bearbeiten.** Am schnellsten gebaut, zeigt aber keine Wirkung und überschreibt gleichzeitige Änderungen aus dem Chat.

## Nicht enthalten

Gruppen umbenennen, Rechte auf Zeit, Änderungen an den Chat-Befehlen, eine Verbindung zwischen Web-Konten und Bot-Rechten.
