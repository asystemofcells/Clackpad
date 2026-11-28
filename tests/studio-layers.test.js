// Studio "Layers" tab (web-config/shared/layers-panel.js) in a real browser. Opt-in: needs Playwright + Chromium
// (pre-installed in the Claude sandbox); skipped, not failed, where they are missing. The rules themselves are covered
// headlessly by tests/keymap.test.js; this checks the editor wiring, validation messages and the profile export.
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');

let chromium = null;
try { ({ chromium } = require('playwright')); } catch (e) { /* not installed */ }
const ROOT = path.join(__dirname, '..');
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.css': 'text/css' };


// Shared harness: serves the repo root, opens Studio in a NEW context with the given viewport, always cleans up.
async function withStudio(viewport, fn) {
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
    const ctx = await browser.newContext({ viewport });
    const pg = await ctx.newPage();
    await pg.goto(url);
    await pg.waitForSelector('.tabbtn');
    await fn(pg, ctx, url);
  } finally {
    await browser.close();
    srv.close();
  }
}
const SKIP = { skip: !chromium && 'playwright not installed' };

test('Layers tab: create, edit, validate, export, persist', SKIP, () => withStudio({ width: 1280, height: 900 }, async (pg, ctx, url) => {
    const pageErrors = [];
    pg.on('pageerror', e => pageErrors.push(e.message));
    await pg.click('.tabbtn:text-is("Layers")');
    await pg.click('button:has-text("Start from an example")');
    assert.deepEqual(await pg.locator('.km-chip').allInnerTexts(), ['⌂ Base', '1 Fn', '+ Layer']);
    assert.match(await pg.locator('.km-status').innerText(), /^Saved: 2 layers/);

    // edit a cell on the Fn layer
    await pg.click('.km-chip:has-text("Fn")');
    await pg.locator('.km-cell').nth(0).click();
    await pg.click('.km-key:text-is("Z")');
    assert.equal(await pg.locator('.km-cell').nth(0).innerText(), 'Z');

    // an invalid keymap is not stored and says why: home layer grid missing a letter
    await pg.click('.km-chip:has-text("⌂")');
    await pg.locator('.km-cell').nth(9).click();
    await pg.click('[data-fk="pin:none"]');
    assert.match(await pg.locator('.km-status').innerText(), /^Not saved: Home layer: every letter/);
    await pg.locator('.km-cell').nth(9).click(); // the selection advanced after 'none'
    const before = await pg.evaluate(() => ClackpadKeymap.parse(buildExportJson().prefs.keymap_v1.v));
    assert.equal(before.ok, true, 'the last valid keymap is what stays stored');

    // put the letter back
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
    pg.on('pageerror', e => pageErrors.push(e.message));
    await pg.goto(url);
    await pg.waitForSelector('.tabbtn');
    await pg.click('.tabbtn:text-is("Layers")');
    assert.deepEqual((await pg.locator('.km-chip').allInnerTexts()).slice(0, 3), ['⌂ Base', '1 Fn', '+ Layer']);
    assert.deepEqual(pageErrors, []);
}));

for (const [w, h] of [[390, 844], [768, 1024], [720, 500]]) {
  test(`Studio shell ${w}x${h}: tabs and every Fn cell are really clickable`, SKIP, () => withStudio({ width: w, height: h }, async pg => {
    await pg.click('.tabbtn:text-is("Layers")');
    await pg.click('button:has-text("Start from an example")');
    await pg.click('.km-chip:has-text("Fn")');
    await pg.locator('.km-cell').nth(0).click();
    const n = await pg.locator('.km-cell').count();
    let hit = 0;
    for (let i = 0; i < n; i++) {
      const loc = pg.locator('.km-cell').nth(i);
      await loc.scrollIntoViewIfNeeded();
      if (await loc.evaluate(c => { const r = c.getBoundingClientRect(); const e = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2); return e === c || c.contains(e); })) hit++;
    }
    assert.ok(n >= 30, 'expected the 30-cell Fn grid, got ' + n);
    assert.equal(hit, n);
  }));
}

test('Studio shell 390: tab bar near top, compact, preview hidden on Layers only', SKIP, () => withStudio({ width: 390, height: 844 }, async pg => {
  const m = await pg.evaluate(() => {
    const b = document.querySelector('#tabbar').getBoundingClientRect();
    return { top: b.top + scrollY, h: b.height, min: Math.min(...[...document.querySelectorAll('.tabbtn')].map(x => x.getBoundingClientRect().height)) };
  });
  assert.ok(m.top < 500, 'tabbar top ' + m.top);
  assert.ok(m.h <= 180, 'tabbar height ' + m.h);
  assert.ok(m.min >= 44, 'tab height ' + m.min);
  const hid = await pg.evaluate(() => {
    const bar = document.querySelector('#tabbar'); const r = bar.getBoundingClientRect();
    return { sw: bar.scrollWidth - bar.clientWidth, off: [...bar.children].filter(b => { const x = b.getBoundingClientRect(); return x.left < r.left - 1 || x.right > r.right + 1; }).map(b => b.textContent) };
  });
  assert.ok(hid.sw <= 1 && hid.off.length === 0, 'every tab is visible without swiping at load: ' + JSON.stringify(hid));
  const disp = () => pg.evaluate(() => getComputedStyle(document.querySelector('.preview-pane')).display);
  await pg.click('.tabbtn:text-is("Layers")');
  assert.equal(await disp(), 'none');
  await pg.click('.tabbtn:text-is("Colors")');
  assert.notEqual(await disp(), 'none');
  const top = sel => pg.evaluate(s => document.querySelector(s).getBoundingClientRect().top + scrollY, sel);
  assert.ok(await top('#kbPreview') < await top('#tabbar'), 'preview sits above the tab bar on Colors');
  assert.ok(await top('#kbPreview') < 400, 'preview visible near the top on Colors');
  await pg.click('.preview-det > summary');
  assert.equal(await pg.evaluate(() => document.querySelector('.preview-det').open), false, 'preview collapses');
  await pg.click('.tabbtn:text-is("Layers")');
  assert.ok(await top('#tabbar') < 300, 'Layers tab bar near top');
}));

test('Studio shell 1280: preview stays sticky beside the tabs', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await pg.click('.tabbtn:text-is("Layers")');
  const r = await pg.evaluate(() => {
    const p = document.querySelector('.preview-pane');
    return { pos: getComputedStyle(p).position, disp: getComputedStyle(p).display, pl: p.getBoundingClientRect().left, tl: document.querySelector('#tabbar').getBoundingClientRect().left };
  });
  assert.equal(r.pos, 'sticky');
  assert.notEqual(r.disp, 'none');
  assert.ok(r.pl < r.tl);
}));

for (const w of [390, 720, 768, 1280]) {
  test(`Studio shell ${w}: no horizontal page scroll on Layers`, SKIP, () => withStudio({ width: w, height: 900 }, async pg => {
    await pg.click('.tabbtn:text-is("Layers")');
    await pg.click('button:has-text("Start from an example")');
    assert.equal(await pg.evaluate(() => document.documentElement.scrollWidth), await pg.evaluate(() => innerWidth));
  }));
}

test('Studio shell: tab roles', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  assert.equal(await pg.getAttribute('#tabbar', 'role'), 'tablist');
  assert.equal(await pg.locator('.tabbtn[role=tab]').count(), await pg.locator('.tabbtn').count());
  assert.equal(await pg.locator('.tabbtn[aria-selected="true"]').count(), 1);
  assert.equal(await pg.locator('.tabbtn.on').getAttribute('aria-selected'), 'true');
  await pg.click('.tabbtn:text-is("Layers")');
  assert.equal(await pg.locator('.tabbtn[aria-selected="true"]').innerText(), 'Layers');
  assert.equal(await pg.locator('.tabbtn.on').getAttribute('aria-selected'), 'true');
}));

test('Studio shell: toast is a polite status, errors use the err style and linger', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  assert.equal(await pg.getAttribute('#toast', 'role'), 'status');
  assert.equal(await pg.getAttribute('#toast', 'aria-live'), 'polite');
  await pg.click('.tabbtn:text-is("Layers")');
  await pg.click('button:has-text("Start from an example")');
  await pg.click('.km-chip:has-text("⌂")');
  await pg.locator('.km-cell').nth(9).click();
  await pg.click('[data-fk="pin:none"]');   // breaks the home letters (reason goes to the status region, not a toast)
  await pg.click('[data-km-act=export]');     // an error toast
  const cls = await pg.getAttribute('#toast', 'class');
  assert.match(cls, /\berr\b/);
  await pg.waitForTimeout(400); // let the colour transition finish
  const same = await pg.evaluate(() => {
    const t = document.querySelector('#toast');
    const probe = document.createElement('i'); probe.style.color = getComputedStyle(document.documentElement).getPropertyValue('--bad'); document.body.appendChild(probe);
    return getComputedStyle(t).color === getComputedStyle(probe).color;
  });
  assert.ok(same, 'toast colour is --bad');
  await pg.waitForTimeout(3500);
  assert.match(await pg.getAttribute('#toast', 'class'), /\bshow\b/);
}));

test('Studio shell: reduced motion collapses transitions', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await pg.emulateMedia({ reducedMotion: 'reduce' });
  const d = await pg.evaluate(() => ['.tabbtn', '#toast'].map(s => parseFloat(getComputedStyle(document.querySelector(s)).transitionDuration)));
  for (const x of d) assert.ok(x <= 0.001, 'transition ' + x);
}));

// ---- S2: one edit pipeline (commit/undo/redo), persistent status bar, kept draft, safe text, 44px ----
const stored = pg => pg.evaluate(() => buildExportJson().prefs.keymap_v1.v);
const storedOk = async pg => assert.equal(await pg.evaluate(() => ClackpadKeymap.parse(buildExportJson().prefs.keymap_v1.v).ok), true, 'stored keymap must stay valid');
const status = pg => pg.locator('[data-km=status]').innerText();
const chips = pg => pg.locator('[data-km=chip], [data-km=addlayer]').allInnerTexts();
const addBlank = async pg => { await pg.click('[data-km=addlayer]'); await pg.click('[data-km-act=add-blank]'); };
const delLayer = async pg => { await pg.click('[data-km-act=layermenu]'); await pg.click('[data-km-act=delete]'); };
async function example(pg) {
  await pg.click('.tabbtn:text-is("Layers")');
  await pg.click('[data-km-act=start-live]');   // the live-home starter: most tests below build on it
}

test('S2 status node is persistent, a live region, and sits above the grid', SKIP, async () => {
  for (const [w, h] of [[1280, 900], [390, 844]]) {
    await withStudio({ width: w, height: h }, async pg => {
      await example(pg);
      await pg.click('[data-km=chip][data-i="1"]');
      await pg.evaluate(() => { window.__s = document.querySelector('[data-km=status]'); });
      await pg.locator('[data-km=cell]').nth(0).click();
      await pg.click('[data-km=chip][data-i="0"]');
      await pg.click('[data-km=chip][data-i="1"]');
      await pg.locator('[data-km=cell]').nth(0).click();
      await pg.click('.km-key:text-is("Z")');
      const r = await pg.evaluate(() => {
        const n = document.querySelector('[data-km=status]');
        return { same: n === window.__s, conn: n.isConnected, role: n.getAttribute('role'), live: n.getAttribute('aria-live'), atomic: n.getAttribute('aria-atomic'), cls: n.classList.contains('km-status'),
          above: n.getBoundingClientRect().top < document.querySelector('[data-km=cell]').getBoundingClientRect().top };
      });
      assert.deepEqual(r, { same: true, conn: true, role: 'status', live: 'polite', atomic: 'true', cls: true, above: true });
      await storedOk(pg);
    });
  }
});

test('S2 undo/redo a layer delete restores chips and stored keymap', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  const before = await stored(pg);
  await delLayer(pg);
  assert.match(await pg.locator('#toast').innerText(), /Layer "Fn" deleted.*Undo restores it/);
  assert.deepEqual(await chips(pg), ['⌂ Base', '+ Layer']);
  await storedOk(pg);
  await pg.click('[data-km-act=undo]');
  assert.deepEqual(await chips(pg), ['⌂ Base', '1 Fn', '+ Layer']);
  assert.equal(await stored(pg), before);
  await storedOk(pg);
  await pg.click('[data-km-act=redo]');
  assert.deepEqual(await chips(pg), ['⌂ Base', '+ Layer']);
  await storedOk(pg);
}));

test('S2 Ctrl+Z restores a valid keymap after an invalid edit; undo/redo of a key', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  await pg.locator('[data-km=cell][data-r="0"][data-c="9"]').click();
  await pg.click('[data-km-act=keydel]');
  assert.match(await status(pg), /^Not saved/);
  await storedOk(pg);
  await pg.locator('[data-km=cell]').nth(0).focus();
  await pg.keyboard.press('Control+z');
  assert.match(await status(pg), /^Saved/);
  assert.equal(await pg.locator('[data-km=cell]').nth(9).innerText(), 'P');
  await storedOk(pg);

  await pg.click('[data-km=chip][data-i="1"]');
  const first = await pg.locator('[data-km=cell]').nth(0).innerText();
  await pg.locator('[data-km=cell]').nth(0).click();
  await pg.click('.km-key:text-is("Z")');
  assert.equal(await pg.locator('[data-km=cell]').nth(0).innerText(), 'Z');
  assert.equal(await pg.locator('[data-km-act=redo]').isDisabled(), true, 'redo is disabled after a new edit');
  await pg.locator('[data-km=cell]').nth(1).focus();
  await pg.keyboard.press('Control+z');
  assert.equal(await pg.locator('[data-km=cell]').nth(0).innerText(), first);
  assert.equal(await pg.locator('[data-km-act=redo]').isDisabled(), false);
  await pg.locator('[data-km=cell]').nth(1).focus();
  await pg.keyboard.press('Control+Shift+z');
  assert.equal(await pg.locator('[data-km=cell]').nth(0).innerText(), 'Z');
  assert.equal(await pg.getAttribute('[data-km-act=undo]', 'aria-label'), 'Undo: Set key');
  await storedOk(pg);
}));

test('S2 undo is disabled on first open of an existing keymap', SKIP, () => withStudio({ width: 1280, height: 900 }, async (pg, ctx, url) => {
  await example(pg);
  const p2 = await ctx.newPage();
  await p2.goto(url);
  await p2.waitForSelector('.tabbtn');
  await p2.click('.tabbtn:text-is("Layers")');
  assert.equal(await p2.locator('[data-km-act=undo]').isDisabled(), true);
  assert.equal(await p2.locator('[data-km-act=redo]').isDisabled(), true);
  assert.deepEqual(await chips(p2), ['⌂ Base', '1 Fn', '+ Layer']);
}));

test('S2 Ctrl+Z inside a text input does not touch the keymap', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await pg.locator('[data-km=cell]').nth(0).click();
  await pg.click('.km-key:text-is("Z")');
  const nm = pg.locator('#km-name');
  await nm.click();
  await nm.type('abc');
  const undoLabel = await pg.getAttribute('[data-km-act=undo]', 'aria-label');
  assert.equal(undoLabel, 'Undo: Rename keymap', 'one snapshot for the typing burst');
  await pg.keyboard.press('Control+z');
  assert.equal(await pg.locator('[data-km=cell]').nth(0).innerText(), 'Z');
  assert.deepEqual(await chips(pg), ['⌂ Base', '1 Fn', '+ Layer']);
  await storedOk(pg);
}));

test('S2 Remove keymap then Undo restores layers and the on switch', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.locator('.switch').first().click();
  assert.equal(await pg.evaluate(() => buildExportJson().prefs.keymap_on.v), true);
  pg.once('dialog', d => d.accept());
  await pg.click('[data-km-act=remove]');
  assert.equal(await pg.locator('[data-km=chip]').count(), 0);
  assert.equal(await pg.evaluate(() => buildExportJson().prefs.keymap_on.v), false);
  await pg.click('[data-km-act=undo]');
  assert.deepEqual(await chips(pg), ['⌂ Base', '1 Fn', '+ Layer']);
  assert.equal(await pg.evaluate(() => buildExportJson().prefs.keymap_on.v), true);
  await storedOk(pg);
}));

test('S2 undoing a key edit does not flip the on switch', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await pg.locator('[data-km=cell]').nth(0).click();
  await pg.click('.km-key:text-is("Z")');
  await pg.locator('.switch').first().click();
  assert.equal(await pg.evaluate(() => buildExportJson().prefs.keymap_on.v), true);
  await pg.click('[data-km-act=undo]');
  assert.equal(await pg.evaluate(() => buildExportJson().prefs.keymap_on.v), true, 'undo of a key edit leaves the switch on');
  await pg.click('[data-km-act=redo]');
  assert.equal(await pg.evaluate(() => buildExportJson().prefs.keymap_on.v), true);
}));

test('S2 an invalid draft survives a tab switch; Revert and Undo', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  assert.equal(await pg.locator('[data-km-act=revert]').isVisible(), false);
  await pg.locator('[data-km=cell]').nth(9).click();
  await pg.click('[data-fk="pin:none"]');
  assert.match(await status(pg), /^Not saved: Home layer/);
  assert.doesNotMatch(await pg.getAttribute('#toast', 'class'), /\bshow\b/);   // reason lives in the status region only
  await pg.click('.tabbtn:text-is("Colors")');
  await pg.click('.tabbtn:text-is("Layers")');
  const st = await status(pg);
  assert.match(st, /^Not saved/);
  assert.match(st, /still in use/);
  assert.equal(await pg.locator('[data-km=cell]').nth(9).innerText(), '✕');
  await storedOk(pg);
  await pg.click('[data-km-act=revert]');
  assert.match(await status(pg), /^Saved/);
  assert.notEqual(await pg.locator('[data-km=cell]').nth(9).innerText(), '✕');
  await pg.click('[data-km-act=undo]');
  assert.match(await status(pg), /^Not saved/);
  assert.equal(await pg.locator('[data-km=cell]').nth(9).innerText(), '✕');
  await storedOk(pg);
}));

test('S2 deleting the target of a to: key leaves none, and the toast counts it', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await addBlank(pg);
  await pg.locator('[data-km=cell]').nth(0).click();
  await pg.click('.km-tab:text-is("Layers")');
  await pg.click('[data-op=tg]');
  await pg.click('.km-key[title="tg:layer2"]');
  await pg.click('[data-km=chip][data-i="1"]');
  await pg.locator('[data-km=cell]').nth(0).click();
  await pg.click('.km-tab:text-is("Layers")');
  await pg.click('[data-op=to]');
  await pg.click('.km-key[title="to:layer2"]');
  await storedOk(pg);
  await pg.click('[data-km=chip][data-i="2"]');
  await delLayer(pg);
  assert.match(await pg.locator('#toast').innerText(), /1 key pointed at it/);
  const cell = await pg.evaluate(() => JSON.parse(buildExportJson().prefs.keymap_v1.v).layers[1].rows[0][0]);
  assert.equal(cell, 'none');
  await storedOk(pg);
}));

test('S2 repairs are reported with a full stop', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.evaluate(() => { const v = ClackpadKeymap.validate; ClackpadKeymap.validate = d => { const r = v(d); return r.ok ? Object.assign({}, r, { repairs: 1 }) : r; }; });
  await pg.click('[data-km=chip][data-i="1"]');
  await pg.locator('[data-km=cell]').nth(0).click();
  await pg.click('.km-key:text-is("Z")');
  assert.match(await status(pg), /layers\. \d+ unusable/);
}));

test('S2 imported names are shown as text, never as HTML', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await pg.click('.tabbtn:text-is("Layers")');
  const name = '<img src=x onerror=_x=1>';
  const f = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'cpkm-')), 'evil.json');
  fs.writeFileSync(f, JSON.stringify({ schema: 'clackpad-keymap/1', name: '<img src=x onerror="window.__x=1">', layers: [{ id: 'base', name: 'Base', rows: null }, { id: 'fn', name, rows: [['a', 'b']] }] }));
  await pg.setInputFiles('[data-km=importfile]', f);
  await pg.waitForSelector('[data-km=chip][data-i="1"]');
  assert.equal(await pg.locator('[data-km=chip][data-i="1"]').innerText(), '1 ' + name);
  await pg.click('[data-km=chip][data-i="1"]');
  await pg.click('.km-tab:text-is("Layers")');
  assert.equal(await pg.evaluate(() => typeof window._x + typeof window.__x), 'undefinedundefined');
  assert.equal(await pg.locator('.km-root img').count(), 0);
  await storedOk(pg);
}));

for (const [w, h] of [[1280, 900], [390, 844]]) {
  test(`S2 every control inside the layers editor is >= 44px high at ${w}`, SKIP, () => withStudio({ width: w, height: h }, async pg => {
    await example(pg);
    await pg.click('[data-km=chip][data-i="1"]');
    await pg.locator('[data-km=cell]').nth(0).click();
    for (const tab of ['Letters & digits', 'Symbols', 'Keys', 'Layers']) {
      await pg.click(`.km-tab:text-is("${tab}")`);
      const small = await pg.evaluate(() => [...document.querySelectorAll('.km-root .km-chip, .km-root .km-tab, .km-root .km-key, .km-root .km-in, .km-root .btn')]
        .filter(e => e.offsetParent !== null).map(e => ({ t: e.textContent || e.getAttribute('aria-label'), h: e.getBoundingClientRect().height })).filter(x => x.h < 43.5));
      assert.deepEqual(small, []);
    }
  }));
}

// ---- S3: keyboard-first grid ----
const fk = pg => pg.evaluate(() => document.activeElement && document.activeElement.dataset.fk);
const rowsOf = pg => pg.evaluate(() => JSON.parse(buildExportJson().prefs.keymap_v1.v).layers);
const cell = (pg, r, c) => pg.locator(`[data-km=cell][data-r="${r}"][data-c="${c}"]`);

test('S3 focus follows clicks; roving tabindex; aria state', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await addBlank(pg);
  assert.equal(await fk(pg), 'chip:2');
  assert.equal(await pg.locator('[data-km=chip][aria-current=true]').count(), 1);
  assert.equal(await pg.locator('.km-cell[tabindex="0"]').count(), 1);
  assert.equal(await pg.locator('.km-cell[aria-pressed=true]').count(), 0);
  await pg.click('[data-km=chip][data-i="1"]');
  assert.equal(await fk(pg), 'chip:1');
  assert.equal(await pg.getAttribute('[data-km=chip][aria-current=true]', 'data-i'), '1');
  assert.equal(await pg.getAttribute('[role=group][aria-label="Layers"]', 'role'), 'group');
  assert.equal(await pg.locator('.km-grid[role=group][aria-label="Fn keys"]').count(), 1);
  await cell(pg, 1, 2).click();
  assert.equal(await fk(pg), 'cell:1:2');
  assert.equal(await pg.locator('.km-cell[aria-pressed=true]').count(), 1);
  assert.equal(await pg.getAttribute('.km-cell[tabindex="0"]', 'data-fk'), 'cell:1:2');
  await pg.click('.km-key:text-is("Z")');
  assert.equal(await pg.evaluate(() => document.activeElement.className.includes('km-cell') && document.activeElement.getAttribute('aria-pressed')), 'true');
  assert.equal(await fk(pg), 'cell:1:3');
  await pg.keyboard.press('Escape');
  assert.equal(await pg.locator('.km-cell[aria-pressed=true]').count(), 0);
  assert.equal(await pg.locator('.km-cell[tabindex="0"]').count(), 1);
  assert.equal(await fk(pg), 'cell:1:3');
  // the Label input's change (Tab out) does not drop focus to <body>
  const lab = pg.locator('#km-layer-name');
  await lab.click(); await lab.type('x'); await pg.keyboard.press('Tab');
  assert.notEqual(await pg.evaluate(() => document.activeElement.tagName), 'BODY');
}));

test('S3 type to assign with auto-advance across rows; Delete/Backspace', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await addBlank(pg);
  await cell(pg, 0, 0).click();
  await pg.keyboard.type('1234567890');
  const L = (await rowsOf(pg))[2];
  assert.deepEqual(L.rows[0], ['1', '2', '3', '4', '5', '6', '7', '8', '9', '0']);
  assert.equal(await fk(pg), 'cell:1:0');
  assert.equal(await pg.locator('.km-cell[aria-pressed=true]').count(), 1);
  await storedOk(pg);

  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  await pg.keyboard.press('q');
  assert.equal((await rowsOf(pg))[1].rows[0][0], 'Q');
  await cell(pg, 0, 0).focus();
  await pg.keyboard.press('Delete');
  assert.equal((await rowsOf(pg))[1].rows[0][0], 'none');
  assert.equal(await fk(pg), 'cell:0:0');
  await cell(pg, 0, 3).focus();
  await pg.keyboard.press('x');
  await pg.keyboard.press('Backspace');
  assert.equal((await rowsOf(pg))[1].rows[0][4], 'none');
  assert.equal(await fk(pg), 'cell:0:3');
}));

test('S3 arrows, Home/End and ragged rows; Tab never trapped', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 1).click();
  await pg.keyboard.press('Escape');
  const seq = [];
  for (const k of ['ArrowRight', 'ArrowDown', 'End', 'Home']) { await pg.keyboard.press(k); seq.push(await fk(pg)); }
  const last = await pg.evaluate(() => JSON.parse(buildExportJson().prefs.keymap_v1.v).layers[1].rows[1].length - 1);
  assert.deepEqual(seq, ['cell:0:2', 'cell:1:2', 'cell:1:' + last, 'cell:1:0']);

  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  await cell(pg, 1, 8).click();
  await pg.keyboard.press('ArrowDown');
  assert.equal(await fk(pg), 'cell:2:6');

  // one tab stop: Tab from the control before the grid lands on a cell, the next Tab leaves the grid
  await pg.locator('[data-km-act=layermenu]').focus();
  await pg.keyboard.press('Tab');
  assert.equal(await pg.evaluate(() => document.activeElement.classList.contains('km-cell')), true);
  await pg.keyboard.press('Tab');
  assert.equal(await pg.evaluate(() => !!document.activeElement.closest('.km-grid')), false);
}));

test('S3 advance toggle, palette without a selection, text inputs isolated, any character', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  assert.equal(await pg.locator('.km-key:disabled').count(), 0);
  await pg.click('.km-key:text-is("Z")');
  assert.equal((await rowsOf(pg))[1].rows[0][0], 'Z');
  assert.equal(await pg.locator('.km-cell[aria-pressed=true]').count(), 1);

  const adv = pg.locator('[data-km-act=advance]');
  assert.equal(await adv.isChecked(), true);
  await adv.uncheck();
  await cell(pg, 1, 1).click();
  await pg.click('.km-key:text-is("Y")');
  assert.equal(await fk(pg), 'cell:1:1');
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km=chip][data-i="1"]');
  assert.equal(await pg.locator('[data-km-act=advance]').isChecked(), false);

  const before = JSON.stringify(await rowsOf(pg));
  for (const sel of ['#km-name', '#km-layer-name']) {
    await pg.locator(sel).click(); await pg.keyboard.type('abc');
  }
  assert.equal(JSON.stringify((await rowsOf(pg)).map(l => l.rows)), JSON.stringify(JSON.parse(before).map(l => l.rows)));

  await cell(pg, 0, 2).click();
  const inp = pg.locator('input[data-km=search]');
  await inp.click(); await inp.type('é'); await pg.keyboard.press('Enter');
  assert.equal((await rowsOf(pg))[1].rows[0][2], 'é');
  assert.equal(await pg.locator('.km-picker [disabled]').count(), 0);
  await storedOk(pg);
}));

// ---- S4: the board ----
const rects = (pg, sel) => pg.evaluate(s => [...document.querySelectorAll(s)].map(e => { const r = e.getBoundingClientRect(); return { l: r.left, r: r.right, t: r.top, w: r.width, h: r.height }; }), sel);
const act = (pg, a, n) => (async () => { for (let i = 0; i < (n === undefined ? 1 : n); i++) await pg.click(`[data-km-act=${a}]:not([disabled])`); })();
const KM = pg => pg.evaluate(() => JSON.parse(buildExportJson().prefs.keymap_v1.v));
const lab = (pg, r, c) => cell(pg, r, c).getAttribute('aria-label');

async function wide(pg, n) {   // Fn layer of the starter with row 0 grown to n keys
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 9).click();
  await act(pg, 'keyadd', n - 10);
}

for (const [w, h] of [[390, 844], [1280, 900]]) {
  test(`S4 board geometry at ${w}`, SKIP, () => withStudio({ width: w, height: h }, async pg => {
    await wide(pg, 10);
    for (const n of [10, 12]) {
      if (n === 12) await act(pg, 'keyadd', 2);
      const cs = await rects(pg, '.km-cell');
      assert.ok(cs.every(c => c.h >= 44 && c.w >= 43.9), 'cells >= 44px at ' + n);
      const m = await pg.evaluate(() => { const b = document.querySelector('.km-board'); return { sw: b.scrollWidth, cw: b.clientWidth, doc: document.documentElement.scrollWidth, iw: innerWidth }; });
      assert.equal(m.doc, m.iw);
      if (w === 390 && n === 12) assert.ok(m.sw > m.cw, 'sideways scroll');
      if (w === 1280) { assert.equal(m.sw, m.cw); assert.ok(cs.every(c => c.w <= 80), 'no cell over 80px'); }
    }
  }));
}

test('S4 QWERTY rows are left-aligned like the phone; ghost cells are gone; row 2 append', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  assert.equal(await pg.locator('.km-cell.ghost').count(), 0);
  const cs = await pg.evaluate(() => [...document.querySelectorAll('.km-cell')].map(e => { const r = e.getBoundingClientRect(); return { r: +e.dataset.r, c: +e.dataset.c, l: r.left, w: r.width }; }));
  const lefts = [0, 1, 2].map(r => cs.find(x => x.r === r && x.c === 0).l);
  assert.ok(lefts.every(l => Math.abs(l - lefts[0]) <= 1), 'first keys share a left edge');
  assert.ok(cs.every(x => Math.abs(x.w - cs[0].w) <= 1), 'equal widths');
  assert.equal(await pg.locator('.km-add').count(), 2);
  const add = pg.locator('.km-add[aria-label="Row 2: add a key"]');
  assert.equal(await add.count(), 1);
  await add.click();
  assert.equal((await KM(pg)).layers[0].rows[1].length, 10);
  assert.equal(await pg.locator('.km-cell[aria-pressed=true]').getAttribute('data-c'), '9');
}));

test('S4 space bar run, legends and notes', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  for (const c of [0, 1, 2]) { await cell(pg, 0, c).click(); await pg.locator('.km-tab:text-is("Keys")').click(); await pg.click('.km-key[title="space"]'); }
  assert.deepEqual(await pg.locator('.km-cell').evaluateAll(l => l.slice(0, 3).map(e => ['sp-l', 'sp-m', 'sp-r'].find(k => e.classList.contains(k)))), ['sp-l', 'sp-m', 'sp-r']);
  const rr = await rects(pg, '.km-cell');
  assert.ok(Math.abs(rr[1].l - rr[0].r) <= 1 && Math.abs(rr[2].l - rr[1].r) <= 1, 'touching');
  assert.deepEqual((await KM(pg)).layers[1].rows[0].slice(0, 3), ['space', 'space', 'space']);
  // starter legends
  assert.equal((await lab(pg, 2, 8)).endsWith('exit this layer'), true);
  assert.match(await cell(pg, 2, 8).innerText(), /exit/);
  assert.match(await lab(pg, 2, 9), /backspace/);
  assert.equal(await cell(pg, 2, 9).innerText(), '⌫');
  assert.equal(await cell(pg, 2, 0).getAttribute('class').then(c => /\bdead\b/.test(c)), true);
  assert.match(await lab(pg, 2, 0), /nothing here/);
  assert.match(await pg.locator('.field-note:text-matches("Some transparent")').innerText(), /nothing under them/);
  assert.equal(await pg.evaluate(() => [...document.querySelectorAll('.km-cell')].every(e => getComputedStyle(e).opacity === '1')), true);
  assert.equal(await pg.evaluate(() => [...document.querySelectorAll('.km-cap')].every(e => e.scrollWidth <= e.clientWidth)), true);
  // mo:fn on the home grid, then rename the label
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  await cell(pg, 0, 0).click();
  await pg.click('.km-tab:text-is("Layers")');
  await pg.click('.km-key[title="mo:fn"]');
  assert.equal(await cell(pg, 0, 0).innerText(), 'hold\n1 Fn');
  assert.match(await lab(pg, 0, 0), /hold Fn/);
  await pg.click('[data-km=chip][data-i="1"]');
  assert.match(await lab(pg, 2, 0), /transparent, uses .* from home/);
  const l = pg.locator('#km-layer-name');
  await l.fill('Numbers'); await l.dispatchEvent('change');
  await pg.click('[data-km=chip][data-i="0"]');
  assert.match(await cell(pg, 0, 0).innerText(), /Numbers/);
  // inherited transparent key
  await pg.click('[data-km=chip][data-i="1"]');
  assert.equal(await cell(pg, 2, 0).innerText(), '▽\nQ'.replace('Q', await cell(pg, 2, 0).locator('.km-main').innerText()));
  assert.match(await cell(pg, 2, 0).getAttribute('class'), /\binh\b/);
  assert.match(await lab(pg, 2, 0), /transparent.*from home/);
}));

test('S4 inherited Z, none glyph', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  await pg.click('[data-km=chip][data-i="1"]');
  assert.match(await cell(pg, 2, 0).getAttribute('class'), /\binh\b/);
  assert.match(await cell(pg, 2, 0).innerText(), /Z/);
  assert.match(await lab(pg, 2, 0), /transparent.*Z/);
  await cell(pg, 0, 0).click(); await pg.click('[data-fk="pin:none"]');
  assert.equal(await cell(pg, 0, 0).innerText(), '✕');
  await pg.screenshot({ path: path.join(os.tmpdir(), 'cp-s4-fn.png') });
}));

test('S4 new layers: none over a live home, home shape over a grid', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await addBlank(pg);
  assert.ok((await KM(pg)).layers[2].rows.every(r => r.length === 10 && r.every(v => v === 'none')));
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  await addBlank(pg);
  const L = (await KM(pg)).layers[3];
  assert.deepEqual(L.rows.map(r => r.length), [10, 9, 7]);
  assert.ok(L.rows.every(r => r.every(v => v === 'trans')));
}));

test('S4 key and row tools are one undo step each, with limits', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  const rows = () => pg.evaluate(() => { const o = []; document.querySelectorAll('.km-cell').forEach(e => { o[+e.dataset.r] = (o[+e.dataset.r] || 0) + 1; }); return o; });
  await cell(pg, 1, 3).click();
  await act(pg, 'keyadd');
  assert.deepEqual(await rows(), [10, 10, 7]);
  assert.equal(await pg.locator('.km-cell[aria-pressed=true]').getAttribute('data-c'), '4');
  await act(pg, 'undo'); assert.deepEqual(await rows(), [10, 9, 7]);
  await cell(pg, 1, 3).click();
  await act(pg, 'keydel'); assert.deepEqual(await rows(), [10, 8, 7]);
  await act(pg, 'undo'); assert.deepEqual(await rows(), [10, 9, 7]);
  await cell(pg, 1, 3).click();
  await act(pg, 'rowadd'); assert.deepEqual(await rows(), [10, 9, 9, 7]);
  await act(pg, 'undo'); assert.deepEqual(await rows(), [10, 9, 7]);
  await cell(pg, 1, 3).click();
  await act(pg, 'rowdel'); assert.deepEqual(await rows(), [10, 7]);
  await act(pg, 'undo'); assert.deepEqual(await rows(), [10, 9, 7]);
  await cell(pg, 1, 3).click();
  await act(pg, 'rowadd', 5);
  assert.equal((await rows()).length, 8);
  assert.equal(await pg.locator('[data-km-act=rowadd]').isDisabled(), true);
  await cell(pg, 0, 3).click();
  await act(pg, 'keyadd', 2);
  assert.equal(await pg.locator('[data-km-act=keyadd]').isDisabled(), true);
  assert.equal((await rows())[0], 12);
  await pg.click('[data-km-act=layermenu]');
  await pg.click('[data-km-act=livehome]');
  assert.equal((await KM(pg)).layers[0].rows, null);
}));

// ---- S5: the key picker ----
const searchBox = pg => pg.locator('input[data-km=search]');
const resultVals = pg => pg.locator('.km-results .km-key').evaluateAll(l => l.map(e => e.title));
const isActive = (pg, sel) => pg.evaluate(s => document.activeElement === document.querySelector(s), sel);

test('S5 search by name, character fallback, input keeps focus and identity', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  const sb = searchBox(pg);
  assert.equal(await sb.getAttribute('aria-label'), 'Search keys or type one character');
  assert.equal(await sb.getAttribute('placeholder'), 'Search keys');
  await sb.click();
  await pg.evaluate(() => { window.__sb = document.querySelector('input[data-km=search]'); });
  await pg.type('input[data-km=search]', 'excl');
  assert.ok((await resultVals(pg)).includes('!'));
  assert.equal(await pg.locator('[aria-label="Key groups"]').isVisible(), false);
  assert.equal(await pg.evaluate(() => window.__sb === document.querySelector('input[data-km=search]') && document.activeElement === window.__sb), true);
  for (const q of ['backspace', 'bksp', 'delete']) { await sb.fill(q); assert.ok((await resultVals(pg)).includes('bksp'), q); }
  await sb.fill('comma');
  const cv = await resultVals(pg);
  assert.ok(cv.includes(',') && cv.includes('comma'));
  await sb.fill('zzzzqq');
  assert.equal(await pg.locator('.km-results').innerText(), 'No key matches.');
  await sb.fill('');
  assert.equal(await pg.locator('[aria-label="Key groups"]').isVisible(), true);
  // another layer's name
  await sb.fill('base');
  assert.ok((await resultVals(pg)).includes('mo:base') || (await resultVals(pg)).includes('to:base'));
  // five typed characters: same node, still focused
  await sb.fill('');
  await pg.type('input[data-km=search]', 'hello');
  assert.equal(await pg.evaluate(() => window.__sb === document.querySelector('input[data-km=search]') && document.activeElement === window.__sb), true);
  // Enter assigns a typed character, clears, advances
  await sb.fill('');
  await pg.type('input[data-km=search]', 'é');
  await pg.keyboard.press('Enter');
  assert.equal((await KM(pg)).layers[1].rows[0][0], 'é');
  assert.equal(await sb.inputValue(), '');
  assert.equal(await pg.locator('.km-cell[aria-pressed=true]').getAttribute('data-c'), '1');
  assert.equal(await fk(pg), 'cell:0:1');
  // ArrowDown focuses the first result; Escape clears and refocuses the cell
  await sb.click(); await pg.type('input[data-km=search]', 'shift');
  await pg.keyboard.press('ArrowDown');
  assert.equal(await pg.evaluate(() => document.activeElement.classList.contains('km-key')), true);
  await sb.click(); await pg.keyboard.press('Escape');
  assert.equal(await sb.inputValue(), '');
  assert.equal(await fk(pg), 'cell:0:1');
  // Enter on the already selected cell focuses the search
  await pg.keyboard.press('Enter');
  assert.equal(await isActive(pg, 'input[data-km=search]'), true);
  await storedOk(pg);
}));

test('S5 pinned keys, tabs, rows, current value', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  const picker = pg.locator('[data-km=picker]');
  assert.equal(await picker.getAttribute('role'), 'region');
  assert.equal(await pg.locator('.km-insp').first().innerText().then(t => t.startsWith('Row 1, key 1:')), true);
  assert.equal(await picker.locator('[disabled]').count(), 0);
  assert.deepEqual(await pg.locator('.km-palrow').allInnerTexts(), ['1234567890', 'QWERTYUIOP', 'ASDFGHJKL', 'ZXCVBNM']);
  assert.equal(await pg.locator('.km-picker [role=tab]').count(), 4);
  assert.equal(await pg.locator('.km-tab.km-chip').count(), 0);
  assert.equal(await pg.locator('.km-picker [role=tab][aria-selected=true]').count(), 1);
  await pg.locator('.km-picker [role=tab][aria-selected=true]').focus();
  await pg.keyboard.press('ArrowRight');
  assert.equal(await pg.locator('.km-picker [role=tab][aria-selected=true]').innerText(), 'Symbols');
  assert.equal(await fk(pg), 'ptab:symbols');
  for (const [name, v] of [['Transparent', 'trans'], ['Disabled', 'none'], ['No key', '']]) {
    for (const tab of ['Keys', 'Layers']) {
      await pg.click(`.km-tab:text-is("${tab}")`);
      assert.equal(await pg.locator(`button[aria-label="${name}"]`).isVisible(), true);
    }
    await searchBox(pg).fill('a');
    assert.equal(await pg.locator(`button[aria-label="${name}"]`).isVisible(), true);
    await searchBox(pg).fill('');
    await cell(pg, 0, 0).click();
    await pg.click(`button[aria-label="${name}"]`);
    assert.equal((await KM(pg)).layers[1].rows[0][0], v);
    await cell(pg, 0, 0).click();
  }
  // current value
  await pg.click('.km-tab:text-is("Letters & digits")');
  await cell(pg, 0, 0).click(); await pg.click('.km-key:text-is("Z")');
  await cell(pg, 0, 0).click();
  assert.equal(await pg.locator('.km-key:text-is("Z")').getAttribute('aria-current'), 'true');
  assert.equal(await pg.locator('.km-key.cur').count(), 1);
  // grid Enter on an unselected cell still selects it
  await cell(pg, 1, 1).focus(); await pg.keyboard.press('Enter');
  assert.equal(await pg.locator('.km-cell[aria-pressed=true]').getAttribute('data-r'), '1');
}));

for (const [w, h] of [[1280, 900], [390, 844]]) {
  test(`S5 picker keys and tabs are >= 44px at ${w}`, SKIP, () => withStudio({ width: w, height: h }, async pg => {
    await example(pg);
    await pg.click('[data-km=chip][data-i="1"]');
    await cell(pg, 0, 0).click();
    for (const tab of ['Letters & digits', 'Symbols', 'Keys', 'Layers']) {
      await pg.click(`.km-tab:text-is("${tab}")`);
      const bad = await pg.evaluate(() => [...document.querySelectorAll('.km-key, .km-tab')].filter(e => e.offsetParent !== null).map(e => { const r = e.getBoundingClientRect(); return { t: e.textContent, w: r.width, h: r.height, k: e.classList.contains('km-key') }; }).filter(x => x.h < 43.5 || (x.k && x.w < 43.5)));
      assert.deepEqual(bad, []);
    }
  }));
}

test('S5 phone sheet: docked, cell stays visible, nothing selected shows only the hint', SKIP, async () => {
  if (!chromium) return;
  const srv = http.createServer((q, r) => {
    const p = path.join(ROOT, decodeURIComponent(q.url.split('?')[0]));
    fs.readFile(p, (e, d) => { if (e) { r.writeHead(404); r.end(); } else { r.writeHead(200, { 'content-type': TYPES[path.extname(p)] || 'application/octet-stream' }); r.end(d); } });
  });
  await new Promise(r => srv.listen(0, '127.0.0.1', r));
  let browser;
  try { browser = await chromium.launch(); } catch (e) { srv.close(); return; }
  try {
    const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, hasTouch: true });
    const pg = await ctx.newPage();
    await pg.goto(`http://127.0.0.1:${srv.address().port}/web-config/studio.html`);
    await pg.waitForSelector('.tabbtn');
    await example(pg);
    await pg.click('[data-km=chip][data-i="1"]');
    await act(pg, 'rowadd', 5);
    assert.equal((await pg.locator('[data-km=cell][data-c="0"]').count()), 8);
    const vis = await pg.evaluate(() => [...document.querySelectorAll('.km-picker > *')].filter(e => e.offsetParent !== null || getComputedStyle(e).position === 'fixed').map(e => e.className));
    assert.deepEqual(vis, ['km-insp']);
    assert.equal(await pg.locator('.km-insp').innerText(), 'Pick a key on the board.');
    await cell(pg, 0, 0).tap();
    const geo = () => pg.evaluate(() => {
      const c = document.querySelector('.km-cell[aria-pressed=true]').getBoundingClientRect();
      const p = document.querySelector('.km-picker').getBoundingClientRect();
      const s = document.querySelector('input[data-km=search]').getBoundingClientRect();
      return { cb: c.bottom, ct: c.top, pt: p.top, ph: p.height, st: s.top, sb: s.bottom, ih: innerHeight };
    });
    let g = await geo();
    assert.ok(g.ct >= 0 && g.cb <= g.pt + 1, JSON.stringify(g));
    assert.ok(g.st >= 0 && g.sb <= g.ih, JSON.stringify(g));
    assert.ok(g.ph <= g.ih * 0.45 + 1, JSON.stringify(g));
    await pg.locator('.km-key:text-is("Q")').tap();
    const edited = await pg.evaluate(() => { const e = document.querySelector('[data-km=cell][data-r="0"][data-c="0"]'); const r = e.getBoundingClientRect(); return { top: r.top, bottom: r.bottom, t: e.innerText, ih: innerHeight }; });
    assert.equal(edited.t, 'Q');
    assert.ok(edited.top >= -1 && edited.bottom <= edited.ih, JSON.stringify(edited));
    await pg.screenshot({ path: path.join(os.tmpdir(), 'cp-s5-phone.png') });
    // a bottom-row key
    await cell(pg, 7, 0).tap();
    g = await geo();
    assert.ok(g.ct >= 0 && g.cb <= g.pt + 1, JSON.stringify(g));
    await pg.click('[data-km-act=pickdone]');
    assert.equal(await fk(pg), 'cell:7:0');
  } finally { await browser.close(); srv.close(); }
});

for (const [w, h] of [[320, 640], [640, 480], [390, 844]]) {
  test(`a11y phone sheet never covers the focused row/key tool at ${w}x${h}`, SKIP, () => withStudio({ width: w, height: h }, async pg => {
    await example(pg);
    await pg.click('[data-km=chip][data-i="1"]');
    await cell(pg, 0, 0).click();
    for (let i = 0; i < 12; i++) {
      await pg.keyboard.press('Tab');
      const r = await pg.evaluate(() => {
        const a = document.activeElement; if (!a || !a.closest('.km-root') || a.closest('.km-picker')) return null;
        const b = a.getBoundingClientRect(); const e = document.elementFromPoint(b.left + b.width / 2, b.top + b.height / 2);
        return { name: a.getAttribute('aria-label') || a.textContent, ok: e === a || a.contains(e) || (e && e.closest('label') === a.closest('label') && !e.closest('.km-picker')) };
      });
      if (r) assert.ok(r.ok, `${w}x${h} covered: ${r.name}`);
    }
  }));
}

// ---- S6: layers like Oryx tabs ----
const addVia = async (pg, act) => { await pg.click('[data-km=addlayer]'); await pg.click(`[data-km-act=${act}]`); };
const lmenu = async (pg, act) => { if (!(await pg.locator('[data-km=layermenu]').count())) await pg.click('[data-km-act=layermenu]'); await pg.click(`[data-km=layermenu] [data-km-act=${act}]`); };
const validStored = pg => pg.evaluate(() => { const r = ClackpadKeymap.validate(JSON.parse(buildExportJson().prefs.keymap_v1.v)); return { ok: r.ok, repairs: r.repairs }; });

test('S6 chip strip: numbers, count, aria, 8 layers disables add and Duplicate', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  assert.deepEqual(await chips(pg), ['⌂ Base', '1 Fn', '+ Layer']);
  assert.equal(await pg.locator('.km-count').innerText(), '2 of 8');
  assert.equal(await pg.getAttribute('[data-km=chip][data-i="1"]', 'aria-label'), 'Layer 1: Fn, no key leads here');
  assert.equal(await pg.getAttribute('[data-km=chip][data-i="0"]', 'aria-label'), 'Layer 0: Base, home layer');
  assert.equal(await pg.getAttribute('[data-km=addlayer]', 'aria-label'), 'Add a layer');
  assert.equal(await pg.getAttribute('[data-km=addlayer]', 'aria-expanded'), 'false');
  for (let i = 0; i < 6; i++) await addBlank(pg);
  assert.equal(await pg.locator('.km-count').innerText(), '8 of 8');
  assert.equal(await pg.locator('[data-km=addlayer]').isDisabled(), true);
  await pg.click('[data-km-act=layermenu]');
  assert.equal(await pg.locator('[data-km-act=dup]').isDisabled(), true);
  await storedOk(pg);
}));

test('S6 Name follows typing in the chip; add choices; templates validate', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  const nm = pg.locator('#km-layer-name');
  assert.equal(await pg.locator('label[for=km-layer-name]').innerText(), 'Name');
  await nm.fill(''); await nm.focus();
  for (const ch of 'Numbers') {
    await pg.keyboard.type(ch);
    assert.match(await pg.locator('[data-km=chip][data-i="1"]').innerText(), /^1 /);
    assert.equal(await fk(pg), 'in:label');
  }
  assert.equal(await pg.locator('[data-km=chip][data-i="1"]').innerText(), '1 Numbers');
  assert.equal(await pg.getAttribute('[data-km=chip][data-i="1"]', 'aria-label'), 'Layer 1: Numbers, no key leads here');
  await pg.keyboard.press('Tab');

  await pg.click('[data-km=addlayer]');
  assert.equal(await pg.getAttribute('[data-km=addlayer]', 'aria-expanded'), 'true');
  assert.equal(await pg.getAttribute('[data-km=addmenu]', 'aria-label'), 'New layer');
  await pg.keyboard.press('Escape');
  assert.equal(await pg.locator('[data-km=addmenu]').count(), 0);
  assert.equal(await fk(pg), 'chip:add');
  await pg.click('[data-km=addlayer]'); await pg.click('[data-km=addlayer]');
  assert.equal(await pg.locator('[data-km=addmenu]').count(), 0);

  await addVia(pg, 'add-blank');
  let km = await KM(pg);
  assert.equal(km.layers[2].name, 'Layer 2');
  assert.equal(await pg.locator('[data-km=chip][aria-current=true]').getAttribute('data-i'), '2');
  assert.equal(await pg.locator('[data-km=addmenu]').count(), 0);
  assert.deepEqual(await validStored(pg), { ok: true, repairs: 0 });

  await addVia(pg, 'add-numbers');
  km = await KM(pg);
  const N = km.layers[3];
  assert.equal(N.name, 'Numbers');
  assert.deepEqual(N.rows[0], '1234567890'.split(''));
  assert.ok(N.rows[2].includes('tg:' + N.id));
  assert.deepEqual(await validStored(pg), { ok: true, repairs: 0 });

  await pg.click('[data-km=chip][data-i="1"]');
  await addVia(pg, 'add-copy');
  km = await KM(pg);
  assert.equal(km.layers[2].name, 'Numbers copy');
  assert.deepEqual(await validStored(pg), { ok: true, repairs: 0 });
}));

test('S6 Duplicate: copy after the current layer, exit rewritten, Copy disabled on a live home', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km=addlayer]');
  assert.equal(await pg.locator('[data-km-act=add-copy]').isDisabled(), true);
  await pg.keyboard.press('Escape');
  await pg.click('[data-km-act=layermenu]');
  assert.equal(await pg.locator('[data-km-act=dup]').isDisabled(), true);
  assert.equal(await pg.locator('[data-km-act=clear]').isDisabled(), true);
  await pg.click('[data-km=chip][data-i="1"]');
  await lmenu(pg, 'dup');
  const km = await KM(pg);
  assert.equal(km.layers.length, 3);
  assert.equal(km.layers[2].name, 'Fn copy');
  assert.ok(km.layers[2].rows.flat().includes('tg:' + km.layers[2].id));
  assert.ok(!km.layers[2].rows.flat().includes('tg:fn'));
  assert.ok(km.layers[1].rows.flat().includes('tg:fn'));
  assert.equal(await pg.locator('[data-km=chip][aria-current=true]').getAttribute('data-i'), '2');
  assert.equal(await pg.locator('[data-km=layermenu]').count(), 0);
  assert.match(await status(pg), /^Saved/);
}));

test('S6 Move left/right keeps ids; Home never moves', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await addBlank(pg);   // layer2
  const order = async () => (await KM(pg)).layers.map(l => l.name);
  await pg.click('[data-km-act=layermenu]');
  assert.equal(await pg.locator('[data-km-act=right]').isDisabled(), true);
  await pg.click('[data-km=chip][data-i="1"]');
  await pg.click('[data-km-act=layermenu]');
  assert.equal(await pg.locator('[data-km-act=left]').isDisabled(), true);
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=layermenu]');
  assert.equal(await pg.locator('[data-km-act=left]').isDisabled(), true);
  assert.equal(await pg.locator('[data-km-act=right]').isDisabled(), true);
  // point Base at layer2 and Fn at layer2 so references must survive a move
  await pg.click('[data-km=chip][data-i="2"]');
  await lmenu(pg, 'left');
  assert.deepEqual(await order(), ['Base', 'Layer 2', 'Fn']);
  assert.equal(await pg.locator('[data-km=chip][aria-current=true]').getAttribute('data-i'), '1');
  assert.equal(await pg.locator('[data-km=layermenu]').count(), 0);
  await lmenu(pg, 'right');
  assert.deepEqual(await order(), ['Base', 'Fn', 'Layer 2']);
  await storedOk(pg);
}));

test('S6 Clear keeps shape, one Undo restores', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await addBlank(pg);   // layer2: not targeted, so clearing leaves a valid keymap
  await cell(pg, 0, 0).click(); await pg.click('.km-key:text-is("Z")');
  const before = (await KM(pg)).layers[2].rows;
  await lmenu(pg, 'clear');
  const after = (await KM(pg)).layers[2].rows;
  assert.deepEqual(after.map(r => r.length), before.map(r => r.length));
  assert.ok(after.flat().every(v => v === 'none'));
  await pg.click('[data-km-act=undo]');
  assert.deepEqual((await KM(pg)).layers[2].rows, before);
}));

test('S6 Layer id field and renames', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  await addBlank(pg);   // layer2 (selected); a to: target needs an exit key
  await cell(pg, 0, 0).click();
  await pg.click('.km-tab:text-is("Layers")');
  await pg.click('[data-km-act=exitkey]');
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  await pg.click('.km-tab:text-is("Layers")');
  await pg.click('[data-op=to]');
  await pg.click('.km-key[title="to:layer2"]');
  await pg.click('[data-km=chip][data-i="2"]');
  await pg.click('[data-km-act=layermenu]');
  await pg.locator('.km-adv summary').click();
  const idIn = pg.locator('#km-layer-id');
  const toastBefore = await pg.getAttribute('#toast', 'class');
  await idIn.fill('9x'); await idIn.blur(); await pg.evaluate(() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r))));
  assert.equal(await idIn.getAttribute('aria-invalid'), 'true');
  const d = await idIn.getAttribute('aria-describedby');
  assert.match(await pg.locator('#' + d).innerText(), /^Use a-z, 0-9/);
  assert.equal(await pg.getAttribute('#toast', 'class'), toastBefore);
  assert.equal(await pg.locator('[data-km=layermenu]').count(), 1);
  assert.equal(await pg.locator('.km-adv').getAttribute('open'), '');
  assert.equal(await idIn.inputValue(), '9x');
  assert.equal((await KM(pg)).layers[2].id, 'layer2');
  await idIn.fill('base'); await idIn.blur(); await pg.evaluate(() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r))));
  assert.match(await pg.locator('.km-err').innerText(), /Another layer/);
  await idIn.fill('nums'); await idIn.blur(); await pg.evaluate(() => new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r))));
  const km = await KM(pg);
  assert.equal(km.layers[2].id, 'nums');
  assert.equal(km.layers[1].rows[0][0], 'to:nums');
  assert.equal(await pg.locator('.km-err').count(), 0);
  await storedOk(pg);
}));

test('S6 Layers tab: two steps, op stays checked, exit only off home, Open jump', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await addVia(pg, 'add-numbers');   // layer id from generator
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  await pg.click('.km-tab:text-is("Layers")');
  assert.equal(await pg.locator('.km-picker [role=radiogroup][aria-label="Layer key type"] [role=radio]').count(), 4);
  assert.equal(await pg.locator('.km-picker [role=radio]').count(), 4);
  assert.equal(await pg.locator('.km-dest').count(), 2);
  assert.equal(await pg.locator('[data-km-act=exitkey]').count(), 1);
  assert.equal(await pg.locator('.km-picker [role=radio][aria-checked=true]').getAttribute('data-op'), 'mo');
  assert.deepEqual(await pg.locator('[role=radio] .km-ksub').allInnerTexts(), ['while held', 'tap on, tap off', 'switch and stay', 'next key only']);
  await pg.locator('[data-op=mo]').focus();
  await pg.keyboard.press('ArrowRight');
  assert.equal(await pg.locator('[role=radio][aria-checked=true]').getAttribute('data-op'), 'tg');
  assert.equal(await fk(pg), 'op:tg');
  assert.equal(await pg.locator('[role=radio][tabindex="0"]').count(), 1);
  const nid = (await KM(pg)).layers[2].id;
  await pg.click(`.km-dest[aria-label="Toggle Numbers"]`);
  assert.equal((await KM(pg)).layers[1].rows[0][0], 'tg:' + nid);
  assert.equal(await pg.locator('[role=radio][aria-checked=true]').getAttribute('data-op'), 'tg');
  await cell(pg, 0, 0).click();
  assert.equal(await cell(pg, 0, 0).innerText(), 'toggle\n2 Numbers');
  // jump
  await pg.click('[data-km-act=jump]');
  assert.equal(await pg.getAttribute('[data-km=chip][data-i="2"]', 'aria-current'), 'true');
  // home: no exit
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  await cell(pg, 0, 0).click();
  await pg.click('.km-tab:text-is("Layers")');
  assert.equal(await pg.locator('[data-km-act=exitkey]').count(), 0);
  assert.equal(await pg.locator('.km-dest').count(), 2);
  assert.match(await pg.locator('.km-dest').first().innerText(), /^1 /);
  await pg.click('[data-op=mo]');
  await pg.click('.km-key[title="mo:fn"]');
  await cell(pg, 0, 0).click();
  assert.equal(await pg.locator('[data-km-act=jump]').innerText(), 'Open Fn');
  await pg.click('[data-km-act=jump]');
  assert.equal(await pg.getAttribute('[data-km=chip][data-i="1"]', 'aria-current'), 'true');
  assert.equal(await fk(pg), 'chip:1');
}));

test('S6 single layer: Add another layer first, opens the add row', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await lmenu(pg, 'delete');
  await pg.click('[data-km-act=edit-grid]');
  await cell(pg, 0, 0).click();
  await pg.click('.km-tab:text-is("Layers")');
  assert.equal(await pg.locator('.km-picker').innerText().then(t => t.includes('Add another layer first.')), true);
  await pg.click('[data-km-act=addfirst]');
  assert.equal(await pg.locator('[data-km=addmenu]').count(), 1);
  assert.equal(await fk(pg), 'add:blank');
}));

test('S6 Layer menu: keyboard, 44px, Delete + Undo; names are literal text', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  const nm = pg.locator('#km-layer-name');
  await nm.fill('<b>x</b>'); await nm.blur();
  assert.equal(await pg.locator('[data-km=chip][data-i="1"]').innerText(), '1 <b>x</b>');
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  await cell(pg, 0, 0).click();
  await pg.click('.km-tab:text-is("Layers")');
  assert.match(await pg.locator('.km-dest').first().innerText(), /<b>x<\/b>/);
  await pg.click('.km-dest');
  assert.match(await cell(pg, 0, 0).innerText(), /<b>x<\/b>/);
  assert.equal(await pg.locator('.km-root b').count(), 0);
  await pg.click('[data-km=chip][data-i="1"]');
  await pg.locator('[data-km-act=layermenu]').focus();
  await pg.keyboard.press('Enter');
  assert.equal(await pg.getAttribute('[data-km-act=layermenu]', 'aria-expanded'), 'true');
  const hs = await pg.evaluate(() => [...document.querySelectorAll('[data-km=layermenu] button, [data-km=layermenu] summary, [data-km=layermenu] input')].map(e => e.getBoundingClientRect().height));
  assert.ok(hs.length >= 6 && hs.every(h => h >= 43.5), JSON.stringify(hs));
  await pg.locator('[data-km=layermenu] button').first().focus();
  await pg.keyboard.press('Escape');
  assert.equal(await pg.locator('[data-km=layermenu]').count(), 0);
  assert.equal(await fk(pg), 'act:layermenu');
  await lmenu(pg, 'delete');
  assert.deepEqual(await chips(pg), ['⌂ Base !', '+ Layer']);   // the key that led to it became 'none': Q is missing at home
  await pg.click('[data-km-act=undo]');
  assert.deepEqual(await chips(pg), ['⌂ Base !', '1 <b>x</b>', '+ Layer']);   // Q is still replaced by the layer key
  await storedOk(pg);
}));

test('S6 phone: single-row strip, no page overflow, menu buttons >= 44px', SKIP, () => withStudio({ width: 390, height: 844 }, async pg => {
  await example(pg);
  for (let i = 0; i < 5; i++) await addBlank(pg);
  const m = await pg.evaluate(() => { const s = document.querySelector('.km-chips'); const tops = new Set([...s.children].map(c => Math.round(c.getBoundingClientRect().top + c.getBoundingClientRect().height / 2))); return { rows: tops.size, sw: s.scrollWidth, cw: s.clientWidth, doc: document.documentElement.scrollWidth, iw: innerWidth }; });
  assert.equal(m.rows, 1);
  assert.ok(m.sw > m.cw);
  assert.equal(m.doc, m.iw);
  await pg.click('[data-km-act=layermenu]');
  await pg.click('[data-km=addlayer]');
  const hs = await pg.evaluate(() => [...document.querySelectorAll('.km-menu button')].map(e => e.getBoundingClientRect().height));
  assert.ok(hs.every(h => h >= 43.5), JSON.stringify(hs));
  assert.equal(await pg.evaluate(() => document.documentElement.scrollWidth), 390);
}));

// ---- S7: copy key (sticky paste mode) and swap keys ----
const mode = pg => pg.locator('[data-km=mode]');
const undoAll = async (pg, n) => { for (let i = 0; i < n; i++) await pg.keyboard.press('Control+z'); };

test('S7 paste mode: stamps a value, survives chip clicks, Done ends it', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 2, 0).click();
  await pg.click('.km-key:text-is("Disabled ✕")');   // advances to (2,1); (2,0) is now none
  assert.equal((await KM(pg)).layers[1].rows[2][0], 'none');
  await cell(pg, 2, 0).click();
  assert.equal(await mode(pg).count(), 0);
  const cp = pg.locator('[data-km-act=copy]');
  assert.equal(await cp.getAttribute('aria-label'), 'Copy this key, then tap keys to paste it');
  assert.ok((await cp.boundingBox()).height >= 43.5);
  assert.ok((await pg.locator('[data-km-act=swap]').boundingBox()).height >= 43.5);
  await cp.click();
  assert.match(await mode(pg).innerText(), /^Pasting disabled key: tap keys\./);
  assert.match(await pg.locator('[data-km=mode-live]').innerText(), /^Pasting disabled key/);
  assert.equal(await pg.getAttribute('[data-km=mode-live]', 'role'), 'status');
  const done = pg.locator('[data-km-act=done]');
  assert.equal(await done.getAttribute('aria-label'), 'Stop pasting');
  assert.ok((await done.boundingBox()).height >= 43.5);
  assert.ok((await mode(pg).boundingBox()).height >= 43.5);
  assert.match(await pg.getAttribute('.km-board', 'class'), /km-mode-paste/);
  const before = await stored(pg);
  for (const c of [1, 2, 3, 4, 5]) await cell(pg, 1, c).click();
  assert.equal(await mode(pg).count(), 1);
  const rows = (await KM(pg)).layers[1].rows;
  assert.deepEqual(rows[1].slice(1, 6), ['none', 'none', 'none', 'none', 'none']);
  assert.equal(await pg.getAttribute('[data-km=cell][data-r="1"][data-c="5"]', 'aria-pressed'), 'true');
  // typing and Delete are suspended; Escape is not a deselect while a mode is active
  await pg.keyboard.press('5'); await pg.keyboard.press('Delete');
  assert.deepEqual((await KM(pg)).layers[1].rows, rows);
  // survives a layer-chip click (and a new layer)
  await pg.click('[data-km=chip][data-i="0"]');
  assert.equal(await mode(pg).count(), 1);
  await pg.click('[data-km=chip][data-i="1"]');
  await addBlank(pg);
  assert.equal(await mode(pg).count(), 1);
  await cell(pg, 0, 0).click();
  assert.equal((await KM(pg)).layers[2].rows[0][0], 'none');
  await storedOk(pg);
  await pg.click('[data-km-act=done]');
  assert.equal(await mode(pg).count(), 0);
  const after = await stored(pg);
  await cell(pg, 0, 1).click();
  assert.equal(await stored(pg), after);
  assert.notEqual(before, after);
}));

test('S7 swap keys, also across layers, one undo step', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  const sw = pg.locator('[data-km-act=swap]');
  assert.equal(await sw.getAttribute('aria-label'), 'Swap this key with another');
  await sw.click();
  assert.match(await mode(pg).innerText(), /^Swapping 1: tap the other key\./);
  assert.equal(await pg.getAttribute('[data-km-act=done]', 'aria-label'), 'Cancel swap');
  assert.match(await cell(pg, 0, 0).getAttribute('class'), /\bsrc\b/);
  await cell(pg, 0, 1).click();
  assert.equal(await mode(pg).count(), 0);
  let r = (await KM(pg)).layers[1].rows[0];
  assert.deepEqual(r.slice(0, 2), ['2', '1']);
  assert.equal(await cell(pg, 0, 1).getAttribute('aria-pressed'), 'true');
  assert.equal(await pg.evaluate(() => document.activeElement.getAttribute('data-fk')), 'cell:0:1');
  await pg.click('[data-km-act=undo]');
  r = (await KM(pg)).layers[1].rows[0];
  assert.deepEqual(r.slice(0, 2), ['1', '2']);

  // across layers: Fn (0,0) = '1' with the new Numbers-like layer cell
  await addBlank(pg);            // layer 2, all trans over a live home -> none
  const snap = await KM(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  await sw.click();
  await pg.click('[data-km=chip][data-i="2"]');
  assert.equal(await mode(pg).count(), 1);
  assert.doesNotMatch(await cell(pg, 0, 0).getAttribute('class'), /\bsrc\b/);
  await cell(pg, 0, 0).click();
  const km = await KM(pg);
  assert.equal(km.layers[1].rows[0][0], snap.layers[2].rows[0][0]);
  assert.equal(km.layers[2].rows[0][0], '1');
  assert.equal(await mode(pg).count(), 0);
  await storedOk(pg);
  await undoAll(pg, 1);
  assert.deepEqual(await KM(pg), snap);
}));

test('S7 swap: clicking the source cancels without an undo entry', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  const undoLabel = () => pg.getAttribute('[data-km-act=undo]', 'aria-label');
  const u0 = await undoLabel(), s0 = await stored(pg);
  await pg.click('[data-km-act=swap]');
  await cell(pg, 0, 0).click();
  assert.equal(await mode(pg).count(), 0);
  assert.equal(await undoLabel(), u0);
  assert.equal(await stored(pg), s0);
}));

test('S7 keyboard: Ctrl+C / Ctrl+V, one undo per paste, Escape order, typing suspended', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  const orig = await stored(pg);
  await pg.keyboard.press('Control+v');   // no mode: nothing
  await cell(pg, 0, 0).click();
  await pg.keyboard.press('Control+v');
  assert.equal(await stored(pg), orig);
  await pg.keyboard.press('Control+c');
  assert.equal(await mode(pg).count(), 1);
  await pg.keyboard.press('ArrowRight');
  await pg.keyboard.press('Control+v');
  assert.equal((await KM(pg)).layers[1].rows[0][1], '1');
  await pg.keyboard.press('ArrowRight'); await pg.keyboard.press('Control+v');
  await pg.keyboard.press('ArrowRight'); await pg.keyboard.press('Control+v');
  assert.deepEqual((await KM(pg)).layers[1].rows[0].slice(0, 4), ['1', '1', '1', '1']);
  await pg.keyboard.press('5');
  assert.deepEqual((await KM(pg)).layers[1].rows[0].slice(0, 4), ['1', '1', '1', '1']);
  // Enter on the focused cell pastes too
  await pg.keyboard.press('ArrowRight'); await pg.keyboard.press('Enter');
  assert.equal((await KM(pg)).layers[1].rows[0][4], '1');
  await undoAll(pg, 4);
  assert.equal(await stored(pg), orig);
  assert.equal(await mode(pg).count(), 0);   // undo ends the mode

  // Escape: leaves the mode first, deselects second
  await cell(pg, 0, 2).click();
  await pg.click('[data-km-act=copy]');
  await pg.keyboard.press('Escape');
  assert.equal(await mode(pg).count(), 0);
  assert.equal(await pg.locator('[data-km=cell][aria-pressed=true]').count(), 1);
  await pg.keyboard.press('Escape');
  assert.equal(await pg.locator('[data-km=cell][aria-pressed=true]').count(), 0);
}));

test('S7 Ctrl+C in the search or Name input does not enter paste mode; Remove keymap ends a mode', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  await pg.locator('[data-km=search]').click();
  await pg.keyboard.type('abc'); await pg.keyboard.press('Control+a'); await pg.keyboard.press('Control+c');
  assert.equal(await mode(pg).count(), 0);
  await pg.locator('#km-layer-name').click();
  await pg.keyboard.press('Control+c');
  assert.equal(await mode(pg).count(), 0);
  await cell(pg, 0, 0).click();
  await pg.click('[data-km-act=copy]');
  pg.once('dialog', d => d.accept());
  await pg.click('[data-km-act=remove]');
  assert.equal(await mode(pg).count(), 0);
}));

test('S7 phone: picker is not docked in a mode and cells are tappable', SKIP, () => withStudio({ width: 390, height: 844 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  assert.equal(await pg.evaluate(() => getComputedStyle(document.querySelector('[data-km=picker]')).position), 'sticky');
  await pg.click('[data-km-act=copy]');
  assert.notEqual(await pg.evaluate(() => getComputedStyle(document.querySelector('[data-km=picker]')).position), 'sticky');
  await cell(pg, 1, 1).click();
  assert.equal((await KM(pg)).layers[1].rows[1][1], '1');
  assert.equal(await pg.evaluate(() => document.documentElement.scrollWidth), 390);
}));

// ---- S8: errors that say where, reachability, starter, layers-off prompt ----
const cls = (loc, c) => loc.evaluate((e, k) => e.classList.contains(k), c);
const chip = (pg, i) => pg.locator(`[data-km=chip][data-i="${i}"]`);
const starterNow = pg => pg.click('.tabbtn:text-is("Layers")').then(() => pg.click('[data-km-act=example]'));

test('S8 starter example works: no warnings, home grid with a hold key', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await starterNow(pg);
  assert.equal(await pg.locator('.km-chip.warn, .km-chip.err').count(), 0);
  assert.match(await status(pg), /^Saved: 2 layers\.$/);
  assert.equal(await cls(pg.locator('[data-km=status]'), 'ok'), true);
  const r = await pg.evaluate(() => { const v = buildExportJson().prefs.keymap_v1.v; const p = ClackpadKeymap.parse(v); return { ok: p.ok, repairs: p.repairs, km: JSON.parse(v) }; });
  assert.equal(r.ok, true); assert.equal(r.repairs, 0);
  assert.ok(r.km.layers[0].rows.some(row => row.includes('mo:fn')));
  assert.equal(await pg.locator('p.field-note:text-is("No keymap yet. Start from an example or import one.")').count(), 0);
}));

test('S8 empty state: one line, three buttons', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await pg.click('.tabbtn:text-is("Layers")');
  assert.equal(await pg.locator('p.field-note:text-is("No keymap yet. Start from an example or import one.")').count(), 1);
  for (const a of ['example', 'start-live', 'import']) assert.ok((await pg.locator(`[data-km-act=${a}]`).boundingBox()).height >= 44);
}));

test('S8 live home: Fn is unreachable until the home becomes a grid and gets a hold key', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await pg.click('.tabbtn:text-is("Layers")');
  await pg.click('[data-km-act=start-live]');
  assert.equal(await cls(chip(pg, 1), 'warn'), true);
  assert.match(await chip(pg, 1).getAttribute('aria-label'), /no key leads here/);
  assert.match(await status(pg), /1 layer cannot be reached\./);
  await chip(pg, 1).click();
  assert.equal(await pg.locator('.km-reach').innerText().then(t => t.includes('No key in this keymap leads to this layer.')), true);
  const before = (await KM(pg)).layers[1].rows;
  await pg.click('[data-km-act=fix-homegrid]');
  assert.deepEqual((await KM(pg)).layers[1].rows, before);
  assert.equal(await chip(pg, 1).getAttribute('aria-current'), 'true');
  assert.equal(await pg.locator('[data-km-act=fix-homegrid]').count(), 0);
  assert.equal((await pg.locator('[data-km-act=fix-reach]').boundingBox()).height >= 44, true);
  await pg.click('[data-km-act=fix-reach]');
  assert.equal(await cls(chip(pg, 1), 'warn'), false);
  assert.ok((await KM(pg)).layers[0].rows.slice(-1)[0].includes('mo:fn'));
  assert.match(await status(pg), /^Saved/);
  assert.equal(await pg.locator('.km-reach').count(), 0);
}));

test('S8 a blank layer on the example is unreachable; the hold key fixes it and undo reverts', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await starterNow(pg);
  await addBlank(pg);
  assert.equal(await cls(chip(pg, 2), 'warn'), true);
  assert.match(await status(pg), /1 layer cannot be reached\./);
  assert.equal(await cls(pg.locator('[data-km=status]'), 'warn'), true);
  await pg.click('[data-km-act=fix-reach]');
  assert.equal(await cls(chip(pg, 2), 'warn'), false);
  assert.match(await status(pg), /^Saved: 3 layers\.$/);
  const row = (await KM(pg)).layers[0].rows.slice(-1)[0];
  assert.ok(row.includes('mo:' + (await KM(pg)).layers[2].id));
  await act(pg, 'undo');
  assert.equal(await cls(chip(pg, 2), 'warn'), true);
}));

test('S8 no exit: the status names the layer; Show and Add exit key; one Undo', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await starterNow(pg);
  await addBlank(pg);   // layer 2, current
  await chip(pg, 1).click();
  await cell(pg, 0, 0).click();
  await pg.click('.km-tab:text-is("Layers")');
  await pg.click('[data-op=to]');
  await pg.click('.km-dest[aria-label="Go to Layer 2"]');
  const st = await status(pg);
  assert.match(st, /^Not saved: Layer "Layer 2" has no way out\. Your last valid keymap is still in use\.$/);
  assert.equal(await cls(chip(pg, 2), 'err'), true);
  assert.equal(await cls(chip(pg, 1), 'err'), false);
  assert.equal(await cls(chip(pg, 0), 'err'), false);
  assert.match(await chip(pg, 2).getAttribute('aria-label'), /has a problem/);
  assert.match(await chip(pg, 2).innerText(), / !$/);
  assert.equal((await pg.locator('[data-km-act=show]').boundingBox()).height >= 44, true);
  assert.equal(await pg.locator('[data-km-act=show]').getAttribute('aria-label'), 'Show the problem');
  await pg.click('[data-km-act=show]');
  assert.equal(await chip(pg, 2).getAttribute('aria-current'), 'true');
  assert.match(await fk(pg), /^cell:/);
  const id = await pg.evaluate(() => { const d = JSON.parse(buildExportJson().prefs.keymap_v1.v); return d.layers[2].id; });
  await pg.click('[data-km-act=fix-exit]');
  assert.match(await status(pg), /^Saved/);
  assert.ok((await KM(pg)).layers[2].rows.flat().includes('tg:' + id));
  assert.equal(await pg.locator('[data-km-act=fix-exit]').isVisible(), false);
  await act(pg, 'undo');
  assert.match(await status(pg), /^Not saved: /);
  assert.equal(await cls(chip(pg, 2), 'err'), true);
}));

test('S8 home letters: missing keeps the old sentence; a duplicate marks both cells', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await starterNow(pg);
  await cell(pg, 0, 9).click();
  await pg.click('[data-fk="pin:none"]');
  const st = await status(pg);
  assert.match(st, /^Not saved: Home layer: every letter/);
  assert.match(st, /Missing: P\./);
  assert.match(st, /still in use/);
  assert.equal(await cls(chip(pg, 0), 'err'), true);
  await cell(pg, 0, 9).click();
  await pg.click('.km-key:text-is("Q")');   // P -> Q: P missing and Q twice (dup is reported first)
  const st2 = await status(pg);
  assert.match(st2, /^Not saved: Home layer: Q appears twice\./);
  for (const c of [0, 9]) {
    assert.equal(await cls(cell(pg, 0, c), 'err'), true);
    assert.equal(await cell(pg, 0, c).getAttribute('aria-invalid'), 'true');
  }
  assert.equal(await cell(pg, 0, 1).getAttribute('aria-invalid'), null);
  await pg.click('[data-km-act=show]');
  assert.equal(await fk(pg), 'cell:0:0');
}));

test('S8 locate: pure helper, null falls back to the plain text', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await pg.click('.tabbtn:text-is("Layers")');
  const r = await pg.evaluate(() => {
    const P = ClackpadLayersPanel, K = ClackpadKeymap;
    const d = K.starter();
    return { ok: P.locate(d, { ok: true }), shape: P.locate(d, { ok: false, error: 'layer_shape' }),
      dup: P.locate({ layers: [{ id: 'a', rows: null }, { id: 'a', rows: [['x']] }] }, { ok: false, error: 'layer_dup' }),
      reach: [...P.reach(d)] };
  });
  assert.equal(r.ok, null); assert.equal(r.shape, null);
  assert.deepEqual(r.dup.layers, [0, 1]);
  assert.match(r.dup.detail, /share the id "a"/);
  assert.deepEqual(r.reach, ['base']);
}));

test('S8 hover or focus on a layer chip lights the keys that lead there', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await starterNow(pg);
  const lit = () => pg.evaluate(() => [...document.querySelectorAll('.km-cell.to-here')].map(e => e.getAttribute('data-v')));
  await chip(pg, 1).hover();
  assert.deepEqual(await lit(), ['mo:fn']);
  await pg.mouse.move(700, 600);
  assert.deepEqual(await lit(), []);
  await chip(pg, 1).focus();
  assert.deepEqual(await lit(), ['mo:fn']);
  await chip(pg, 0).focus();
  assert.deepEqual(await lit(), []);
  await chip(pg, 1).click();
  await chip(pg, 1).focus();
  assert.ok((await lit()).length === 1 && (await lit())[0] === 'tg:fn');
}));

test('S8 Turn layers on prompt', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await starterNow(pg);
  const btn = pg.locator('[data-km-act=turnon]');
  assert.equal(await btn.isVisible(), true);
  assert.ok((await btn.boundingBox()).height >= 44);
  await btn.click();
  assert.equal(await pg.evaluate(() => buildExportJson().prefs.keymap_on.v), true);
  assert.equal(await pg.locator('.km-bar .switch input').first().isChecked(), true);
  assert.equal(await btn.isVisible(), false);
}));

test('S8 phone: new status buttons fit and are 44px', SKIP, () => withStudio({ width: 390, height: 844 }, async pg => {
  await starterNow(pg);
  await addBlank(pg);
  const m = await pg.evaluate(() => ({ doc: document.documentElement.scrollWidth, iw: innerWidth }));
  assert.equal(m.doc, m.iw);
  for (const a of ['turnon', 'fix-reach']) assert.ok((await pg.locator(`[data-km-act=${a}]`).boundingBox()).height >= 44);
}));

// ---- S9: accessibility and house-rule sweep ----
const SWEEP_SEL = '.km-root button, .km-root input:not([type=file]), .km-root [role=tab], .km-root [role=radio], .km-root summary';
async function sweep(pg) {
  return pg.evaluate(sel => {
    const bad = { unnamed: [], small: [], nokey: [] };
    document.querySelectorAll(sel).forEach(e => {
      if (e.offsetParent === null) return;
      const name = (e.getAttribute('aria-label') || (e.labels && e.labels[0] && e.labels[0].textContent) || e.textContent || e.title || '').trim();
      const id = e.tagName + ':' + (e.getAttribute('data-fk') || e.className || e.textContent.slice(0, 20));
      if (!name) bad.unnamed.push(id);
      if (e.tagName !== 'SUMMARY' && !e.getAttribute('data-fk')) bad.nokey.push(id);
      let box = e;
      if (e.type === 'checkbox') box = e.closest('label') || e;
      let h = box.getBoundingClientRect().height;
      if (box.classList && box.classList.contains('switch') && Math.round(box.getBoundingClientRect().width) === 44) h = 44;
      if (h < 43.5) bad.small.push(id + ' h=' + h);
      if (/km-(key|cell|add)\b/.test(e.className) && e.getBoundingClientRect().width < 43.5) bad.small.push(id + ' w=' + e.getBoundingClientRect().width);
    });
    return bad;
  }, SWEEP_SEL);
}
function lum(rgb) {
  const [r, g, b] = rgb.match(/\d+/g).slice(0, 3).map(Number).map(v => { v /= 255; return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}
const contrast = (a, b) => { const x = lum(a), y = lum(b); return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05); };

for (const vp of [{ width: 390, height: 844 }, { width: 1280, height: 900 }]) {
  test('Layers tab: every control is named and at least 44px (' + vp.width + ')', SKIP, () => withStudio(vp, async pg => {
    const seen = [];
    const check = async label => { const r = await sweep(pg); seen.push(label); assert.deepEqual(r, { unnamed: [], small: [], nokey: [] }, label); };
    await pg.click('.tabbtn:text-is("Layers")');
    await check('empty');
    await pg.click('button:has-text("Start from an example")');
    await check('header');
    await pg.click('[data-km=addlayer]');
    await check('add row open');
    await pg.click('[data-km=addlayer]');
    await pg.click('[data-km-act=layermenu]');
    await pg.locator('.km-adv summary').click();
    await check('layer menu + advanced');
    await pg.click('[data-km-act=layermenu]');
    await pg.locator('.km-cell').nth(3).click();
    await check('board selected');
    for (const id of ['basic', 'symbols', 'keys', 'layers']) {
      await pg.click('[data-fk="ptab:' + id + '"]');
      await check('picker ' + id);
    }
    await pg.fill('[data-km=search]', 'sp');
    await check('picker search');
    await pg.fill('[data-km=search]', '');
    await pg.click('[data-km-act=copy]');
    await check('mode bar');
    await pg.click('[data-km-act=done]');
    await pg.click('[data-km-act=swap]');
    await check('swap mode');
    await pg.click('[data-km-act=done]');
    // status bar with Undo/Redo/Revert/Show: an invalid home layer
    await pg.locator('.km-cell').nth(0).click();
    await pg.click('[data-fk="pin:none"]');
    await check('invalid status');
    await pg.click('[data-km-act=undo]');
    await pg.click('[data-km-act=redo]');
    await check('undo/redo');
    assert.ok(seen.length >= 10);

    // contrast of borders against the panel
    await pg.click('[data-km-act=revert]');
    const c = await pg.evaluate(() => {
      const bc = s => { const e = document.querySelector(s); const cs = getComputedStyle(e); return { b: cs.borderTopColor, o: cs.opacity }; };
      return { cell: bc('.km-cell'), key: bc('.km-key'), chip: bc('.km-chip:last-of-type'), inp: bc('.km-in') };
    });
    for (const k of Object.keys(c)) assert.ok(contrast(c[k].b, 'rgb(28, 28, 38)') >= 3, k + ' border ' + c[k].b);
    for (const k of ['cell', 'key', 'chip']) assert.equal(c[k].o, '1');
  }));
}

test('S9 header: named switch, name field, Export/Import, notes, scrollWidth', SKIP, () => withStudio({ width: 390, height: 844 }, async pg => {
  await pg.click('.tabbtn:text-is("Layers")');
  await pg.click('button:has-text("Start from an example")');
  assert.equal(await pg.getByRole('checkbox', { name: 'Use layers on the keyboard' }).count(), 1);
  await pg.getByText('Use layers on the keyboard', { exact: true }).click();
  assert.equal(await pg.evaluate(() => buildExportJson().prefs.keymap_on.v), true);
  assert.equal(await pg.getByLabel('Keymap name', { exact: true }).count(), 1);
  assert.equal(await pg.getByLabel('Name', { exact: true }).count(), 1);
  await pg.click('[data-km-act=layermenu]');
  await pg.locator('.km-adv summary').click();
  assert.equal(await pg.getByLabel('Layer id', { exact: true }).count(), 1);
  assert.equal(await pg.getByRole('button', { name: 'Import keymap file' }).count(), 1);
  await pg.fill('#km-name', 'My map');
  const [dl] = await Promise.all([pg.waitForEvent('download'), pg.getByRole('button', { name: 'Export keymap file' }).click()]);
  assert.equal(dl.suggestedFilename(), 'My-map.cpkeymap.json');
  const body = fs.readFileSync(await dl.path(), 'utf8');
  assert.equal(body, await pg.evaluate(() => buildExportJson().prefs.keymap_v1.v));
  const notes = await pg.locator('.km-root .field-note, .field-note').allInnerTexts();
  notes.forEach(n => assert.ok(n.length <= 120, n));
  assert.ok((await pg.locator('.section .field-note').first().innerText()).startsWith('Layers for the Clackpad keyboard. The preview on the left does not show them.'));
  assert.equal(await pg.evaluate(() => document.documentElement.scrollWidth === innerWidth), true);
  // focus: outline vs selection
  await pg.locator('.km-cell').nth(0).click();
  await pg.locator('.km-cell').nth(1).focus();
  await pg.keyboard.press('ArrowLeft');
  const o = await pg.evaluate(() => { const cs = getComputedStyle(document.activeElement); return [cs.outlineStyle, cs.outlineWidth]; });
  assert.deepEqual(o, ['solid', '2px']);
  await pg.locator('.km-cell').nth(5).focus();
  await pg.locator('.km-chip').first().focus();
  const sel = await pg.evaluate(() => { const cs = getComputedStyle(document.querySelector('.km-cell.sel')); return [cs.outlineStyle, cs.boxShadow]; });
  assert.equal(sel[0], 'none'); assert.match(sel[1], /142, 123, 255/);
  for (const s of ['.km-chip', '.km-in', '.km-key']) {
    await pg.locator(s).first().focus(); await pg.keyboard.press('Shift+Tab'); await pg.locator(s).first().focus();
    assert.equal(await pg.evaluate(() => getComputedStyle(document.activeElement).outlineStyle), 'solid', s);
  }
  await pg.locator('#km-on').focus();
  assert.equal(await pg.evaluate(() => getComputedStyle(document.querySelector('#km-on + .track')).outlineStyle), 'solid');
}));

test('Import names and highlights the repaired cells', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await importKm(pg, [
    { id: 'base', name: 'Base', rows: null },
    { id: 'fn', name: 'Fn', rows: [['a', 'b'], ['c', 'mo:zzz']] },
  ]);
  const st = await pg.locator('.km-status').innerText();
  assert.match(st, /Fn row 2 key 2: mo:zzz was blanked/);
  assert.equal(await pg.locator('.km-cell.rep').count(), 1);
  assert.equal(await pg.locator('.km-cell.rep').getAttribute('data-r'), '1');
  assert.equal(await pg.locator('.km-cell.rep').getAttribute('data-c'), '1');
  assert.equal(await pg.locator('.km-cell.sel').getAttribute('data-c'), '1');
  await cell(pg, 0, 0).click();
  await pg.click('.km-key:text-is("Z")');
  assert.equal(await pg.locator('.km-cell.rep').count(), 0);
}));

async function importKm(pg, layers) {
  await pg.click('.tabbtn:text-is("Layers")');
  const f = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'cpkm-')), 'in.json');
  fs.writeFileSync(f, JSON.stringify({ schema: 'clackpad-keymap/1', name: 'T', layers }));
  await pg.setInputFiles('[data-km=importfile]', f);
  await pg.waitForSelector('[data-km=chip][data-i="1"]');
}
const PS_LAYERS = [
  { id: 'base', name: 'Base', rows: null },
  { id: 'fn', name: 'Fn', rows: [['mo:b', 'a', 'tg:fn']] },
  { id: 'b', name: 'B', rows: [['x', 'y', 'tg:b']] },
];

test('S7 swap refuses a layer op the other layer cannot hold', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await importKm(pg, PS_LAYERS);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  await pg.click('[data-km-act=swap]');
  await pg.click('[data-km=chip][data-i="2"]');
  const before = await KM(pg);
  await cell(pg, 0, 0).click();      // mo:b would land on layer b itself
  assert.deepEqual(await KM(pg), before);
  assert.equal(await mode(pg).count(), 1);
  assert.equal(await cell(pg, 0, 0).getAttribute('data-v'), 'x');
}));

test('S7 paste refuses a layer op for a deleted or own layer', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await importKm(pg, PS_LAYERS);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  await pg.click('[data-km-act=copy]');
  await pg.click('[data-km=chip][data-i="2"]');
  const before = await KM(pg);
  await cell(pg, 0, 1).click();      // own layer, not tg
  assert.deepEqual(await KM(pg), before);
  assert.equal(await mode(pg).count(), 1);
  // delete layer b: the stale paste mode is dropped, nothing shows a layer that is gone
  await pg.click('[data-km-act=layermenu]');
  await pg.click('[data-km-act=delete]');
  assert.equal(await mode(pg).count(), 0);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 1).click();
  assert.equal(await cell(pg, 0, 1).getAttribute('data-v'), 'a');
}));

test('a11y keyboard focus is never lost to BODY after Revert, Remove keymap, or a Layer id change', SKIP, () => withStudio({ width: 1440, height: 1000 }, async pg => {
  const active = () => pg.evaluate(() => document.activeElement === document.body ? 'BODY' : (document.activeElement.getAttribute('data-fk') || document.activeElement.tagName));
  await example(pg);
  // Revert (hidden after it runs)
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  await pg.locator('[data-km=cell]').nth(9).click();
  await pg.click('[data-fk="pin:none"]');
  await pg.focus('[data-km-act=revert]');
  await pg.keyboard.press('Enter');
  assert.notEqual(await active(), 'BODY', 'focus after Revert');
  // Layer id, valid then invalid
  await pg.click('[data-km=chip][data-i="1"]');
  await pg.click('[data-fk="act:layermenu"]');
  const adv = pg.locator('.km-adv summary');
  if (!(await pg.locator('#km-layer-id').isVisible())) await adv.click();
  await pg.fill('#km-layer-id', 'newid');
  await pg.keyboard.press('Tab');
  await pg.waitForTimeout(150);
  assert.notEqual(await active(), 'BODY', 'focus after valid id + Tab');
  if (!(await pg.locator('#km-layer-id').isVisible())) await adv.click();
  await pg.fill('#km-layer-id', '9bad');
  await pg.keyboard.press('Tab');
  await pg.waitForTimeout(150);
  assert.notEqual(await active(), 'BODY', 'focus after invalid id + Tab');
  assert.equal(await pg.locator('#km-id-err').count(), 1);
  // Remove keymap
  await pg.focus('[data-km-act=remove]');
  pg.once('dialog', d => d.accept());
  await pg.keyboard.press('Enter');
  assert.notEqual(await active(), 'BODY', 'focus after Remove keymap');
}));

test('a11y focus ring has room inside scrollers, survives paste mode, covers summary', SKIP, () => withStudio({ width: 390, height: 844 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  const pad = sel => pg.evaluate(s => { const c = getComputedStyle(document.querySelector(s)); return [c.paddingTop, c.paddingRight, c.paddingBottom, c.paddingLeft].map(parseFloat); }, sel);
  for (const sel of ['.km-chips', '.km-board', '.tabbar']) {
    for (const v of await pad(sel)) assert.ok(v >= 4, `${sel} padding ${v} leaves room for the 4px ring`);
  }
  await cell(pg, 0, 0).click();
  await pg.keyboard.press('Control+c');
  await pg.keyboard.press('ArrowRight');
  const o = await pg.evaluate(() => { const c = getComputedStyle(document.activeElement); return [c.outlineStyle, c.outlineColor]; });
  assert.deepEqual(o, ['solid', 'rgb(255, 255, 255)'], 'focused cell in paste mode keeps the white ring');
  await pg.keyboard.press('Escape');
  await pg.click('[data-km-act=layermenu]');
  const sm = pg.locator('.km-adv summary');
  if (await sm.count()) {
    await sm.focus(); await pg.keyboard.press('Tab'); await pg.keyboard.press('Shift+Tab');
    assert.equal(await sm.evaluate(e => getComputedStyle(e).outlineColor), 'rgb(255, 255, 255)');
  }
}));

test('a11y: status is written only on change; results are announced', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 1, 0).click();
  await pg.evaluate(() => {
    window.__mut = 0;
    new MutationObserver(m => { window.__mut += m.length; }).observe(document.querySelector('.km-status'), { childList: true, characterData: true, subtree: true });
  });
  await pg.keyboard.press('ArrowRight'); await pg.keyboard.press('ArrowRight');
  assert.equal(await pg.evaluate(() => window.__mut), 0);
  await pg.fill('[data-km=search]', 'zzzzqq');
  assert.equal(await pg.locator('[data-km=results-live]').innerText(), 'No key matches.');
  await pg.fill('[data-km=search]', 'a');
  assert.match(await pg.locator('[data-km=results-live]').innerText(), /match/);
}));

test('a11y: palette keys are one tab stop with arrow roving; Escape returns to the cell', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 1, 0).click();
  const stops = () => pg.evaluate(() => Array.from(document.querySelectorAll('[data-km=picker] .km-pal .km-key')).filter(k => k.tabIndex === 0).length);
  assert.equal(await stops(), 1, 'one tab stop in the letters page');
  assert.equal(await pg.locator('[data-km=picker] .km-pin .km-key[tabindex="0"]').count(), 1, 'one tab stop in the pinned row');
  await pg.locator('[data-km=picker] .km-pal .km-key').first().focus();
  await pg.keyboard.press('ArrowRight');
  assert.equal(await fk(pg), 'pal:2');
  assert.equal(await stops(), 1);
  assert.equal(await pg.evaluate(() => document.activeElement.tabIndex), 0);
  await pg.keyboard.press('Escape');
  assert.equal(await fk(pg), 'cell:1:0');
  await pg.fill('[data-km=search]', 'a');
  await pg.keyboard.press('ArrowDown');
  assert.equal(await pg.locator('[data-km=results] .km-key[tabindex="0"], .km-results .km-key[tabindex="0"]').count(), 1);
  await pg.keyboard.press('ArrowUp');
  assert.equal(await fk(pg), 'in:search');
}));

// ---- a11y: contrast of the selected cell, swap source cue, button boundaries ----
test('A11y selected-cell captions are light, swap source is dashed, buttons have a 3:1 edge', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  await cell(pg, 0, 0).click();
  const lum = c => { const v = c.match(/[\d.]+/g).slice(0, 3).map(n => { n /= 255; return n <= 0.03928 ? n / 12.92 : Math.pow((n + 0.055) / 1.055, 2.4); }); return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2]; };
  const ratio = (a, b) => { const x = lum(a), y = lum(b); return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05); };
  const col = await pg.evaluate(() => {
    const cap = document.querySelector('.km-cell.sel .km-cap') || document.querySelector('.km-cell.sel .km-main');
    return { cap: getComputedStyle(cap).color, panel: getComputedStyle(document.documentElement).getPropertyValue('--panel2').trim() };
  });
  const hex = h => 'rgb(' + [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16)).join(',') + ')';
  // selected fill = rgba(142,123,255,.18) over panel2
  const p2 = hex(col.panel).match(/\d+/g).map(Number), fill = 'rgb(' + p2.map((v, i) => Math.round(v * .82 + [142, 123, 255][i] * .18)).join(',') + ')';
  assert.ok(ratio(col.cap, fill) >= 4.5, 'caption on selected fill ' + ratio(col.cap, fill));
  await pg.click('[data-km-act=swap]');
  assert.equal(await cell(pg, 0, 0).evaluate(e => getComputedStyle(e).borderTopStyle), 'dashed');
  const btn = await pg.evaluate(() => getComputedStyle(document.querySelector('.km-root .btn')).borderTopColor);
  assert.equal(btn, 'rgb(107, 110, 128)');
}));

test('chip strip keeps the active layer in view on a phone', SKIP, () => withStudio({ width: 390, height: 844 }, async pg => {
  await example(pg);
  for (let i = 0; i < 6; i++) {
    await addBlank(pg);
  }
  const inView = () => pg.evaluate(() => {
    const st = document.querySelector('.km-chips'), s = st.getBoundingClientRect();
    const c = document.querySelector('.km-chip.on').getBoundingClientRect();
    return { ok: c.left >= s.left - 1 && c.right <= s.right + 1, over: st.scrollWidth > s.width };
  });
  const v = await inView();
  assert.equal(v.over, true);
  assert.equal(v.ok, true, 'new last layer visible');
  await pg.click('[data-km=chip][data-i="0"]');
  assert.equal((await inView()).ok, true, 'first layer visible after jumping back');
  await pg.click('[data-km=chip][data-i="5"]');
  assert.equal((await inView()).ok, true, 'middle layer visible');
}));

test('phone: Layers picker tab shows the first destination without scrolling, and picking a type keeps it visible', SKIP, () => withStudio({ width: 390, height: 844 }, async pg => {
  await pg.click('.tabbtn:text-is("Layers")');
  await pg.click('button:has-text("Start from an example")');
  await pg.locator('.km-cell').nth(0).click();
  await pg.click('[data-km=ptab][data-fk="ptab:layers"]');
  const m = () => pg.evaluate(() => {
    const pk = document.querySelector('.km-picker'), p = pk.getBoundingClientRect();
    const d = document.querySelector('[aria-label="Destination layer"] .km-key').getBoundingClientRect();
    const t = document.querySelector('.km-tabs');
    return { top: d.top, bottom: d.bottom, pTop: p.top, pBottom: p.bottom, vh: innerHeight, tabsH: t.getBoundingClientRect().height, tabsWrap: getComputedStyle(t).flexWrap };
  });
  let r = await m();
  assert.equal(r.tabsWrap, 'nowrap');
  assert.ok(r.tabsH <= 50, 'tabs on one row, got ' + r.tabsH);
  assert.ok(r.top >= r.pTop && r.bottom <= Math.min(r.pBottom, r.vh) + 1, 'destination visible after opening tab: ' + JSON.stringify(r));
  await pg.click('[data-km=op][data-op=tg]');
  r = await m();
  assert.ok(r.top >= r.pTop && r.bottom <= Math.min(r.pBottom, r.vh) + 1, 'destination visible after choosing type: ' + JSON.stringify(r));
}));

test('Phone: the status bar stays visible under the header when the page is scrolled', SKIP, () => withStudio({ width: 390, height: 844 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  await pg.locator('[data-km=cell][data-r="0"][data-c="9"]').click();
  await pg.click('[data-km-act=keydel]');   // missing letter: invalid, "Not saved"
  assert.match(await status(pg), /^Not saved/);
  await pg.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
  const r = await pg.evaluate(() => {
    const s = document.querySelector('.km-statusbar'), h = document.querySelector('header.top');
    const sb = s.getBoundingClientRect(), hb = h.getBoundingClientRect();
    return { pos: getComputedStyle(s).position, scrolled: window.scrollY > 0, gap: sb.top - hb.bottom, vis: sb.bottom > 0 && sb.top < innerHeight };
  });
  assert.equal(r.pos, 'sticky');
  assert.ok(r.vis && r.gap >= -1 && r.gap <= 2, JSON.stringify(r));
}));

test('F11 layer keys show the destination index and never clip horizontally at 390', SKIP, () => withStudio({ width: 390, height: 844 }, async pg => {
  await example(pg);
  await pg.click('[data-km=chip][data-i="1"]');
  const l = pg.locator('#km-layer-name');
  await l.fill('Navigation'); await l.dispatchEvent('change');
  await pg.click('[data-km=chip][data-i="0"]');
  await pg.click('[data-km-act=edit-grid]');
  await cell(pg, 0, 0).click();
  await pg.click('.km-tab:text-is("Layers")');
  await pg.click('.km-key[title="mo:fn"]');
  assert.equal(await cell(pg, 0, 0).innerText(), 'hold\n1 Navigation');
  assert.match(await lab(pg, 0, 0), /hold Navigation/);
  assert.equal(await cell(pg, 0, 0).locator('.km-main').evaluate(e => e.scrollWidth <= e.clientWidth), true, 'layer legend does not clip sideways');
}));

for (const [w, h] of [[1440, 1000], [768, 1024]]) {
  test(`Picker is docked inside the viewport at ${w}x${h}`, SKIP, () => withStudio({ width: w, height: h }, async pg => {
    await example(pg);
    await pg.click('[data-km=chip][data-i="1"]');
    await cell(pg, 0, 0).click();
    const r = await pg.evaluate(() => { const b = document.querySelector('.km-picker.open').getBoundingClientRect(); return { top: b.top, bottom: b.bottom, h: innerHeight }; });
    assert.ok(r.bottom <= r.h + 1 && r.top >= 0, JSON.stringify(r));
  }));
}

for (const [w, h] of [[1440, 1000], [768, 1024]]) {
  test(`Picker is docked inside the viewport with an 8-row board at ${w}x${h}`, SKIP, () => withStudio({ width: w, height: h }, async pg => {
    await example(pg);
    await pg.click('[data-km=chip][data-i="1"]');
    await cell(pg, 0, 3).click();
    await act(pg, 'rowadd', 5);
    await cell(pg, 0, 0).click();
    const r = await pg.evaluate(() => { const b = document.querySelector('.km-picker.open').getBoundingClientRect(); return { top: b.top, bottom: b.bottom, h: innerHeight }; });
    assert.ok(r.bottom <= r.h + 1 && r.top >= 0 && r.top < r.h - 100, JSON.stringify(r));
  }));
}

test('STUDIO.md records the deferred Layers features with the change each needs', () => {
  const md = fs.readFileSync(path.join(ROOT, 'web-config', 'STUDIO.md'), 'utf8');
  const i = md.indexOf('Layers tab: DEFERRED');
  assert.ok(i > 0, 'deferred section exists');
  const sec = md.slice(i, md.indexOf('## Known limitations', i)).toLowerCase();
  for (const k of ['layer colours', 'tap/hold', 'combos', 'macros', 'more than 8 layers', 'tt', 'revisions', 'heatmap', 'keymapmodel.kt']) assert.ok(sec.includes(k), k);
});

test('STUDIO.md and the panel header describe the delivered Layers UI', () => {
  const md = fs.readFileSync(path.join(ROOT, 'web-config', 'STUDIO.md'), 'utf8');
  const i = md.indexOf('## Layers tab');
  const sec = md.slice(i, md.indexOf('Layers tab: DEFERRED', i));
  for (const stale of ['Download .cpkeymap.json', 'Import keymap file', 'equal-cell']) assert.ok(!sec.includes(stale), stale);
  for (const k of ['**Export**', '**Import**', 'search', 'Undo', 'Copy', 'Swap', 'unreachable', 'example']) assert.ok(sec.includes(k), k);
  const js = fs.readFileSync(path.join(ROOT, 'web-config', 'shared', 'layers-panel.js'), 'utf8').slice(0, 1800);
  assert.ok(!js.includes('equal-sized') && /undo\/redo/.test(js) && /search/.test(js));
});

// Advice in the Layers tab (keymap-advice.js): the trans-over-live-board warning with its convert button, and the landscape note.
test('Layers tab advice: trans over a live home offers a convert; too many rows says landscape falls back', SKIP, () => withStudio({ width: 1280, height: 900 }, async pg => {
  const errs = [];
  pg.on('pageerror', e => errs.push(e.message));
  await pg.click('.tabbtn:text-is("Layers")');
  await pg.click('button:has-text("Start from an example")');
  // Put Home back on the live keyboard (Layer menu on Home), then look at Fn, which uses transparent keys.
  await pg.click('[data-km-act="layermenu"]');
  await pg.click('[data-fk="lm:livehome"]');
  await pg.click('.km-chip:has-text("Fn")');
  // Transparent keys do nothing while Home is the live board: say so, and offer the fix.
  assert.match(await pg.locator('.field-note.warn').first().innerText(), /Transparent keys do nothing while Home is your live keyboard/);
  assert.equal(await pg.locator('[data-km-act="convert-live"]').count(), 1);
  assert.equal(await pg.locator('.field-note.warn:has-text("landscape")').count(), 0, 'three rows fit landscape: no note');
  // Add rows until the layer is taller than landscape takes (4): the note appears and names the limit.
  await pg.locator('.km-cell').nth(0).click();
  for (let i = 0; i < 2; i++) await pg.click('[data-km-act="rowadd"]');
  const note = pg.locator('.field-note.warn:has-text("landscape")');
  assert.equal(await note.count(), 1);
  assert.match(await note.innerText(), /too many rows \(5; landscape takes at most 4\).*landscape keeps your live board/s);
  // Converting the live board turns Home into a grid, and the trans warning goes.
  await pg.click('[data-km-act="convert-live"]');
  assert.equal(await pg.locator('[data-km-act="convert-live"]').count(), 0);
  assert.match(await pg.locator('.km-status').innerText(), /^Saved/);
  assert.deepEqual(errs, []);
}));
