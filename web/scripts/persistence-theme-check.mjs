import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { chromium, expect } from '@playwright/test';

const metadata = JSON.parse(await fs.readFile(process.argv[2], 'utf8'));
assert.equal(metadata.mode, 'fixture', 'Only use the isolated local fixture.');
const base = metadata.url.replace(/\/$/, '');
const checks = [], errors = [];
const browser = await chromium.launch({headless: true, executablePath: process.env.CERBERUS_BROWSER});
const context = await browser.newContext({viewport:{width:1440,height:1100}, colorScheme:'dark', locale:'de-DE', reducedMotion:'reduce'});
const page = await context.newPage();
page.on('pageerror', error => errors.push(error.message));
const report = process.argv[3] || '../docs/validation/persistence-theme-browser.json';
const screenshot = async path => { await page.evaluate(()=>scrollTo(0,0)); await page.screenshot({path,fullPage:true}); };
const shots = process.env.CERBERUS_QA_SHOTS || '/private/tmp/cerberus-persistence-qa';
async function check(name, run) { await run(); checks.push({name,passed:true}); console.log('PASS '+name); }
async function api(path, body, method = body ? 'POST' : 'GET', token = metadata.admin) {
 const response = await fetch(base+path,{method,headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},...(body?{body:JSON.stringify(body)}:{})});
 assert.ok(response.ok, path+': HTTP '+response.status);
 return response.status === 204 ? null : response.json();
}
const media = (path, body, method) => api('/api/plugins/music'+path,body,method);
async function login() {
 await page.locator(".auth-legacy > summary").waitFor();
  if (await page.locator(".auth-legacy:not([open]) > summary").isVisible()) await page.locator(".auth-legacy > summary").click();
 await page.getByLabel('Zugriffstoken',{exact:true}).fill(metadata.admin);
 await page.getByRole('button',{name:'Mit Token anmelden',exact:true}).click();
 await expect(page.getByLabel('Zugriffstoken',{exact:true})).toHaveCount(0);
}
async function nav(name) {
 const toggle=page.getByRole('button',{name:'Navigation öffnen',exact:true});
 if(await toggle.isVisible())await toggle.click();
 await page.getByRole('navigation',{name:'Hauptnavigation'}).getByRole('link',{name,exact:true}).click();
}
const root = page.locator('[data-plugin-page="music/control"]');
async function settled(prefix) { await expect(root.locator('#'+prefix+'-notice')).not.toHaveText(/wird ausgeführt|läuft …/); await expect(root.locator('#'+prefix+'-error')).toBeHidden(); }
try {
 await fs.mkdir(shots,{recursive:true});
 const directory = path.join(metadata.data,'music','files'); await fs.mkdir(directory,{recursive:true});
 const pcm=Buffer.alloc(48000*4*60), header=Buffer.alloc(44);
 header.write('RIFF'); header.writeUInt32LE(pcm.length+36,4); header.write('WAVEfmt ',8);
 header.writeUInt32LE(16,16); header.writeUInt16LE(1,20); header.writeUInt16LE(2,22);
 header.writeUInt32LE(48000,24); header.writeUInt32LE(192000,28); header.writeUInt16LE(4,32);
 header.writeUInt16LE(16,34); header.write('data',36); header.writeUInt32LE(pcm.length,40);
 await fs.writeFile(path.join(directory,'start.wav'),Buffer.concat([header,pcm]));
 for (const bot of await media('/bots')) await media('/bots/'+encodeURIComponent(bot.id), undefined, 'DELETE');
 for (const bot of (await media('/video')).bots) await media('/video/'+encodeURIComponent(bot.id), undefined, 'DELETE');
 await page.goto(base);
 await check('System theme follows OS changes and explicit choice survives reload',async()=>{
  await expect(page.locator('html')).toHaveClass('dark');
  await page.emulateMedia({colorScheme:'light'});await expect(page.locator('html')).not.toHaveClass('dark');
  await page.getByLabel('Farbschema',{exact:true}).selectOption('dark');
  await page.reload();await expect(page.locator('html')).toHaveClass('dark');await expect(page.getByLabel('Farbschema',{exact:true})).toHaveValue('dark');
 });
 await login();await nav('Musik-Bots');await expect(root).toHaveAttribute('aria-busy','false');
 await check('Permanent audio bot is created with configured startup music',async()=>{
  const form=root.locator('#music-create');
  await form.locator('[name=id]').fill('radio');await form.locator('[name=nickname]').fill('Radio');
  await form.locator('[name=permanent]').selectOption('true');await form.locator('[name=startSource]').fill('start.wav');
  await form.getByRole('button',{name:'Bot verbinden',exact:true}).click();await settled('music');
  await expect.poll(async()=> (await media('/bots')).find(bot=>bot.id==='radio')?.current).toBe('start.wav');
  const bot=(await media('/bots')).find(bot=>bot.id==='radio');assert.equal(bot.permanent,true);assert.equal(bot.startSource,'start.wav');
 });
 await check('Profile form saves changes and polling preserves drafts',async()=>{
  await root.locator('#music-connection-title').click();
  const form=root.locator('#music-persistence');await form.locator('[name=startSource]').fill('draft.wav');
  await page.waitForTimeout(4300);await expect(form.locator('[name=startSource]')).toHaveValue('draft.wav');
  await form.locator('[name=startSource]').fill('start.wav');await form.getByRole('button',{name:'Startverhalten speichern',exact:true}).click();await settled('music');
  await expect(root.locator('#music-current')).toHaveText('start.wav');
 });
 await media('/bots',{id:'guest',channelId:1,nickname:'Temporary Guest'});
 await root.getByRole('button',{name:'Video-Bots',exact:true}).click();
 await check('Permanent video profile starts through the actual worker IPC',async()=>{
  const form=root.locator('#video-create');await form.locator('[name=id]').fill('kino');
  await form.locator('[name=permanent]').selectOption('true');await form.locator('[name=startSource]').fill('clip.mp4');
  await form.getByRole('button',{name:'Video-Bot verbinden',exact:true}).click();await settled('video');
  await expect(root.locator('#video-title')).toHaveText('Lokaler Testfilm');
  const bot=(await media('/video')).bots.find(bot=>bot.id==='kino');assert.equal(bot.permanent,true);assert.equal(bot.current,'clip.mp4');
  await root.getByRole('button',{name:'Video pausieren',exact:true}).click();await settled('video');
  assert.equal((await media('/video')).bots[0].paused,true);
 });
 await check('Plugin unload and reactivation restore permanent audio/video and discard temporary bots',async()=>{
  await api('/api/web/plugins/music/disable',{});await api('/api/web/plugins/music/enable',{});
  await expect.poll(async()=> (await media('/bots')).map(bot=>bot.id)).toEqual(['radio']);
  await expect.poll(async()=> (await media('/video')).bots.find(bot=>bot.id==='kino')?.current).toBe('clip.mp4');
  assert.equal((await media('/video')).bots[0].paused,false);
  await page.reload();await login();await nav('Musik-Bots');await expect(root).toHaveAttribute('aria-busy','false');
 });
 await check('Dark audio/video UI and navigation fit desktop tablet and mobile',async()=>{
  for(const width of [1440,1024,768,390,320]){
   await page.setViewportSize({width,height:1100});
   assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth <= innerWidth+1),'Audio overflow at '+width);
   if(width===1440||width===390)await screenshot(`${shots}/audio-dark-${width}.png`);
  }
  await root.getByRole('button',{name:'Video-Bots',exact:true}).click();
  for(const width of [1440,768,390,320]){
   await page.setViewportSize({width,height:1100});assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth <= innerWidth+1),'Video overflow at '+width);
   if(width===1440)await screenshot(`${shots}/video-dark.png`);
  }
 });
 await check('Theme applies to plugin management and server editors and switches back to light',async()=>{
  await page.setViewportSize({width:1440,height:1100});await nav('Plugins');
  assert.equal(await page.locator('.panel').first().evaluate(element=>getComputedStyle(element).backgroundColor),'rgb(25, 33, 46)');
  await screenshot(`${shots}/plugins-dark.png`);
  await nav('Channels');await screenshot(`${shots}/channels-dark.png`);
  await page.getByLabel('Farbschema',{exact:true}).selectOption('light');await expect(page.locator('html')).not.toHaveClass('dark');
  await nav('Musik-Bots');await expect(root).toHaveAttribute('aria-busy','false');await screenshot(`${shots}/audio-light.png`);
 });
 await check('Profile writes are denied to read-only tokens',async()=>{
  for(const path of ['/bots/radio/settings','/video/kino/settings']){
   const response=await fetch(base+'/api/plugins/music'+path,{method:'POST',headers:{Authorization:'Bearer '+metadata.read,'Content-Type':'application/json'},body:JSON.stringify({permanent:false})});assert.equal(response.status,401);
  }
 });
 assert.deepEqual(errors,[]);
 await fs.writeFile(report,JSON.stringify({mode:'isolated-framework-fixture',voice:'simulated',video:'simulated worker, real IPC',checks,browserErrors:errors},null,2)+'\n');
} catch (error) { await page.screenshot({path: shots+'/failure.png',fullPage:true}); throw error; } finally { await browser.close(); }
