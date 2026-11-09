// Studio "Layers" tab (web-config/shared/layers-panel.js) in a real browser. Opt-in: needs Playwright + Chromium
// (pre-installed in the Claude sandbox); skipped, not failed, where they are missing. The rules themselves are covered
// headlessly by tests/keymap.test.js; this checks the editor wiring, validation messages and the profile export.
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');

let chromium = null;
try { ({ chromium } = require('playwright')); } catch (e) { /* not installed */ }
const ROOT = path.join(__dirname, '..');
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.css': 'text/css' };

test('Layers tab: create, edit, validate, export, persist', { skip: !chromium && 'playwright not installed' }, async () => {
  const srv = http.createServer((q, r) => {
    const p = path.join(ROOT, decodeURIComponent(q.url.split('?')[0]));
    if (!p.startsWith(ROOT)) { r.writeHead(403); r.end(); return; }
    fs.readFile(p, (e, d) => { if (e) { r.writeHead(404); r.end(); } else { r.writeHead(200, { 'content-type': TYPES[path.extname(p)] || 'application/octet-stream' }); r.end(d); } });
  });
  await new Promise(r => srv.listen(0, '127.0.0.1', r));
  const url = `http://127.0.0.1:${srv.address().port}/web-config/studio.html`;
  let browser;
  try {
    browser = await chromium.launch();
  } catch (e) {
    srv.close();
    return; // no usable browser binary: nothing to test here
  }
  try {
    const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 } });
    let pg = await ctx.newPage();
    const pageErrors = [];
    pg.on('pageerror', e => pageErrors.push(e.message));
    await pg.goto(url);
    await pg.waitForSelector('.tabbtn');
    await pg.click('.tabbtn:text-is("Layers")');
    await pg.click('button:has-text("Start from an example")');
    assert.deepEqual(await pg.locator('.km-chip').allInnerTexts(), ['⌂ Base', 'Fn', '+ Layer']);
    assert.match(await pg.locator('.km-status').innerText(), /^Saved: 2 layers/);

    // edit a cell on the Fn layer
    await pg.click('.km-chip:has-text("Fn")');
    await pg.locator('.km-cell').nth(0).click();
    await pg.click('.km-key:text-is("Z")');
    assert.equal(await pg.locator('.km-cell').nth(0).innerText(), 'Z');

    // an invalid keymap is not stored and says why: home layer grid missing a letter
    await pg.click('.km-chip:has-text("⌂")');
    await pg.click('button:has-text("Edit the home layer as a grid")');
    await pg.locator('.km-cell').nth(9).click();
    await pg.click('.km-chip:text-is("Blank / none / trans")');
    await pg.click('.km-key:has-text("none")');
    assert.match(await pg.locator('.km-status').innerText(), /^Not saved: Home layer: every letter/);
    const before = await pg.evaluate(() => ClackpadKeymap.parse(buildExportJson().prefs.keymap_v1.v));
    assert.equal(before.ok, true, 'the last valid keymap is what stays stored');

    // put the letter back
    await pg.click('.km-chip:text-is("Letters")');
    await pg.click('.km-key:text-is("P")');
    assert.match(await pg.locator('.km-status').innerText(), /^Saved/);

    // export carries canonical text and the switch
    await pg.locator('.switch').first().click();
    const exp = await pg.evaluate(() => { const j = buildExportJson().prefs; return { on: j.keymap_on, km: j.keymap_v1 }; });
    assert.deepEqual(exp.on, { t: 'b', v: true });
    assert.equal(exp.km.t, 's');
    const again = await pg.evaluate(v => { const r = ClackpadKeymap.parse(v); return { ok: r.ok, same: r.canonical === v, repairs: r.repairs }; }, exp.km.v);
    assert.deepEqual(again, { ok: true, same: true, repairs: 0 });

    // survives a fresh page in the same browser profile
    pg = await ctx.newPage();
    await pg.goto(url);
    await pg.waitForSelector('.tabbtn');
    await pg.click('.tabbtn:text-is("Layers")');
    assert.deepEqual((await pg.locator('.km-chip').allInnerTexts()).slice(0, 3), ['⌂ Base', 'Fn', '+ Layer']);
    assert.deepEqual(pageErrors, []);
  } finally {
    await browser.close();
    srv.close();
  }
});
