// Run against a fresh tools/WebPreview.java fixture; no real TeamSpeak connections.
import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
const require = createRequire(new URL('../web/package.json', import.meta.url));
const { chromium, expect } = require('@playwright/test');
const meta = JSON.parse(await fs.readFile(process.argv[2], 'utf8'));
assert.equal(meta.mode, 'fixture');
const output = process.argv[3] || '/private/tmp/cerberus-external-music-qa';
await fs.mkdir(output, { recursive: true });
const browser = await chromium.launch({ headless: true, executablePath: process.env.CERBERUS_BROWSER });
const page = await browser.newPage({ viewport: { width: 1440, height: 1100 }, locale: 'de-DE' });
const errors = [], checks = [];
page.on('pageerror', e => errors.push(e.message));
async function check(name, run) { await run(); checks.push(name); console.log('PASS ' + name); }
async function bots() {
  const response = await page.request.get(meta.url + 'api/plugins/music/bots');
  assert.equal(response.status(), 200);
  return response.json();
}
async function submit(form, run) {
  const response = page.waitForResponse(r => r.url().includes('/api/plugins/music/') && r.request().method() === 'POST');
  await run();
  const result = await response;
  assert.equal(result.status(), 200, await result.text());
  await expect(page.locator('[data-plugin-page="music/control"]')).toHaveAttribute('aria-busy', 'false');
  return result.request().postDataJSON();
}
try {
  const registered = await page.request.post(meta.url + 'api/auth/register', {
    headers: { 'X-Cerberus-Client': 'web' },
    data: { username: 'MusicOwner', password: 'Local fixture password only!', setupCode: meta.setup },
  });
  assert.equal(registered.status(), 201);
  assert.equal((await page.request.post(meta.url + 'api/auth/login', {
    headers: { 'X-Cerberus-Client': 'web' },
    data: { username: 'MusicOwner', password: 'Local fixture password only!', remember: true },
  })).status(), 200);
  await page.goto(meta.url);
  await page.getByRole('navigation', { name: 'Hauptnavigation' }).getByRole('link', { name: 'Musik-Bots', exact: true }).click();
  const form = page.locator('#music-create');
  await check('External fields are conditional and submit the selected voice target', async () => {
    await expect(form.locator('[data-external-create]')).toBeHidden();
    await form.locator('[name="target"]').selectOption('external');
    await expect(form.locator('[data-main-create]')).toBeHidden();
    await expect(form.locator('[name="channelId"]')).toBeDisabled();
    await form.locator('[name="id"]').fill('remote');
    await form.locator('[name="nickname"]').fill('External Radio');
    await form.locator('[name="serverHost"]').fill('ts.example.org');
    await form.locator('[name="serverPort"]').fill('10089');
    await form.locator('[name="serverPassword"]').fill('fixture-server-secret');
    await form.locator('[name="permanent"]').selectOption('true');
    const body = await submit(form, () => form.getByRole('button', { name: 'Bot verbinden', exact: true }).click());
    assert.deepEqual(body.externalServer, { host: 'ts.example.org', port: 10089, password: 'fixture-server-secret' });
    assert.equal(body.channelId, 0); assert.equal(body.permanent, true);
    await expect(form.locator('[name="serverPassword"]')).toHaveValue('');
    const status = (await bots())[0];
    assert.equal(status.external, true); assert.equal(status.server.host, 'ts.example.org');
    assert.equal(JSON.stringify(status).includes('fixture-server-secret'), false);
    await expect(page.locator('#music-bots')).toContainText('Extern');
  });
  await page.locator('#music-connection-title').click();
  const move = page.locator('#music-move-form');
  await check('External move uses manual remote channel IDs and preserves unsaved input during polling', async () => {
    await expect(page.locator('#music-client')).toContainText('ts.example.org:10089');
    await expect(move.locator('[data-main-move]')).toBeHidden();
    await expect(move.locator('[name="channelId"]')).toBeDisabled();
    await move.locator('[name="externalChannelId"]').fill('42');
    await move.locator('[name="channelPassword"]').fill('fixture-channel-secret');
    await page.waitForResponse(r => r.url().endsWith('/api/plugins/music/bots') && r.request().method() === 'GET');
    await expect(move.locator('[name="externalChannelId"]')).toHaveValue('42');
    const body = await submit(move, () => move.getByRole('button', { name: 'In Channel verschieben' }).click());
    assert.equal(body.channelId, 42);
    assert.equal((await bots())[0].channelId, 42);
    await expect(move.locator('[name="channelPassword"]')).toHaveValue('');
  });
  await check('Switching back to the main server sends no external credentials', async () => {
    await page.locator('#music-create-details summary').click();
    await form.locator('[name="target"]').selectOption('main');
    await expect(form.locator('[data-external-create]')).toBeHidden();
    await expect(form.locator('[name="serverHost"]')).toBeDisabled();
    await expect(form.locator('[name="channelId"]')).toBeEnabled();
    await form.locator('[name="id"]').fill('local');
    await form.locator('[name="nickname"]').fill('Local Radio');
    const body = await submit(form, () => form.getByRole('button', { name: 'Bot verbinden', exact: true }).click());
    assert.equal(body.externalServer, null); assert.ok(body.channelId > 0);
    await expect(move.locator('[data-external-move]')).toBeHidden();
    await expect(move.locator('[name="channelId"]')).toBeEnabled();
    assert.equal((await bots()).find(b => b.id === 'local').external, false);
  });
  await check('External form works in dark mode on desktop and mobile without horizontal overflow', async () => {
    await page.getByLabel('Farbschema', { exact: true }).selectOption('dark');
    await page.locator('#music-create-details summary').click();
    await form.locator('[name="target"]').selectOption('external');
    await page.screenshot({ path: path.join(output, 'external-desktop-dark.png'), fullPage: true });
    await page.setViewportSize({ width: 390, height: 844 });
    await expect(form.locator('[name="serverHost"]')).toBeVisible();
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1));
    await page.screenshot({ path: path.join(output, 'external-mobile-dark.png'), fullPage: true });
    await page.getByLabel('Farbschema', { exact: true }).selectOption('light');
    await page.screenshot({ path: path.join(output, 'external-mobile-light.png'), fullPage: true });
  });
  await check('Reload keeps the login and renders the external destination', async () => {
    await page.reload();
    await expect(page.locator('#music-bots')).toContainText('remote');
    await expect(page.locator('#music-client')).toContainText('ts.example.org:10089');
    assert.deepEqual(errors, []);
  });
  await fs.writeFile(path.join(output, 'checks.json'), JSON.stringify({ fixture: true, checks, browserErrors: errors }, null, 2));
} finally {
  for (const id of ['local', 'remote']) await page.request.delete(meta.url + 'api/plugins/music/bots/' + id).catch(() => {});
  await browser.close();
}
