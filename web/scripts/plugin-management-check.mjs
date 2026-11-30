import fs from "node:fs/promises";
import path from "node:path";
import assert from "node:assert/strict";
import { chromium, expect } from "@playwright/test";
const meta = JSON.parse(await fs.readFile(process.argv[2], "utf8"));
if (meta.mode !== "fixture") throw new Error("Use isolated fixture only");
const fixtures = process.argv[3],
  base = meta.url.replace(/\/$/, ""),
  checks = [],
  errors = [];
const browser = await chromium.launch({
  headless: true,
  executablePath: process.env.CERBERUS_BROWSER,
  args: ["--use-angle=swiftshader", "--enable-unsafe-swiftshader"],
});
const page = await browser.newPage({
  viewport: { width: 1440, height: 1000 },
  locale: "de-DE",
  reducedMotion: "reduce",
});
page.on("pageerror", (e) => errors.push(e.message));
const clean = (message) =>
  String(message)
    .replaceAll(meta.admin, "[token]")
    .replaceAll(meta.read, "[token]");
async function check(name, work) {
  try {
    await work();
    checks.push({ name, passed: true });
    console.log("PASS " + name);
  } catch (e) {
    checks.push({ name, passed: false, error: clean(e.message) });
    throw new Error(clean(e.message));
  }
}
async function api(endpoint, method = "GET") {
  return fetch(base + endpoint, {
    method,
    headers: { Authorization: "Bearer " + meta.admin },
  });
}
async function plugins() {
  const response = await api("/api/web/plugins");
  assert.ok(response.ok);
  return response.json();
}
async function login(token = meta.admin) {
  await page.locator(".auth-legacy > summary").waitFor();
  if (await page.locator(".auth-legacy:not([open]) > summary").isVisible()) await page.locator(".auth-legacy > summary").click();
  await page.getByLabel("Zugriffstoken", { exact: true }).fill(token);
  await page
    .getByRole("button", { name: "Mit Token anmelden", exact: true })
    .click();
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
}
const card = (id) =>
  page.getByRole("article", { name: "Plugin " + id, exact: true });
async function upload(version) {
  await page
    .getByLabel("Plugin-JAR", { exact: true })
    .setInputFiles(
      path.join(
        fixtures,
        version,
        version === "broken" ? "broken.jar" : "pluginqa.jar",
      ),
    );
  await page
    .getByRole("button", { name: "Hochladen & aktivieren", exact: true })
    .click();
}
try {
  for (const id of ["pluginqa", "broken"])
    await api("/api/web/plugins/" + id, "DELETE");
  await page.goto(base);
  await login();
  await navigate("Plugins");
  await check("installed plugins show actual lifecycle state", async () => {
    await expect(card("welcome")).toContainText("Aktiv");
    await expect(card("music")).toContainText("Aktiv");
  });
  await check(
    "upload immediately loads an actual plugin JAR without restarting",
    async () => {
      await upload("v1");
      await expect(
        page
          .getByRole("status")
          .filter({ hasText: "Plugin hinzugefügt und direkt aktiviert." }),
      ).toBeVisible({ timeout: 15000 });
      await expect(card("pluginqa")).toContainText("Aktiv");
      assert.equal(
        (await (await api("/api/plugins/pluginqa/probe")).json()).version,
        "1",
      );
    },
  );
  await check("new plugin page appears and runs immediately", async () => {
    await card("pluginqa")
      .getByRole("link", { name: "Plugin-Test öffnen", exact: true })
      .click();
    await expect(
      page.locator('[data-plugin-page="pluginqa/probe"]'),
    ).toHaveText("Plugin direkt geladen");
    await navigate("Plugins");
  });
  await check(
    "deactivate unregisters routes and navigation then activate restores them",
    async () => {
      await card("pluginqa")
        .getByRole("button", { name: "Deaktivieren", exact: true })
        .click();
      await expect(card("pluginqa")).toContainText("Deaktiviert");
      assert.equal((await api("/api/plugins/pluginqa/probe")).status, 404);
      await expect(
        page
          .getByRole("navigation", { name: "Hauptnavigation" })
          .getByRole("link", { name: "Plugin-Test", exact: true }),
      ).toHaveCount(0);
      await card("pluginqa")
        .getByRole("button", { name: "Aktivieren", exact: true })
        .click();
      await expect(
        card("pluginqa").getByRole("button", {
          name: "Deaktivieren",
          exact: true,
        }),
      ).toBeVisible();
      assert.equal((await api("/api/plugins/pluginqa/probe")).status, 200);
    },
  );
  await check(
    "polling preserves selected upload and activation preference",
    async () => {
      await page
        .getByLabel("Plugin-JAR", { exact: true })
        .setInputFiles(path.join(fixtures, "v2", "pluginqa.jar"));
      await page
        .getByLabel("Nach dem Upload direkt aktivieren", { exact: true })
        .uncheck();
      await page.waitForTimeout(6500);
      assert.equal(
        await page
          .getByLabel("Plugin-JAR", { exact: true })
          .evaluate((el) => el.files[0].name),
        "pluginqa.jar",
      );
      await expect(
        page.getByLabel("Nach dem Upload direkt aktivieren", { exact: true }),
      ).not.toBeChecked();
      await page
        .getByLabel("Nach dem Upload direkt aktivieren", { exact: true })
        .check();
      await page.getByLabel("Plugin-JAR", { exact: true }).setInputFiles([]);
    },
  );
  for (const width of [1440, 1024, 768, 390, 320])
    await check(`plugin management fits ${width}px`, async () => {
      await page.setViewportSize({ width, height: 1000 });
      assert.ok(
        await page.evaluate(
          () => document.documentElement.scrollWidth <= innerWidth + 1,
        ),
      );
      assert.deepEqual(
        await page
          .locator(".plugin-actions button")
          .evaluateAll((elements) =>
            elements
              .filter((e) => e.getBoundingClientRect().height < 43.5)
              .map((e) => e.textContent),
          ),
        [],
      );
      await fs.mkdir("shots", { recursive: true });
      await page.screenshot({
        path: `shots/plugin-management-${width}.png`,
        fullPage: true,
      });
    });
  await page.setViewportSize({ width: 1440, height: 1000 });
  await check(
    "deletion requires confirmation and can be cancelled",
    async () => {
      await card("pluginqa")
        .getByRole("button", { name: "Löschen", exact: true })
        .click();
      await card("pluginqa")
        .getByRole("button", { name: "Abbrechen", exact: true })
        .click();
      assert.ok(
        (await plugins()).some((p) => p.id === "pluginqa" && p.enabled),
      );
    },
  );
  await check(
    "confirmed deletion removes the JAR and running plugin",
    async () => {
      await card("pluginqa")
        .getByRole("button", { name: "Löschen", exact: true })
        .click();
      await card("pluginqa")
        .getByRole("button", { name: "Endgültig löschen", exact: true })
        .click();
      await expect(card("pluginqa")).toHaveCount(0);
      assert.equal((await api("/api/plugins/pluginqa/probe")).status, 404);
    },
  );
  await check(
    "re-upload after deletion runs replacement class version",
    async () => {
      await upload("v2");
      await expect(card("pluginqa")).toContainText("v2");
      await expect(
        card("pluginqa").getByRole("button", {
          name: "Deaktivieren",
          exact: true,
        }),
      ).toBeVisible();
      assert.equal(
        (await (await api("/api/plugins/pluginqa/probe")).json()).version,
        "2",
      );
    },
  );
  await check(
    "failed activation is visible and other plugins keep running",
    async () => {
      await upload("broken");
      await expect(card("broken")).toContainText("Fehler");
      await expect(
        page.locator('.plugin-management > [role="alert"]'),
      ).toContainText("Plugin installiert.");
      assert.equal((await api("/api/plugins/pluginqa/probe")).status, 200);
      assert.equal((await api("/api/plugins/broken/probe")).status, 404);
      assert.ok(
        !(await page.locator(".plugin-management").textContent()).includes(
          "SECRET",
        ),
      );
    },
  );
  await check(
    "read-only tokens cannot disable upload or delete plugins",
    async () => {
      await page
        .getByRole("button", { name: "Vom Webinterface abmelden", exact: true })
        .click();
      await login(meta.read);
      await navigate("Plugins");
      await card("pluginqa")
        .getByRole("button", { name: "Deaktivieren", exact: true })
        .click();
      await expect(
        page.locator('.plugin-management > [role="alert"]'),
      ).toContainText("nicht berechtigt");
      assert.ok(
        (await plugins()).some((p) => p.id === "pluginqa" && p.enabled),
      );
      await upload("v1");
      await expect(
        page.locator('.plugin-management > [role="alert"]'),
      ).toContainText("nicht berechtigt");
      await card("pluginqa")
        .getByRole("button", { name: "Löschen", exact: true })
        .click();
      await card("pluginqa")
        .getByRole("button", { name: "Endgültig löschen", exact: true })
        .click();
      await expect(
        page.locator('.plugin-management > [role="alert"]'),
      ).toContainText("nicht berechtigt");
      assert.ok(
        (await plugins()).some((p) => p.id === "pluginqa" && p.enabled),
      );
    },
  );
  await check("no uncaught browser exceptions", async () =>
    assert.deepEqual(errors, []),
  );
} finally {
  for (const id of ["pluginqa", "broken"])
    await api("/api/web/plugins/" + id, "DELETE").catch(() => {});
  await browser.close();
  await fs.writeFile(
    process.argv[4] || "../docs/validation/plugin-management-browser.json",
    JSON.stringify(
      { mode: "isolated-real-plugin-jars", checks, errors },
      null,
      2,
    ) + "\n",
  );
}
