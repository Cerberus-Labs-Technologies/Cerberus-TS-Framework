import fs from "node:fs/promises";
import path from "node:path";
import assert from "node:assert/strict";
import { chromium, expect } from "@playwright/test";

const metadata = JSON.parse(await fs.readFile(process.argv[2], "utf8"));
if (metadata.mode !== "fixture" || !metadata.panel)
  throw new Error("Game server checks only run with the invented panel.");
const reportFile =
  process.argv[3] || "../docs/validation/web-pelican-browser.json";
const shots = process.env.CERBERUS_QA_SHOTS;
if (shots) await fs.mkdir(shots, { recursive: true });
const base = metadata.url.replace(/\/$/, "");
const password = "Only a local fixture password!";
const results = [];
const problems = [];
const browser = await chromium.launch({
  headless: true,
  executablePath: process.env.CERBERUS_BROWSER,
});
async function check(name, run) {
  try {
    await run();
    results.push({ name, passed: true });
    console.log("PASS " + name);
  } catch (error) {
    let message = String(error.message);
    for (const secret of [
      metadata.admin,
      metadata.read,
      ...Object.values(metadata.panel),
    ])
      message = message.replaceAll(secret, "[entfernt]");
    results.push({ name, passed: false, error: message });
    throw new Error(message);
  }
}
/** Signs in a fresh browser and returns its page. */
async function open(username, options = {}) {
  const context = await browser.newContext({
    viewport: { width: 1440, height: 900 },
    locale: "de-DE",
    reducedMotion: "reduce",
    ...options,
  });
  context.setDefaultTimeout(8000);
  const page = await context.newPage();
  page.on("pageerror", (error) => problems.push(error.message));
  page.on("dialog", (dialog) => {
    problems.push("Dialog: " + dialog.message());
    void dialog.dismiss();
  });
  await page.goto(base);
  await page.getByLabel("Benutzername", { exact: true }).fill(username);
  await page.getByLabel("Passwort", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Anmelden", exact: true }).click();
  await expect(page.locator(".app-shell")).toBeVisible();
  return page;
}
async function register(username, setupCode) {
  const response = await fetch(base + "/api/auth/register", {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Cerberus-Client": "web",
    },
    body: JSON.stringify({ username, password, setupCode }),
  });
  assert.ok(response.ok, `Registrierung: HTTP ${response.status}`);
}
/** Plays the panel's operator and returns what the panel now holds. */
async function panel(action, parameters = {}) {
  const query = new URLSearchParams(parameters);
  const response = await fetch(
    `${metadata.panel.url}/fixture/${action}?${query}`,
  );
  return response.json();
}
const button = (page, name) => page.getByRole("button", { name, exact: true });
const field = (page, name) => page.getByLabel(name, { exact: true });
/** Waits for visible text; the page asks for news only every five seconds. */
const notice = (page, text) =>
  expect(page.locator(".app-content")).toContainText(text, {
    useInnerText: true,
    timeout: 12000,
  });
const fits = async (page, label) =>
  assert.ok(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
    `${label} läuft seitlich über`,
  );
const shot = async (page, name) =>
  shots &&
  page.screenshot({ path: path.join(shots, name + ".png"), fullPage: true });

try {
  await register("Owner", metadata.setup);
  const admin = await open("Owner");
  await admin.goto(base + "/#/plugins/pelican/servers");
  await check("the setup names what is wrong with a key", async () => {
    await field(admin, "Adresse").fill(metadata.panel.url);
    await field(admin, "Client-Schlüssel").fill(metadata.panel.adminKey);
    await field(admin, "Application-Schlüssel").fill(
      metadata.panel.applicationKey,
    );
    await button(admin, "Prüfen und speichern").click();
    await notice(admin, "ist Administrator");
    await field(admin, "Client-Schlüssel").fill(metadata.panel.clientKey);
    await button(admin, "Prüfen und speichern").click();
    await expect(button(admin, "Vorlagen")).toHaveAttribute(
      "aria-pressed",
      "true",
    );
    await button(admin, "Verbindung").click();
    await notice(admin, "dem Benutzer „cerberus-ts“");
    await expect(field(admin, "Client-Schlüssel")).toHaveValue("");
    await field(admin, "Adresse").fill("https://panel.example.org");
    await notice(admin, "werden beide Schlüssel neu gebraucht");
  });
  await check("a template opens only what the game allows", async () => {
    await button(admin, "Vorlagen").click();
    await button(admin, "Neue Vorlage").click();
    await field(admin, "Spiel").selectOption({ label: "Paper" });
    await field(admin, "Name").fill("Minecraft Paper");
    await field(admin, "RAM in GB").fill("2.5");
    await field(admin, "Ports").fill("25565-25600, 30000");
    for (const name of [
      "Minecraft-Version",
      "Spielerlimit",
      "Spielmodus",
      "Nur gekaufte Accounts",
    ])
      await field(admin, `${name} darf geändert werden`).check();
    await expect(field(admin, "Build darf geändert werden")).toBeDisabled();
    // Only what owners fill in themselves may stay empty.
    const required = (name) =>
      field(admin, name).evaluate((node) => node.required);
    assert.deepEqual(
      await Promise.all(["Build", "Minecraft-Version"].map(required)),
      [true, false],
    );
    await shot(admin, "vorlage");
    await button(admin, "Vorlage anlegen").click();
    await expect(admin.locator(".game-select-list")).toContainText(
      "Paper, 2,5 GB RAM, 0 Server",
    );
    await admin.locator(".game-select-list button").click();
    await expect(field(admin, "Ports")).toHaveValue("25565-25600, 30000");
    await expect(field(admin, "RAM in GB")).toHaveValue("2.5");
    await expect(
      field(admin, "Spielerlimit darf geändert werden"),
    ).toBeChecked();
  });
  await register("Player");
  await check("the new role is given away like any other", async () => {
    await admin
      .getByRole("navigation", { name: "Hauptnavigation" })
      .getByRole("link", { name: "Benutzer & Konto" })
      .click();
    const row = admin.locator("form, li, tr, article").filter({
      hasText: "Player",
    });
    await row.getByRole("combobox").first().selectOption("GAMESERVER");
    await row.getByRole("combobox").nth(1).selectOption("ACTIVE");
    await row.getByRole("button", { name: /speichern/i }).click();
    await notice(admin, "Player");
  });
  const player = await open("Player");
  await check(
    "a game server account sees nothing of the TeamSpeak server",
    async () => {
      const links = player
        .getByRole("navigation", { name: "Hauptnavigation" })
        .getByRole("link");
      await expect(links).toHaveText(["Konto", "Gameserver"]);
      await expect(player.getByRole("heading", { level: 1 })).toHaveText(
        "Gameserver",
      );
      await notice(player, "noch nicht für Gameserver freigeschaltet");
      const refused = await player.evaluate(async () => [
        (await fetch("/api/web/status")).status,
        (await fetch("/api/plugins/music/bots")).status,
        (await fetch("/api/plugins/pelican/admin")).status,
      ]);
      assert.deepEqual(refused, [403, 403, 403]);
      await player.goto(base + "/#/clients");
      await expect(player.getByRole("heading", { level: 1 })).toHaveText(
        "Gameserver",
      );
    },
  );
  await check("limits are set per account", async () => {
    await admin.goto(base + "/#/plugins/pelican/servers");
    await button(admin, "Berechtigte").click();
    await field(admin, "Server").last().fill("2");
    await field(admin, "RAM in GB").fill("4");
    await button(admin, "Freischalten").click();
    await notice(admin, "Player ist freigeschaltet.");
    await player.reload();
    await notice(player, "0 von 2 Servern");
    await notice(player, "0 von 4 GB RAM");
  });
  const name = '<img src=x onerror="alert(1)">';
  const card = player.locator(".game-server").first();
  await check("a server is created from a template", async () => {
    await button(player, "Server erstellen").click();
    await expect(player.getByRole("radio")).toBeChecked();
    await field(player, "Name").fill(name);
    await field(player, "Spielerlimit").fill("12");
    await field(player, "Spielmodus").selectOption("creative");
    await field(player, "Nur gekaufte Accounts").uncheck();
    await shot(player, "erstellen");
    await player
      .getByRole("form", { name: "Server erstellen" })
      .getByRole("button", { name: "Server erstellen" })
      .click();
    await expect(card.getByRole("heading", { level: 2 })).toHaveText(name);
    await expect(card).toContainText("Wird eingerichtet");
    await notice(player, "1 von 2 Servern");
    await notice(player, "2,5 von 4 GB RAM");
    const [created] = await panel("state");
    assert.equal(created.environment.MAX_PLAYERS, "12");
    assert.equal(created.environment.GAMEMODE, "creative");
    assert.equal(created.environment.ONLINE_MODE, "0");
    assert.equal(created.environment.BUILD_NUMBER, "latest");
  });
  await check("what does not fit cannot be chosen", async () => {
    await button(player, "Server erstellen").click();
    await expect(player.getByRole("radio")).toBeDisabled();
    await notice(player, "Braucht 2,5 GB RAM, dir bleiben noch 1,5 GB.");
    await button(player, "Abbrechen").click();
    await expect(button(player, "Server erstellen")).toBeFocused();
  });
  const output = player.locator(".game-output");
  await check("the Minecraft agreement is one button", async () => {
    await expect(player.locator(".game-notice")).toBeVisible({
      timeout: 15000,
    });
    await expect(card).toContainText("Gestoppt");
    await expect(field(player, "Befehl")).toBeDisabled();
    await shot(player, "eula");
    await button(player, "Zustimmen und starten").click();
    await expect(output).toContainText("Done (7.214s)!", { timeout: 15000 });
    await expect(player.locator(".game-notice")).toBeHidden();
    await expect(card).toContainText("Läuft seit");
    await expect(card).toContainText("spiele.example.org:25565");
    const [server] = await panel("state");
    assert.equal(server.files["/eula.txt"], "eula=true\n");
  });
  await check("the console takes commands and remembers them", async () => {
    await field(player, "Befehl").fill("say hallo");
    await field(player, "Befehl").press("Enter");
    await expect(output).toContainText("INFO]: say hallo");
    await expect(field(player, "Befehl")).toHaveValue("");
    await field(player, "Befehl").press("ArrowUp");
    await expect(field(player, "Befehl")).toHaveValue("say hallo");
    await field(player, "Befehl").press("ArrowDown");
    await panel("print", { name, line: "<b onclick=alert(2)>fett</b>" });
    await expect(output).toContainText("<b onclick=alert(2)>fett</b>");
    assert.equal(await output.locator("b").count(), 0);
    assert.deepEqual((await panel("state"))[0].commands, ["say hallo"]);
    await shot(player, "konsole");
  });
  const files = player.locator(".game-files");
  const pick = (entry) => field(player, `${entry} auswählen`).check();
  await check("files are uploaded, opened and saved", async () => {
    await button(player, "Dateien").click();
    const send = (entries) =>
      player.locator('input[type="file"]').setInputFiles(
        entries.map(([entry, content]) => ({
          name: entry,
          mimeType: "text/plain",
          buffer: Buffer.from(content),
        })),
      );
    await send([
      ["Regeln 100%..txt", "eins\r\nzwei\r\n"],
      ["welt.zip", "PK"],
    ]);
    await notice(player, "2 Dateien wurden hochgeladen.");
    await button(player, "Regeln 100%..txt").click();
    const editor = field(player, "Inhalt von /Regeln 100%..txt");
    await expect(editor).toHaveValue("eins\nzwei\n");
    await editor.fill("eins\nzwei\ndrei\n");
    // Leaving with unsaved text asks first, whichever way someone leaves.
    await button(player, "Konsole").click();
    await notice(player, "Änderungen verwerfen?");
    await expect(editor).toBeVisible();
    await button(player, "Abbrechen").click();
    await editor.press("Control+s");
    await notice(player, "Datei gespeichert.");
    assert.equal(
      (await panel("state"))[0].files["/Regeln 100%..txt"],
      "eins\r\nzwei\r\ndrei\r\n",
    );
    await button(player, "Schließen").click();
    await send([["Regeln 100%..txt", "neu"]]);
    await notice(player, "ersetzen?");
    await button(player, "Ersetzen").click();
    await notice(player, "„Regeln 100%..txt“ wurde hochgeladen.");
    await pick("Regeln 100%..txt");
    const pending = player.waitForEvent("download");
    await player.getByRole("link", { name: "Herunterladen" }).click();
    const download = await pending;
    assert.equal(download.suggestedFilename(), "Regeln 100%..txt");
    assert.equal(await fs.readFile(await download.path(), "utf8"), "neu");
    await shot(player, "dateien");
  });
  await check("files are moved, unpacked and deleted", async () => {
    await button(player, "Umbenennen oder verschieben").click();
    await field(player, "Neuer Name oder Pfad").fill("/plugins/regeln.txt");
    await button(player, "Umbenennen").click();
    await expect(files).not.toContainText("Regeln");
    await button(player, "plugins").click();
    await expect(files).toContainText("regeln.txt");
    await button(player, "Neuer Ordner").click();
    await field(player, "Neuer Ordner").fill("alt");
    await button(player, "Ordner anlegen").click();
    await expect(button(player, "alt")).toBeVisible();
    await button(player, "Serverordner").click();
    await pick("welt.zip");
    await button(player, "Entpacken").click();
    await expect(button(player, "entpackt")).toBeVisible();
    await pick("welt.zip");
    await pick("entpackt");
    await player
      .getByRole("group", { name: "Auswahl" })
      .getByRole("button", { name: "Löschen" })
      .click();
    await notice(player, "2 Einträge löschen?");
    await player
      .getByRole("group", { name: "2 Einträge löschen?" })
      .getByRole("button", { name: "Löschen" })
      .click();
    await expect(files).not.toContainText("welt.zip");
    await expect(files).not.toContainText("entpackt");
  });
  await check("backups are limited, restored and removed", async () => {
    await button(player, "Backups").click();
    for (const text of ["Vor dem Umbau", "Danach"]) {
      await field(player, "Name (freiwillig)").fill(text);
      await button(player, "Backup erstellen").click();
      await expect(player.locator(".game-backups")).toContainText(text);
    }
    await notice(player, "2 von 2 Backups belegt. Lösche eines");
    await expect(button(player, "Backup erstellen")).toBeHidden();
    await expect(button(player, "Wiederherstellen")).toHaveCount(2, {
      timeout: 12000,
    });
    const row = player.locator(".game-backups li").filter({
      hasText: "Vor dem Umbau",
    });
    await row.getByRole("button", { name: "Wiederherstellen" }).click();
    await shot(player, "backups");
    await row
      .getByRole("group")
      .getByRole("button", { name: "Wiederherstellen" })
      .click();
    await notice(player, "Das Backup wird eingespielt.");
    await row.getByRole("button", { name: "Löschen" }).click();
    await button(player, "Backup löschen").click();
    await expect(player.locator(".game-backups li")).toHaveCount(1);
  });
  await check("settings are saved", async () => {
    await button(player, "Einstellungen").click();
    await field(player, "Name").fill("Survival");
    await field(player, "Minecraft-Version").fill("1.21.4");
    await field(player, "Laufzeitumgebung").selectOption({ label: "Java 17" });
    await button(player, "Einstellungen speichern").click();
    await notice(player, "Einstellungen gespeichert.");
    await expect(card.getByRole("heading", { level: 2 })).toHaveText(
      "Survival",
    );
    const [server] = await panel("state");
    assert.equal(server.name, "Survival");
    assert.equal(server.environment.MINECRAFT_VERSION, "1.21.4");
    await shot(player, "einstellungen");
  });
  await check("stopping and starting is visible at once", async () => {
    await button(player, "Stoppen").click();
    await expect(card).toContainText("Gestoppt");
    await expect(button(player, "Neustart")).toBeHidden();
    await button(player, "Starten").click();
    await expect(card).toContainText("Läuft seit", { timeout: 12000 });
  });
  await check("no view overflows, light or dark", async () => {
    for (const width of [1440, 1024, 768, 390, 320]) {
      await player.setViewportSize({ width, height: 800 });
      await admin.setViewportSize({ width, height: 800 });
      await player.emulateMedia({
        colorScheme: width === 390 ? "dark" : "light",
        reducedMotion: "reduce",
      });
      for (const area of ["Konsole", "Dateien", "Backups", "Einstellungen"]) {
        await button(player, area).click();
        await player.waitForTimeout(150);
        await fits(player, `${area} bei ${width}`);
        if (width < 400) await shot(player, `${width}-${area}`);
      }
      for (const area of ["Server", "Vorlagen", "Berechtigte", "Verbindung"]) {
        await button(admin, area).first().click();
        if (area === "Vorlagen")
          await admin.locator(".game-select-list button").first().click();
        await admin.waitForTimeout(150);
        await fits(admin, `${area} bei ${width}`);
      }
    }
    for (const page of [player, admin])
      await page.setViewportSize({ width: 1440, height: 900 });
  });
  await check("every control has a name", async () => {
    for (const page of [player, admin]) {
      const unnamed = await page.evaluate(() =>
        [
          ...document.querySelectorAll(
            "[data-plugin-page] :is(input, select, textarea, button, a)",
          ),
        ]
          .filter(
            (node) =>
              node.checkVisibility() &&
              !node.getAttribute("aria-label") &&
              !node.labels?.length &&
              !node.textContent.trim(),
          )
          .map((node) => node.outerHTML),
      );
      assert.deepEqual(unnamed, []);
    }
  });
  await check("trouble with the panel keeps the list", async () => {
    await panel("down");
    await notice(player, "Das Panel meldet einen Fehler (HTTP 503).");
    await expect(card.getByRole("heading", { level: 2 })).toHaveText(
      "Survival",
    );
    const facts = await card
      .locator(".game-server-facts, .game-meters")
      .allInnerTexts();
    assert.equal(facts.length, 2, "Karte ohne Angaben");
    assert.doesNotMatch(facts.join(" "), /unbegrenzt|Noch keine Adresse/);
    await panel("up");
    await expect(player.locator(".game-error")).toBeHidden({ timeout: 15000 });
  });
  await check("an administrator assigns and helps", async () => {
    await panel("add", { name: "Altbestand" });
    await button(admin, "Server").click();
    await expect(admin.locator(".game-rest")).toContainText("Altbestand", {
      timeout: 15000,
    });
    await field(admin, "Konto für Altbestand").selectOption({
      label: "Player",
    });
    await button(admin, "Zuweisen").click();
    await notice(admin, "2 Server");
    await notice(player, "2 von 2 Servern");
    await expect(button(player, "Server erstellen")).toBeHidden();
    await notice(player, "Dein Platz ist belegt.");
    await shot(admin, "verwaltung");
  });
  await check(
    "a server is deleted from its card, by its exact name",
    async () => {
      const survival = player.locator(".game-server").filter({
        has: player.getByRole("heading", { name: "Survival" }),
      });
      const foreign = player.locator(".game-server").filter({
        has: player.getByRole("heading", { name: "Altbestand" }),
      });
      await player.reload();
      await expect(survival.locator(".game-body")).toBeHidden();
      // Only what the framework created: the other one was made in the panel.
      await button(foreign, "Server löschen").click();
      await expect(
        player.getByText("lässt sich nur dort löschen"),
      ).toBeVisible();
      await expect(button(player, "Endgültig löschen")).toHaveCount(0);
      const remove = button(survival, "Server löschen");
      await remove.click();
      const confirm = button(survival, "Endgültig löschen");
      const typed = field(survival, "Zur Bestätigung „Survival“ eingeben");
      await expect(typed).toBeFocused();
      await expect(confirm).toBeDisabled();
      await typed.fill("survival");
      await expect(confirm).toBeDisabled();
      // The question outlives the regular updates of the list.
      await player.waitForTimeout(6000);
      await expect(remove).toBeHidden();
      await expect(typed).toHaveValue("survival");
      await shot(player, "loeschen");
      await typed.press("Escape");
      await expect(remove).toBeFocused();
      await remove.click();
      // Phones like to add a space after a word.
      await typed.fill("Survival ");
      await confirm.click();
      await expect(player.locator(".game-server")).toHaveCount(1);
      await expect(foreign).toHaveCount(1);
      assert.deepEqual(
        (await panel("state")).map((server) => server.name),
        ["Altbestand"],
      );
    },
  );
  await check("the change log names who did what", async () => {
    await admin
      .getByRole("navigation", { name: "Hauptnavigation" })
      .getByRole("link", { name: "Moderation" })
      .click();
    await button(admin, "Protokoll").click();
    for (const text of [
      "Gameserver erstellt",
      "Gameserver gelöscht",
      "Backup wiederhergestellt",
      "Gameserver zugewiesen",
      "Gameserver-Vorlage erstellt",
    ])
      await notice(admin, text);
    const page = await admin.locator("body").innerText();
    assert.ok(!page.includes("pacc_") && !page.includes("papp_"));
  });
  assert.deepEqual(problems, [], "Fehler im Browser");
} finally {
  await fs.mkdir(path.dirname(reportFile), { recursive: true });
  await fs.writeFile(
    reportFile,
    JSON.stringify(
      { checkedAt: new Date().toISOString(), results, problems },
      null,
      2,
    ) + "\n",
  );
  await browser.close();
}
