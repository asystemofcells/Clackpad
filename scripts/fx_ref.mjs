#!/usr/bin/env node
// FX REFERENCE renderer — boots the REAL keyboard.html in headless Chromium
// (same boot pattern as scripts/skin_parity_ref.mjs: an `window.AndroidBridge={}`
// stub so the boot IIFE actually builds a board, then `window.applyConfig(cfg)`)
// and captures reference PNGs for the three ported-but-not-yet-native effects:
// the chin dot-matrix (CFG.chinMode), the whole-board key-light effects
// (CFG.keyLightEffect), and the space-bar cap animations (CFG.spaceAnim). These
// are used later (phase 2) to compare against the native Kotlin fx classes'
// own rendering, the same way skin_parity_ref.mjs's PNGs feed skin_parity_diff.py.
//
// Run with (from the repo root):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers \
//   NODE_PATH=/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw/node_modules \
//   node scripts/fx_ref.mjs
import { mkdirSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const repoRoot = join(__dirname, '..');

// Playwright is not a repo dependency — resolve it from the scratchpad install
// (see scripts/skin_parity_ref.mjs's own header note for why).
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
  '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/fx',
  'ref'
);
mkdirSync(OUT_DIR, { recursive: true });

// Baseline config: default soft/black/silver board, chin off, no key-light/
// space-anim, so each capture below only turns on the ONE thing it's testing.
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
  chin: false,
  chinMode: 'off',
  keyLightEffect: 'none',
  keyLightColor: '',
  modTint: false,
  spaceAnim: 'none',
  glowColor: '#8E7BFF',
  reducedMotion: false,
};

async function settleFrame(page) {
  await page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
}

/** Dispatches a real `touchstart` (optionally followed by `touchend`) on the
 *  element at `(x,y)` — mkCPkey's own touch listeners (keyboard.html
 *  ~10281-10291) are what fire splash/burst/scene/meter-ping, and a plain
 *  Playwright `click()` doesn't reach them (they're on touchstart/touchend, not
 *  click). Requires the page context to have `hasTouch:true` so `Touch`/
 *  `TouchEvent` actually construct. */
async function dispatchTouch(page, x, y, phase) {
  await page.evaluate(
    ({ x, y, phase }) => {
      const el = document.elementFromPoint(x, y);
      if (!el) return false;
      const touch = new Touch({ identifier: 1, target: el, clientX: x, clientY: y });
      const opts = { touches: phase === 'end' ? [] : [touch], targetTouches: phase === 'end' ? [] : [touch], changedTouches: [touch], bubbles: true, cancelable: true };
      el.dispatchEvent(new TouchEvent('touch' + phase, opts));
      return true;
    },
    { x, y, phase }
  );
}

async function tapKey(page, selector) {
  const box = await page.$eval(selector, (el) => {
    const r = el.getBoundingClientRect();
    return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
  });
  await dispatchTouch(page, box.x, box.y, 'start');
  await dispatchTouch(page, box.x, box.y, 'end');
  return box;
}

async function pressAndHold(page, selector) {
  const box = await page.$eval(selector, (el) => {
    const r = el.getBoundingClientRect();
    return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
  });
  await dispatchTouch(page, box.x, box.y, 'start');
  return box;
}

async function releaseTouch(page, x, y) {
  await dispatchTouch(page, x, y, 'end');
}

async function findLetterKeySelector(page, letter) {
  return page.evaluateHandle(
    (ch) =>
      Array.from(document.querySelectorAll('.cpk.letterkey')).find(
        (el) => el.querySelector('span:not(.cpka)')?.textContent === ch
      ),
    letter
  );
}

async function screenshotEl(page, selector, path) {
  const el = await page.$(selector);
  if (!el) {
    console.warn(`  ! selector not found: ${selector}`);
    return false;
  }
  await el.screenshot({ path, omitBackground: false });
  return true;
}

async function main() {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({
    viewport: { width: 1637, height: 1400 },
    deviceScaleFactor: 1,
    hasTouch: true,
  });

  // Same boot workaround skin_parity_ref.mjs documents: keyboard.html's own
  // mode-wiring IIFE never builds a board without a truthy `bridge`. Unlike
  // that script's bare `{}` stub, `commitText`/`typeKey` need to be real no-ops
  // here — `emitChar()` (keyboard.html ~5254-5259) calls `bridge.commitText(ch)`
  // UNCONDITIONALLY (no `bridge.commitText&&` guard) whenever `bridge.typeKey`
  // is absent, so a bare `{}` throws synchronously out of `typeChar()` — before
  // it ever reaches its own `curWord+=...` line — which silently broke the
  // `chin_word` capture below (curWord never advanced, so it fell through to
  // the `chinLabel()` fallback every time).
  await page.addInitScript(() => {
    window.AndroidBridge = { commitText() {}, typeKey() {}, vibrate() {}, keyCombo() {}, moveCursor() {} };
  });

  page.on('pageerror', (err) => console.error('[pageerror]', err.message));

  console.log('Navigating to', PREVIEW_URL);
  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, { timeout: 15000 });

  const results = [];
  async function capture(name, fn) {
    try {
      await fn();
      results.push({ name, ok: true });
      console.log(`  ok  ${name}`);
    } catch (err) {
      results.push({ name, ok: false, error: err.message });
      console.error(`  FAIL ${name}: ${err.stack || err.message}`);
    }
  }

  // ── CHIN DOT-MATRIX (chin_on, chin_h 64) ──────────────────────────────────
  const chinModes = ['text', 'marquee', 'clock', 'word', 'meter', 'eq'];
  for (const mode of chinModes) {
    await capture(`chin_${mode}`, async () => {
      await page.evaluate(
        (cfg) => window.applyConfig(cfg),
        { ...BASE_CFG, chin: true, chinH: 64, chinMode: mode, chinText: '' }
      );
      await page.waitForFunction(() => document.querySelector('.cpchin-dm') != null, { timeout: 10000 });

      if (mode === 'word') {
        // curWord is a module-scope `let`, not exposed on `window` — type a real
        // word ("HI") via synthetic touch taps on the letter keys so `word` mode
        // has something in-progress to show instead of falling back to the label.
        for (const letter of ['H', 'I']) {
          const handle = await findLetterKeySelector(page, letter);
          const box = await handle.evaluate((el) => {
            const r = el.getBoundingClientRect();
            return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
          });
          await dispatchTouch(page, box.x, box.y, 'start');
          await dispatchTouch(page, box.x, box.y, 'end');
        }
      }
      if (mode === 'meter') {
        // Ping the meter a few times (chinKeyActivityPing fires on every
        // setPress(true)) so the reference frame shows live bars, not a flat grid.
        for (let i = 0; i < 6; i++) {
          const handle = await findLetterKeySelector(page, 'A');
          const box = await handle.evaluate((el) => {
            const r = el.getBoundingClientRect();
            return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
          });
          await dispatchTouch(page, box.x, box.y, 'start');
          await dispatchTouch(page, box.x, box.y, 'end');
        }
      }
      // A couple of animation frames so text/marquee/eq have visibly progressed
      // past their very first (identical-looking) frame.
      await settleFrame(page);
      await settleFrame(page);
      await screenshotEl(page, '.cpchin', join(OUT_DIR, `chin_${mode}.png`));
    });
  }

  // ── KEY-LIGHT EFFECTS ──────────────────────────────────────────────────────
  const keyLightEffects = ['gradient', 'swirl', 'breathing'];
  for (const effect of keyLightEffects) {
    await capture(`keylight_${effect}`, async () => {
      await page.evaluate((cfg) => window.applyConfig(cfg), { ...BASE_CFG, keyLightEffect: effect });
      await settleFrame(page);
      await screenshotEl(page, '.cpkb', join(OUT_DIR, `keylight_${effect}.png`));
    });
  }

  await capture('keylight_splash', async () => {
    await page.evaluate((cfg) => window.applyConfig(cfg), { ...BASE_CFG, keyLightEffect: 'splash' });
    const handle = await findLetterKeySelector(page, 'F');
    const box = await handle.evaluate((el) => {
      const r = el.getBoundingClientRect();
      return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
    });
    await dispatchTouch(page, box.x, box.y, 'start');
    await page.waitForTimeout(200); // mid-animation (klSplash is .55s)
    await screenshotEl(page, '.cpkb', join(OUT_DIR, 'keylight_splash_200ms.png'));
    await dispatchTouch(page, box.x, box.y, 'end');
  });

  // ── SPACE-BAR ANIMATIONS ───────────────────────────────────────────────────
  const continuousSpaceAnims = ['glow', 'pulse', 'fire'];
  for (const anim of continuousSpaceAnims) {
    await capture(`space_${anim}`, async () => {
      await page.evaluate((cfg) => window.applyConfig(cfg), { ...BASE_CFG, spaceAnim: anim });
      await settleFrame(page);
      await screenshotEl(page, '.cpspace', join(OUT_DIR, `space_${anim}.png`));
    });
  }

  const oneShotSpaceAnims = ['burst', 'scene'];
  for (const anim of oneShotSpaceAnims) {
    await capture(`space_${anim}`, async () => {
      await page.evaluate((cfg) => window.applyConfig(cfg), { ...BASE_CFG, spaceAnim: anim });
      const box = await page.$eval('.cpspace', (el) => {
        const r = el.getBoundingClientRect();
        return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
      });
      await dispatchTouch(page, box.x, box.y, 'start');
      await page.waitForTimeout(200); // mid-animation (spBurst .5s / spScenePop .8s)
      await screenshotEl(page, '.cpspace', join(OUT_DIR, `space_${anim}_200ms.png`));
      await dispatchTouch(page, box.x, box.y, 'end');
    });
  }

  await browser.close();

  console.log('\n=== fx_ref summary ===');
  const okCount = results.filter((r) => r.ok).length;
  console.log(`ok: ${okCount}/${results.length}`);
  for (const r of results) {
    console.log(r.ok ? `  ok    ${r.name}` : `  FAILED ${r.name}: ${r.error}`);
  }
  if (okCount < results.length) process.exitCode = 1;
}

main().catch((err) => {
  console.error(err);
  process.exitCode = 1;
});
