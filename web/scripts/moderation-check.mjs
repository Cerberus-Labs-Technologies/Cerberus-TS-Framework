import fs from "node:fs/promises";
import path from "node:path";
import assert from "node:assert/strict";
import { chromium, expect } from "@playwright/test";

const metadata = JSON.parse(await fs.readFile(process.argv[2], "utf8"));
if (metadata.mode !== "fixture")
  throw new Error("Moderation checks kick and ban; use the isolated fixture.");
const reportFile =
  process.argv[3] || "../docs/validation/web-moderation-browser.json";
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
async function api(endpoint) {
  const response = await fetch(base + "/api/web" + endpoint, {
    headers: { Authorization: `Bearer ${metadata.admin}` },
  });
  assert.ok(response.ok, `${endpoint}: HTTP ${response.status}`);
  return response.json();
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
const row = (text) => page.getByRole("row").filter({ hasText: text });
async function submit(name, endpoint, method, status = 204) {
  const pending = page.waitForResponse(
    (r) =>
      r.url().startsWith(base + "/api/web" + endpoint) &&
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
    await navigate("Clients");
    await button("UI-Testnutzer verwalten").click();
    await field("Nachricht").fill("Ohne Berechtigung");
    await submit("Client anstupsen", "/clients/11/poke", "POST", 401);
    await expect(page.getByRole("alert")).toContainText("nicht berechtigt");
    await expect(field("Nachricht")).toHaveValue("Ohne Berechtigung");
    assert.deepEqual(await api("/audit"), []);
    await button("Vom Webinterface abmelden").click();
  });
  await login();
  await check("the client table opens an editor beside it", async () => {
    await navigate("Clients");
    await expect(
      page.getByRole("columnheader", { name: "Client-ID" }),
    ).toBeVisible();
    await button("UI-Testnutzer verwalten").click();
    await expect(
      page.getByRole("heading", { name: "UI-Testnutzer", exact: true }),
    ).toBeVisible();
    await expect(button("UI-Testnutzer verwalten")).toHaveAttribute(
      "aria-expanded",
      "true",
    );
    await expect(
      page.getByRole("columnheader", { name: "Client-ID" }),
    ).toHaveCount(0);
    await expect(page.locator(".client-details")).toContainText(
      "fixture-alice",
    );
  });
  await check(
    "closing the editor returns the focus to its button",
    async () => {
      await button("Schließen").click();
      await expect(button("UI-Testnutzer verwalten")).toBeFocused();
      await expect(page.locator(".editor-panel")).toHaveCount(0);
      await page.keyboard.press("Enter");
      await expect(page.locator(".editor-panel")).toBeVisible();
    },
  );
  await check("poking names the person and clears the message", async () => {
    await field("Nachricht").fill("Bitte leiser");
    assert.deepEqual(
      await submit("Client anstupsen", "/clients/11/poke", "POST"),
      { uniqueId: "fixture-alice", message: "Bitte leiser" },
    );
    await expect(page.getByText("Angestupst.", { exact: true })).toBeVisible();
    await expect(field("Nachricht")).toHaveValue("");
  });
  await check("drafts survive polling and switching sections", async () => {
    await field("Nachricht").fill("Entwurf");
    await section("Kicken");
    await section("Anstupsen");
    await page.waitForTimeout(6300);
    await expect(field("Nachricht")).toHaveValue("Entwurf");
  });
  await check("moving offers other channels only", async () => {
    await section("Verschieben");
    await expect(
      field("Ziel-Channel").locator("option", { hasText: "Lobby" }),
    ).toHaveCount(0);
    await field("Ziel-Channel").selectOption("3");
    await submit("Client verschieben", "/clients/11/move", "POST");
    await expect(page.getByText("Nach Support verschoben.")).toBeVisible();
    await expect(row("UI-Testnutzer")).toContainText("Support");
  });
  await check("Enter in the reason kicks from the channel only", async () => {
    await section("Kicken");
    await field("Grund").locator("visible=true").fill("Kurze Pause");
    const pending = page.waitForRequest(
      (r) => r.method() === "POST" && r.url().endsWith("/clients/11/kick"),
    );
    await page.keyboard.press("Enter");
    assert.deepEqual((await pending).postDataJSON(), {
      uniqueId: "fixture-alice",
      from: "channel",
      reason: "Kurze Pause",
    });
    await expect(row("UI-Testnutzer")).toContainText("Lobby");
    await submit("Aus dem Channel kicken", "/clients/11/kick", "POST", 409);
    await expect(page.getByRole("alert")).toContainText("Standard-Channel");
  });
  await check("an address shared with others is not banned", async () => {
    await button("Musik-Testclient verwalten").click();
    await section("Bannen");
    await field("Auch die IP-Adresse sperren").check();
    await submit("Client bannen", "/bans", "POST", 409);
    await expect(page.getByRole("alert")).toContainText("Test-Query");
    assert.equal((await api("/bans")).length, 0);
  });
  await check("a ban with address closes the editor and reports", async () => {
    await button("UI-Testnutzer verwalten").click();
    await section("Bannen");
    await field("Dauer").selectOption({ label: "Dauerhaft" });
    await field("Grund").locator("visible=true").fill("Werbung");
    await field("Auch die IP-Adresse sperren").check();
    await submit("Client bannen", "/bans", "POST");
    const done = page.locator(".notice-done");
    await expect(done).toContainText("UI-Testnutzer ist dauerhaft gebannt.");
    await expect(done).toBeFocused();
    await expect(page.locator(".editor-panel")).toHaveCount(0);
    await expect(row("UI-Testnutzer")).toHaveCount(0);
    assert.equal((await api("/bans")).length, 2);
  });
  await check("somebody who has left can still be banned", async () => {
    await button("Musik-Testclient verwalten").click();
    await section("Kicken");
    await submit("Vom Server kicken", "/clients/12/kick", "POST");
    await expect(page.getByText("Nicht mehr verbunden.")).toBeVisible();
    await expect(page.getByRole("tab")).toHaveCount(0);
    await expect(field("Auch die IP-Adresse sperren")).toHaveCount(0);
    await field("Dauer").selectOption({ label: "1 Stunde" });
    const body = await submit("Client bannen", "/bans", "POST");
    assert.deepEqual(
      [body.uniqueId, body.seconds, body.includeIp],
      ["fixture-bot", 3600, false],
    );
  });
  await check("the ban list joins rules that belong together", async () => {
    await page.getByRole("link", { name: "Zur Bannliste" }).click();
    await expect(page.getByRole("heading", { level: 1 })).toHaveText(
      "Moderation",
    );
    await expect(page.getByText("2 Banns", { exact: true })).toBeVisible();
    const alice = row("UI-Testnutzer");
    await expect(alice).toHaveCount(1);
    await expect(alice).toContainText("Identität");
    await expect(alice).toContainText("IP-Adresse 203.0.113.10");
    await expect(alice).toContainText("Dauerhaft");
    await expect(alice).toContainText("Werbung");
    await field("Banns suchen").fill("203.0.113");
    await expect(row("Musik-Testclient")).toHaveCount(0);
    await field("Banns suchen").fill("");
  });
  for (const width of [1440, 1024, 820, 768, 390, 320])
    await check(`moderation pages fit ${width}px`, async () => {
      await page.setViewportSize({ width, height: 844 });
      await noOverflow("Bannliste");
      await button("Protokoll").click();
      await expect(row("Client gebannt").first()).toBeVisible();
      await noOverflow("Protokoll");
      await button("Bannliste").click();
      await expect(row("Musik-Testclient")).toBeVisible();
    });
  await check("lifting removes every rule of the ban", async () => {
    await page.setViewportSize({ width: 1440, height: 900 });
    await button("Bann für UI-Testnutzer aufheben").click();
    const done = page.locator(".notice-done");
    await expect(done).toHaveText("UI-Testnutzer ist nicht mehr gebannt.");
    await expect(done).toBeFocused();
    await expect(row("UI-Testnutzer")).toHaveCount(0);
    assert.deepEqual(
      (await api("/bans")).map((ban) => ban.nickname),
      ["Musik-Testclient"],
    );
    await button("Bann für Musik-Testclient aufheben").click();
    await expect(
      page.getByRole("heading", { name: "Niemand ist gebannt" }),
    ).toBeVisible();
  });
  await check("the log shows who did what, newest first", async () => {
    await button("Protokoll").click();
    const first = page.getByRole("row").nth(1);
    await expect(first).toContainText("Bann aufgehoben");
    await expect(first).toContainText("Musik-Testclient");
    await expect(first).toContainText("API-Token");
    await field("Protokoll durchsuchen").fill("bitte leiser");
    await expect(row("Client angestupst")).toHaveCount(1);
    await expect(page.getByText(/^1 von \d+ Einträge/)).toBeVisible();
  });
  await check("the client page says when nobody is left", async () => {
    await navigate("Clients");
    await expect(
      page.getByRole("heading", { name: "Keine Clients verbunden" }),
    ).toBeVisible();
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
console.log(`Moderation browser checks passed: ${results.length}`);
