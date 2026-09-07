#!/usr/bin/env node
// Smart-action chips + glide-decode alternatives ribbon — REFERENCE renderer,
// sibling to scripts/edit_ref.mjs/trackpad_ref.mjs (same boot recipe:
// AndroidBridge stub + applyConfig). Scoped to keyboard.html's
// renderSmartActionChips (~5199-5222) and renderPendingChoice's glide branch
// (~7237-7262) instead of a whole panel.
//
// Drives the JS's own module state directly (typedBuffer/glideChoice) rather
// than simulating real key taps — both states are reached from a plain
// refreshSugg() call once the underlying variable is set, and neither has a
// UI affordance to "arrive" at other than actually typing/gliding, which a
// static reference capture has no reason to reproduce keystroke-by-keystroke.
//
// Run with (from the repo root):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers \
//   NODE_PATH=/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw/node_modules \
//   node scripts/ribbon_ref.mjs
import { mkdirSync, writeFileSync } from 'node:fs';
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

const PREVIEW_URL =
  'file://' + join(repoRoot, 'clackpad/app/src/main/assets/keyboard.html') + '?mode=port&preview=1';

const OUT_DIR = join(
  '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity',
  'ribbon-ref'
);
mkdirSync(OUT_DIR, { recursive: true });

const browser = await chromium.launch({ headless: true });
const page = await browser.newPage({ viewport: { width: 1637, height: 1600 }, deviceScaleFactor: 1 });
await page.addInitScript(() => {
  window.AndroidBridge = {};
});
page.on('pageerror', (e) => console.error('[pageerror]', e.message));

await page.goto(PREVIEW_URL, { waitUntil: 'load' });
await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 20000 });
await page.evaluate(() =>
  window.applyConfig({ keyStyle: 'soft', colorway: 'black', portCursor: 'pad', suggRow: true, chin: true, smartChips: true })
);

async function raf2() {
  await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
}

async function shootStrip(stem) {
  const strip = await page.$('.cprbn');
  await strip.screenshot({ path: join(OUT_DIR, `${stem}.png`) });
  const kb = await page.$('.cpkb');
  await kb.screenshot({ path: join(OUT_DIR, `${stem}_full.png`) });
}

// ── smart-action chips (renderSmartActionChips, ~5199-5222) ────────────────
// Each case: reset the module's per-session dismissal, seed typedBuffer with
// text realBefore(200) will read back (bridge-less preview falls back to
// typedBuffer.slice — see realBefore's own doc), then call refreshSugg()
// exactly like a real keystroke would at the end of onFn/pressKey.
async function smartCase(stem, text) {
  await page.evaluate((t) => {
    smartChipDismissed = '';
    typedBuffer = t;
    curWord = '';
    acChoice = null;
    glideChoice = null;
    refreshSugg();
  }, text);
  await raf2();
  await shootStrip(stem);
}

await smartCase('smart_phone', 'call me at (555) 123-4567 ok');
await smartCase('smart_email', 'reach me at jane.doe@example.com thanks');
await smartCase('smart_date', "let's meet Jan 5th, 2027 for lunch");
await smartCase('smart_address', 'come to 221 Baker Street please');

// ── glide-decode alternatives (renderPendingChoice's glide branch, ~7237-7262) ──
// glideChoice is set directly (no real glide stroke) — cands/cap are exactly
// the shape commitGlideWord's own call site builds.
async function glideCase(stem, cands, cap) {
  await page.evaluate(
    ({ cands, cap }) => {
      acChoice = null;
      typedBuffer = (cap ? cands[0][0].toUpperCase() + cands[0].slice(1) : cands[0]) + ' ';
      curWord = '';
      glideChoice = { cands, cap };
      refreshSugg();
    },
    { cands, cap }
  );
  await raf2();
  await shootStrip(stem);
}

await glideCase('glide_alt_3', ['cook', 'book', 'look'], false);
await glideCase('glide_alt_2', ['cook', 'book'], false);
await glideCase('glide_alt_cap', ['cook', 'book', 'look'], true);

await browser.close();
console.log('wrote ribbon references to', OUT_DIR);
