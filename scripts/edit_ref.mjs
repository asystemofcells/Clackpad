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
// Renders four states, matching editSelectMode/editGranularity's own module
// state (driven by clicking the real chips, exactly like a user would):
//   move_char       — the default: Move mode, Char granularity
//   select_word     — Select mode, Word granularity
//   scrolled_top    — item7-e: `.bbedit-body` scrolled to its top (scrollTop=0)
//   scrolled_bottom — item7-e: `.bbedit-body` scrolled to its max scrollTop,
//                     so the Select/Delete/Clipboard/Recent-clips rows this
//                     item added are actually in frame
// and writes item7-e's own geometry — every new row's + the clip strip's +
// each clip item's `getBoundingClientRect()`, relative to `.cpkb` — to
// ref.json, for NativeEditOverlayRenderTest's behaviour tests and this
// item's own report to cite exact numbers against (NOT as a pixel-match
// oracle — see the doc above).
//
// Run with (from the repo root):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers \
//   NODE_PATH=/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw/node_modules \
//   node scripts/edit_ref.mjs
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
  'edit-ref'
);
mkdirSync(OUT_DIR, { recursive: true });

// item7-e — same five-clip fixture tools_panel_ref.mjs's `--tab clip` run
// uses (CLIP_SAMPLES there): one pinned, one sensitive/masked, one each of
// the remaining classifyClip() categories. The edit panel's own strip does
// NOT sort pinned-first (see buildEditPanel's own `clips.slice(0,8)`, no
// sort) so `pinned` is along for fixture-reuse only, not exercised here.
const CLIP_SAMPLES = [
  { id: 'c1', text: 'https://example.com/reset-password?token=abc123', at: 5000, sensitive: false, pinned: true },
  { id: 'c2', text: '4111 1111 1111 1111', at: 4000, sensitive: true, pinned: false },
  { id: 'c3', text: 'jane.doe@example.com', at: 3000, sensitive: false, pinned: false },
  { id: 'c4', text: 'Remember to pick up milk on the way home from work today.', at: 2000, sensitive: false, pinned: false },
  { id: 'c5', text: '555-123-4567', at: 1000, sensitive: false, pinned: false },
];

const browser = await chromium.launch({ headless: true });
const page = await browser.newPage({ viewport: { width: 1637, height: 1600 }, deviceScaleFactor: 1 });
await page.addInitScript((clips) => {
  window.AndroidBridge = { clipHistory: () => JSON.stringify(clips) };
}, CLIP_SAMPLES);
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

// item7-e — scrolled_top/scrolled_bottom: `.bbedit-body` is the JS's own
// scrolling element (`overflow-y:auto` — keyboard.html:2737); reopen fresh
// (showEditMode() resets editSelectMode/editGranularity) so this pair isn't
// coloured by the select_word state above.
await page.evaluate(() => window.showEditMode());
await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
await page.evaluate(() => { document.querySelector('.bbedit-body').scrollTop = 0; });
await shoot('scrolled_top');

await page.evaluate(() => {
  const body = document.querySelector('.bbedit-body');
  body.scrollTop = body.scrollHeight;
});
await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
await shoot('scrolled_bottom');

// ── item7-e geometry dump — every new row + the clip strip + each clip
// item's rect, relative to `.cpkb` (same `rel()` convention as
// scripts/tools_panel_ref.mjs). Read AFTER scrolling to the bottom so the
// rows below the fold have real (not zero-height/off-screen) rects.
const geometry = await page.evaluate(() => {
  const kb = document.querySelector('.cpkb');
  const kbRect = kb.getBoundingClientRect();
  const rel = (r) => ({
    x: Math.round((r.left - kbRect.left) * 100) / 100,
    y: Math.round((r.top - kbRect.top) * 100) / 100,
    w: Math.round(r.width * 100) / 100,
    h: Math.round(r.height * 100) / 100,
  });
  const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);
  const sublabelByText = (text) =>
    Array.from(document.querySelectorAll('.bbedit-sublabel')).find((el) => el.textContent === text) || null;
  const rowAfter = (sublabelEl) => (sublabelEl ? sublabelEl.nextElementSibling : null);

  const selectLabel = sublabelByText('Select');
  const deleteLabel = sublabelByText('Delete');
  const clipboardLabel = sublabelByText('Clipboard');
  const clipsLabel = sublabelByText('Recent clips');
  const selectRow = rowAfter(selectLabel);
  const deleteRow = rowAfter(deleteLabel);
  const clipboardRow = rowAfter(clipboardLabel);
  const clipStrip = document.querySelector('.bbedit-clipstrip');

  return {
    select: {
      label: rectOf(selectLabel),
      row: rectOf(selectRow),
      cells: Array.from(selectRow ? selectRow.children : []).map((el) => ({ text: el.textContent, rect: rectOf(el) })),
    },
    delete: {
      label: rectOf(deleteLabel),
      row: rectOf(deleteRow),
      cells: Array.from(deleteRow ? deleteRow.children : []).map((el) => ({ text: el.textContent, rect: rectOf(el) })),
    },
    clipboard: {
      label: rectOf(clipboardLabel),
      row: rectOf(clipboardRow),
      cells: Array.from(clipboardRow ? clipboardRow.children : []).map((el) => ({ text: el.textContent, rect: rectOf(el) })),
    },
    clipsLabel: rectOf(clipsLabel),
    clipStrip: rectOf(clipStrip),
    clipItems: Array.from(document.querySelectorAll('.bbedit-clipitem')).map((el) => ({
      masked: el.classList.contains('masked'),
      text: el.textContent,
      rect: rectOf(el),
    })),
  };
});
writeFileSync(join(OUT_DIR, 'ref.json'), JSON.stringify(geometry, null, 2));

await browser.close();
console.log('wrote', join(OUT_DIR, 'move_char.png'), join(OUT_DIR, 'select_word.png'),
  join(OUT_DIR, 'scrolled_top.png'), join(OUT_DIR, 'scrolled_bottom.png'), 'and', join(OUT_DIR, 'ref.json'));
