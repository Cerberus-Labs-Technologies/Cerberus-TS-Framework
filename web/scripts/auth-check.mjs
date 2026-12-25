import fs from "node:fs/promises";
import path from "node:path";
import assert from "node:assert/strict";
import { chromium, expect } from "@playwright/test";
const meta = JSON.parse(await fs.readFile(process.argv[2], "utf8"));
assert.equal(
  meta.mode,
  "fixture",
  "Only use an isolated fixture with no existing accounts.",
);
const base = meta.url.replace(/\/$/, ""),
  report = process.argv[3] || "../docs/validation/web-auth-browser.json";
const shots = process.env.CERBERUS_QA_SHOTS || "/private/tmp/cerberus-auth-qa";
const password = "Only a local fixture password!",
  changed = "A new local fixture password!";
const checks = [],
  errors = [];
const browser = await chromium.launch({
  headless: true,
  executablePath: process.env.CERBERUS_BROWSER,
});
const adminContext = await browser.newContext({
  viewport: { width: 1440, height: 1000 },
  locale: "de-DE",
  colorScheme: "dark",
  reducedMotion: "reduce",
});
const guestContext = await browser.newContext({
  viewport: { width: 390, height: 900 },
  locale: "de-DE",
  colorScheme: "dark",
  reducedMotion: "reduce",
});
const otherContext = await browser.newContext({
  viewport: { width: 1024, height: 900 },
  locale: "de-DE",
});
const admin = await adminContext.newPage(),
  guest = await guestContext.newPage(),
  other = await otherContext.newPage();
for (const page of [admin, guest, other])
  page.on("pageerror", (error) => errors.push(error.message));
async function check(name, run) {
  await run();
  checks.push({ name, passed: true });
  console.log("PASS " + name);
}
async function nav(page, name) {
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
async function login(page, username, secret = password) {
  await page.getByLabel("Benutzername", { exact: true }).fill(username);
  await page.getByLabel("Passwort", { exact: true }).fill(secret);
  await page.getByRole("button", { name: "Anmelden", exact: true }).click();
  await expect(page.locator(".app-shell")).toBeVisible();
}
async function shot(page, name) {
  await page.evaluate(() => scrollTo(0, 0));
  await page.screenshot({
    path: path.join(shots, name + ".png"),
    fullPage: true,
  });
}
try {
  await fs.mkdir(shots, { recursive: true });
  await admin.goto(base);
  await check(
    "First administrator is established through the setup form",
    async () => {
      await expect(
        admin.getByRole("heading", {
          name: "Admin-Konto einrichten",
          exact: true,
        }),
      ).toBeVisible();
      await admin
        .getByLabel("Farbschema", { exact: true })
        .selectOption("dark");
      await shot(admin, "setup-dark");
      await admin.getByLabel("Benutzername", { exact: true }).fill("Owner");
      await admin.getByLabel("Passwort", { exact: true }).fill(password);
      await admin
        .getByLabel("Passwort wiederholen", { exact: true })
        .fill(password);
      await admin
        .getByLabel("Einrichtungscode", { exact: true })
        .fill(
          "\u200B Einrichtungscode (15 Minuten gültig): " +
            meta.setup +
            "\uFEFF",
        );
      await admin
        .getByRole("button", { name: "Admin-Konto erstellen", exact: true })
        .click();
      await expect(admin.getByRole("heading", { level: 1 })).toHaveText(
        "Übersicht",
      );
    },
  );
  await check(
    "Reload restores the account and current plugin route without a token",
    async () => {
      await nav(admin, "Musik-Bots");
      await expect(
        admin.locator('[data-plugin-page="music/control"]'),
      ).toHaveAttribute("aria-busy", "false");
      await admin.reload();
      await expect(admin.getByRole("heading", { level: 1 })).toHaveText(
        "Musik-Bots",
      );
      const cookies = await adminContext.cookies();
      const cookie = cookies.find(
        (cookie) => cookie.name === "cerberus_session",
      );
      assert.ok(cookie?.httpOnly);
      assert.equal(cookie.sameSite, "Lax");
      assert.ok(cookie.expires > Date.now() / 1000 + 86400);
      const storage = await admin.evaluate(() => ({
        local: { ...localStorage },
        session: { ...sessionStorage },
        cookies: document.cookie,
      }));
      assert.ok(!JSON.stringify(storage).includes(password));
      assert.ok(!JSON.stringify(storage).includes(cookie.value));
      assert.equal(
        (await admin.request.get(base + "/api/web/status")).status(),
        200,
      );
      assert.equal(
        (
          await admin.request.post(base + "/api/plugins/music/bots", {
            data: { id: "denied", channelId: 1 },
          })
        ).status(),
        403,
      );
    },
  );
  await guest.goto(base);
  await check("Public registration waits for admin approval", async () => {
    await guest
      .getByRole("button", {
        name: "Noch kein Konto? Registrieren",
        exact: true,
      })
      .click();
    await guest.getByLabel("Benutzername", { exact: true }).fill("Listener");
    await guest.getByLabel("Passwort", { exact: true }).fill(password);
    await guest
      .getByLabel("Passwort wiederholen", { exact: true })
      .fill(password);
    await guest
      .getByRole("button", { name: "Registrieren", exact: true })
      .click();
    await expect(guest.getByRole("status")).toContainText("Administrator");
    await guest.getByLabel("Passwort", { exact: true }).fill(password);
    await guest.getByRole("button", { name: "Anmelden", exact: true }).click();
    await expect(guest.getByRole("alert")).toContainText("Freigabe");
  });
  await nav(admin, "Benutzer & Konto");
  await check(
    "Administrator approves the new user with limited music rights",
    async () => {
      const user = admin.getByRole("article", {
        name: "Benutzer Listener",
        exact: true,
      });
      await expect(user).toBeVisible();
      await user
        .getByLabel("Rolle für Listener", { exact: true })
        .selectOption("MUSIC");
      await user
        .getByLabel("Status für Listener", { exact: true })
        .selectOption("ACTIVE");
      await user
        .getByRole("button", { name: "Speichern", exact: true })
        .click();
      await expect(admin.getByRole("status")).toContainText(
        "Benutzer gespeichert.",
      );
      await login(guest, "Listener");
      await nav(guest, "Musik-Bots");
      const session = await (
        await guest.request.get(base + "/api/auth/session")
      ).json();
      assert.equal(
        (
          await guest.request.post(base + "/api/web/plugins/upload", {
            headers: { "X-CSRF-Token": session.csrfToken },
            data: {},
          })
        ).status(),
        403,
      );
      assert.equal(
        (await guest.request.get(base + "/api/auth/users")).status(),
        403,
      );
    },
  );
  await check(
    "Cookie-authenticated music actions work through the plugin UI",
    async () => {
      const form = guest.locator("#music-create");
      await form.locator("[name=id]").fill("userbot");
      await form
        .getByRole("button", { name: "Bot verbinden", exact: true })
        .click();
      await expect(guest.locator("#music-notice")).toHaveText(
        "Musik-Bot verbunden.",
      );
      await guest.reload();
      await expect(guest.locator("#music-bots")).toContainText("userbot");
    },
  );
  await check(
    "Overview offers music controls only to roles that may use them",
    async () => {
      const page = await guestContext.newPage();
      let role = "MUSIC";
      await page.route("**/api/auth/session", async (route) => {
        const response = await route.fetch();
        const session = await response.json();
        session.user.role = role;
        await route.fulfill({ response, json: session });
      });
      await page.route("**/api/web/music", (route) =>
        route.fulfill({
          json: [
            {
              id: "radio",
              connected: true,
              current: "a.wav",
              queued: [],
              paused: false,
              volume: 50,
              error: null,
              metadata: { title: "Ein sehr langer Titel ".repeat(8) },
              phase: "PLAYING",
            },
          ],
        }),
      );
      await page.goto(base);
      const bot = page.getByRole("article", { name: "Musik-Bot radio" });
      await expect(
        bot.getByRole("button", { name: "Pausieren" }),
      ).toBeVisible();
      role = "VIEWER";
      await page.reload();
      await expect(bot).toContainText("Ein sehr langer Titel");
      await expect(bot.getByRole("button")).toHaveCount(0);
      await page.setViewportSize({ width: 320, height: 640 });
      assert.ok(
        await page.evaluate(
          () => document.documentElement.scrollWidth <= innerWidth,
        ),
      );
      await page.close();
    },
  );
  await check("Moderation is offered to administrators only", async () => {
    await expect(
      admin.getByRole("link", { name: "Moderation", exact: true }),
    ).toHaveCount(1);
    await expect(
      guest.getByRole("link", { name: "Moderation", exact: true }),
    ).toHaveCount(0);
    await nav(guest, "Clients");
    await expect(
      guest.getByRole("cell", { name: "UI-Testnutzer" }),
    ).toBeVisible();
    await expect(guest.getByRole("button", { name: /verwalten$/ })).toHaveCount(
      0,
    );
    for (const path of ["/api/web/bans", "/api/web/audit"])
      assert.equal((await guest.request.get(base + path)).status(), 403);
    await guest.goto(base + "/#/moderation");
    await expect(guest.getByRole("heading", { level: 1 })).toHaveText(
      "Seite nicht gefunden",
    );
  });
  await check(
    "Account and registration forms fit mobile tablet and desktop in both themes",
    async () => {
      for (const width of [1440, 768, 390, 320]) {
        await admin.setViewportSize({ width, height: 1000 });
        assert.ok(
          await admin.evaluate(
            () => document.documentElement.scrollWidth <= innerWidth + 1,
          ),
          "Account overflow " + width,
        );
        if (width === 1440 || width === 390)
          await shot(admin, "accounts-dark-" + width);
      }
      await admin.setViewportSize({ width: 1440, height: 1000 });
      await other.goto(base);
      await other
        .getByLabel("Farbschema", { exact: true })
        .selectOption("light");
      await shot(other, "login-light");
      for (const width of [390, 320]) {
        await other.setViewportSize({ width, height: 900 });
        assert.ok(
          await other.evaluate(
            () => document.documentElement.scrollWidth <= innerWidth + 1,
          ),
        );
      }
    },
  );
  await check(
    "Password change replaces the current session and revokes another device",
    async () => {
      await login(other, "Owner");
      await admin
        .getByLabel("Aktuelles Passwort", { exact: true })
        .fill(password);
      await admin.getByLabel("Neues Passwort", { exact: true }).fill(changed);
      await admin
        .getByLabel("Neues Passwort wiederholen", { exact: true })
        .fill(changed);
      await admin
        .getByRole("button", { name: "Passwort ändern", exact: true })
        .click();
      await expect(admin.getByRole("status")).toContainText(
        "Passwort geändert.",
      );
      assert.equal(
        (await other.request.get(base + "/api/auth/session")).status(),
        401,
      );
      await admin.reload();
      await expect(admin.getByRole("heading", { level: 1 })).toHaveText(
        "Benutzer & Konto",
      );
    },
  );
  await check("Disabling a user terminates its active UI session", async () => {
    const user = admin.getByRole("article", {
      name: "Benutzer Listener",
      exact: true,
    });
    await user
      .getByLabel("Status für Listener", { exact: true })
      .selectOption("DISABLED");
    await user.getByRole("button", { name: "Speichern", exact: true }).click();
    await expect(
      guest.getByRole("heading", { name: "Am Bot anmelden", exact: true }),
    ).toBeVisible({ timeout: 15000 });
    assert.equal(
      (await guest.request.get(base + "/api/auth/session")).status(),
      401,
    );
  });
  await check("The change log names the account behind a change", async () => {
    await nav(admin, "Moderation");
    await admin.getByRole("button", { name: "Protokoll", exact: true }).click();
    const latest = admin.getByRole("row").nth(1);
    await expect(latest).toContainText("Web-Konto geändert");
    await expect(latest).toContainText("Listener, Rolle");
    await expect(latest.getByRole("cell").nth(1)).toHaveText("Owner");
  });
  await check(
    "Logout clears the session and a reload stays logged out",
    async () => {
      await admin
        .getByRole("button", { name: "Vom Webinterface abmelden", exact: true })
        .click();
      await expect(
        admin.getByRole("heading", { name: "Am Bot anmelden", exact: true }),
      ).toBeVisible();
      await admin.reload();
      await expect(
        admin.getByRole("heading", { name: "Am Bot anmelden", exact: true }),
      ).toBeVisible();
      assert.ok(
        !(await adminContext.cookies()).some(
          (cookie) => cookie.name === "cerberus_session",
        ),
      );
    },
  );
  assert.deepEqual(errors, []);
  await fs.writeFile(
    report,
    JSON.stringify(
      { mode: "isolated-framework-fixture", checks, browserErrors: errors },
      null,
      2,
    ) + "\n",
  );
} catch (error) {
  await shot(admin, "auth-failure");
  throw error;
} finally {
  await browser.close();
}
