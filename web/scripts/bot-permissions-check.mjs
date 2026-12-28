import fs from "node:fs/promises";
import path from "node:path";
import assert from "node:assert/strict";
import { chromium, expect } from "@playwright/test";

const metadata = JSON.parse(await fs.readFile(process.argv[2], "utf8"));
if (metadata.mode !== "fixture")
  throw new Error(
    "Bot permission checks change who may do what; use the isolated fixture.",
  );
const reportFile =
  process.argv[3] || "../docs/validation/web-bot-permissions-browser.json";
const results = [],
  uncaught = [];
const browser = await chromium.launch({
  headless: true,
  executablePath: process.env.CERBERUS_BROWSER,
});
const page = await browser.newPage({
  viewport: { width: 1440, height: 900 },
  locale: "de-DE",
  reducedMotion: "reduce",
});
page.setDefaultTimeout(8000);
page.on("pageerror", (error) => uncaught.push(error.message));
const base = metadata.url.replace(/\/$/, "");
async function check(name, fn) {
  try {
    await fn();
    results.push({ name, passed: true });
    console.log("PASS " + name);
  } catch (error) {
    const message = String(error.message)
      .replaceAll(metadata.admin, "[token]")
      .replaceAll(metadata.read, "[token]");
    results.push({ name, passed: false, error: message });
    throw new Error(message);
  }
}
async function login(token = metadata.admin) {
  await page.locator(".auth-legacy > summary").waitFor();
  if (await page.locator(".auth-legacy:not([open]) > summary").isVisible())
    await page.locator(".auth-legacy > summary").click();
  await page.getByLabel("Zugriffstoken", { exact: true }).fill(token);
  await page.getByRole("button", { name: "Mit Token anmelden" }).click();
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("Übersicht");
}
async function navigate(name) {
  const toggle = page.getByRole("button", {
    name: "Navigation öffnen",
    exact: true,
  });
  if (await toggle.isVisible()) await toggle.click();
  await page
    .getByRole("navigation", { name: "Hauptnavigation" })
    .getByRole("link", { name, exact: true })
    .click();
  await expect(page.getByRole("dialog")).toHaveCount(0);
}
const button = (name) => page.getByRole("button", { name, exact: true });
const field = (name) => page.getByLabel(name, { exact: true });
const section = (name) => page.getByRole("tab", { name, exact: true }).click();
const person = (name) =>
  page.locator(".admin-list-item").filter({ hasText: name });
const entry = (name) =>
  page
    .locator(".admin-permission:visible")
    .filter({ has: page.getByText(name, { exact: true }) });

const right = "cerberus.music.control";
async function submit(name, endpoint, method, status = 204) {
  const pending = page.waitForResponse(
    (r) =>
      r.url() === base + "/api/web/bot-permissions" + endpoint &&
      r.request().method() === method,
  );
  await button(name).click();
  const response = await pending;
  assert.equal(
    response.status(),
    status,
    `${name}: ${await response.text().catch(() => "")}`,
  );
  return response.request().postDataJSON();
}
const noOverflow = async (label) =>
  assert.ok(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
    `${label} overflows`,
  );
try {
  await page.goto(base);
  await login(metadata.read);
  await check("a read token sees a reason instead of an effect", async () => {
    await navigate("Bot-Rechte");
    await person("UI-Testnutzer").click();
    await field("Recht").selectOption(right);
    await submit("Recht hinzufügen", "/people/permissions", "PUT", 401);
    await expect(page.getByRole("alert")).toContainText("nicht berechtigt");
    await expect(field("Recht")).toHaveValue(right);
    await button("Vom Webinterface abmelden").click();
  });
  await login();
  await check(
    "people with entries come first and say what they have",
    async () => {
      await navigate("Bot-Rechte");
      await expect(page.locator(".admin-list-item")).toHaveText([
        /Betreiber\s*Vollzugriff/,
        /Musik-Testclient\s*Keine eigenen Rechte/,
        /UI-Testnutzer\s*Keine eigenen Rechte/,
      ]);
      await field("Personen suchen").fill("fixture-bot");
      await expect(page.locator(".admin-list-item")).toHaveCount(1);
      await field("Personen suchen").fill("");
    },
  );
  await check("the configured administrator cannot be removed", async () => {
    await person("Betreiber").click();
    await expect(entry("*")).toContainText("Steht in der Bot-Konfiguration");
    await expect(entry("*").getByRole("button")).toHaveCount(0);
    await expect(
      field("Recht").locator("option", { hasText: "Vollzugriff" }),
    ).toHaveCount(0);
  });
  await check("the choice explains which commands it unlocks", async () => {
    await person("UI-Testnutzer").click();
    await field("Recht").selectOption(right);
    await expect(page.getByText("Gilt für !music, !musik.")).toBeVisible();
    // A number is only asked for when 1 is not known to be enough.
    await expect(field("Wert")).toHaveCount(0);
    await field("Recht").selectOption({ label: "Anderes Recht eingeben" });
    await expect(field("Wert")).toHaveValue("1");
    await field("Verbieten").check();
    await expect(field("Wert")).toHaveCount(0);
    await field("Erlauben").check();
  });
  await check("granting is visible as an entry and as an effect", async () => {
    await section("Befehle");
    await expect(entry("!music, !musik")).toContainText("Nicht erlaubt");
    await expect(entry("!music, !musik")).toContainText(`Es fehlt ${right}.`);
    await section("Rechte");
    await field("Recht").selectOption(right);
    assert.deepEqual(
      await submit("Recht hinzufügen", "/people/permissions", "PUT"),
      { uniqueId: "fixture-alice", permission: right, value: 1 },
    );
    await expect(page.getByText("Recht gespeichert.")).toBeVisible();
    await expect(entry(right)).toContainText(
      "Erlaubt. Schaltet !music, !musik frei.",
    );
    await expect(field("Recht")).toHaveValue("");
    await expect(person("UI-Testnutzer")).toContainText("1 Recht");
    await section("Befehle");
    await expect(entry("!music, !musik")).toContainText(
      `Durch ${right} (eigenes Recht).`,
    );
    await expect(entry("!music, !musik").locator(".bot-verdict")).toHaveText(
      "Erlaubt",
    );
  });
  await check("drafts survive polling and switching sections", async () => {
    await section("Rechte");
    await field("Recht").selectOption({ label: "Anderes Recht eingeben" });
    await field("Name des Rechts").fill("cerberus.mus");
    await section("Gruppen");
    await section("Rechte");
    await page.waitForTimeout(6300);
    await expect(field("Name des Rechts")).toHaveValue("cerberus.mus");
  });
  await check("a wrong name is explained and kept", async () => {
    await field("Name des Rechts").fill("cerberus..music");
    await submit("Recht hinzufügen", "/people/permissions", "PUT", 400);
    await expect(page.getByRole("alert")).toContainText(
      "getrennt durch Punkte",
    );
    await expect(field("Name des Rechts")).toHaveValue("cerberus..music");
    await field("Name des Rechts").fill("cerberus.*");
    await expect(page.getByText(/^Gilt für .*!music/)).toBeVisible();
    await field("Verbieten").check();
    assert.equal(
      (await submit("Recht hinzufügen", "/people/permissions", "PUT")).value,
      0,
    );
    // The exact entry still decides over the wildcard.
    await expect(entry("cerberus.*")).toContainText("Verboten. Sperrt");
    await section("Befehle");
    await expect(entry("!music, !musik").locator(".bot-verdict")).toHaveText(
      "Erlaubt",
    );
    await expect(entry("!grant, !group-create, !group-link")).toContainText(
      "Verboten durch cerberus.*",
    );
  });
  await check("removing takes the right away", async () => {
    await section("Rechte");
    await submit(`Recht cerberus.* entfernen`, "/people/permissions", "DELETE");
    await submit(`Recht ${right} entfernen`, "/people/permissions", "DELETE");
    await expect(page.getByText("Keine eigenen Rechte.")).toBeVisible();
    await expect(person("UI-Testnutzer")).toContainText("Keine eigenen Rechte");
  });
  await check("somebody absent is found by identity only", async () => {
    await button("Person per ID öffnen").click();
    await field("Eindeutige ID").fill("tippfehler");
    await button("Person öffnen").click();
    await expect(page.getByRole("alert")).toContainText("nicht bekannt");
    await field("Eindeutige ID").fill(" fixture-gone ");
    await button("Person öffnen").click();
    await expect(
      page.getByRole("heading", { name: "Schon weg", exact: true }),
    ).toBeVisible();
    await section("Gruppen");
    await expect(page.getByText("Es gibt noch keine Gruppe.")).toBeVisible();
  });
  await check("a new group opens ready for its rights", async () => {
    await button("Gruppen").click();
    await expect(
      page.getByRole("heading", { name: "Noch keine Gruppen" }),
    ).toBeVisible();
    for (const name of ["Basis", "Radio DJs"]) {
      await button("Neue Gruppe").click();
      await field("Gruppenname").fill(name);
      await submit("Gruppe erstellen", "/groups", "POST");
      await expect(
        page.getByRole("heading", { name, exact: true }),
      ).toBeVisible();
    }
    await button("Neue Gruppe").click();
    await field("Gruppenname").fill("radio djs");
    await submit("Gruppe erstellen", "/groups", "POST", 409);
    await expect(page.getByRole("alert")).toContainText("gibt es bereits");
    await person("Basis").click();
    await field("Recht").selectOption(right);
    await submit("Recht hinzufügen", "/groups/permissions", "PUT");
    await expect(person("Basis")).toContainText("1 Recht, 0 Mitglieder");
  });
  await check("rights are taken over from another group once", async () => {
    await person("Radio DJs").click();
    await section("Allgemein");
    await field("Von Gruppe").selectOption("Basis");
    await submit("Rechte übernehmen", "/groups/parents", "PUT");
    await expect(entry("Basis")).toBeVisible();
    await expect(page.getByText("Keine weitere Gruppe,")).toBeVisible();
    await person("Basis").click();
    await expect(page.getByText("Keine weitere Gruppe,")).toBeVisible();
  });
  await check("members get the rights of the group", async () => {
    await person("Radio DJs").click();
    await section("Mitglieder");
    await field("Person").selectOption({ label: "UI-Testnutzer" });
    await submit("Mitglied hinzufügen", "/people/groups", "PUT");
    await expect(entry("UI-Testnutzer")).toBeVisible();
    await field("Person").selectOption({ label: "Andere Person per ID" });
    await field("Eindeutige ID").fill("fixture-gone");
    await submit("Mitglied hinzufügen", "/people/groups", "PUT");
    await expect(entry("Schon weg")).toBeVisible();
    await button("Personen").click();
    await person("UI-Testnutzer").click();
    await section("Befehle");
    await expect(entry("!music, !musik")).toContainText(
      `Durch ${right} (Gruppe Radio DJs, übernommen von Basis).`,
    );
    await section("Gruppen");
    await submit("Aus Gruppe Radio DJs entfernen", "/people/groups", "DELETE");
    await expect(page.getByText("In keiner Gruppe.")).toBeVisible();
  });
  await check("a server group link reaches everybody in it", async () => {
    await button("Gruppen").click();
    await person("Radio DJs").click();
    await section("Allgemein");
    const link = field("TeamSpeak-Servergruppe");
    await expect(link.locator("option", { hasText: "Query" })).toHaveCount(0);
    await link.selectOption({ label: "Mitglied (#7)" });
    await submit("Servergruppe speichern", "/groups/server-group", "PUT");
    await section("Mitglieder");
    await expect(
      page.getByText("auch für alle in der Servergruppe „Mitglied“"),
    ).toBeVisible();
    await button("Personen").click();
    await person("Musik-Testclient").click();
    await section("Gruppen");
    await expect(entry("Radio DJs")).toContainText("Servergruppe");
    await expect(entry("Radio DJs").getByRole("button")).toHaveCount(0);
    await section("Befehle");
    await expect(entry("!music, !musik").locator(".bot-verdict")).toHaveText(
      "Erlaubt",
    );
  });
  for (const width of [1440, 1024, 820, 768, 390, 320])
    await check(`bot permission pages fit ${width}px`, async () => {
      await page.setViewportSize({ width, height: 844 });
      await button("Personen").click();
      await person("Betreiber").click();
      for (const name of ["Rechte", "Gruppen", "Befehle"]) {
        await section(name);
        await noOverflow(`Personen, ${name}`);
      }
      await button("Gruppen").click();
      await person("Radio DJs").click();
      for (const name of ["Rechte", "Mitglieder", "Allgemein"]) {
        await section(name);
        await noOverflow(`Gruppen, ${name}`);
      }
    });
  await check("deleting names the consequences and reports", async () => {
    await page.setViewportSize({ width: 1440, height: 900 });
    await person("Basis").click();
    await section("Allgemein");
    await page.getByText("Gruppe löschen", { exact: true }).click();
    await expect(page.locator(".admin-danger")).toContainText(
      "Ihre Rechte entfallen für die Gruppe „Radio DJs“.",
    );
    await submit("Endgültig löschen", "/groups", "DELETE");
    const done = page.locator(".notice-done");
    await expect(done).toHaveText("Die Gruppe „Basis“ ist gelöscht.");
    await expect(done).toBeFocused();
    await expect(page.locator(".admin-list-item")).toHaveCount(1);
  });
  await check("the log shows every change with its target", async () => {
    await navigate("Moderation");
    await button("Protokoll").click();
    const first = page.getByRole("row").nth(1);
    await expect(first).toContainText("Bot-Gruppe gelöscht");
    await expect(first).toContainText("Basis");
    await field("Protokoll durchsuchen").fill("UI-Testnutzer: cerberus.");
    await expect(page.getByRole("row")).toHaveCount(5);
  });
  assert.deepEqual(uncaught, []);
} finally {
  await browser.close();
  await fs.mkdir(path.dirname(reportFile), { recursive: true });
  await fs.writeFile(
    reportFile,
    JSON.stringify(
      {
        mode: metadata.mode,
        date: new Date().toISOString(),
        results,
        uncaught,
      },
      null,
      2,
    ),
  );
}
console.log(`Bot permission browser checks passed: ${results.length}`);
