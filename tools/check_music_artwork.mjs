// Requires a fresh tools/WebPreview.java fixture; all voice clients are simulated.
import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
const require = createRequire(new URL('../web/package.json', import.meta.url));
const testing = require('@playwright/test');
const expect = testing.expect.configure({ timeout: 15000 });
const meta = JSON.parse(await fs.readFile(process.argv[2], 'utf8'));
assert.equal(meta.mode, 'fixture');
const output = process.argv[3] || '/private/tmp/cerberus-artwork-qa';
await fs.mkdir(output, { recursive: true });
const browser = await testing.chromium.launch({ headless: true, executablePath: process.env.CERBERUS_BROWSER });
const page = await browser.newPage({ viewport: { width: 1440, height: 1100 }, locale: 'de-DE' });
const checks = [], errors = [];
let csrf;
page.on('pageerror', e => errors.push(e.message));
async function check(name, run) { await run(); checks.push(name); console.log('PASS ' + name); }
async function request(url, method = 'GET', data) {
  const response = await page.request.fetch(meta.url + 'api/plugins/music' + url, { method, data, headers: { 'X-Cerberus-Client': 'web', 'X-CSRF-Token': csrf || '' } });
  assert.ok(response.ok(), `${method} ${url}: HTTP ${response.status()}`);
  return response.status() === 204 ? null : response.json();
}
let mode = 'avatar', hideSecondAvatar = false, delayed = false, observed, release;
let avatarReads = 0;
try {
  const headers = { 'X-Cerberus-Client': 'web' };
  const registration = await page.request.post(meta.url + 'api/auth/register', {
    headers, data: { username: 'ArtworkOwner', password: 'Local artwork fixture only!', setupCode: meta.setup },
  });
  assert.ok([201, 409].includes(registration.status()));
  const login = await page.request.post(meta.url + 'api/auth/login', {
    headers, data: { username: 'ArtworkOwner', password: 'Local artwork fixture only!', remember: true },
  });
  assert.equal(login.status(), 200);
  csrf = (await login.json()).csrfToken;
  await request('/bots', 'POST', { id: 'radio', nickname: 'Radio A', channelId: 1 });
  await request('/bots', 'POST', { id: 'second', nickname: 'Radio B', channelId: 1 });
  await expect.poll(async () => (await request('/bots')).every(b => b.avatarRevision)).toBe(true);
  const firstAvatar = await request('/bots/radio/avatar');
  const waiting = new Promise(resolve => { release = resolve; });
  const seen = new Promise(resolve => { observed = resolve; });
  await page.route('**/api/plugins/music/bots/radio/avatar', async route => {
    avatarReads++;
    if (!delayed) return route.continue();
    observed();
    await waiting;
    await route.fulfill({ json: firstAvatar }).catch(() => {}); // Selection may already have aborted the request.
  });
  // Only metadata is changed by this fixture: image bytes and avatar API use the real implementation.
  await page.route('**/api/plugins/music/bots', async route => {
    if (route.request().method() !== 'GET') return route.continue();
    const response = await route.fetch();
    const bots = await response.json();
    for (const bot of bots) {
      if (bot.id === 'radio') {
        if (mode === 'cover' || mode === 'broken') bot.metadata = {
          title: 'Fixture cover', artworkUrl: `https://covers.example.invalid/${mode}.png`,
        };
        if (delayed) bot.avatarRevision = 'new-fixture-revision';
      }
      if (bot.id === 'second' && hideSecondAvatar) bot.avatarRevision = null;
    }
    await route.fulfill({ response, json: bots });
  });
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a0yYAAAAASUVORK5CYII=', 'base64');
  await page.route('https://covers.example.invalid/**', route => route.request().url().endsWith('/broken.png')
    ? route.abort() : route.fulfill({ contentType: 'image/png', body: png }));
  await page.goto(meta.url + '#/plugins/music/control');
  const image = page.locator('#music-artwork'), record = page.locator('.audio-player .music-disc');
  await check('Radio without a cover displays the actual uploaded avatar instead of the record', async () => {
    await expect(image).toBeVisible();
    await expect(image).toHaveAttribute('data-kind', 'avatar');
    await expect(image).toHaveAttribute('alt', 'Avatar von Radio A');
    await expect.poll(() => image.evaluate(e => e.naturalWidth)).toBe(300);
    assert.equal(await image.getAttribute('src'), firstAvatar.dataUrl);
    await expect(record).toBeHidden();
    await page.getByLabel('Farbschema', { exact: true }).selectOption('dark');
    await page.screenshot({ path: path.join(output, 'avatar-desktop-dark.png'), fullPage: true });
  });
  await check('Unchanged avatar revisions do not fetch image data on every status poll', async () => {
    const reads = avatarReads;
    for (let i = 0; i < 2; i++) await page.waitForResponse(r => r.url().endsWith('/api/plugins/music/bots') && r.request().method() === 'GET');
    assert.equal(avatarReads, reads);
  });
  await check('Available cover takes priority over the avatar', async () => {
    mode = 'cover';
    await expect(image).toHaveAttribute('data-kind', 'cover');
    await expect.poll(() => image.evaluate(e => e.naturalWidth)).toBe(1);
    await expect(record).toBeHidden();
  });
  await check('Broken cover falls back to the avatar and remains usable on mobile', async () => {
    mode = 'broken';
    await expect(image).toHaveAttribute('data-kind', 'avatar');
    await expect.poll(() => image.evaluate(e => e.naturalWidth)).toBe(300);
    await page.setViewportSize({ width: 390, height: 844 });
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1));
    await page.screenshot({ path: path.join(output, 'avatar-mobile-dark.png'), fullPage: true });
  });
  await check('Late avatar response cannot overwrite a newly selected bot', async () => {
    mode = 'avatar'; delayed = true;
    await seen;
    await page.locator('#music-bots button').filter({ hasText: 'second' }).click();
    await expect(image).toHaveAttribute('alt', 'Avatar von Radio B');
    release();
    await page.waitForResponse(r => r.url().endsWith('/api/plugins/music/bots') && r.request().method() === 'GET');
    await expect(image).toHaveAttribute('alt', 'Avatar von Radio B');
    await expect(record).toBeHidden();
  });
  await check('Missing cover and avatar show the record without a broken image', async () => {
    hideSecondAvatar = true;
    await expect(image).toBeHidden();
    await expect(record).toBeVisible();
    assert.equal(await image.getAttribute('src'), null);
    assert.deepEqual(errors, []);
  });
  await fs.writeFile(path.join(output, 'checks.json'), JSON.stringify({ fixture: true, checks, browserErrors: errors }, null, 2));
} finally {
  release?.();
  for (const id of ['radio', 'second']) await request('/bots/' + id, 'DELETE').catch(() => {});
  await browser.close();
}
