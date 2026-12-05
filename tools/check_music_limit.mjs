// Run only against a fresh tools/WebPreview.java fixture; no real TeamSpeak connections.
import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
const require = createRequire(new URL('../web/package.json', import.meta.url));
const { chromium, expect } = require('@playwright/test');
const meta = JSON.parse(await fs.readFile(process.argv[2], 'utf8'));
assert.equal(meta.mode, 'fixture');
const output = process.argv[3] || '/private/tmp/cerberus-limit-qa';
await fs.mkdir(output, { recursive: true });
const browser = await chromium.launch({ headless: true, executablePath: process.env.CERBERUS_BROWSER });
const context = await browser.newContext({ viewport: { width: 1440, height: 1100 }, locale: 'de-DE', colorScheme: 'dark' });
const page = await context.newPage();
const checks = [], errors = [];
page.on('pageerror', e => errors.push(e.message));
const password = 'Local fixture password only!';
let csrf;
async function check(name, run) { await run(); checks.push({name, passed: true}); console.log('PASS ' + name); }
async function api(url, data, method = data ? 'POST' : 'GET') {
  const response = await page.request.fetch(meta.url + url, { method, ...(data ? {data} : {}), headers: {'X-Cerberus-Client':'web', ...(csrf ? {'X-CSRF-Token': csrf} : {})} });
  assert.ok(response.ok(), url + ': HTTP ' + response.status());
  return response.status() === 204 ? undefined : response.json();
}
const limits = () => api('api/web/music/settings');
const media = (url, data, method) => api('api/plugins/music'+url, data, method);
const field = page.getByLabel('Maximale Anzahl der Musikbots', {exact:true});
const save = page.getByRole('button', {name:'Limit speichern', exact:true});
const panel = page.getByRole('region', {name:'Musik-Bot-Limit', exact:true});
async function nav(target = page) {
  const toggle = target.getByRole('button', {name:'Navigation öffnen', exact:true});
  if(await toggle.isVisible()) await toggle.click();
  await target.getByRole('navigation', {name:'Hauptnavigation'}).getByRole('link',{name:'Musik-Bots',exact:true}).click();
  await expect(target.locator('[data-plugin-page="music/control"]')).toHaveAttribute('aria-busy','false');
}
async function setLimit(value) {
  await field.fill(String(value));
  const response = page.waitForResponse(r => r.url().endsWith('/api/web/music/settings') && r.request().method() === 'PUT');
  await save.click();
  const result = await response;
  assert.equal(result.status(), 200);
  assert.equal(result.request().headers()['x-csrf-token'], csrf);
  await expect(panel).toContainText('Aktuelles Limit: '+value);
  await expect(panel).toContainText('gespeichert und sofort angewendet');
}
try {
  await api('api/auth/register',{username:'LimitOwner',password,setupCode:meta.setup});
  csrf = (await api('api/auth/login',{username:'LimitOwner',password,remember:true})).csrfToken;
  await page.goto(meta.url); await nav();
  await check('Current startup limit is shown and invalid or unchanged input cannot be saved',async()=>{
    await expect(field).toHaveValue('4');
    await expect(save).toBeDisabled();
    for (const value of ['0','33','2.5','']) { await field.fill(value); await expect(save).toBeDisabled(); }
    assert.equal((await limits()).maxBots,4);
  });
  await check('Polling preserves the draft and keyboard focus',async()=>{
    await field.fill('8'); await field.focus();
    await page.waitForResponse(r=>r.url().endsWith('/api/web/music/settings')&&r.request().method()==='GET');
    await expect(field).toHaveValue('8');await expect(field).toBeFocused();
  });
  await check('Save persists immediately with cookie CSRF and survives a page reload',async()=>{
    await setLimit(8);
    assert.equal(JSON.parse(await fs.readFile(path.join(meta.data,'music/settings.json'),'utf8')).maxBots,8);
    await page.reload();await expect(field).toHaveValue('8');
  });
  await check('Lowering preserves permanent local and external bots and blocks new connections',async()=>{
    await media('/bots',{id:'local',channelId:2,permanent:true});
    await media('/bots',{id:'remote',channelId:0,permanent:true,externalServer:{host:'ts.example.org'}});
    await setLimit(1);
    await expect(panel).toContainText('Belegte Plätze: 2');
    await expect(panel).toContainText('Das Limit ist überschritten');
    assert.equal((await media('/bots')).filter(bot=>bot.connected).length,2);
    const denied=await page.request.post(meta.url+'api/plugins/music/bots',{headers:{'X-CSRF-Token':csrf},data:{id:'blocked',channelId:2}});
    assert.equal(denied.status(),409);
    const reconnect=await page.request.post(meta.url+'api/plugins/music/bots/local/actions',{headers:{'X-CSRF-Token':csrf},data:{action:'connect'}});
    assert.equal(reconnect.status(),409);
    assert.equal((await media('/bots')).filter(bot=>bot.connected).length,2);
  });
  await check('A failed disk write preserves the active limit and input; retry succeeds',async()=>{
    const settings=path.join(meta.data,'music/settings.json');
    await fs.rename(settings,settings+'.backup');await fs.mkdir(settings);
    try {
      await field.fill('3');
      const response=page.waitForResponse(r=>r.url().endsWith('/api/web/music/settings')&&r.request().method()==='PUT');
      await save.click();assert.equal((await response).status(),500);
      await expect(panel.getByRole('alert')).toContainText('konnte nicht gespeichert');
      await expect(field).toHaveValue('3');assert.equal((await limits()).maxBots,1);
    } finally {await fs.rmdir(settings);await fs.rename(settings+'.backup',settings);}
    await setLimit(3);await media('/bots',{id:'third',channelId:2});
    assert.equal((await media('/bots')).length,3);
  });
  await check('Desktop and mobile views fit in light and dark modes',async()=>{
    await expect(page.locator('#music-bots button')).toHaveCount(3);
    await expect(panel).toContainText('Belegte Plätze: 3');
    await page.getByRole('heading',{name:'Musik-Bots',exact:true}).click();
    for(const theme of ['dark','light']) {
      await page.getByLabel('Farbschema',{exact:true}).selectOption(theme);
      for(const width of [1440,390,320]) {
        await page.setViewportSize({width,height:width<600?900:1100});
        assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'overflow at '+width);
        await expect(field).toBeVisible();await expect(save).toBeVisible();
        if(width!==320) await page.screenshot({path:path.join(output,`music-limit-${theme}-${width}.png`),fullPage:true});
      }
    }
  });
  await check('MUSIC and VIEWER accounts see the limit but cannot change it',async()=>{
    await api('api/auth/register',{username:'LimitMember',password});
    const member=(await api('api/auth/users')).find(user=>user.username==='LimitMember');
    for(const role of ['MUSIC','VIEWER']) {
      await api('api/auth/users/'+member.id,{role,status:'ACTIVE'},'PUT');
      const memberContext=await browser.newContext({viewport:{width:1440,height:1000}});
      try {
        const response=await memberContext.request.post(meta.url+'api/auth/login',{headers:{'X-Cerberus-Client':'web'},data:{username:'LimitMember',password}});
        assert.equal(response.status(),200);const login=await response.json();
        const memberPage=await memberContext.newPage();await memberPage.goto(meta.url);await nav(memberPage);
        const memberPanel=memberPage.getByRole('region',{name:'Musik-Bot-Limit'});
        await expect(memberPanel).toContainText('Aktuelles Limit: 3');
        await expect(memberPanel).toContainText('Nur Administratoren');
        await expect(memberPage.getByLabel('Maximale Anzahl der Musikbots',{exact:true})).toHaveCount(0);
        const denied=await memberContext.request.put(meta.url+'api/web/music/settings',{headers:{'X-CSRF-Token':login.csrfToken},data:{maxBots:12}});
        assert.equal(denied.status(),403);assert.equal((await limits()).maxBots,3);
      } finally { await memberContext.close(); }
    }
  });
  await check('Leaving the page stops settings polling',async()=>{
    await page.setViewportSize({width:1440,height:1100});
    await page.getByRole('navigation',{name:'Hauptnavigation'}).getByRole('link',{name:'Übersicht',exact:true}).click();
    let reads=0;const listener=request=>{if(request.url().endsWith('/api/web/music/settings'))reads++;};
    page.on('request',listener);await page.waitForTimeout(6500);page.off('request',listener);assert.equal(reads,0);
  });
  assert.deepEqual(errors,[]);
} finally {
  await browser.close();
  await fs.writeFile(path.join(output,'checks.json'),JSON.stringify({mode:'fixture',date:new Date().toISOString(),checks,errors},null,2));
}
