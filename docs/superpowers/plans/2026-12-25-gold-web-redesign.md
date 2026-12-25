# Gold Web Redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Die gesamte Weboberfläche samt Musik- und Begrüßungsseite auf das freigegebene Gold-Design umstellen.

**Architecture:** `index.css` trägt Tokens und Klassen, `Shell.tsx` das neue Gerüst (Bahnen, Zeichen, Lasche, Blatt), die Seiten behalten ihre Datenflüsse. Plugin-Seiten nutzen weiter die CSS-Variablen des Rahmens.

**Tech Stack:** React 19, Tailwind 4, radix-ui, Vite 8, Playwright-Prüfskripte in `web/scripts`.

**Spec:** `docs/superpowers/specs/2026-12-25-gold-web-redesign-design.md`

## Global Constraints

- Gold `#DFAC34`, helles Gold `#EFC75F`, dunkles Gold `#C08A1A`, Schwarz `#1D1D1B`; Goldtext auf Weiß `#805500`.
- Text auf Gold ist `#1D1D1B`, nie Weiß. Bedienelemente mindestens 44 px hoch, Schrift mindestens 14 px.
- URLs, API-Aufrufe, Formularfelder und ihre Beschriftungen bleiben gleich.
- Bestehende Variablen (`--card`, `--surface`, `--primary`, `--p-*` …) und `.panel` bleiben; neu ist `--primary-ink`.
- Keine externen Ressourcen, keine Animation bei `prefers-reduced-motion`.

## Review Focus

- Langer Servername, Seitentitel oder Musiktitel: wird gekürzt oder umbrochen, nie seitliches Scrollen (320 px).
- Viele Plugin-Seiten: Navigation scrollt, Lasche bleibt neben dem Farbschema.
- Entwurf in „Allgemein“, Wechsel zu „Rechte“ und zurück: Text ist noch da.
- Rolle „Lesen“: keine Musikknöpfe in der Übersicht; Ablehnung durch den Server erscheint als Text.
- Verbindung weg: Übersicht zeigt „Status unbekannt“ und keine alte Zahl als aktuell.

### Task 1: Tokens, Schrift, Zeichen und Gerüst

**Files:** Create `web/src/components/Shell.tsx`; Modify `web/package.json`, `web/src/index.css`, `web/src/App.tsx`, `web/index.html`, `web/public/favicon.svg`, `web/src/components/{AuthPage,ThemeSelect}.tsx`, `web/src/components/ui/*.tsx`

**Interfaces:** Produces `Bands()`, `Mark({name?: boolean})`, `Folder({title, position, aside, children})` mit `position` von 0 bis 1.

- [x] Prüfskripte erwarten `h1` „Übersicht“ statt „Dein Server im Überblick“; Lauf schlägt fehl
- [x] Gerüst, Anmeldung und Tokens bauen; `npm run check` ohne Fehler
- [x] `browser-check.mjs` bis zur Breitenprüfung bestanden; Commit

### Task 2: Übersicht und Clients

**Files:** Modify `web/src/App.tsx`, `web/src/index.css`, `web/scripts/browser-check.mjs`; Create `web/src/components/Overview.tsx`, `web/src/components/ChannelTree.tsx`

**Interfaces:** Produces `Overview({api, refresh, status, statusError, canControlMusic})`, `ChannelTree` mit bisherigen Eigenschaften.

- [x] Prüfungen: Kopfzeile nennt `N von 16 online`; „Status unbekannt“ genau einmal und ohne Zahl; Pause in der Übersicht ändert den Bot über die API; Lesezugang sieht die Ablehnung
- [x] Umsetzen, `browser-check.mjs` bestanden; Commit

### Task 3: Editoren in Bereiche teilen

**Files:** Modify `web/src/components/Administration.tsx`, `web/scripts/administration-check.mjs`

- [x] Prüfungen: Bereiche per Klick und Pfeiltaste; Entwurf überlebt den Wechsel; Position und Rechte über ihren Bereich
- [x] `EditorSections({label, value, onChange, sections})` mit radix `Tabs` und dauerhaft eingehängten Inhalten; `administration-check.mjs` bestanden; Commit

### Task 4: Plugins, Konto und Musiklimit

**Files:** Modify `web/src/components/{PluginsPage,WebAccountsPage,MusicBotLimit}.tsx`, `web/src/index.css`

- [x] Liste vor dem Hochladen, Kontofelder mit Abstand; `plugin-management-check.mjs` und `check_music_limit.mjs` bestanden; Commit

### Task 5: Musik- und Begrüßungsseite

**Files:** Modify `examples/music-plugin/src/main/resources/web/{index,video}.js`, `style.css`, `examples/welcome-plugin/src/main/resources/web/style.css`

- [x] Stylesheet neu, Versal-Überzeilen entfernt, kein Blau (`grep -niE '#(1864e8|245be7|1749ce|213c6e|111a29)'` leer)
- [x] `music-check.mjs`, `video-check.mjs`, `check_music_artwork.mjs`, `check_music_external.mjs` bestanden; Commit

### Task 6: Nachweis und Doku

**Files:** Modify `web/DESIGN.md`, `docs/web.md`, `CHANGELOG.md`; Create `docs/validation/gold-redesign/`

- [x] Kontraste gemessen, alle Prüfungen und `./gradlew test` gelaufen, Bilder in Hell, Dunkel und Telefon angesehen
- [x] Vorher-Nachher-Bilder ablegen, Doku anpassen, Commit, Pull Request
