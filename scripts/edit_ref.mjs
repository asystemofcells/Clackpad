#!/usr/bin/env node
// Trackpad edit-mode overlay skin-parity — REFERENCE renderer, sibling to
// scripts/trackpad_ref.mjs (same boot recipe: AndroidBridge stub + applyConfig),
// scoped to keyboard.html's `.bbedit-panel` (showEditMode/buildEditPanel)
// instead of the pad/orb.
//
// item7-f: this documents the JS layout — it is NOT the pass/fail oracle for
// NativeEditOverlayRenderTest.kt. See item7-x-density's own report for why a
// pixel match to this reference would reproduce the "squashed" bug the user
// reported, not fix it: the JS panel's own design-unit metrics (chips ~17dp,
// buttons ~21dp on a real phone) ARE the squashed panel in img_042.
//
// Renders two states, matching editSelectMode/editGranularity's own module
// state (driven by clicking the real chips, exactly like a user would):
//   move_char   — the default: Move mode, Char granularity
//   select_word — Select mode, Word granularity
//
// Run with (from the repo root):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers \
//   NODE_PATH=/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw/node_modules \
//   node scripts/edit_ref.mjs
import { mkdirSync } from 'node:fs';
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
  'edit-ref'
);
mkdirSync(OUT_DIR, { recursive: true });

const browser = await chromium.launch({ headless: true });
const page = await browser.newPage({ viewport: { width: 1637, height: 1600 }, deviceScaleFactor: 1 });
await page.addInitScript(() => { window.AndroidBridge = {}; });
page.on('pageerror', (e) => console.error('[pageerror]', e.message));

await page.goto(PREVIEW_URL, { waitUntil: 'load' });
await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 20000 });
await page.evaluate(() =>
  window.applyConfig({ keyStyle: 'soft', colorway: 'black', portCursor: 'pad', suggRow: true, chin: true })
);

async function clickChip(label) {
  const chip = page.locator('.bbedit-chip', { hasText: label }).first();
  await chip.click();
  await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
}

async function shoot(stem) {
  const kb = await page.$('.cpkb');
  await kb.screenshot({ path: join(OUT_DIR, `${stem}.png`) });
}

// move_char: showEditMode()'s own reset ("each opening starts fresh" —
// editGranularity='char', editSelectMode=false) is exactly this state.
await page.evaluate(() => window.showEditMode());
await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
await shoot('move_char');

// select_word: drive the real chips, not the module variables directly —
// this exercises buildEditPanel()'s own click handlers the same way a real
// tap would.
await clickChip('Select');
await clickChip('Word');
await shoot('select_word');

await browser.close();
console.log('wrote', join(OUT_DIR, 'move_char.png'), 'and', join(OUT_DIR, 'select_word.png'));
