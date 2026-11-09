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

// ── the 8 combos the task asked for, PLUS item3-k's "extend the covered
// matrix at least to pressed states and landscape": jelly was ported (see
// NativeLandscapeKeyboardView's own candy/jelly deck-fill work) but never
// added to this reference matrix — every candy/jelly/holo key-style variant
// this task's owner asked landport_ref.mjs to cover for verification now has
// its own combo (console_jelly_pad alongside the existing candy/holo ones,
// plus a jelly linear combo mirroring linear_candy_pad's own coverage). ──
const combos = [
  { name: 'console_soft_pad', cfg: { landLayout: 'console', landSplit: 1.0, keyStyle: 'soft', portCursor: 'pad' } },
  { name: 'console_candy_pad', cfg: { landLayout: 'console', landSplit: 1.0, keyStyle: 'candy', portCursor: 'pad' } },
  { name: 'console_jelly_pad', cfg: { landLayout: 'console', landSplit: 1.0, keyStyle: 'jelly', portCursor: 'pad' } },
  { name: 'console_holo_pad', cfg: { landLayout: 'console', landSplit: 1.0, keyStyle: 'holo', portCursor: 'pad' } },
  { name: 'console_soft_orb', cfg: { landLayout: 'console', landSplit: 1.0, keyStyle: 'soft', portCursor: 'orb' } },
  { name: 'console_split07_soft_pad', cfg: { landLayout: 'console', landSplit: 0.7, keyStyle: 'soft', portCursor: 'pad' } },
  { name: 'console_split13_soft_pad', cfg: { landLayout: 'console', landSplit: 1.3, keyStyle: 'soft', portCursor: 'pad' } },
  { name: 'linear_soft_pad', cfg: { landLayout: 'linear', landSplit: 1.0, keyStyle: 'soft', portCursor: 'pad' } },
  { name: 'linear_candy_pad', cfg: { landLayout: 'linear', landSplit: 1.0, keyStyle: 'candy', portCursor: 'pad' } },
  { name: 'linear_jelly_pad', cfg: { landLayout: 'linear', landSplit: 1.0, keyStyle: 'jelly', portCursor: 'pad' } },
  // landport-harness-black-only — every combo above hardcodes (via
  // FIXED_CFG) `colorway: 'black'`, under which candyJellyDeckFill()
  // collapses to a flat #000 fill and NativeTrackpad's own black early-return
  // short-circuits too — so the non-black `--key-tint` layering candy/jelly's
  // OWN CSS rules apply (1039-1044/1101-1105) was never exercised by this
  // harness at all, and a clean diff score under black is evidence only that
  // #000 equals #000. These two add a non-black colourway for both styles.
  { name: 'console_candy_pad_violet', cfg: { landLayout: 'console', landSplit: 1.0, keyStyle: 'candy', portCursor: 'pad', colorway: 'violet' } },
  { name: 'console_jelly_pad_violet', cfg: { landLayout: 'console', landSplit: 1.0, keyStyle: 'jelly', portCursor: 'pad', colorway: 'violet' } },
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

  // landport-wrap-fudge-tuned-to-harness-font — headless Chromium here has
  // no bundled `Inter` webfont (none is shipped in clackpad/app/src/main/
  // assets), so keyboard.html:106's `font-family:"Inter",ui-sans-serif,
  // system-ui,-apple-system,sans-serif` used to fall back to whatever
  // sans-serif fontconfig resolves on THIS machine (a DejaVu-class face,
  // visibly wider per glyph than Android's Roboto) instead of the Roboto a
  // real on-device WebView actually resolves to. NativeLandscapeKeyboardView
  // used to compensate for this MACHINE-SPECIFIC quirk with a shipped
  // `WRAP_WIDTH_FUDGE` constant, which made on-device wrapping/spacing
  // diverge from keyboard.html on every real device just to flatter a diff
  // score against this harness — removed there; fixed here instead, the
  // same way every other *_ref*.mjs renderer already does (see
  // scripts/ref_fonts.mjs's own doc): register the @font-face rules BEFORE
  // navigation (`addInitScript` only takes effect on the page load that
  // follows it), so keyboard.html's own font-family resolution lands on
  // Roboto from the very first paint.
  await injectRobotoFonts(page, loadRobotoFaces());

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
      // item3-k: a plain LETTER key (no `.fn`/`.spc`/`.cpenter` suffix — see
      // mkLPKey's own className build) plus the space bar, so the diff side
      // can score candy/jelly's own per-key deck-fill/legend work region by
      // region instead of only the whole-board mean this manifest used to
      // carry alone.
      const letterEl = document.querySelector('.lport-key:not(.fn):not(.spc):not(.cpenter)');
      const spaceEl = document.querySelector('.lport-key.spc');
      return {
        cvPx: { w: Math.round(cvRect.width), h: Math.round(cvRect.height) },
        tpad: rectOf('.lport-tpad') || rectOf('.lport-tball'),
        strip: rectOf('.lport-strip'),
        modetog: rectOf('.lport-modetog'),
        ctrl: rectOf('.lport-alt'),
        clickbox: rectOf('.lport-clickbox'),
        center: rectOf('.lport-center'),
        letter: letterEl ? rel(letterEl.getBoundingClientRect()) : null,
        space: spaceEl ? rel(spaceEl.getBoundingClientRect()) : null,
        keyCount: document.querySelectorAll('.lport-key').length,
      };
    });

    const cv = page.locator('.lport-cv');
    const path = join(OUT_DIR, `${combo.name}.png`);
    await cv.screenshot({ path });
    console.log(`[${combo.name}] ${JSON.stringify(rects)}`);
    results.push({ name: combo.name, ok: true, rects, png: path });

    // item3-k: "extend the covered matrix at least to pressed states" — press
    // the same LETTER key `rects.letter` just measured (`.pressed`, the same
    // class setPress()/fire() add — see keyboard.html's own mkLPKey `pressed`
    // handling) and re-screenshot, mirroring skin_parity_ref.mjs's own P1
    // pressed-variant capture (see that script's own comment for why this is
    // the load-bearing state candy/jelly's pressed-dim math needs verified
    // against, not just the resting frame every combo above already covers).
    const pressedOk = await page.evaluate(() => {
      const letterEl = document.querySelector('.lport-key:not(.fn):not(.spc):not(.cpenter)');
      if (!letterEl) return false;
      letterEl.classList.add('pressed');
      return true;
    });
    if (pressedOk) {
      await page.waitForTimeout(60);
      const pressedPath = join(OUT_DIR, `${combo.name}__pressed.png`);
      await cv.screenshot({ path: pressedPath });
      results.push({ name: `${combo.name}__pressed`, ok: true, rects, png: pressedPath });
      await page.evaluate(() => {
        const el = document.querySelector('.lport-key.pressed');
        if (el) el.classList.remove('pressed');
      });
    }
  }

  writeFileSync(join(OUT_DIR, '_manifest.json'), JSON.stringify(results, null, 2));
  await browser.close();
  // `results` now holds each combo's resting board PLUS (when a letter key
  // was found) its own `__pressed` entry — report against `results.length`
  // itself, not `combos.length`, so this line stays accurate now that it's
  // no longer a strict 1:1 combo:board mapping (item3-k pressed-state add).
  console.log(`\nWrote ${results.filter((r) => r.ok).length}/${results.length} boards to ${OUT_DIR}`);
}

await main();
