// Extension Studio (web-config/extension-studio.html) in a real browser. Opt-in like tests/studio-layers.test.js: needs
// Playwright + Chromium, skipped where they are missing. The point is the contract between the page and the Node SDK:
// the page applies the SDK's own rules (validate-core.mjs), and a .cpx it exports must pass `validate.mjs`.
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

let chromium = null;
try { ({ chromium } = require('playwright')); } catch (e) { /* not installed */ }
const ROOT = path.join(__dirname, '..');
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.json': 'application/json', '.css': 'text/css', '.png': 'image/png' };

test('Extension Studio: template, live validation, export validates in Node, re-import', { skip: !chromium && 'playwright not installed' }, async () => {
  const srv = http.createServer((q, r) => {
    const p = path.join(ROOT, decodeURIComponent(q.url.split('?')[0]));
    if (!p.startsWith(ROOT)) { r.writeHead(403); r.end(); return; }
    fs.readFile(p, (e, d) => { if (e) { r.writeHead(404); r.end(); } else { r.writeHead(200, { 'content-type': TYPES[path.extname(p)] || 'application/octet-stream' }); r.end(d); } });
  });
  await new Promise(r => srv.listen(0, '127.0.0.1', r));
  const url = `http://127.0.0.1:${srv.address().port}/web-config/extension-studio.html`;
  let browser;
  try { browser = await chromium.launch(); } catch (e) { srv.close(); return; }
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'xs-'));
  try {
    const sdk = await import(path.join(ROOT, 'clackpad/extensions-sdk/validate.mjs'));
    const ctx = await browser.newContext({ acceptDownloads: true, viewport: { width: 1280, height: 1000 } });
    const pg = await ctx.newPage();
    const pageErrors = [];
    pg.on('pageerror', e => pageErrors.push(e.message));
    await pg.goto(url);
    await pg.waitForSelector('#problems');

    // a blank extension is not valid, and says why
    assert.match(await pg.locator('#problems').innerText(), /author|description|contribut/i);

    // starter template validates, with no problems, through the SDK's own rules
    await pg.selectOption('#tplPick', 'hello');
    await pg.click('#tplGo');
    await pg.waitForFunction(() => /Valid: this package would install/.test(document.querySelector('#problems').innerText));

    // the page and the CLI agree: same files through both validators give the same answer
    const same = await pg.evaluate(() => ExtensionStudio.allProblems());
    assert.deepEqual(same, []);

    // using {{typed}} without the permission is refused, adding the permission clears it
    await pg.click('.tab:text-is("Actions")');
    await pg.locator('.item textarea').first().fill('Note: {{typed}}');
    await pg.waitForFunction(() => /typed:read/.test(document.querySelector('#problems').innerText));
    await pg.click('.tab:text-is("Permissions")');
    await pg.locator('label.chk:has-text("typed:read") input').check();
    await pg.waitForFunction(() => /Valid: this package would install/.test(document.querySelector('#problems').innerText));

    // a host older than minClackpad is reported
    await pg.fill('#hostVersion', '10');
    await pg.waitForFunction(() => /minClackpad|newer/i.test(document.querySelector('#problems').innerText));
    await pg.fill('#hostVersion', '50');
    await pg.waitForFunction(() => /Valid/.test(document.querySelector('#problems').innerText));

    // change identity, then export
    await pg.click('.tab:text-is("Basics")');
    await pg.locator('#form input[type=text]').first().fill('com.me.greeter');
    await pg.click('.tab:text-is("Export")');
    await pg.waitForFunction(() => !document.querySelector('#dlCpx').disabled);
    assert.match(await pg.locator('#exportInfo').innerText(), /com\.me\.greeter-1\.0\.0\.cpx.*sha256 [0-9a-f]{64}/);
    const entry = JSON.parse(await pg.locator('#catalogEntry').inputValue());
    assert.equal(entry.id, 'com.me.greeter');
    assert.deepEqual(entry.permissions, ['typed:read']);
    assert.match(entry.sha256, /^[0-9a-f]{64}$/);

    const [dl] = await Promise.all([pg.waitForEvent('download'), pg.click('#dlCpx')]);
    const out = path.join(tmp, dl.suggestedFilename());
    await dl.saveAs(out);
    assert.equal(dl.suggestedFilename(), 'com.me.greeter-1.0.0.cpx');
    assert.deepEqual(sdk.validatePath(out), [], 'a .cpx exported from the browser validates with the Node SDK');
    const crypto = require('node:crypto');
    assert.equal(crypto.createHash('sha256').update(fs.readFileSync(out)).digest('hex'), entry.sha256, 'the sha256 shown is the file\'s');

    // an invalid package cannot be exported
    await pg.click('.tab:text-is("Basics")');
    await pg.locator('#form input[type=text]').first().fill('Bad Id');
    await pg.click('.tab:text-is("Export")');
    await pg.waitForFunction(() => document.querySelector('#dlCpx').disabled);

    // re-open the exported package: identity and permissions come back, and it validates
    await pg.setInputFiles('#openFile', out);
    await pg.waitForFunction(() => ExtensionStudio.manifest.id === 'com.me.greeter');
    assert.deepEqual(await pg.evaluate(() => ExtensionStudio.manifest.permissions), ['typed:read']);
    assert.deepEqual(await pg.evaluate(() => ExtensionStudio.allProblems()), []);

    // a package smuggling native code is refused on open (the same rule the app applies when it unpacks)
    const zipCore = await import(path.join(ROOT, 'clackpad/extensions-sdk/zip-core.mjs'));
    const bad = path.join(tmp, 'bad.cpx');
    fs.writeFileSync(bad, zipCore.buildZip([
      { name: 'extension.json', data: Buffer.from(JSON.stringify({ schema: 'clackpad-extension/1', id: 'com.me.bad', name: 'Bad', version: '1.0.0', author: 'x', description: 'x', minClackpad: 50, contributes: { toolsTab: [] } })) },
      { name: 'payload.bin', data: Buffer.from([0x7f, 0x45, 0x4c, 0x46, 1, 2, 3, 4]) },
    ]));
    await pg.setInputFiles('#openFile', bad);
    await pg.waitForFunction(() => /Could not open it: .*native or Dalvik code/.test(document.querySelector('#toast').textContent));
    assert.equal(await pg.evaluate(() => ExtensionStudio.manifest.id), 'com.me.greeter', 'the open package is untouched');
    assert.deepEqual(pageErrors, []);
  } finally {
    await browser.close();
    srv.close();
    fs.rmSync(tmp, { recursive: true, force: true });
  }
});
