#!/usr/bin/env node
// Landport (landscape) skin/geometry REFERENCE renderer — the landscape twin
// of scripts/skin_parity_ref.mjs. Boots the REAL keyboard.html in headless
// Chromium at ?mode=landport, drives it through applyConfig() for each combo
// the task asked for (console default / 0.7 / 1.3 split, linear, x
// {soft,candy,holo} key styles, x {pad,orb} cursor), and screenshots the live
// `.lport-cv` element (the whole 3200x390-design-unit board, whatever CSS
// `scale()` scaleLandPort() put on it) so a second step can eyeball it next
// to NativeLandscapeKeyboardViewRenderTest's own PNGs.
//
// Run with (from the repo root):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers \
//   NODE_PATH=/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw/node_modules \
//   node scripts/landport_ref.mjs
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

const PREVIEW_URL = 'file://' + join(repoRoot, 'clackpad/app/src/main/assets/keyboard.html') + '?mode=landport';

const OUT_DIR = join(
  '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity',
  'landport/ref'
);
mkdirSync(OUT_DIR, { recursive: true });

// Fields applyConfig() needs on top of the combo's own knobs, so the JS's
// CFG.* landing values match LandportInput's own Kotlin defaults exactly
// (see LandportGeometry.kt / NativeLandscapeKeyboardView.applyPrefs).
const FIXED_CFG = {
  legendStyle: 'printed',
  altGlyphs: true,
  capsOnKeys: true,
  suggRow: true,
  suggSize: 1.0,
  capSize: 1.0,
  fretColorway: 'silver',
  colorway: 'black',
};

// ── the 8 combos the task asked for ─────────────────────────────────────
const combos = [
  { name: 'console_soft_pad', cfg: { landLayout: 'console', landSplit: 1.0, keyStyle: 'soft', portCursor: 'pad' } },
  { name: 'console_candy_pad', cfg: { landLayout: 'console', landSplit: 1.0, keyStyle: 'candy', portCursor: 'pad' } },
  { name: 'console_holo_pad', cfg: { landLayout: 'console', landSplit: 1.0, keyStyle: 'holo', portCursor: 'pad' } },
  { name: 'console_soft_orb', cfg: { landLayout: 'console', landSplit: 1.0, keyStyle: 'soft', portCursor: 'orb' } },
  { name: 'console_split07_soft_pad', cfg: { landLayout: 'console', landSplit: 0.7, keyStyle: 'soft', portCursor: 'pad' } },
  { name: 'console_split13_soft_pad', cfg: { landLayout: 'console', landSplit: 1.3, keyStyle: 'soft', portCursor: 'pad' } },
  { name: 'linear_soft_pad', cfg: { landLayout: 'linear', landSplit: 1.0, keyStyle: 'soft', portCursor: 'pad' } },
  { name: 'linear_candy_pad', cfg: { landLayout: 'linear', landSplit: 1.0, keyStyle: 'candy', portCursor: 'pad' } },
];

async function main() {
  const browser = await chromium.launch({ executablePath: '/opt/pw-browsers/chromium', headless: true });
  // A real landscape-phone-ish viewport, matching what repro_clip_land.mjs
  // already proved boots the landport DOM successfully (915x412) — wide
  // enough that scaleLandPort()'s `s=fit.clientWidth/3200` doesn't collapse
  // the board to a sliver.
  const page = await browser.newPage({ viewport: { width: 1600, height: 700 }, deviceScaleFactor: 1 });
  page.on('pageerror', (e) => console.log('PAGE EXCEPTION:', e.message));

  await page.addInitScript(() => {
    window.AndroidBridge = {
      getConfig: () => '{}',
      log: () => {},
      vibrate: () => {},
      reportBootFailure: () => {},
      clipHistory: () => '[]',
      clipPin: () => {},
      clipDelete: () => {},
      commitText: () => {},
      deleteBack: () => {},
      pointerReady: () => false,
    };
  });

  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForTimeout(400);

  const results = [];
  for (const combo of combos) {
    const cfg = { ...FIXED_CFG, ...combo.cfg };
    const applied = await page.evaluate((c) => {
      try {
        window.applyConfig(c);
        return { ok: true };
      } catch (e) {
        return { ok: false, error: String((e && e.stack) || e) };
      }
    }, cfg);
    if (!applied.ok) {
      console.log(`[${combo.name}] applyConfig threw: ${applied.error}`);
      results.push({ name: combo.name, ok: false, error: applied.error });
      continue;
    }
    await page.waitForTimeout(150);

    const rects = await page.evaluate(() => {
      const cv = document.querySelector('.lport-cv');
      if (!cv) return { error: 'no .lport-cv' };
      const cvRect = cv.getBoundingClientRect();
      const rel = (r) => ({
        x: Math.round((r.left - cvRect.left) / (cvRect.width / 3200)),
        y: Math.round((r.top - cvRect.top) / (cvRect.height / 390)),
        w: Math.round(r.width / (cvRect.width / 3200)),
        h: Math.round(r.height / (cvRect.height / 390)),
      });
      const rectOf = (sel) => {
        const el = document.querySelector(sel);
        return el ? rel(el.getBoundingClientRect()) : null;
      };
      return {
        cvPx: { w: Math.round(cvRect.width), h: Math.round(cvRect.height) },
        tpad: rectOf('.lport-tpad') || rectOf('.lport-tball'),
        strip: rectOf('.lport-strip'),
        modetog: rectOf('.lport-modetog'),
        ctrl: rectOf('.lport-alt'),
        clickbox: rectOf('.lport-clickbox'),
        center: rectOf('.lport-center'),
        keyCount: document.querySelectorAll('.lport-key').length,
      };
    });

    const cv = page.locator('.lport-cv');
    const path = join(OUT_DIR, `${combo.name}.png`);
    await cv.screenshot({ path });
    console.log(`[${combo.name}] ${JSON.stringify(rects)}`);
    results.push({ name: combo.name, ok: true, rects, png: path });
  }

  writeFileSync(join(OUT_DIR, '_manifest.json'), JSON.stringify(results, null, 2));
  await browser.close();
  console.log(`\nWrote ${results.filter((r) => r.ok).length}/${combos.length} boards to ${OUT_DIR}`);
}

await main();
