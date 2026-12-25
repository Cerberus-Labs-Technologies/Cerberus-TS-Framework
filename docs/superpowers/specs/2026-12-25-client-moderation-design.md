# Clients moderieren

**Auftrag:** Clients im Webinterface verschieben, anstupsen, kicken und bannen, dazu eine Bannliste. Mitschreiben, wer im Webinterface was geändert hat.

**Wofür:** Der Betreiber greift ein, ohne den TeamSpeak-Client zu öffnen, und kann später nachsehen, wer eingegriffen hat.

## Verhalten der Server

Gemessen an TS3 3.13.7 und TS6 beta15.1, beide gleich:

- `banclient` legt zwei Regeln an, Identität und IP-Adresse. Bleibt eine davon stehen, bleibt die Person ausgesperrt.
- Die IP-Regel trifft jeden unter dieser Adresse, auch eigene Musik-Bots.
- `banadd uid=…` trennt eine verbundene Person sofort und geht auch, wenn sie schon weg ist.
- Gründe über 80 Zeichen werden stillschweigend gekürzt, unbekannte Identitäten beim Bannen ohne Fehler angenommen (`clientgetnamefromuid` meldet sie mit Code 512). Anstupsen erlaubt 100 Zeichen.

## Entscheidungen

- **Rechte:** Moderieren dürfen Administratoren. Bannliste und Protokoll sind auch lesend nur für sie, weil dort IP-Adressen und Namen stehen. API-Tokens richten sich weiter nach ihrem Pfad.
- **Richtige Person:** Jede Aktion nennt die eindeutige ID. Client-IDs werden wiederverwendet; passt die ID nicht mehr, passiert nichts.
- **Bannen:** immer die Identität, die IP-Adresse auf Wunsch. Sind unter derselben Adresse weitere Clients oder der Bot selbst verbunden, lehnt die API die IP-Sperre ab und nennt sie.
- **Bannen nach dem Verlassen:** Das Formular bleibt offen und bannt dann über die Identität.
- **Bannliste:** Zusammengehörige Regeln erscheinen als ein Eintrag und werden gemeinsam aufgehoben.
- **Protokoll:** an einer Stelle im REST-Dienst, damit künftige Verwaltungsaktionen nicht vergessen werden. Es nennt Zeitpunkt, Konto, Aktion und Ziel, nie Passwörter. Die Musiksteuerung bleibt außen vor, sie würde alles andere überdecken.

## Oberfläche

Die Clienttabelle bleibt. „Verwalten“ öffnet rechts einen Editor mit den Bereichen Anstupsen, Verschieben, Kicken und Bannen; unter 1280 px darunter. Neue Seite „Moderation“ mit Bannliste und Protokoll.

## Nicht enthalten

Eine eigene Moderatorenrolle, Banns nach Namensmuster oder frei eingegebener IP-Adresse, Textnachrichten, Beschwerden.

## Verworfen

- **`banclient` für alles:** sperrt ungefragt auch Mitbewohner und eigene Bots aus.
- **Protokoll je Endpunkt:** neunzehn Stellen statt einer, und die nächste neue Aktion fehlt.
