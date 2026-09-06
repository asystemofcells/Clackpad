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

main().catch((err) => {
  console.error(err);
  process.exitCode = 1;
});
