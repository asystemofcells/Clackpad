#!/usr/bin/env node
// Wave D / tools-panel nav parity — REFERENCE renderer. Sibling to
// scripts/skin_parity_ref.mjs (same AndroidBridge-stub boot trick, same
// output convention) — boots the REAL keyboard.html in headless Chromium,
// portrait mode, DEFAULT layout knobs (same FIXED_CFG as skin_parity_ref.mjs,
// so `.cpkb`'s height matches soft_black_silver's 864px exactly), opens the
// tools panel on the Clipboard tab with an EMPTY clipboard (the stub bridge
// has no clipHistory() at all, so keyboard.html's own `(bridge&&
// bridge.clipHistory)?...:'[]'` fallback kicks in — the real ".cpclip-empty"
// "Nothing copied yet" state), once per `CFG.navBarLayout` value, and
// screenshots the whole `.cpclip` overlay (it already covers the full
// `.cpkb` box at (0,0,KBW,KBH) — see `sizeClipPanel()`).
//
// Run with (from the repo root):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers \
//   NODE_PATH=/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw/node_modules \
//   node scripts/tools_panel_ref.mjs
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

// Deliberately NOT `&preview=1` (unlike skin_parity_ref.mjs) — PREVIEW_MODE
// makes `showClipboard()` short-circuit to a generic "only works on the real
// keyboard" message instead of building the real nav bar (see
// keyboard.html's own `if(PREVIEW_MODE){...return;}` branch in
// `showClipboard()`), which is exactly the panel content this script needs
// to screenshot.
const PREVIEW_URL =
  'file://' + join(repoRoot, 'clackpad/app/src/main/assets/keyboard.html') + '?mode=port';

const OUT_DIR = join(
  '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity',
  'ref'
);
mkdirSync(OUT_DIR, { recursive: true });

// Same defaults skin_parity_ref.mjs pins, so `.cpkb`'s height (864px, see
// scratchpad/skin-parity/ref/geometry_default.json) matches
// NativeToolsPanelRenderTest's PortraitGeometryInput() default exactly.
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

const LAYOUTS = ['hfixed', 'hscroll', 'vscroll'];

// Roboto @font-face injection (see scripts/ref_fonts.mjs) — loaded once here
// and used by runRecoverFloatHandTab below, so its button/chip/hint text
// renders in the SAME glyphs the phone shows (Android resolves keyboard.
// html's `"Inter",ui-sans-serif,system-ui,sans-serif` stack to Roboto,
// same as the native painters' own Typeface calls) instead of headless
// Linux Chromium's narrower DejaVu/Liberation fallback — see
// ToolsTabFloat.kt/ToolsTabHand.kt's own render-parity notes for the
// measured gap this closes. Every OTHER --tab mode in this file predates
// this fix and is left alone, per the wave's house rules.
const ROBOTO_FACES = loadRobotoFaces();

// ── --tab clip ── Wave D / ToolsTabClip parity — same boot trick as the nav
// parity run above (FIXED_CFG, portrait file:// URL, empty AndroidBridge
// stub) but this time the stub grows a real clipHistory() so
// renderClipTab()'s real-clips branch runs (search bar + category chips +
// the coverflow of actual cards) instead of the SAMPLES empty state the nav
// parity run exercises. Five clips, matching ClipTabView's own Robolectric
// render test fixture exactly (see ToolsTabClipRenderTest's fakeHost): one
// pinned (sorts first), one sensitive/masked (renders as ••••••••••), one
// each of the remaining classifyClip() categories (email/number/text) so
// every category chip has at least one match.
const CLIP_SAMPLES = [
  { id: 'c1', text: 'https://example.com/reset-password?token=abc123', at: 5000, sensitive: false, pinned: true },
  { id: 'c2', text: '4111 1111 1111 1111', at: 4000, sensitive: true, pinned: false },
  { id: 'c3', text: 'jane.doe@example.com', at: 3000, sensitive: false, pinned: false },
  { id: 'c4', text: 'Remember to pick up milk on the way home from work today.', at: 2000, sensitive: false, pinned: false },
  { id: 'c5', text: '555-123-4567', at: 1000, sensitive: false, pinned: false },
];

async function runClipTab() {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({
    viewport: { width: 1637, height: 1400 },
    deviceScaleFactor: 1,
  });

  await page.addInitScript((clips) => {
    window.AndroidBridge = {
      clipHistory: () => JSON.stringify(clips),
      vibrate() {},
      clipPin() {},
      clipDelete() {},
      clipClear() {},
    };
  }, CLIP_SAMPLES);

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

  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.evaluate(
    () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
  );
  await page.evaluate(() => document.fonts.ready);

  const panelEl = await page.$('.cpclip.show');
  if (!panelEl) throw new Error('.cpclip.show not found after showClipboard()');

  const pngPath = join(OUT_DIR, 'tab_clip.png');
  await panelEl.screenshot({ path: pngPath, omitBackground: false });

  const data = await page.evaluate(() => {
    const kb = document.querySelector('.cpclip.show');
    const kbRect = kb.getBoundingClientRect();
    const rel = (r) => ({
      x: Math.round(r.left - kbRect.left),
      y: Math.round(r.top - kbRect.top),
      w: Math.round(r.width),
      h: Math.round(r.height),
    });
    const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
    const body = document.querySelector('.cpclip-body');
    const flow = document.querySelector('.cpclip-flow');
    const cards = Array.from(document.querySelectorAll('.cpclip-card')).map((el) => {
      const cs = getComputedStyle(el);
      return {
        rect: rectOf(el),
        transform: cs.transform,
        opacity: cs.opacity,
        classes: el.className,
        text: el.querySelector('.cpclip-ctext')?.textContent || null,
        pinOn: el.querySelector('.cpclip-pin')?.classList.contains('on') || false,
      };
    });
    const chips = Array.from(document.querySelectorAll('.cpclip-chip')).map((el) => ({
      label: el.textContent,
      on: el.classList.contains('on'),
      rect: rectOf(el),
    }));
    return {
      panel: rel(kbRect),
      body: rectOf(body),
      searchWrap: rectOf(document.querySelector('.cpclip-search-wrap')),
      searchBox: rectOf(document.querySelector('.cpclip-search-box')),
      chipsWrap: rectOf(document.querySelector('.cpclip-chips')),
      chips,
      flow: rectOf(flow),
      nav: rectOf(document.querySelector('.cpclip-nav')),
      cards,
    };
  });
  writeFileSync(join(OUT_DIR, 'tab_clip.json'), JSON.stringify(data, null, 2));

  await browser.close();

  console.log(`ok  tab_clip  ${pngPath}`);
  console.log(JSON.stringify(data, null, 2));
}

// ── --tab sym / --tab xform / --tab pwgen ── Wave D / ToolsTabSymbols,
// ToolsTabTransform, ToolsTabPwGen parity — same boot trick as runClipTab
// above (empty AndroidBridge stub is enough for all three: Symbols only ever
// calls commitText/vibrate, Transform reads textBeforeCursor — the stub
// omits it, so aiContextText()'s typedBuffer fallback kicks in, same as a
// freshly-opened keyboard with nothing typed yet — and pwgen's own RNG/word
// list live entirely client-side). Reaches the target tab by CLICKING ITS
// REAL NAV BUTTON (`.cpclip-navtab[aria-label=…]`, matching `mkNavTab()`'s
// own `aria-label=label` — HorizKeebService.kt-adjacent JS ~11565-11575)
// rather than poking `panelTab`/calling an internal render fn directly, so
// this exercises the exact same click path a user's tap does.
const GENERIC_TABS = {
  sym: { ariaLabel: 'Symbols', waitSelector: '.cpsym-wrap' },
  xform: { ariaLabel: 'Transform', waitSelector: '.cpxform-wrap' },
  pwgen: { ariaLabel: 'Generator', waitSelector: '.cppwgen' },
};

async function runGenericTab(tabId) {
  const { ariaLabel, waitSelector } = GENERIC_TABS[tabId];
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({
    viewport: { width: 1637, height: 1400 },
    deviceScaleFactor: 1,
  });

  await page.addInitScript(() => {
    window.AndroidBridge = {};
  });

  page.on('pageerror', (err) => console.error('[pageerror]', err.message));

  console.log('Navigating to', PREVIEW_URL);
  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, {
    timeout: 15000,
  });

  // navBarLayout:'hscroll' (not FIXED_CFG's implicit 'hfixed' default) —
  // 'xform'/'pwgen' are NOT in DEFAULT_FIXED_TABS's 7-tab set
  // (NativeToolsPanel.kt's own `hfixed` fallback), so their nav buttons
  // simply don't exist to click under the default layout. 'hscroll' shows
  // every eligible tab at its natural width, guaranteeing every id this
  // function is asked for actually has a button.
  await page.evaluate((c) => window.applyConfig(c), { ...FIXED_CFG, navBarLayout: 'hscroll' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, {
    timeout: 10000,
  });

  // Land on Clipboard first (panelTab's own default), THEN click the real
  // nav button for the target tab — exactly the two-tap path a user takes
  // (open panel, tap a different tab), not a shortcut into internal state.
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click(`.cpclip-navtab[aria-label="${ariaLabel}"]`);
  await page.waitForSelector(waitSelector, { timeout: 5000 });

  await page.evaluate(
    () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
  );
  await page.evaluate(() => document.fonts.ready);

  const panelEl = await page.$('.cpclip.show');
  if (!panelEl) throw new Error('.cpclip.show not found after switching tabs');

  const pngPath = join(OUT_DIR, `tab_${tabId}.png`);
  await panelEl.screenshot({ path: pngPath, omitBackground: false });

  const data = await page.evaluate(() => {
    const kb = document.querySelector('.cpclip.show');
    const kbRect = kb.getBoundingClientRect();
    const rel = (r) => ({
      x: Math.round(r.left - kbRect.left),
      y: Math.round(r.top - kbRect.top),
      w: Math.round(r.width),
      h: Math.round(r.height),
    });
    const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
    const csOf = (el, props) => {
      if (!el) return null;
      const cs = getComputedStyle(el);
      const out = {};
      for (const p of props) out[p] = cs[p];
      return out;
    };
    return {
      panel: rel(kbRect),
      body: rectOf(document.querySelector('.cpclip-body')),
      nav: rectOf(document.querySelector('.cpclip-nav')),
      // Symbols: category chips + every glyph cell's own rect (so the
      // Kotlin grid math can be diffed cell-for-cell, not just eyeballed).
      symCats: Array.from(document.querySelectorAll('.cpsym-cat')).map((el) => ({
        label: el.textContent,
        on: el.classList.contains('on'),
        rect: rectOf(el),
      })),
      symCells: Array.from(document.querySelectorAll('.cpsym-cell')).map((el) => ({
        ch: el.textContent,
        catstart: el.classList.contains('cpsym-catstart'),
        rect: rectOf(el),
      })),
      // Transform: category chips + the active group's card labels + the
      // computed style of one card (font-size/weight/padding/min-width) so
      // the native card can be built from measured numbers, not the raw
      // CSS source text (weight:600 in the stylesheet can still resolve to
      // a different USED value; this is the actual value the browser drew).
      xformCats: Array.from(document.querySelectorAll('.cpxform-cat')).map((el) => ({
        label: el.textContent,
        on: el.classList.contains('on'),
        rect: rectOf(el),
      })),
      xformCards: Array.from(document.querySelectorAll('.cpxform-card')).map((el) => ({
        label: el.textContent,
        rect: rectOf(el),
      })),
      xformCardStyle: csOf(document.querySelector('.cpxform-card'), [
        'fontSize', 'fontWeight', 'fontFamily', 'padding', 'minWidth', 'borderRadius', 'gap',
      ]),
      // Generator: kind tabs + the big preview text + every icon/label size
      // this tab's port needs to match exactly (all read via computed
      // style, never re-typed from the CSS source, so a `calc()` or a
      // font fallback is caught too).
      pwgenKindTabs: Array.from(document.querySelectorAll('.cppwgen-kindtab')).map((el) => ({
        label: el.textContent,
        on: el.classList.contains('on'),
        rect: rectOf(el),
        style: csOf(el, ['fontSize', 'fontWeight', 'padding', 'borderRadius']),
      })),
      pwgenPreview: rectOf(document.querySelector('.cppwgen-bigpreview')),
      pwgenBigtxt: {
        rect: rectOf(document.querySelector('.cppwgen-bigtxt')),
        style: csOf(document.querySelector('.cppwgen-bigtxt'), [
          'fontSize', 'fontWeight', 'fontFamily', 'letterSpacing', 'color',
        ]),
      },
      pwgenEye: {
        rect: rectOf(document.querySelector('.cppwgen-eye')),
        svgRect: rectOf(document.querySelector('.cppwgen-eye svg')),
      },
      pwgenStackBtns: Array.from(document.querySelectorAll('.cppwgen-stackbtn')).map((el) => ({
        text: el.textContent,
        rect: rectOf(el),
        svgRect: rectOf(el.querySelector('svg')),
        style: csOf(el, ['fontSize', 'borderRadius', 'gap']),
      })),
      pwgenDial: {
        wrapRect: rectOf(document.querySelector('.cppwgen-dial')),
        style: csOf(document.querySelector('.cppwgen-dial'), ['height']),
        items: Array.from(document.querySelectorAll('.cppwgen-dial .cprbn-sc:not(.spc)')).map((el) => {
          const cs = getComputedStyle(el);
          return {
            label: el.textContent,
            pri: el.classList.contains('pri'),
            rect: rectOf(el),
            fontSize: cs.fontSize,
            fontWeight: cs.fontWeight,
            color: cs.color,
            opacity: cs.opacity,
            transform: cs.transform,
            padding: cs.padding,
          };
        }),
      },
      pwgenSliderWord: {
        rect: rectOf(document.querySelector('.cppwgen-sliderword')),
        style: csOf(document.querySelector('.cppwgen-sliderword'), ['fontSize', 'fontWeight', 'color']),
      },
      pwgenSliderEnds: Array.from(document.querySelectorAll('.cppwgen-sliderend')).map((el) => ({
        rect: rectOf(el),
        svgRect: rectOf(el.querySelector('svg')),
      })),
      pwgenSliderTrack: rectOf(document.querySelector('.cppwgen-slidertrack')),
      pwgenSliderThumb: csOf(document.querySelector('.cppwgen-slider'), ['height']),
    };
  });

  // Transform-only: also capture every OTHER category's card layout by
  // clicking through the remaining `.cpxform-cat` chips — the JSON above
  // only ever holds whichever group happened to be active (Case, by
  // default), and the native port needs all three groups' real wrap
  // points, not just the first one.
  if (tabId === 'xform') {
    const groupCount = await page.$$eval('.cpxform-cat', (els) => els.length);
    const groups = {};
    for (let i = 0; i < groupCount; i++) {
      await page.click(`.cpxform-cat:nth-child(${i + 1})`);
      await page.evaluate(
        () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
      );
      const g = await page.evaluate(() => {
        const kb = document.querySelector('.cpclip.show');
        const kbRect = kb.getBoundingClientRect();
        const rel = (r) => ({
          x: Math.round(r.left - kbRect.left),
          y: Math.round(r.top - kbRect.top),
          w: Math.round(r.width),
          h: Math.round(r.height),
        });
        const label = document.querySelector('.cpxform-cat.on')?.textContent;
        const cards = Array.from(document.querySelectorAll('.cpxform-card')).map((el) => ({
          label: el.textContent,
          rect: rel(el.getBoundingClientRect()),
        }));
        return { label, cards };
      });
      groups[g.label] = g.cards;
    }
    data.xformGroups = groups;
    // Re-screenshot on Case (the group the native render test also opens
    // on) so the PNG matches what tab_xform.json's top-level xformCards
    // describes.
    await page.click('.cpxform-cat:nth-child(1)');
    await page.evaluate(
      () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
    );
    await panelEl.screenshot({ path: pngPath, omitBackground: false });
  }

  writeFileSync(join(OUT_DIR, `tab_${tabId}.json`), JSON.stringify(data, null, 2));

  await browser.close();

  console.log(`ok  tab_${tabId}  ${pngPath}`);
  console.log(JSON.stringify(data, null, 2));
}

// ── --tab sticker ── Wave D / ToolsTabStickers parity — same boot trick as
// runClipTab above (a stubbed AndroidBridge with just enough surface for
// renderStickersTab() to run its real-library branch instead of the
// `stickerList` missing -> `'[]'` fallback). SAME 12 names as
// ToolsTabStickersRenderTest's SAMPLE_STICKER_NAMES fixture (one per
// StickerCatalog bucket, so every chip shows up on both sides) — the actual
// PNG bytes behind each name don't exist under this script's `file://` load,
// so every `<img src="https://stickers.clackpad.local/...">` 404s and shows
// the browser's own broken-image glyph; that's an accepted, documented
// mismatch against the native side's placeholder tile (see
// ToolsTabStickersRenderTest's own doc) — this run is for CHIP ROW / CELL
// GRID / SEARCH BOX geometry parity, not per-thumbnail pixels.
const SAMPLE_STICKER_NAMES = [
  'sticker_1738000300000.png',
  'my_cat_meme.png',
  'default_flora_01-fern.png',
  'default_fauna_02-lanternfly.png',
  'default_fauna_01-owl.png',
  'default_bao_04-everyday-life_01-reading.png',
  'default_bao_03-affection-support_01-loving-heart.png',
  'default_bao_02-conversation_01-thinking.png',
  'default_bao_01-core-emotions_02-laughing-tears.png',
  'default_bao_01-core-emotions_01-happy.png',
  'default_bao_00-originals_02-thumbsup.png',
  'default_bao_00-originals_01-wave-hello.png',
];

async function runStickerTab() {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({
    viewport: { width: 1637, height: 1400 },
    deviceScaleFactor: 1,
  });

  await page.addInitScript((names) => {
    window.AndroidBridge = {
      stickerList: () => JSON.stringify(names),
      insertSticker() {},
      commitText() {},
      vibrate() {},
    };
  }, SAMPLE_STICKER_NAMES);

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

  // Land on Clipboard first, then click the real Stickers nav button — same
  // two-tap path runGenericTab uses.
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click('.cpclip-navtab[aria-label="Stickers"]');
  await page.waitForSelector('.cpstk-wrap', { timeout: 5000 });

  await page.evaluate(
    () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
  );
  await page.evaluate(() => document.fonts.ready);

  const panelEl = await page.$('.cpclip.show');
  if (!panelEl) throw new Error('.cpclip.show not found after switching tabs');

  const pngPath = join(OUT_DIR, 'tab_sticker.png');
  await panelEl.screenshot({ path: pngPath, omitBackground: false });

  const data = await page.evaluate(() => {
    const kb = document.querySelector('.cpclip.show');
    const kbRect = kb.getBoundingClientRect();
    const rel = (r) => ({
      x: Math.round(r.left - kbRect.left),
      y: Math.round(r.top - kbRect.top),
      w: Math.round(r.width),
      h: Math.round(r.height),
    });
    const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
    return {
      panel: rel(kbRect),
      nav: rectOf(document.querySelector('.cpclip-nav')),
      rail: rectOf(document.querySelector('.cpmediarail')),
      searchBox: rectOf(document.querySelector('.cpmedia-search')),
      chipsWrap: rectOf(document.querySelector('.cpstk-chips')),
      chips: Array.from(document.querySelectorAll('.cpstk-chip')).map((el) => ({
        label: el.textContent,
        on: el.classList.contains('on'),
        rect: rectOf(el),
      })),
      scroll: rectOf(document.querySelector('.cpstk-scroll')),
      cells: Array.from(document.querySelectorAll('.cpstk-cell')).map((el) => ({
        classes: el.className,
        rect: rectOf(el),
      })),
    };
  });
  writeFileSync(join(OUT_DIR, 'tab_sticker.json'), JSON.stringify(data, null, 2));

  await browser.close();

  console.log(`ok  tab_sticker  ${pngPath}`);
  console.log(JSON.stringify(data, null, 2));
}

// ── --tab recover / --tab float / --tab hand ── Wave D / ToolsTabRecovery,
// ToolsTabFloat, ToolsTabHand parity. Unlike every other --tab mode above,
// these three tabs' own render functions (renderRecoveryTab/renderFloatTab/
// renderHandTab, keyboard.html ~13154-13354) append their content to
// `clipPanelEl` (the WHOLE `.cpclip` overlay — already holding the nav bar
// AND the always-present, still-EMPTY `.cpclip-body`) instead of
// `clipBodyEl` (the body slot every other tab correctly renders into,
// `.cpclip-body`) — a real keyboard.html bug (reproduced live: the nav bar
// ends up sandwiched between a blank flex:1 box and the tab's actual
// content, and on a real device this content might not even be visible at
// all — see ToolsTabRecovery.kt's class doc for the exact repro). A whole-
// panel screenshot of these three tabs would therefore show something no
// native tab (which IS given the real body rect by NativeToolsPanel) could
// ever match. `fixupBodySlot()` below corrects this AFTER the real render
// function has already run — moving the misplaced content into the empty
// `.cpclip-body` it was always meant to land in — so what gets screenshotted
// is the BODY RECT itself, exactly like the generic-tab runner above already
// captures implicitly (their render functions don't have this bug).
async function fixupBodySlot(page) {
  await page.evaluate(() => {
    const panel = document.querySelector('.cpclip.show');
    const body = document.querySelector('.cpclip-body');
    const nav = document.querySelector('.cpclip-nav');
    if (!panel || !body || !nav) return;
    let seenNav = false;
    const extra = [];
    for (const child of Array.from(panel.children)) {
      if (child === nav) { seenNav = true; continue; }
      if (child === body) continue;
      if (seenNav) extra.push(child);
    }
    extra.forEach((el) => body.appendChild(el));
  });
}

// renderRecoveryTab()'s coverflow has a SECOND, independent bug on top of
// the append-target one above: applyFlowMag() (keyboard.html ~13426-13458)
// assumes every flow child is a `.cpclip-slot` WRAPPER whose firstElementChild
// is the real card (true for the Clipboard tab's own coverflow) and animates
// THAT — but renderRecoveryTab() appends bare `.cpclip-card` elements
// directly with no slot wrapper, so the scale/opacity transform lands on the
// card's own first child (`.cpclip-ctext`, the text div) instead of the card
// itself; the outer card box never actually magnifies on the real WebView
// (verified live: every `.cpclip-card.recov`'s own computed `transform` is
// `"none"`). `fixupCoverflowTransform()` reapplies the SAME falloff formula
// (unchanged from applyFlowMag — FLOW_FALLOFF=0.70, FLOW_MINSCALE=0.34) to
// the card element itself, which is what ClipFlowMath.kt (the native side's
// own port of this same math) already encodes and what ToolsTabRecovery.kt
// draws — so this reference reflects the INTENDED coverflow, not the
// mis-targeted one, exactly like the body-slot fix above.
async function fixupCoverflowTransform(page) {
  await page.evaluate(() => {
    const flow = document.querySelector('.cpclip-flow');
    if (!flow) return;
    const kids = [...flow.children].filter((k) => !k.classList.contains('spc'));
    if (!kids.length) return;
    const vc = flow.scrollLeft + flow.clientWidth / 2;
    const pitch = Math.max(1, kids[0].offsetWidth);
    const FLOW_FALLOFF = 0.7, FLOW_MINSCALE = 0.34;
    const scale = [];
    const dist = [];
    let ci = 0;
    let bestD = Infinity;
    for (let i = 0; i < kids.length; i++) {
      const it = kids[i];
      const d = Math.abs(it.offsetLeft + it.offsetWidth / 2 - vc);
      dist[i] = d / pitch;
      scale[i] = Math.max(FLOW_MINSCALE, Math.pow(FLOW_FALLOFF, dist[i]));
      if (d < bestD) { bestD = d; ci = i; }
    }
    for (let i = 0; i < kids.length; i++) {
      const card = kids[i];
      // Undo the buggy target's stray transform first.
      if (card.firstElementChild) {
        card.firstElementChild.style.transform = '';
        card.firstElementChild.style.opacity = '';
      }
      card.style.transformOrigin = 'center center';
      card.style.transform = 'scale(' + scale[i].toFixed(3) + ')';
      card.style.opacity = (0.62 + 0.38 * Math.max(0, 1 - Math.abs(i - ci) / 4)).toFixed(3);
      card.style.zIndex = String(200 - Math.round(dist[i] * 10));
    }
  });
}

const RECOVERY_SAMPLES = [
  { id: 'r1', text: 'hello world this got deleted', at: 1000, kind: 'delete' },
  { id: 'r2', text: 'another lost fragment of text', at: 2000, kind: 'leave' },
  { id: 'r3', text: 'a third one just to see three cards', at: 3000, kind: 'delete' },
];

// Rects relative to the whole PANEL (`.cpclip.show`), matching every other
// --tab mode's own JSON dump convention (runClipTab/runGenericTab/
// runStickerTab) — plus an explicit `body` rect (still `.cpclip-body`, now
// correctly filled by fixupBodySlot()) so a consumer can crop straight to
// the body region without re-deriving it from `nav`'s own height.
async function panelTabRectDump(page) {
  return page.evaluate(() => {
    const kb = document.querySelector('.cpclip.show');
    const kbRect = kb.getBoundingClientRect();
    const rel = (r) => ({
      x: Math.round(r.left - kbRect.left),
      y: Math.round(r.top - kbRect.top),
      w: Math.round(r.width),
      h: Math.round(r.height),
    });
    const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
    return {
      panel: rel(kbRect),
      nav: rectOf(document.querySelector('.cpclip-nav')),
      body: rectOf(document.querySelector('.cpclip-body')),
      cards: Array.from(document.querySelectorAll('.cpclip-card')).map((el) => ({
        classes: el.className,
        rect: rectOf(el),
        transform: getComputedStyle(el).transform,
        opacity: getComputedStyle(el).opacity,
        text: el.querySelector('.cpclip-ctext')?.textContent || null,
      })),
      btns: Array.from(document.querySelectorAll('.cpclip-btn')).map((el) => {
        const cs = getComputedStyle(el);
        return {
          text: el.textContent,
          primary: el.classList.contains('primary'),
          rect: rectOf(el),
          fontSize: cs.fontSize,
          fontWeight: cs.fontWeight,
          padding: cs.padding,
          borderRadius: cs.borderRadius,
        };
      }),
      chips: Array.from(document.querySelectorAll('.cpclip-chip')).map((el) => {
        const cs = getComputedStyle(el);
        return {
          text: el.textContent,
          on: el.classList.contains('on'),
          rect: rectOf(el),
          fontSize: cs.fontSize,
          fontWeight: cs.fontWeight,
          padding: cs.padding,
          borderRadius: cs.borderRadius,
        };
      }),
      hint: (() => {
        const el = document.querySelector('.cpempty-msg');
        if (!el) return null;
        const cs = getComputedStyle(el);
        return {
          text: el.textContent,
          rect: rectOf(el),
          fontSize: cs.fontSize,
          maxWidth: cs.maxWidth,
          parentPadding: getComputedStyle(el.parentElement).padding,
          parentRect: rectOf(el.parentElement),
        };
      })(),
    };
  });
}

async function runRecoverFloatHandTab(tabId) {
  // navBarLayout has NO baked-in default in keyboard.html's own CFG object
  // (`CFG.navBarLayout||'hfixed'` is the ONLY place it's read — a genuinely
  // absent key, not merely unset-and-defaulted elsewhere), so it resolves to
  // 'hfixed' unless a config push says otherwise — and 'hfixed' caps the bar
  // at `navFixedTabs`'s 7-tab default (clip/gif/sym/ai/sticker/voice/sign),
  // which none of these three tabs are ever in. 'hscroll' shows every
  // ELIGIBLE tab (see buildClipboard()'s NAV_TABS construction), which is
  // what actually makes `.cpclip-navtab[aria-label=…]` exist to click below.
  const spec = {
    recover: { ariaLabel: 'Recovery', cfg: { recoveryWindow: '60s', navBarLayout: 'hscroll' } },
    float: { ariaLabel: 'Float', cfg: { navBarLayout: 'hscroll' } },
    hand: { ariaLabel: 'One-handed', cfg: { navBarLayout: 'hscroll' } },
  }[tabId];

  const browser = await chromium.launch({ headless: true });
  // try/finally: an unhandled throw anywhere below (a selector that never
  // appears, say) must still close `browser` — Playwright otherwise leaves
  // the headless Chromium subprocess (and, empirically, this Node process's
  // own event loop) running indefinitely, which reads as a silent hang
  // rather than the actual error. Reproduced live during this tab's own
  // development, hence being explicit about it here.
  try {
    await runRecoverFloatHandTabBody(browser, tabId, spec);
  } finally {
    await browser.close();
  }
}

async function runRecoverFloatHandTabBody(browser, tabId, spec) {
  const page = await browser.newPage({
    viewport: { width: 1637, height: 1400 },
    deviceScaleFactor: 1,
  });

  // IMPORTANT: `page.addInitScript(fn, arg)` structured-clones `arg` across
  // the Node↔page boundary — function VALUES inside it silently vanish (the
  // clone drops them, it does not throw), so `bridge.recoveryHistory`/
  // `bridge.setFloatMode` would come out `undefined` on the page side and
  // `canRecover`/`canFloat` would read false no matter what this script
  // intends (reproduced live: passing a bridge object built in Node, with
  // real closures as its methods, left `.cpclip-navtab[aria-label="Recovery"]`
  // simply absent). Every OTHER --tab mode in this file avoids this by
  // writing its bridge methods as literal function EXPRESSIONS inside the
  // injected closure itself (see runClipTab's `clipHistory: () =>
  // JSON.stringify(clips)`, closing over a plain-data `arg`) — this does the
  // same: only `tabId` and the plain-data `RECOVERY_SAMPLES` array cross the
  // boundary, and the bridge methods are written as real in-page functions.
  await page.addInitScript(({ id, samples }) => {
    window.AndroidBridge =
      id === 'recover' ? { recoveryHistory: () => JSON.stringify(samples) } :
      id === 'float' ? { setFloatMode: () => 'ok', setFloatPreset() {} } :
      {};
  }, { id: tabId, samples: RECOVERY_SAMPLES });

  // Inject BEFORE goto (addInitScript only takes effect on the navigation
  // that follows it) — see scripts/ref_fonts.mjs's own doc for why this has
  // to happen this early.
  await injectRobotoFonts(page, ROBOTO_FACES);

  page.on('pageerror', (err) => console.error('[pageerror]', err.message));

  console.log('Navigating to', PREVIEW_URL);
  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, {
    timeout: 15000,
  });

  await page.evaluate((c) => window.applyConfig(c), { ...FIXED_CFG, ...spec.cfg });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, {
    timeout: 10000,
  });

  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click(`.cpclip-navtab[aria-label="${spec.ariaLabel}"]`);
  await page.waitForFunction(
    (id) => {
      if (id === 'recover') return !!document.querySelector('.cpclip-card.recov') || !!document.querySelector('.cpclip-empty');
      return !!document.querySelector('.cpclip-btn');
    },
    tabId,
    { timeout: 5000 },
  );

  // Recovery only: reveal cards 2 and 3 via REAL clicks (the same
  // reveal()/buildClipboard() path a user's tap takes) so the sample set
  // shows both a masked and a revealed card side by side, then correct the
  // two independent bugs documented above.
  if (tabId === 'recover') {
    const cards = await page.$$('.cpclip-card.recov');
    if (cards.length >= 3) {
      await cards[1].click();
      await page.waitForSelector('.cpclip-card.recov', { timeout: 5000 });
      const cardsAgain = await page.$$('.cpclip-card.recov');
      if (cardsAgain.length >= 3) await cardsAgain[2].click();
      await page.waitForSelector('.cpclip-card.recov', { timeout: 5000 });
    }
  }

  await fixupBodySlot(page);
  if (tabId === 'recover') await fixupCoverflowTransform(page);

  await page.evaluate(
    () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
  );
  await page.evaluate(() => document.fonts.ready);

  // Whole-panel screenshot (nav + body), matching runClipTab/runGenericTab/
  // runStickerTab's own convention — fixupBodySlot() above has already made
  // `.cpclip-body` the correctly-filled body slot, so this is a normal,
  // directly comparable panel render despite the two source bugs it works
  // around. (Nav-bar SHAPE parity across hfixed/hscroll/vscroll is already
  // covered separately by this script's own `main()` / NativeToolsPanelRenderTest —
  // this run's `navBarLayout:'hscroll'` override exists only to make these
  // three tabs' buttons exist to click, same reasoning as runGenericTab's.)
  const panelEl = await page.$('.cpclip.show');
  if (!panelEl) throw new Error('.cpclip.show not found');

  const pngPath = join(OUT_DIR, `tab_${tabId}.png`);
  await panelEl.screenshot({ path: pngPath, omitBackground: false });

  const data = await panelTabRectDump(page);
  writeFileSync(join(OUT_DIR, `tab_${tabId}.json`), JSON.stringify(data, null, 2));

  console.log(`ok  tab_${tabId}  ${pngPath}`);
  console.log(JSON.stringify(data, null, 2));
}

async function main() {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({
    viewport: { width: 1637, height: 1400 },
    deviceScaleFactor: 1,
  });

  // Same load-bearing stub as skin_parity_ref.mjs: keyboard.html's boot IIFE
  // never builds a board at all without a truthy `bridge`.
  await page.addInitScript(() => {
    window.AndroidBridge = {};
  });

  page.on('pageerror', (err) => console.error('[pageerror]', err.message));

  console.log('Navigating to', PREVIEW_URL);
  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, {
    timeout: 15000,
  });

  const results = [];

  for (const navBarLayout of LAYOUTS) {
    const stem = `tools_${navBarLayout}`;
    try {
      await page.evaluate((c) => window.applyConfig(c), { ...FIXED_CFG, navBarLayout });
      await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, {
        timeout: 10000,
      });

      // Open the tools panel on the Clipboard tab (`panelTab` already starts
      // at 'clip', and `showClipboard` is a top-level function declaration in
      // a classic <script> — i.e. implicitly `window.showClipboard` — exactly
      // like the `window.showStickers`/`window.showSign`/... entry points
      // the task brief names).
      await page.evaluate(() => window.showClipboard());
      await page.waitForSelector('.cpclip.show', { timeout: 5000 });

      // Two settle frames (rebuild + the .show class's own transition, if any)
      // plus web fonts, same discipline as skin_parity_ref.mjs.
      await page.evaluate(
        () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
      );
      await page.evaluate(() => document.fonts.ready);

      const panelEl = await page.$('.cpclip.show');
      if (!panelEl) throw new Error('.cpclip.show not found after showClipboard()');
      const box = await panelEl.boundingBox();
      if (!box) throw new Error('.cpclip has no bounding box');

      const pngPath = join(OUT_DIR, `${stem}.png`);
      await panelEl.screenshot({ path: pngPath, omitBackground: false });

      // Rects for the nav bar pieces, relative to the panel itself, so the
      // Kotlin side (ToolsNavLayout, design units at scale=1) can be diffed
      // numerically as well as visually.
      const data = await page.evaluate(() => {
        const kb = document.querySelector('.cpclip.show');
        const kbRect = kb.getBoundingClientRect();
        const rel = (r) => ({
          x: Math.round(r.left - kbRect.left),
          y: Math.round(r.top - kbRect.top),
          w: Math.round(r.width),
          h: Math.round(r.height),
        });
        const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
        const tabs = Array.from(document.querySelectorAll('.cpclip-navtab')).map((el) => ({
          label: el.querySelector('.cpnav-lb')?.textContent || null,
          on: el.classList.contains('on'),
          rect: rectOf(el),
        }));
        return {
          panel: rel(kbRect),
          nav: rectOf(document.querySelector('.cpclip-nav')),
          back: rectOf(document.querySelector('.cpclip-done')),
          tabs,
        };
      });
      writeFileSync(join(OUT_DIR, `${stem}.json`), JSON.stringify({ stem, navBarLayout, ...data }, null, 2));

      results.push({ stem, ok: true, w: Math.round(box.width), h: Math.round(box.height), tabs: data.tabs.length });
      console.log(`  ok  ${stem}  ${Math.round(box.width)}x${Math.round(box.height)}  tabs=${data.tabs.length}`);
    } catch (err) {
      console.error(`  FAIL ${stem}: ${err.message}`);
      results.push({ stem, ok: false, error: err.message });
    }
  }

  await browser.close();

  console.log('\n=== tools_panel_ref summary ===');
  const okCount = results.filter((r) => r.ok).length;
  console.log(`ok: ${okCount}/${results.length}`);
  for (const r of results) {
    if (r.ok) console.log(`${r.stem.padEnd(16)} ${`${r.w}x${r.h}`.padEnd(12)} tabs=${r.tabs}`);
    else console.log(`${r.stem.padEnd(16)} FAILED: ${r.error}`);
  }

  if (okCount < results.length) process.exitCode = 1;
}

const tabArgIdx = process.argv.indexOf('--tab');
const tabArg = tabArgIdx >= 0 ? process.argv[tabArgIdx + 1] : null;

const entry =
  tabArg === 'clip' ? runClipTab :
  tabArg === 'sticker' ? runStickerTab :
  (tabArg === 'recover' || tabArg === 'float' || tabArg === 'hand') ? () => runRecoverFloatHandTab(tabArg) :
  tabArg && GENERIC_TABS[tabArg] ? () => runGenericTab(tabArg) :
  main;

entry().catch((err) => {
  console.error(err);
  process.exitCode = 1;
});
