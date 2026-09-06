#!/usr/bin/env node
// Wave D / tools-panel nav parity — REFERENCE renderer for the DICTIONARY
// and STICKER EDITOR tabs. Sibling to scripts/tools_panel_ref.mjs (same
// AndroidBridge-stub boot trick, same output convention, same fixed
// portrait config) but covers the two tabs that script doesn't:
// `--tab define-landing|define-result|define-empty|stickeredit|stickeredit-layers`.
//
// Run with (from the repo root):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers \
//   NODE_PATH=/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw/node_modules \
//   node scripts/tools_panel_ref_define.mjs --tab <name>
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const repoRoot = join(__dirname, '..');

const SCRATCH_PW = '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw';
let chromium;
try {
  ({ chromium } = await import('playwright'));
} catch {
  const pwEntry = join(SCRATCH_PW, 'node_modules', 'playwright', 'index.mjs');
  ({ chromium } = await import(pwEntry));
}

// Same reasoning as tools_panel_ref.mjs: NOT `&preview=1` — PREVIEW_MODE
// short-circuits showClipboard() to a generic placeholder instead of
// building the real tab content.
const PREVIEW_URL =
  'file://' + join(repoRoot, 'clackpad/app/src/main/assets/keyboard.html') + '?mode=port';

const OUT_DIR = join(
  '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity',
  'ref'
);
mkdirSync(OUT_DIR, { recursive: true });

// Same defaults tools_panel_ref.mjs / skin_parity_ref.mjs pin, so `.cpkb`'s
// height matches NativeToolsPanelRenderTest's PortraitGeometryInput()
// default exactly.
const FIXED_CFG = {
  keyStyle: 'soft',
  colorway: 'black',
  fretColorway: 'silver',
  legendStyle: 'printed',
  altGlyphs: true,
  capsOnKeys: true,
  suggRow: true,
  suggSize: 1.0,
  keyH: 1.2,
  fretH: 28,
  rowGap: 8,
  capSize: 1.0,
  rails: false,
  capsBar: true,
  chinMode: 'off',
  navLabelMode: 'both',
};

// keyboard.html's WordNet/multilang lookup fetches `https://dict.clackpad.local/…`
// (lookupWord()/mlLookup(), ~6229/6341/6366) — on-device this is intercepted
// by HorizKeebService's own WebViewClient.shouldInterceptRequest and served
// straight out of the APK's bundled assets, exactly like the
// `stickers.clackpad.local` trick `openStickerEditor`'s base image uses.
// This harness has no such WebViewClient, so without a route handler the
// request goes out over the REAL network — which this sandbox's egress
// proxy rejects (`connect_rejected`) after a long hang, and `lookupWord`
// then resolves as "no entry" regardless of the word queried. Intercepting
// the same URLs and serving the SAME on-disk asset bytes the real
// interceptor would mirrors that on-device behaviour faithfully rather
// than papering over a missing dictionary.
async function installDictAssetRoute(page) {
  await page.route('https://dict.clackpad.local/**', async (route) => {
    const url = new URL(route.request().url());
    let localPath = null;
    if (url.pathname.startsWith('/defs/')) {
      localPath = join(repoRoot, 'clackpad/app/src/main/assets', url.pathname);
    } else if (url.pathname.startsWith('/ml/')) {
      localPath = join(repoRoot, 'shared-libraries/multilang-dict/assets/mldict', url.pathname.slice('/ml/'.length));
    } else if (url.pathname === '/full_en.txt') {
      localPath = join(repoRoot, 'clackpad/app/src/main/assets/dict_full_en.txt');
    }
    if (localPath && existsSync(localPath)) {
      const body = readFileSync(localPath);
      const contentType = localPath.endsWith('.json') ? 'application/json' : 'text/plain; charset=utf-8';
      await route.fulfill({ status: 200, contentType, body });
    } else {
      await route.fulfill({ status: 404, body: '' });
    }
  });
}

async function boot(page, stubBridge) {
  await page.addInitScript((bridge) => {
    window.AndroidBridge = bridge || {};
  }, stubBridge);
  await installDictAssetRoute(page);

  page.on('pageerror', (err) => console.error('[pageerror]', err.message));

  console.log('Navigating to', PREVIEW_URL);
  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, {
    timeout: 15000,
  });
  await page.evaluate((c) => window.applyConfig(c), FIXED_CFG);
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, {
    timeout: 10000,
  });
}

async function settle(page) {
  await page.evaluate(
    () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
  );
  await page.evaluate(() => document.fonts.ready);
}

async function screenshotPanel(page, stem) {
  const panelEl = await page.$('.cpclip.show');
  if (!panelEl) throw new Error('.cpclip.show not found');
  const pngPath = join(OUT_DIR, `${stem}.png`);
  await panelEl.screenshot({ path: pngPath, omitBackground: false });
  console.log(`ok  ${stem}  ${pngPath}`);
  return pngPath;
}

// ── --tab define-landing / define-result / define-empty ────────────────
// Reaches the Dictionary tab the same way its own long-press launcher does
// (`defineDirectBtn`'s click handler, keyboard.html ~10478):
// `panelTab='define'; showClipboard();` — NOT a nav-bar click, because
// "define" is not one of the 7 tabs `CFG.navFixedTabs` ships by default
// (confirmed against a real run of this exact page: the default
// `hfixed`/7-tab nav shows Clipboard/GIFs/Symbols/AI/Stickers/Voice/Sign
// only), so there is no `.cpclip-navtab[aria-label="Dictionary"]` to click
// without also pushing a `navFixedTabs` override through `applyConfig` —
// an extra knob this harness doesn't need since `panelTab`/`showClipboard`
// is exactly what the app's own UI calls to reach this tab too.
// `defineQuery` (and `curWord`, left at its default '') are top-level `let` bindings in
// keyboard.html's own (classic, non-module) script — not `window`
// properties, but reachable as bare identifiers from another script
// evaluated in the same page realm, which is what `page.evaluate` runs
// against. Setting `defineQuery` BEFORE the tab is built means
// `renderDefineTab()`'s own `box.value=defineQuery||curWord||''` seeds the
// search box, and its unconditional trailing `run()` call performs the
// lookup synchronously against the real bundled WordNet asset.
async function runDefineTab(state) {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({ viewport: { width: 1637, height: 1400 }, deviceScaleFactor: 1 });
  await boot(page, { commitText() {}, vibrate() {}, setDictLang() {} });

  if (state === 'define-result') {
    await page.evaluate(() => { defineQuery = 'light'; });
  } else if (state === 'define-empty') {
    await page.evaluate(() => { defineQuery = 'zzznotarealword'; });
  }
  // 'define-landing' sets nothing — defineQuery/curWord are both '' fresh.

  await page.evaluate(() => { panelTab = 'define'; showClipboard(); });
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.waitForFunction(() => !!document.querySelector('.cpdef-langs'), { timeout: 5000 });
  // The lookup itself is synchronous (in-page fetch of a same-origin asset
  // via the intercepted-fetch shim) but give it a couple of settle frames
  // for the DOM it writes to actually paint.
  await settle(page);

  const stem = { 'define-landing': 'tab_define_landing', 'define-result': 'tab_define_result', 'define-empty': 'tab_define_empty' }[state];
  await screenshotPanel(page, stem);

  const data = await page.evaluate(() => {
    const kb = document.querySelector('.cpclip.show');
    const kbRect = kb.getBoundingClientRect();
    const rel = (r) => ({ x: Math.round(r.left - kbRect.left), y: Math.round(r.top - kbRect.top), w: Math.round(r.width), h: Math.round(r.height) });
    const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
    return {
      panel: rel(kbRect),
      searchBox: rectOf(document.querySelector('.cpmedia-search')),
      langs: Array.from(document.querySelectorAll('.cpdef-lang')).map((el) => ({ label: el.textContent, on: el.classList.contains('on'), rect: rectOf(el) })),
      from: rectOf(document.querySelector('.cpdef-from')),
      reading: rectOf(document.querySelector('.cpdef-reading')),
      senses: Array.from(document.querySelectorAll('.cpdef-sense')).map((el) => ({
        pos: el.querySelector('.cpdef-pos')?.textContent || null,
        gloss: el.querySelector('.cpdef-gloss')?.textContent || null,
        syn: Array.from(el.querySelectorAll('.cpdef-syn')).map((s) => s.textContent),
        ant: Array.from(el.querySelectorAll('.cpdef-ant')).map((s) => s.textContent),
        rect: rectOf(el),
      })),
      empty: document.querySelector('.cpdef-empty')?.textContent || null,
      drift: rectOf(document.querySelector('.cpdef-drift')),
      driftCopy: document.querySelector('.cpdef-driftcopy')?.textContent || null,
    };
  });
  writeFileSync(join(OUT_DIR, `${stem}.json`), JSON.stringify(data, null, 2));
  console.log(JSON.stringify(data, null, 2));

  await browser.close();
}

// ── --tab stickeredit / stickeredit-layers ──────────────────────────────
// Calls window.openStickerEditor(null) directly (the same entry point the
// Stickers tab's "+" button uses) rather than clicking through a Stickers
// grid this harness doesn't otherwise need to boot. For the layers state,
// `stkEdLayers` (also a bare top-level `let`, reset to [] by
// openStickerEditor) is pushed into RIGHT AFTER that reset and BEFORE the
// settle frames below, so the pending `stkEdLayers.forEach(renderLayer)`
// (queued on the editor's own requestAnimationFrame — see
// renderStickerEditorTab()) picks both up.
async function runStickerEditor(state) {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({ viewport: { width: 1637, height: 1400 }, deviceScaleFactor: 1 });
  await boot(page, { saveSticker() {}, vibrate() {}, commitText() {} });

  await page.evaluate(() => { window.openStickerEditor(null); });

  if (state === 'stickeredit-layers') {
    await page.evaluate(() => {
      stkEdLayers.push({ id: 't1', type: 'text', content: 'hi', x: 500, y: 400, s: 1, r: 0 });
      stkEdLayers.push({ id: 'e1', type: 'emoji', content: '😀', x: 900, y: 400, s: 1, r: 0 });
    });
  }

  await page.waitForSelector('.cpstked', { timeout: 5000 });
  await settle(page);
  // The layer re-show pass is itself gated on a requestAnimationFrame
  // inside renderStickerEditorTab() (see its own "re-show layers kept
  // across an editor rebuild" comment) — one more settle pass after
  // pushing covers it even though we pushed post-mount above.
  await settle(page);

  const stem = state === 'stickeredit-layers' ? 'tab_stickeredit_layers' : 'tab_stickeredit_blank';
  await screenshotPanel(page, stem);

  const data = await page.evaluate(() => {
    const kb = document.querySelector('.cpclip.show');
    const kbRect = kb.getBoundingClientRect();
    const rel = (r) => ({ x: Math.round(r.left - kbRect.left), y: Math.round(r.top - kbRect.top), w: Math.round(r.width), h: Math.round(r.height) });
    const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
    return {
      panel: rel(kbRect),
      stage: rectOf(document.querySelector('.cpstked-stage')),
      top: rectOf(document.querySelector('.cpstked-top')),
      tools: Array.from(document.querySelectorAll('.cpstked-tool')).map((el) => rectOf(el)),
      hint: document.querySelector('.cpstked-hint')?.textContent || null,
      layers: Array.from(document.querySelectorAll('.cpstked-layer')).map((el) => ({
        classes: el.className,
        text: el.firstChild ? el.firstChild.textContent : null,
        rect: rectOf(el),
        transform: getComputedStyle(el).transform,
      })),
      save: rectOf(document.querySelector('.cpstked-save')),
    };
  });
  writeFileSync(join(OUT_DIR, `${stem}.json`), JSON.stringify(data, null, 2));
  console.log(JSON.stringify(data, null, 2));

  await browser.close();
}

const tabArgIdx = process.argv.indexOf('--tab');
const tabArg = tabArgIdx >= 0 ? process.argv[tabArgIdx + 1] : null;

const DEFINE_STATES = new Set(['define-landing', 'define-result', 'define-empty']);
const STICKER_STATES = new Set(['stickeredit', 'stickeredit-layers']);

async function main() {
  if (!tabArg) {
    console.error('Usage: node tools_panel_ref_define.mjs --tab <define-landing|define-result|define-empty|stickeredit|stickeredit-layers>');
    process.exitCode = 1;
    return;
  }
  if (DEFINE_STATES.has(tabArg)) {
    await runDefineTab(tabArg);
  } else if (STICKER_STATES.has(tabArg)) {
    await runStickerEditor(tabArg);
  } else {
    console.error(`Unknown --tab ${tabArg}`);
    process.exitCode = 1;
  }
}

main().catch((err) => {
  console.error(err);
  process.exitCode = 1;
});
