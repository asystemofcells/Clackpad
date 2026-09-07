#!/usr/bin/env node
// Wave D / ToolsTabGif + ToolsTabVoice + ToolsTabSign parity — REFERENCE
// renderer. Sibling to scripts/tools_panel_ref.mjs (same AndroidBridge-stub
// boot trick, same file://…?mode=port URL, same FIXED_CFG/viewport, same
// screenshot+JSON-dump convention) — this file exists separately per the
// wave's house rules ("do NOT edit scripts/tools_panel_ref.mjs — other
// agents own it"), so its boot code is a deliberate copy, not a shared
// import.
//
// Run with (from the repo root):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers \
//   NODE_PATH=/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw/node_modules \
//   node scripts/tools_panel_ref_media.mjs --tab gif|voice|sign|emoji
import { mkdirSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
import { loadRobotoFaces, injectRobotoFonts } from './ref_fonts.mjs';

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

// Deliberately NOT `&preview=1` — see tools_panel_ref.mjs's own comment:
// PREVIEW_MODE short-circuits showClipboard() to a static "only works on the
// real keyboard" message instead of building the real tab content.
const PREVIEW_URL =
  'file://' + join(repoRoot, 'clackpad/app/src/main/assets/keyboard.html') + '?mode=port';

const OUT_DIR = join(
  '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity',
  'ref'
);
mkdirSync(OUT_DIR, { recursive: true });

// Same Roboto @font-face injection scripts/tools_panel_ref.mjs uses (see
// scripts/ref_fonts.mjs) — loaded once here rather than per-tab-function,
// matching that file's own convention.
const ROBOTO_FACES = loadRobotoFaces();

// Same defaults tools_panel_ref.mjs/skin_parity_ref.mjs pin, so `.cpkb`'s
// height (864px) matches every other reference render + NativeToolsPanel's
// PortraitGeometryInput() default exactly.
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

// A tiny 8x8 opaque-red-square GIF — real GIF89a bytes (not a PNG relabelled),
// small enough to inline as a data: URI so the masonry has real <img> content
// to lay out and paint (a bare 404'd src would still report the CSS box size
// correctly, but this stays honest with "does an actual GIF decode/paint
// here" for the eyeball pass). Same 1x1-scaled trick repeated at 8x8 so the
// thumbnail isn't a single flat pixel.
const TINY_GIF_DATA_URL =
  'data:image/gif;base64,R0lGODlhCAAIAPAAAP8AAAAAACH5BAEAAAAALAAAAAAIAAgAAAINhI+py+0Po5y02osLADs=';

// ── --tab gif ── ToolsTabGif parity. Six fake local GIF names (so the
// masonry has real cells to lay out) plus a stubbed gifSearchOnline that
// resolves with a couple of online hits once a query is typed, so the
// .cpgif-online / .cpgif-onlinetag path renders too.
const GIF_NAMES = [
  'party_wave.gif', 'thumbs_up.gif', 'cat_typing.gif',
  'confetti.gif', 'mind_blown.gif', 'slow_clap.gif',
];

async function runGifTab() {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({ viewport: { width: 1637, height: 1400 }, deviceScaleFactor: 1 });

  await page.addInitScript((names, dataUrl) => {
    window.AndroidBridge = {
      gifList: () => JSON.stringify(names),
      insertGif() {},
      insertGifOnline() {},
      vibrate() {},
      gifSearchOnline(q) {
        setTimeout(() => {
          if (window.onGifSearchResults) {
            window.onGifSearchResults(JSON.stringify([
              { id: 'o1', thumb: dataUrl, full: dataUrl },
              { id: 'o2', thumb: dataUrl, full: dataUrl },
            ]));
          }
        }, 10);
      },
    };
    // renderGifTab() builds each local cell's <img src> from a fixed
    // https://gifs.clackpad.local/<name> URL it expects the WebView's own
    // request interceptor to serve (see HorizKeebService's shouldInterceptRequest,
    // ~6886) — nothing intercepts file:// loads here, so give the masonry real
    // pixels anyway by rewriting those particular <img> loads to the inline
    // GIF above once they're in the DOM (a MutationObserver, since buildGrid()
    // recreates the cells every time the query/filter changes).
    const rewrite = () => {
      document.querySelectorAll('.cpgif-cell:not(.cpgif-online) img').forEach((img) => {
        if (img.src.indexOf('gifs.clackpad.local') >= 0) img.src = dataUrl;
      });
    };
    const armObserver = () => new MutationObserver(rewrite).observe(document.documentElement, { childList: true, subtree: true });
    // addInitScript runs at document_start — document.documentElement doesn't
    // exist yet at that instant (before the parser has produced <html>), so
    // observing it straight away throws "parameter 1 is not of type 'Node'".
    // Defer to DOMContentLoaded (or run immediately if the document somehow
    // already finished parsing by the time this executes).
    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', armObserver, { once: true });
    } else {
      armObserver();
    }
  }, GIF_NAMES, TINY_GIF_DATA_URL);

  page.on('pageerror', (err) => console.error('[pageerror]', err.message));

  console.log('Navigating to', PREVIEW_URL);
  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 15000 });
  await page.evaluate((c) => window.applyConfig(c), { ...FIXED_CFG, gifOnlineEnabled: true });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 10000 });

  // `panelTab` is a top-level `let` inside keyboard.html's own classic
  // <script> — NOT a `window.panelTab` property (only `var`/function
  // declarations hoist onto `window`) — so it cannot be poked from outside.
  // Reach the GIF tab the same way tools_panel_ref.mjs's runGenericTab does:
  // land on Clipboard (panelTab's own default), then click the real GIFs nav
  // button (aria-label="GIFs", NAV_TABS's own label — keyboard.html ~11560).
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click('.cpclip-navtab[aria-label="GIFs"]');
  await page.waitForSelector('.cpclip.show .cpgif-wrap', { timeout: 5000 });
  await page.waitForTimeout(150); // let the MutationObserver rewrite + <img> decode

  await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
  await page.evaluate(() => document.fonts.ready);

  const panelEl = await page.$('.cpclip.show');
  if (!panelEl) throw new Error('.cpclip.show not found after opening the GIF tab');
  await panelEl.screenshot({ path: join(OUT_DIR, 'tab_gif.png'), omitBackground: false });

  const data = await dumpGifRects(page);
  writeFileSync(join(OUT_DIR, 'tab_gif.json'), JSON.stringify(data, null, 2));
  console.log('ok  tab_gif  ' + join(OUT_DIR, 'tab_gif.png'));
  console.log(JSON.stringify(data, null, 2));

  // A second pass: type into the search box so the online-results branch and
  // the "no match" empty state both get exercised too.
  await page.click('.cpmediarail .ric');
  await page.waitForSelector('.cpmedia-search', { state: 'visible', timeout: 3000 });
  await page.fill('.cpmedia-search', 'party');
  await page.waitForTimeout(120);
  await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
  await panelEl.screenshot({ path: join(OUT_DIR, 'tab_gif_search.png'), omitBackground: false });
  const data2 = await dumpGifRects(page);
  writeFileSync(join(OUT_DIR, 'tab_gif_search.json'), JSON.stringify(data2, null, 2));
  console.log('ok  tab_gif_search  ' + join(OUT_DIR, 'tab_gif_search.png'));

  await browser.close();
}

async function dumpGifRects(page) {
  return page.evaluate(() => {
    const kb = document.querySelector('.cpclip.show');
    const kbRect = kb.getBoundingClientRect();
    const rel = (r) => ({ x: Math.round(r.left - kbRect.left), y: Math.round(r.top - kbRect.top), w: Math.round(r.width), h: Math.round(r.height) });
    const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
    return {
      panel: rel(kbRect),
      nav: rectOf(document.querySelector('.cpclip-nav')),
      rail: rectOf(document.querySelector('.cpmediarail')),
      railIcons: Array.from(document.querySelectorAll('.cpmediarail .ric')).map((el) => ({ on: el.classList.contains('on'), rect: rectOf(el) })),
      searchBox: rectOf(document.querySelector('.cpmedia-search')),
      scroll: rectOf(document.querySelector('.cpgif-scroll')),
      masonry: rectOf(document.querySelector('.cpgif-masonry')),
      cells: Array.from(document.querySelectorAll('.cpgif-cell')).map((el) => ({ classes: el.className, rect: rectOf(el) })),
      nomatch: rectOf(document.querySelector('.cpgif-nomatch')),
    };
  });
}

// ── --tab voice ── ToolsTabVoice parity: default (off), listening (on, with
// a partial transcript), and error states, one screenshot each.
async function runVoiceTab() {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({ viewport: { width: 1637, height: 1400 }, deviceScaleFactor: 1 });

  await page.addInitScript(() => {
    window.AndroidBridge = { startVoice() {}, holdVoiceStart() {}, holdVoiceStop() {}, setVoiceHoldMode() {}, vibrate() {} };
  });
  page.on('pageerror', (err) => console.error('[pageerror]', err.message));

  console.log('Navigating to', PREVIEW_URL);
  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 15000 });
  await page.evaluate((c) => window.applyConfig(c), FIXED_CFG);
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 10000 });

  await page.evaluate(() => window.showVoice());
  await page.waitForSelector('.cpclip.show .cpvoice', { timeout: 5000 });
  await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
  await page.evaluate(() => document.fonts.ready);

  const panelEl = await page.$('.cpclip.show');
  await panelEl.screenshot({ path: join(OUT_DIR, 'tab_voice_off.png'), omitBackground: false });
  const dataOff = await dumpVoiceRects(page);
  writeFileSync(join(OUT_DIR, 'tab_voice_off.json'), JSON.stringify(dataOff, null, 2));
  console.log('ok  tab_voice_off  ' + join(OUT_DIR, 'tab_voice_off.png'));
  console.log(JSON.stringify(dataOff, null, 2));

  // Listening, with a partial transcript.
  await page.evaluate(() => { window.onVoiceState('on'); window.onVoicePartial('hello world'); });
  await page.waitForTimeout(60);
  await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
  await panelEl.screenshot({ path: join(OUT_DIR, 'tab_voice_on.png'), omitBackground: false });
  const dataOn = await dumpVoiceRects(page);
  writeFileSync(join(OUT_DIR, 'tab_voice_on.json'), JSON.stringify(dataOn, null, 2));
  console.log('ok  tab_voice_on  ' + join(OUT_DIR, 'tab_voice_on.png'));

  // Error state.
  await page.evaluate(() => window.onVoiceState('error'));
  await page.waitForTimeout(30);
  await panelEl.screenshot({ path: join(OUT_DIR, 'tab_voice_error.png'), omitBackground: false });
  const dataErr = await dumpVoiceRects(page);
  writeFileSync(join(OUT_DIR, 'tab_voice_error.json'), JSON.stringify(dataErr, null, 2));
  console.log('ok  tab_voice_error  ' + join(OUT_DIR, 'tab_voice_error.png'));

  await browser.close();
}

async function dumpVoiceRects(page) {
  return page.evaluate(() => {
    const kb = document.querySelector('.cpclip.show');
    const kbRect = kb.getBoundingClientRect();
    const rel = (r) => ({ x: Math.round(r.left - kbRect.left), y: Math.round(r.top - kbRect.top), w: Math.round(r.width), h: Math.round(r.height) });
    const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
    return {
      panel: rel(kbRect),
      wrap: rectOf(document.querySelector('.cpvoice')),
      rings: Array.from(document.querySelectorAll('.cpvoice-ring')).map((el) => ({ on: el.classList.contains('on'), rect: rectOf(el), delay: el.style.animationDelay })),
      mic: rectOf(document.querySelector('.cpvoice-mic')),
      micClasses: document.querySelector('.cpvoice-mic')?.className || null,
      modeBtn: rectOf(document.querySelector('.cpvoice-modebtn')),
      modeBtnText: document.querySelector('.cpvoice-modebtn span')?.textContent || null,
      status: rectOf(document.querySelector('.cpvoice-status')),
      statusText: document.querySelector('.cpvoice-status')?.textContent || null,
      partial: rectOf(document.querySelector('.cpvoice-partial')),
      partialText: document.querySelector('.cpvoice-partial')?.textContent || null,
    };
  });
}

// ── --tab sign ── ToolsTabSign parity: the tool buttons + hint before any
// stroke, then one drawn stroke (via real pointer events) so the Insert pill
// shows.
async function runSignTab() {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({ viewport: { width: 1637, height: 1400 }, deviceScaleFactor: 1 });

  await page.addInitScript(() => {
    window.AndroidBridge = { insertSignature() {}, vibrate() {} };
  });
  page.on('pageerror', (err) => console.error('[pageerror]', err.message));

  console.log('Navigating to', PREVIEW_URL);
  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 15000 });
  await page.evaluate((c) => window.applyConfig(c), FIXED_CFG);
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 10000 });

  await page.evaluate(() => window.showSign());
  await page.waitForSelector('.cpclip.show .cpsign', { timeout: 5000 });
  await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
  await page.evaluate(() => document.fonts.ready);

  const panelEl = await page.$('.cpclip.show');
  await panelEl.screenshot({ path: join(OUT_DIR, 'tab_sign_empty.png'), omitBackground: false });
  const dataEmpty = await dumpSignRects(page);
  writeFileSync(join(OUT_DIR, 'tab_sign_empty.json'), JSON.stringify(dataEmpty, null, 2));
  console.log('ok  tab_sign_empty  ' + join(OUT_DIR, 'tab_sign_empty.png'));
  console.log(JSON.stringify(dataEmpty, null, 2));

  // One real stroke via pointer events on the canvas — renderSignTab() wires
  // touchstart/mousedown, not pointerdown, so mouse.move+down/up (which
  // Playwright dispatches as real `mousedown`/`mousemove`/`mouseup`) is the
  // faithful way to exercise it, not page.evaluate()'d synthetic events.
  const box = await page.locator('.cpsign-canvas').boundingBox();
  const x0 = box.x + box.width * 0.25, y0 = box.y + box.height * 0.55;
  const x1 = box.x + box.width * 0.7, y1 = box.y + box.height * 0.4;
  await page.mouse.move(x0, y0);
  await page.mouse.down();
  await page.mouse.move((x0 + x1) / 2, (y0 + y1) / 2 - 40, { steps: 8 });
  await page.mouse.move(x1, y1, { steps: 8 });
  await page.mouse.up();
  await page.waitForSelector('.cpsign-insert.show', { timeout: 3000 });
  await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
  await panelEl.screenshot({ path: join(OUT_DIR, 'tab_sign_stroke.png'), omitBackground: false });
  const dataStroke = await dumpSignRects(page);
  writeFileSync(join(OUT_DIR, 'tab_sign_stroke.json'), JSON.stringify(dataStroke, null, 2));
  console.log('ok  tab_sign_stroke  ' + join(OUT_DIR, 'tab_sign_stroke.png'));

  await browser.close();
}

async function dumpSignRects(page) {
  return page.evaluate(() => {
    const kb = document.querySelector('.cpclip.show');
    const kbRect = kb.getBoundingClientRect();
    const rel = (r) => ({ x: Math.round(r.left - kbRect.left), y: Math.round(r.top - kbRect.top), w: Math.round(r.width), h: Math.round(r.height) });
    const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
    return {
      panel: rel(kbRect),
      canvas: rectOf(document.querySelector('.cpsign-canvas')),
      hint: rectOf(document.querySelector('.cpsign-hint')),
      xBtn: rectOf(document.querySelector('.cpsign-x')),
      clearBtn: rectOf(document.querySelector('.cpsign-clear')),
      insert: rectOf(document.querySelector('.cpsign-insert')),
      insertShown: document.querySelector('.cpsign-insert')?.classList.contains('show') || false,
    };
  });
}

// ── --tab emoji ── item4-c parity REFERENCE. UNLIKE every tab above, there
// is no `.cpclip-*` DOM to screenshot: keyboard.html has no tools-panel
// emoji tab at all (`NAV_TABS` never lists one — see
// ToolsTabEmoji.kt's own class doc for the full accounting). The real JS
// emoji picker is a whole KEYBOARD MODE (`portEmoji`/`paintEmojiMode`,
// entered via the top-level `setMode('emoji')` function `emojiBtn`'s click
// handler calls) that swaps the key grid itself into a category picker with
// the matching glyphs painted into the suggestion strip above. This
// reference therefore captures THAT — the real, honest JS emoji experience
// — as the parity anchor, not a fabricated tools-tab DOM; see
// ToolsTabEmojiRenderTest's own doc for how the NATIVE side (a tools-panel
// tab, this item's deliberate divergence) is rendered for the other half of
// the comparison. The two are expected to look different in overall shape —
// this pair is an "does the DATA look sane / are glyphs legible at a
// comparable size" eyeball check, not a pixel diff.
async function runEmojiTab() {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({ viewport: { width: 1637, height: 1400 }, deviceScaleFactor: 1 });

  await page.addInitScript(() => {
    window.AndroidBridge = { vibrate() {} };
  });
  page.on('pageerror', (err) => console.error('[pageerror]', err.message));

  // Inject BEFORE goto (addInitScript only takes effect on the navigation
  // that follows it) — see scripts/ref_fonts.mjs's own doc for why this has
  // to happen this early.
  await injectRobotoFonts(page, ROBOTO_FACES);

  console.log('Navigating to', PREVIEW_URL);
  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 15000 });
  await page.evaluate((c) => window.applyConfig(c), FIXED_CFG);
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 10000 });

  // `setMode`/`portEmoji` are top-level `let`/`function` inside keyboard.html's
  // own classic <script> — `function` declarations DO hoist onto `window`
  // (unlike the `let panelTab` tools_panel_ref_media.mjs's own GIF-tab
  // comment calls out), so `window.setMode('emoji')` reaches it directly —
  // the exact call `emojiBtn`'s click handler makes (keyboard.html ~10441).
  await page.evaluate(() => window.setMode('emoji'));
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey.ecatactive, .cpk.letterkey').length > 0, { timeout: 5000 });
  await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
  await page.evaluate(() => document.fonts.ready);

  const panelEl = await page.$('.cpkb');
  if (!panelEl) throw new Error('.cpkb not found after entering emoji mode');
  await panelEl.screenshot({ path: join(OUT_DIR, 'tab_emoji.png'), omitBackground: false });

  const data = await dumpEmojiRects(page);
  writeFileSync(join(OUT_DIR, 'tab_emoji.json'), JSON.stringify(data, null, 2));
  console.log('ok  tab_emoji  ' + join(OUT_DIR, 'tab_emoji.png'));
  console.log(JSON.stringify(data, null, 2));

  await browser.close();
}

async function dumpEmojiRects(page) {
  return page.evaluate(() => {
    const kb = document.querySelector('.cpkb');
    const kbRect = kb.getBoundingClientRect();
    const rel = (r) => ({ x: Math.round(r.left - kbRect.left), y: Math.round(r.top - kbRect.top), w: Math.round(r.width), h: Math.round(r.height) });
    const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
    return {
      board: rel(kbRect),
      // Category tabs are row-1 letterkeys re-painted (see paintEmojiMode) —
      // the active one carries .ecatactive.
      categoryTabs: Array.from(document.querySelectorAll('.cpk.letterkey')).slice(0, 10).map((el) => ({
        active: el.classList.contains('ecatactive'),
        label: el.getAttribute('aria-label'),
        rect: rectOf(el),
      })),
      emojiCells: Array.from(document.querySelectorAll('.cpk.letterkey')).slice(10).map((el) => ({
        glyph: el.textContent,
        rect: rectOf(el),
      })),
      suggStrip: rectOf(document.querySelector('.cpsugg')),
    };
  });
}

const tabArgIdx = process.argv.indexOf('--tab');
const tabArg = tabArgIdx >= 0 ? process.argv[tabArgIdx + 1] : null;

const entry =
  tabArg === 'gif' ? runGifTab :
  tabArg === 'voice' ? runVoiceTab :
  tabArg === 'sign' ? runSignTab :
  tabArg === 'emoji' ? runEmojiTab :
  null;

if (!entry) {
  console.error('Usage: node scripts/tools_panel_ref_media.mjs --tab gif|voice|sign|emoji');
  process.exitCode = 1;
} else {
  entry().catch((err) => {
    console.error(err);
    process.exitCode = 1;
  });
}
