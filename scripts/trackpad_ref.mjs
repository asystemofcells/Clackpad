#!/usr/bin/env node
// Trackpad skin-parity — REFERENCE renderer, sibling to scripts/skin_parity_ref.mjs
// (same boot recipe: AndroidBridge stub + applyConfig), scoped to keyboard.html's
// `.cporbpad`/`.cporb` cursor control instead of the whole board. Renders the same
// states NativeTrackpadRenderTest.kt renders natively:
//   pad_default, pad_engaged, pad_holo_discreet, pad_holo_discreet_engaged,
//   orb_default, orb_onyx, orb_pearl
//
// Run with (from the repo root):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers \
//   NODE_PATH=/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw/node_modules \
//   node scripts/trackpad_ref.mjs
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
  'trackpad-ref'
);
mkdirSync(OUT_DIR, { recursive: true });

// Forced to a fixed 124x124 CSS-px box after build (matching
// NativeTrackpadRenderTest's SIDE_PX) — the element's own `transform:
// translate(-50%,-50%)` recentres on whatever width/height it's given, and
// every background here is either percentage-sized (the radial highlight
// ellipses, the marble finish layers) or a FIXED-px repeating pattern (the
// 5/8/9px hairline/dot grids) that's independent of box size either way, so
// this reproduces the native render's "1 design unit == 1px" convention
// exactly rather than comparing two different physical sizes.
const SIDE_PX = 124;

// Same base config every state starts from — plain 'soft' board, pad cursor,
// default (unthemed) trackball/pad colours — overridden per state below.
const BASE_CFG = {
  keyStyle: 'soft',
  colorway: 'black',
  fretColorway: 'silver',
  legendStyle: 'printed',
  portCursor: 'pad',
  holoTpadDiscreet: false,
  cursorColor: '',
  cursorRing: '',
  padTint: '',
  glowColor: '#8E7BFF',
  trackballLively: false,
  padBloom: 'keyboard',
};

// { stem, selector, cfg overrides, engage }
const STATES = [
  { stem: 'pad_default', selector: '.cporbpad', engage: false, cfg: {} },
  { stem: 'pad_engaged', selector: '.cporbpad', engage: true, cfg: { padBloom: 'pad' } },
  { stem: 'pad_holo_discreet', selector: '.cporbpad', engage: false, cfg: { keyStyle: 'holo', holoTpadDiscreet: true } },
  { stem: 'pad_holo_discreet_engaged', selector: '.cporbpad', engage: true, cfg: { keyStyle: 'holo', holoTpadDiscreet: true, padBloom: 'pad' } },
  { stem: 'orb_default', selector: '.cporb', engage: false, cfg: { portCursor: 'orb' } },
  { stem: 'orb_onyx', selector: '.cporb', engage: false, cfg: { portCursor: 'orb', cursorColor: 'marble:onyx' } },
  { stem: 'orb_pearl', selector: '.cporb', engage: false, cfg: { portCursor: 'orb', cursorColor: 'marble:pearl' } },
  // item9 — the six selectable joy_style skins (SettingsActivity's
  // joyStyleScroller), idle/centred (no simulated drag) — matches
  // NativeTrackpadRenderTest's own renderJoystick, which likewise never
  // dispatches a touch for these. This is what the investigation flagged as
  // entirely missing from this harness (no joystick row at all).
  { stem: 'joystick_analog', selector: '.cpjoy', engage: false, cfg: { portCursor: 'joystick', joyStyle: 'analog' } },
  { stem: 'joystick_metal_amber', selector: '.cpjoy', engage: false, cfg: { portCursor: 'joystick', joyStyle: 'metal_amber' } },
  { stem: 'joystick_metal_green', selector: '.cpjoy', engage: false, cfg: { portCursor: 'joystick', joyStyle: 'metal_green' } },
  { stem: 'joystick_reactor', selector: '.cpjoy', engage: false, cfg: { portCursor: 'joystick', joyStyle: 'reactor' } },
  { stem: 'joystick_halo', selector: '.cpjoy', engage: false, cfg: { portCursor: 'joystick', joyStyle: 'halo' } },
  { stem: 'joystick_chrome', selector: '.cpjoy', engage: false, cfg: { portCursor: 'joystick', joyStyle: 'chrome' } },
];

async function main() {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({
    viewport: { width: 1637, height: 1400 },
    deviceScaleFactor: 1,
  });

  // keyboard.html's boot IIFE never builds a board without a truthy bridge —
  // see skin_parity_ref.mjs's own comment on this exact stub.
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

  for (const state of STATES) {
    const stem = state.stem;
    try {
      const cfg = { ...BASE_CFG, ...state.cfg };
      await page.evaluate((c) => window.applyConfig(c), cfg);
      await page.waitForSelector(state.selector, { timeout: 10000 });

      // Force the fixed comparison size, then one settle frame so the
      // transform:translate(-50%,-50%) recentre + any CSS transition (the
      // engage box-shadow, the .padmode::after grid opacity) has resolved.
      await page.evaluate(
        ({ sel, side, engage }) => {
          const el = document.querySelector(sel);
          el.style.width = side + 'px';
          el.style.height = side + 'px';
          if (engage) {
            // Skip the `.12s` transform/box-shadow transition so the
            // screenshot captures the settled engaged state deterministically
            // instead of racing an in-flight animation frame.
            el.style.transition = 'none';
            el.classList.add('engaged');
            // -webkit-mask/mask's --mx/--my (the grid bloom's own touch-point
            // centre) default to 50%/50% via the CSS var fallback, i.e.
            // dead-centre — matching NativeTrackpadRenderTest's centre-tap.
          }
        },
        { sel: state.selector, side: SIDE_PX, engage: state.engage }
      );
      await page.evaluate(
        () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
      );

      const el = await page.$(state.selector);
      const box = await el.boundingBox();
      if (!box) throw new Error(`${state.selector} has no bounding box`);
      await el.screenshot({ path: join(OUT_DIR, `${stem}.png`), omitBackground: false });

      results.push({ stem, ok: true, w: Math.round(box.width), h: Math.round(box.height) });
      console.log(`  ok  ${stem}  ${Math.round(box.width)}x${Math.round(box.height)}`);
    } catch (err) {
      console.error(`  FAIL ${stem}: ${err.message}`);
      results.push({ stem, ok: false, error: err.message });
    }
  }

  await browser.close();

  console.log('\n=== trackpad_ref summary ===');
  const okCount = results.filter((r) => r.ok).length;
  console.log(`ok: ${okCount}/${results.length}`);
  for (const r of results) {
    console.log(r.ok ? `  ${r.stem}: ${r.w}x${r.h}` : `  ${r.stem}: FAILED - ${r.error}`);
  }
  if (okCount < results.length) process.exitCode = 1;
}

main().catch((err) => {
  console.error(err);
  process.exitCode = 1;
});
