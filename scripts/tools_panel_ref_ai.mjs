#!/usr/bin/env node
// Wave D / ToolsTabAi + ToolsTabMacro parity — REFERENCE renderer. Sibling
// to scripts/tools_panel_ref.mjs (SAME AndroidBridge-stub boot trick, SAME
// output convention, SAME FIXED_CFG so `.cpkb`'s height matches the
// Robolectric side's default portrait geometry exactly) — boots the REAL
// keyboard.html in headless Chromium and screenshots the AI/Macros tab
// content for each of the eight states this wave's native render tests
// also produce (`ToolsTabAiRenderTest`/`ToolsTabMacroRenderTest`), so the
// two can be diffed side-by-side region-by-region.
//
// Run with (from the repo root):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers \
//   NODE_PATH=/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw/node_modules \
//   node scripts/tools_panel_ref_ai.mjs --tab <ai|ai-empty|ai-private|ai-sheet|macro|macro-recording|macro-naming|macro-list>
import { mkdirSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
import { loadRobotoFaces, injectRobotoFonts } from './ref_fonts.mjs';

const __dirname = dirname(fileURLToPath(import.meta.url));
const repoRoot = join(__dirname, '..');

// Roboto @font-face injection (see scripts/ref_fonts.mjs, and
// tools_panel_ref.mjs's own `runRecoverFloatHandTabBody` for the live
// pattern this copies) — keyboard.html's font stack
// (`"Inter",ui-sans-serif,system-ui,-apple-system,sans-serif`) resolves to
// Roboto on Android, same as every native painter's own `Typeface.create`
// calls; without this, headless Linux Chromium falls back to DejaVu/
// Liberation, which measures WIDER for the same string — exactly the kind
// of glyph-width mismatch that made the ai-empty subtitle/CTA width compare
// unreliable against the native side.
const ROBOTO_FACES = loadRobotoFaces();

const SCRATCH_PW = '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw';
let chromium;
try {
  ({ chromium } = await import('playwright'));
} catch {
  const pwEntry = join(SCRATCH_PW, 'node_modules', 'playwright', 'index.mjs');
  ({ chromium } = await import(pwEntry));
}

// Deliberately NOT `&preview=1` — see tools_panel_ref.mjs's own note: PREVIEW_MODE
// short-circuits showClipboard() before it builds the real nav bar / tab content.
const PREVIEW_URL =
  'file://' + join(repoRoot, 'clackpad/app/src/main/assets/keyboard.html') + '?mode=port';

const OUT_DIR = join(
  '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity',
  'ref',
);
mkdirSync(OUT_DIR, { recursive: true });

// Same defaults tools_panel_ref.mjs/skin_parity_ref.mjs pin, so `.cpkb`'s
// height matches [PortraitGeometryInput]'s default exactly on both sides.
const BASE_CFG = {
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

/** [aiRewriteReply]/[translateReply] are what the stubbed bridge "returns"
 *  synchronously via `window.onAiRewrite` — a headless page has no real
 *  Gemini Nano/ML Kit to call, so this stands in for it, same spirit as
 *  `ToolsTabAiRenderTest`'s fake [ToolsHost.aiRewrite]/[translateText]. */
const SAMPLE_CONTEXT = 'The quick brown fox jumps over the lazy dog.';
const TRANSLATE_REPLY = 'El zorro marrón rápido salta sobre el perro perezoso.';

async function bootPage(cfgOverrides, bridgeOverrides) {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({ viewport: { width: 1637, height: 1400 }, deviceScaleFactor: 1 });

  await page.addInitScript((overrides) => {
    window.AndroidBridge = {
      commitText() {},
      commitPastedText() {},
      vibrate() {},
      textBeforeCursor: () => overrides.sampleContext,
      textAfterCursor: () => '',
      aiSupported: () => true,
      aiRewrite(text, tone) {
        window.onAiRewrite(overrides.aiRewriteReply || text);
      },
      translateText(text) {
        window.onAiRewrite(overrides.translateReply || text);
      },
      openSettings() {},
      openSettingsSection() {},
      learnedWords: () => '{}',
      saveLearnedWords() {},
      deleteBack() {},
      deleteForward() {},
      moveCursor() {},
      moveCursorVert() {},
      selectExtend() {},
      typeKey() {},
    };
  }, { sampleContext: SAMPLE_CONTEXT, aiRewriteReply: bridgeOverrides?.aiRewriteReply, translateReply: bridgeOverrides?.translateReply ?? TRANSLATE_REPLY });

  // Inject BEFORE goto (addInitScript only takes effect on the navigation
  // that follows it) — see scripts/ref_fonts.mjs's own doc for why this has
  // to happen this early.
  await injectRobotoFonts(page, ROBOTO_FACES);

  page.on('pageerror', (err) => console.error('[pageerror]', err.message));

  console.log('Navigating to', PREVIEW_URL);
  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 15000 });

  await page.evaluate((c) => window.applyConfig(c), { ...BASE_CFG, ...cfgOverrides });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 10000 });

  return { browser, page };
}

async function settle(page) {
  await page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
  await page.evaluate(() => document.fonts.ready);
}

async function dumpAndShoot(page, el, stem, extraData) {
  const pngPath = join(OUT_DIR, `tab_${stem}.png`);
  await el.screenshot({ path: pngPath, omitBackground: false });
  const data = await page.evaluate((extra) => {
    const rectOf = (sel, root = document) => {
      const e = root.querySelector(sel);
      if (!e) return null;
      const r = e.getBoundingClientRect();
      return { x: Math.round(r.left), y: Math.round(r.top), w: Math.round(r.width), h: Math.round(r.height) };
    };
    const listOf = (sel) => Array.from(document.querySelectorAll(sel)).map((e) => {
      const r = e.getBoundingClientRect();
      return { text: e.textContent, rect: { x: Math.round(r.left), y: Math.round(r.top), w: Math.round(r.width), h: Math.round(r.height) } };
    });
    return {
      cards: listOf('.cpai-card .lb'),
      chips: listOf('.cpai-chipm .nm'),
      macroRows: listOf('.cpmacro-name'),
      sheet: rectOf('.cpai-sheet'),
      sheetBody: document.querySelector('.cpai-sheet .body')?.textContent || null,
      ...extra,
    };
  }, extraData || {});
  writeFileSync(join(OUT_DIR, `tab_${stem}.json`), JSON.stringify({ stem, ...data }, null, 2));
  console.log(`ok  tab_${stem}  ${pngPath}`);
}

// ── AI tab states ────────────────────────────────────────────────────────

async function runAi() {
  const { browser, page } = await bootPage({ proUnlocked: true, aiAvailable: true });
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click('.cpclip-navtab[aria-label="AI"]');
  await page.waitForSelector('.cpai-cards', { timeout: 5000 });
  await settle(page);
  await dumpAndShoot(page, await page.$('.cpclip.show'), 'ai');
  await browser.close();
}

async function runAiEmpty() {
  const { browser, page } = await bootPage({ proUnlocked: true, aiAvailable: false });
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click('.cpclip-navtab[aria-label="AI"]');
  await page.waitForSelector('.cpai-empty', { timeout: 5000 });
  await settle(page);
  // Wave D / ToolsTabAi's renderEmptyState() port needs the REAL measured
  // heights (not hand-derived CSS arithmetic) to fit heading+subtitle+
  // carousel+CTA inside the body without clipping — same discipline as
  // ClipFlowMathTest's own tab_clip.json citations. rectOf/computed give
  // both the box geometry AND the actual resolved font-size/margin/gap
  // (calc()/percentage values as pixels) for every constant this port cares
  // about.
  const emptyData = await page.evaluate(() => {
    const rectOf = (el) => {
      if (!el) return null;
      const r = el.getBoundingClientRect();
      return { x: Math.round(r.left), y: Math.round(r.top), w: Math.round(r.width), h: Math.round(r.height) };
    };
    const styleOf = (el, props) => {
      if (!el) return null;
      const cs = getComputedStyle(el);
      const out = {};
      for (const p of props) out[p] = cs[p];
      return out;
    };
    const body = document.querySelector('.cpclip-body');
    const empty = document.querySelector('.cpai-empty');
    const heading = document.querySelector('.cpai-empty-h');
    const sub = document.querySelector('.cpai-empty-sub');
    const carousel = document.querySelector('.cpai-carousel');
    const chip = document.querySelector('.cpai-chipm');
    const badge = document.querySelector('.cpai-chipm .badge');
    const btn = document.querySelector('.cpai-getbtn');
    const transRow = document.querySelector('.cpai-cards');
    return {
      bodyRect: rectOf(body),
      transRowRect: rectOf(transRow),
      transRowStyle: styleOf(transRow, ['flex', 'height']),
      emptyRect: rectOf(empty),
      emptyStyle: styleOf(empty, ['gap', 'paddingTop', 'paddingBottom', 'justifyContent']),
      headingRect: rectOf(heading),
      headingStyle: styleOf(heading, ['fontSize', 'fontWeight', 'lineHeight']),
      subRect: rectOf(sub),
      subStyle: styleOf(sub, ['fontSize', 'lineHeight', 'paddingLeft', 'paddingRight']),
      carouselRect: rectOf(carousel),
      carouselStyle: styleOf(carousel, ['gap', 'paddingTop', 'paddingBottom', 'paddingLeft']),
      chipRect: rectOf(chip),
      chipStyle: styleOf(chip, ['width', 'padding', 'borderRadius']),
      badgeRect: rectOf(badge),
      badgeStyle: styleOf(badge, ['width', 'height', 'fontSize', 'borderRadius']),
      btnRect: rectOf(btn),
      btnStyle: styleOf(btn, ['fontSize', 'padding', 'borderRadius', 'gap']),
    };
  });
  console.log('=== ai-empty measured layout ===');
  console.log(JSON.stringify(emptyData, null, 2));
  await dumpAndShoot(page, await page.$('.cpclip.show'), 'ai-empty', emptyData);
  await browser.close();
}

async function runAiPrivate() {
  const { browser, page } = await bootPage({ proUnlocked: true, aiAvailable: true });
  // PRIVATE_MODE hides the AI nav tab entirely (buildClipboard()'s own
  // gate) — there is no real nav button to click, matching
  // ToolsCapabilities.privateMode dropping the tab outright on the native
  // side too. renderAiTab() itself still handles PRIVATE_MODE defensively
  // (see its own top-of-function guard), so this calls it directly, the
  // one deliberate departure from every other state's "click the real nav
  // button" discipline (see this script's class-level doc / the wave's
  // report for why).
  await page.evaluate(() => window.setPrivateMode(true));
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.evaluate(() => {
    clipBodyEl.innerHTML = '';
    panelTab = 'ai';
    renderAiTab();
  });
  await page.waitForSelector('.cpclip-empty', { timeout: 5000 });
  await settle(page);
  await dumpAndShoot(page, await page.$('.cpclip.show'), 'ai-private');
  await browser.close();
}

async function runAiSheet() {
  const { browser, page } = await bootPage({ proUnlocked: true, aiAvailable: true });
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click('.cpclip-navtab[aria-label="AI"]');
  await page.waitForSelector('.cpai-cards', { timeout: 5000 });
  // Tapping the Translate card calls hideClipboard() FIRST (closing the
  // tools panel), THEN doTranslate() — aiSheetEl is a sibling of the panel,
  // not inside it, so it stays visible over the now-revealed keyboard. See
  // ToolsTabAi.kt's own "ONE DELIBERATE DEPARTURE" doc for how the native
  // port necessarily differs here (it keeps the panel open instead).
  await page.click('.cpai-card'); // Translate is always the first card
  await page.waitForSelector('.cpai-sheet.show', { timeout: 5000 });
  await settle(page);
  const sheetEl = await page.$('.cpai-sheet.show');
  await dumpAndShoot(page, sheetEl, 'ai-sheet');
  await browser.close();
}

// ── Macros tab states ────────────────────────────────────────────────────

async function runMacro() {
  const { browser, page } = await bootPage({ navBarLayout: "hscroll" });
  await page.evaluate(() => { try { localStorage.removeItem('clackpad_macros'); } catch (e) {} });
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click('.cpclip-navtab[aria-label="Macros"]');
  await page.waitForSelector('.cpxform-wrap', { timeout: 5000 });
  await settle(page);
  await dumpAndShoot(page, await page.$('.cpclip.show'), 'macro');
  await browser.close();
}

async function runMacroRecording() {
  const { browser, page } = await bootPage({ navBarLayout: "hscroll" });
  await page.evaluate(() => { try { localStorage.removeItem('clackpad_macros'); } catch (e) {} });
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click('.cpclip-navtab[aria-label="Macros"]');
  await page.waitForSelector('.cpxform-wrap', { timeout: 5000 });
  // Record closes the whole panel (recBtn's own click handler calls
  // hideClipboard()) — macroUiState stays 'recording' regardless, so
  // reopening Macros lands straight back on the Stop row. Faithfully
  // reproduces that round trip rather than poking macroUiState directly.
  await page.click('.cpmacro-rec');
  await page.waitForFunction(() => !document.querySelector('.cpclip')?.classList.contains('show'), { timeout: 5000 });
  // NOTE: `macroSteps` (like `macroRecording`/`macroUiState`) is a top-level
  // `let` in keyboard.html's classic <script> — a script-scope binding, NOT
  // a `window` property — so it must be referenced bare here, not via
  // `window.macroSteps` (which is `undefined` and throws on `.push`).
  await page.evaluate(() => { macroSteps.push({ m: 'commitText', a: ['hello'] }, { m: 'typeKey', a: ['!'] }); });
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click('.cpclip-navtab[aria-label="Macros"]');
  await page.waitForSelector('.cpmacro-rec.on', { timeout: 5000 });
  await settle(page);
  await dumpAndShoot(page, await page.$('.cpclip.show'), 'macro-recording');
  await browser.close();
}

async function runMacroNaming() {
  const { browser, page } = await bootPage({ navBarLayout: "hscroll" });
  await page.evaluate(() => { try { localStorage.removeItem('clackpad_macros'); } catch (e) {} });
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click('.cpclip-navtab[aria-label="Macros"]');
  await page.waitForSelector('.cpxform-wrap', { timeout: 5000 });
  await page.click('.cpmacro-rec');
  await page.waitForFunction(() => !document.querySelector('.cpclip')?.classList.contains('show'), { timeout: 5000 });
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click('.cpclip-navtab[aria-label="Macros"]');
  await page.waitForSelector('.cpmacro-rec.on', { timeout: 5000 });
  await page.click('.cpmacro-rec.on'); // Stop
  await page.waitForSelector('.cpmacro-nameinput', { timeout: 5000 });
  await settle(page);
  await dumpAndShoot(page, await page.$('.cpclip.show'), 'macro-naming');
  await browser.close();
}

async function runMacroList() {
  const { browser, page } = await bootPage({ navBarLayout: "hscroll" });
  await page.evaluate(() => {
    const macros = {
      'Sign-off': [{ m: 'commitText', a: ['Best,\nAlex'] }],
      'Delete word': [{ m: 'deleteBack', a: [] }, { m: 'deleteBack', a: [] }],
    };
    try { localStorage.setItem('clackpad_macros', JSON.stringify(macros)); } catch (e) {}
  });
  await page.evaluate(() => window.showClipboard());
  await page.waitForSelector('.cpclip.show', { timeout: 5000 });
  await page.click('.cpclip-navtab[aria-label="Macros"]');
  await page.waitForSelector('.cpmacro-row', { timeout: 5000 });
  await settle(page);
  await dumpAndShoot(page, await page.$('.cpclip.show'), 'macro-list');
  await browser.close();
}

const TABS = {
  ai: runAi,
  'ai-empty': runAiEmpty,
  'ai-private': runAiPrivate,
  'ai-sheet': runAiSheet,
  macro: runMacro,
  'macro-recording': runMacroRecording,
  'macro-naming': runMacroNaming,
  'macro-list': runMacroList,
};

const tabArgIdx = process.argv.indexOf('--tab');
const tabArg = tabArgIdx >= 0 ? process.argv[tabArgIdx + 1] : null;

async function main() {
  const names = tabArg ? [tabArg] : Object.keys(TABS);
  const results = [];
  for (const name of names) {
    const fn = TABS[name];
    if (!fn) { console.error(`unknown --tab ${name}`); results.push({ name, ok: false }); continue; }
    try {
      await fn();
      results.push({ name, ok: true });
    } catch (err) {
      console.error(`FAIL ${name}:`, err.message);
      results.push({ name, ok: false, error: err.message });
    }
  }
  console.log('\n=== tools_panel_ref_ai summary ===');
  for (const r of results) console.log(`${r.name.padEnd(18)} ${r.ok ? 'ok' : 'FAILED: ' + r.error}`);
  if (results.some((r) => !r.ok)) process.exitCode = 1;
}

main().catch((err) => {
  console.error(err);
  process.exitCode = 1;
});
