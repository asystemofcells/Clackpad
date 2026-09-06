#!/usr/bin/env node
// Wave E1/skin-parity — REFERENCE renderer. For every {keyStyle, colorway,
// fretColorway} combo the owner asked for, boots the REAL keyboard.html in
// headless Chromium (portrait mode, default layout knobs), screenshots the
// live .cpkb element and dumps every chrome piece's design-unit rect
// (letters/bksp/enter/space/frets/capsTab/chin/bezel/fstrip/ribbon/casebg) so
// a second script can diff the native Kotlin painters' output against it
// region-by-region. See docs comment block below for the load-bearing gotcha
// this script works around (keyboard.html's own boot IIFE never builds a
// board at all without a truthy `bridge`).
//
// Run with (from the repo root):
//   PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers \
//   NODE_PATH=/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/pw/node_modules \
//   node scripts/skin_parity_ref.mjs
//
// (NODE_PATH lets plain `import 'playwright'` resolve without a local
// node_modules/package.json in the repo — Playwright itself is NOT vendored
// into this repo, it lives in the scratchpad per the task's tooling note.)
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const repoRoot = join(__dirname, '..');

// Playwright is not a repo dependency (see run instructions above) — resolve
// it explicitly from the scratchpad install rather than relying on NODE_PATH
// alone, so this script also works when invoked without that env var set.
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

// ── ROUND 5 / A: font parity ────────────────────────────────────────────────
// keyboard.html's font stack (line 106) is `"Inter",ui-sans-serif,system-ui,
// -apple-system,sans-serif`. On the real phone WebView "Inter" isn't installed
// either, so it falls through to `ui-sans-serif`/`system-ui`, which Android
// resolves to Roboto — the SAME family the native painters draw with
// (Typeface sans-serif / sans-serif-medium / bold / sans-serif-black). Headless
// Linux Chromium has none of Inter/Roboto and resolves the whole stack to
// DejaVu/Liberation instead, which is why every legend region has had to be
// scored with the glyph area masked out up to now. Fix: inject @font-face
// rules that redirect every name in that stack (that headless Chromium would
// otherwise actually resolve, i.e. not the Apple-only `-apple-system` keyword)
// to real Roboto TTFs, so the reference renders the same glyphs the phone does.
//
// TTF SOURCE: no Roboto ships in this repo or in the Robolectric android-all
// jars this project's tests already pull from Maven (checked: `unzip -l` on
// both org.robolectric:android-all-instrumented 14/15 jars in ~/.m2 turns up
// no font resources at all — Robolectric's shadow font loader for THOSE jars
// draws on the JVM's own installed fonts, not a bundled Roboto TTF, so there's
// nothing to extract from them). Obtained instead via PyPI: `pip download
// font-roboto` (a data-only package - https://pypi.org/project/font-roboto/,
// mirrors Google Fonts' own Roboto build) unpacks Roboto-{Regular,Medium,Bold,
// Black}.ttf under font_roboto/files/ — those four weights are exactly what
// KeycapPainter.kt's Typeface.create() calls need (sans-serif=400,
// sans-serif-medium=500, bold=700, sans-serif-black=900). Copied to
// FONTS_DIR below (not vendored into the repo — a scratch asset, like the
// Playwright browser install already is per this script's own header note).
const FONTS_DIR = '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/fonts';
let ROBOTO_FACES = null;
try {
  const b64 = (name) => readFileSync(join(FONTS_DIR, name)).toString('base64');
  ROBOTO_FACES = {
    regular: b64('Roboto-Regular.ttf'), // weight 400
    medium: b64('Roboto-Medium.ttf'),   // weight 500
    bold: b64('Roboto-Bold.ttf'),       // weight 600 (matches Android's Typeface.BOLD
                                         // synthesis for CSS 600 — see KeycapPainter's
                                         // own "600/700 -> BOLD" convention) and 700
    black: b64('Roboto-Black.ttf'),     // weight 800 (matches Android's sans-serif-black
                                         // being reused for CSS >=800) and 900
  };
} catch (err) {
  console.warn(
    `[fonts] Roboto TTFs not found under ${FONTS_DIR} (${err.message}) — ` +
      'reference boards will render with headless Chromium\'s fallback serif/sans ' +
      '(DejaVu/Liberation), NOT Roboto. Legend regions will need the legacy ' +
      'legend-masked score again until this is fixed.'
  );
}

/** @font-face rules mapping every name in keyboard.html's stack that headless
 *  Chromium would actually resolve (all but the Apple-only `-apple-system`
 *  keyword, which no Linux browser matches to anything, so it's a harmless
 *  no-op to skip) straight to the Roboto TTFs above, at the same weight
 *  buckets Android's Typeface.create() family names collapse onto. */
function robotoFontFaceCss(faces) {
  const families = ['Inter', 'ui-sans-serif', 'system-ui', 'sans-serif', 'Arial', 'Helvetica', 'Roboto'];
  const weights = [
    [400, faces.regular],
    [500, faces.medium],
    [600, faces.bold],
    [700, faces.bold],
    [800, faces.black],
    [900, faces.black],
  ];
  let css = '';
  for (const fam of families) {
    for (const [w, data] of weights) {
      css +=
        `@font-face{font-family:'${fam}';font-weight:${w};font-style:normal;` +
        `font-display:block;src:url(data:font/ttf;base64,${data}) format('truetype');}\n`;
    }
  }
  return css;
}

// build/skin-parity is NOT git-ignored at the repo root (only clackpad/build/
// etc. are — verified with `git check-ignore build/skin-parity`, which came
// back "not ignored"). Per the house rules that means DON'T write it into the
// tracked tree; redirect to the session scratchpad instead and say so loudly.
const OUT_DIR = join(
  '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity',
  'ref'
);
mkdirSync(OUT_DIR, { recursive: true });

// ── the 26 combos the owner asked for ───────────────────────────────────────
// NOTE: the task brief says "(27 boards)" but the three bullets as literally
// written cross-multiply to 26 distinct <keyStyle>_<colorway>_<fretColorway>
// stems (6 + 16 + 4 — see the arithmetic in each block below). Implemented
// exactly as specified rather than padding to 27; reported here rather than
// "fixed" on either side per the task's own instruction not to paper over a
// numbers mismatch.
const SOFT_COLORWAYS = ['silver', 'black', 'violet', 'forest', 'red', 'grey'];
const NON_SOFT_STYLES = ['sharp', 'angled', 'jellybean', 'blocky', 'holo', 'stone', 'candy', 'jelly'];
const NON_SOFT_COLORWAYS = ['black', 'silver'];
const SOFT_BLACK_FRETS = ['black', 'violet', 'forest', 'gold'];

const combos = [];
for (const cw of SOFT_COLORWAYS) combos.push({ keyStyle: 'soft', colorway: cw, fretColorway: 'silver' }); // 6
for (const ks of NON_SOFT_STYLES)
  for (const cw of NON_SOFT_COLORWAYS)
    combos.push({ keyStyle: ks, colorway: cw, fretColorway: 'silver' }); // 8*2 = 16
for (const fc of SOFT_BLACK_FRETS)
  combos.push({ keyStyle: 'soft', colorway: 'black', fretColorway: fc }); // 4

function stemOf(c) {
  return `${c.keyStyle}_${c.colorway}_${c.fretColorway}`;
}

// Fields applyConfig() needs on top of {keyStyle,colorway,fretColorway} to
// reproduce PortraitGeometryInput()'s defaults exactly (see PortraitGeometry.kt)
// — legendStyle/altGlyphs/capsOnKeys per the owner's combo spec. chin/proUnlocked
// are deliberately NOT set here: CFG's own defaults (chin:false, proUnlocked:false)
// already make chinShown() true, which is what "default layout" means.
const FIXED_CFG = {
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
};

// ── in-page extraction helpers (stringified, run via page.evaluate) ────────
/** Returns {x,y,w,h} of `el` relative to `kb` (.cpkb), rounded to integers. */
function extractAll() {
  const kb = document.querySelector('.cpkb');
  if (!kb) return { error: 'no .cpkb' };
  const kbRect = kb.getBoundingClientRect();
  const rel = (r) => ({
    x: Math.round(r.left - kbRect.left),
    y: Math.round(r.top - kbRect.top),
    w: Math.round(r.width),
    h: Math.round(r.height),
  });
  const rectOf = (el) => (el ? rel(el.getBoundingClientRect()) : null);

  const letterEls = Array.from(document.querySelectorAll('.cpk.letterkey'));
  const rawLetters = letterEls.map((el) => {
    const r = rel(el.getBoundingClientRect());
    const glyphEl = el.querySelector('span:not(.cpka)');
    return {
      col: el.dataset.col != null ? parseInt(el.dataset.col, 10) : null,
      ch: glyphEl ? glyphEl.textContent : '',
      right: el.classList.contains('r'),
      rect: r,
    };
  });
  // Row banding: with the default (no adaptive/sym/punc rows) layout there are
  // exactly 3 letter rows, but under `.cpkb.jelly` each key also carries a
  // PER-COLUMN CSS transform (skewY + translateY, up to ~39px) that shifts its
  // OWN getBoundingClientRect() top independently of its row — so two keys in
  // the same physical row can report different rect.y, and (H3) exact-equality
  // bucketing (distinctYs.indexOf) misassigns nearly every jelly letter to the
  // wrong row, dropping letterL/letterR from the region report entirely.
  //
  // Fix: cluster by the two LARGEST gaps between sorted Y values instead of by
  // exact equality. The per-column jitter (<=39px) is always far smaller than
  // the gap between two different rows (row height ~108-112 plus the fret
  // gap), so the two biggest gaps are always the true row boundaries — this
  // tolerates arbitrary per-key jitter, not just a fixed ±60px window, and
  // degrades to the old exact-equality behaviour when jitter is zero (every
  // non-jelly style).
  const sortedYs = Array.from(new Set(rawLetters.map((l) => l.rect.y))).sort((a, b) => a - b);
  const gaps = [];
  for (let i = 1; i < sortedYs.length; i++) gaps.push({ idx: i, gap: sortedYs[i] - sortedYs[i - 1] });
  gaps.sort((a, b) => b.gap - a.gap);
  const boundaries = gaps.slice(0, 2)
    .map((g) => (sortedYs[g.idx - 1] + sortedYs[g.idx]) / 2)
    .sort((a, b) => a - b);
  const bandOf = (y) => boundaries.reduce((band, b) => (y > b ? band + 1 : band), 1);
  const letters = rawLetters.map((l) => ({
    row: bandOf(l.rect.y),
    col: l.col,
    ch: l.ch,
    right: l.right,
    rect: l.rect,
  }));

  const frets = Array.from(document.querySelectorAll('.cpfret')).map((el) => rectOf(el));

  // Two elements can carry the .cpfstrip class: an optional zero-content
  // "gap filler" (when FUNC_Y>TH) plus the real function strip (which alone
  // holds the .fi icon children) — see buildPortrait() ~10410 vs ~10416/10720.
  const fstripEls = Array.from(document.querySelectorAll('.cpfstrip'));
  const realFstrip = fstripEls.find((el) => el.querySelector('.fi')) || fstripEls[fstripEls.length - 1] || null;

  return {
    kbh: kbRect.height,
    letters,
    bksp: rectOf(document.querySelector('.cpk.cpbksp')),
    enter: rectOf(document.querySelector('.cpk.cpenter')),
    space: rectOf(document.querySelector('.cpk.cpspace')),
    frets,
    capsTab: rectOf(document.querySelector('.cpcaps')),
    chin: rectOf(document.querySelector('.cpchin')),
    bezel: rectOf(document.querySelector('.cpbezel')),
    fstrip: rectOf(realFstrip),
    ribbon: rectOf(document.querySelector('.cprbn')),
    casebg: rectOf(document.querySelector('.cpcasebg')),
  };
}

async function main() {
  const browser = await chromium.launch({ headless: true });
  const page = await browser.newPage({
    viewport: { width: 1637, height: 1400 },
    deviceScaleFactor: 1,
  });

  // keyboard.html's own boot IIFE (`const bridge=window.AndroidBridge||null;`
  // then `if(bridge&&port){ portMode=true; buildPortrait(); ... }`) NEVER
  // builds a board at all when bridge is falsy — every branch in the
  // mode-wiring IIFE at the bottom of the file is gated on `bridge` being
  // truthy, portMode included. Without this stub the page loads to a blank
  // .cpkb-less DOM and every combo below fails identically. Every method
  // call ON the bridge elsewhere in the file IS separately guarded
  // (`bridge&&bridge.foo&&...`), so an empty stub object never throws.
  await page.addInitScript(() => {
    window.AndroidBridge = {};
  });

  // A: inject the Roboto @font-face set BEFORE navigation, at document start,
  // so it's already registered by the time keyboard.html's own stylesheet
  // resolves font-family. addInitScript runs before any page script but the
  // parser hasn't necessarily created <head> yet at that instant, so fall
  // back to appending on DOMContentLoaded when it hasn't.
  if (ROBOTO_FACES) {
    const css = robotoFontFaceCss(ROBOTO_FACES);
    await page.addInitScript((cssText) => {
      const inject = () => {
        const style = document.createElement('style');
        style.setAttribute('data-skin-parity-roboto', '1');
        style.textContent = cssText;
        (document.head || document.documentElement).appendChild(style);
      };
      if (document.head) inject();
      else document.addEventListener('DOMContentLoaded', inject, { once: true });
    }, css);
  }

  page.on('pageerror', (err) => console.error('[pageerror]', err.message));

  console.log(ROBOTO_FACES ? `[fonts] Roboto TTFs loaded from ${FONTS_DIR} (source: PyPI font-roboto package)` : '[fonts] NO ROBOTO — falling back to Chromium default sans');
  console.log('Navigating to', PREVIEW_URL);
  await page.goto(PREVIEW_URL, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, {
    timeout: 15000,
  });

  const results = [];
  let geometryWritten = false;

  for (const combo of combos) {
    const stem = stemOf(combo);
    try {
      const cfg = { ...combo, ...FIXED_CFG };
      await page.evaluate((c) => window.applyConfig(c), cfg);
      // buildPortrait() runs synchronously inside applyConfig(), but poll
      // anyway per the task instructions (also covers the always-possible
      // "rebuild threw, board is stale" case — see applyConfig's own
      // _cfgBuildOk comment in keyboard.html).
      await page.waitForFunction(() => document.querySelectorAll('.cpk.letterkey').length > 0, {
        timeout: 10000,
      });
      // One full animation frame (double rAF = wait for a frame that was
      // itself scheduled after the rebuild, not just "some" frame) + fonts.
      await page.evaluate(
        () =>
          new Promise((resolve) => {
            requestAnimationFrame(() => requestAnimationFrame(resolve));
          })
      );
      await page.evaluate(() => document.fonts.ready);

      const data = await page.evaluate(extractAll);
      if (data.error) throw new Error(data.error);

      const kbEl = await page.$('.cpkb');
      const box = await kbEl.boundingBox();
      if (!box) throw new Error('cpkb has no bounding box');
      const pngPath = join(OUT_DIR, `${stem}.png`);
      await kbEl.screenshot({ path: pngPath, omitBackground: false });

      const widthOk = Math.round(box.width) === 1637;
      if (!widthOk) console.warn(`  ! ${stem}: .cpkb width ${box.width}px != 1637`);

      const json = {
        stem,
        combo,
        kbh: data.kbh,
        letters: data.letters,
        bksp: data.bksp,
        enter: data.enter,
        space: data.space,
        frets: data.frets,
        capsTab: data.capsTab,
        chin: data.chin,
        bezel: data.bezel,
        fstrip: data.fstrip,
        ribbon: data.ribbon,
        casebg: data.casebg,
      };
      writeFileSync(join(OUT_DIR, `${stem}.json`), JSON.stringify(json, null, 2));

      results.push({ stem, ok: true, width: Math.round(box.width), height: Math.round(box.height), kbh: data.kbh, letters: data.letters.length });
      console.log(`  ok  ${stem}  ${Math.round(box.width)}x${Math.round(box.height)}  letters=${data.letters.length}`);

      // P1 — pressed variant: press the 'F' letter key and the space bar exactly
      // as setPress() does (the '.pressed' class — see keyboard.html ~10199-10213)
      // and call showKeyPopup for 'F' with the SAME (x,y,w,h,ch) it would use
      // (setPress reads reg.p off the key's own opt.x/y/w/h closure — those are
      // literally the numbers mkCPkey wrote into the key's own style.left/top/
      // width/height, so re-reading them off the live element reproduces that
      // call exactly without needing setPress's own private closures).
      const pressedInfo = await page.evaluate(() => {
        const fEl = Array.from(document.querySelectorAll('.cpk.letterkey')).find(
          (el) => el.querySelector('span:not(.cpka)')?.textContent === 'F'
        );
        const spaceEl = document.querySelector('.cpk.cpspace');
        if (!fEl || !spaceEl || typeof window.showKeyPopup !== 'function') {
          return { ok: false };
        }
        fEl.classList.add('pressed');
        spaceEl.classList.add('pressed');
        const x = parseFloat(fEl.style.left);
        const y = parseFloat(fEl.style.top);
        const w = parseFloat(fEl.style.width);
        const h = parseFloat(fEl.style.height);
        window.showKeyPopup(x, y, w, h, 'F');
        return { ok: true };
      });
      if (pressedInfo.ok) {
        // One more settle frame so the added class/popup are fully painted
        // before the screenshot (same double-rAF discipline as the normal capture).
        await page.evaluate(
          () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
        );
        const kbElP = await page.$('.cpkb');
        await kbElP.screenshot({ path: join(OUT_DIR, `${stem}__pressed.png`), omitBackground: false });
        const pressedRects = await page.evaluate(() => {
          const kb = document.querySelector('.cpkb');
          const kbRect = kb.getBoundingClientRect();
          const rel = (r) => ({
            x: Math.round(r.left - kbRect.left),
            y: Math.round(r.top - kbRect.top),
            w: Math.round(r.width),
            h: Math.round(r.height),
          });
          const fEl = Array.from(document.querySelectorAll('.cpk.letterkey')).find(
            (el) => el.querySelector('span:not(.cpka)')?.textContent === 'F'
          );
          const spaceEl = document.querySelector('.cpk.cpspace');
          const popupEl = document.querySelector('.cpk-popup');
          const popupVisible = popupEl && getComputedStyle(popupEl).display !== 'none';
          return {
            pressedF: fEl ? rel(fEl.getBoundingClientRect()) : null,
            pressedSpace: spaceEl ? rel(spaceEl.getBoundingClientRect()) : null,
            popup: popupVisible ? rel(popupEl.getBoundingClientRect()) : null,
          };
        });
        writeFileSync(
          join(OUT_DIR, `${stem}__pressed.json`),
          JSON.stringify({ stem: `${stem}__pressed`, combo, ...pressedRects }, null, 2)
        );
        console.log(`  ok  ${stem}__pressed`);
      } else {
        console.warn(`  ! ${stem}__pressed: F key / space bar / showKeyPopup not found`);
      }

      // Geometry dump — soft_black_silver only, derived from element rects
      // (window.KBH/SUGG_H/etc. are bare `let` module globals, NOT properties
      // of window in a classic <script> — only window.CFG/window.keyReg are
      // explicitly exposed near keyboard.html:9906-9907 — so everything below
      // is DERIVED from getBoundingClientRect(), not read off window).
      if (stem === 'soft_black_silver' && !geometryWritten) {
        const byRow = { 1: [], 2: [], 3: [] };
        for (const l of data.letters) if (byRow[l.row]) byRow[l.row].push(l);
        const colX = new Array(10).fill(null);
        for (const l of byRow[1]) if (l.col != null) colX[l.col] = l.rect.x;
        const row1 = byRow[1][0], row2 = byRow[2][0], row3 = byRow[3][0];
        const geometry = {
          _source: 'derived from getBoundingClientRect() of the rendered DOM, NOT read off window ' +
            '(window.KBH etc. are unexposed bare `let` globals in keyboard.html)',
          combo,
          kbw: 1637,
          kbh: data.kbh,
          suggH: data.ribbon ? data.ribbon.h : null,
          funcY: data.fstrip ? data.fstrip.y : null,
          funcH: data.fstrip ? data.fstrip.h : null,
          lipY: data.fstrip ? data.fstrip.y + data.fstrip.h : null,
          keyW: row1 ? row1.rect.w : null,
          colX,
          r1Y: row1 ? row1.rect.y : null,
          r1H: row1 ? row1.rect.h : null,
          r2Y: row2 ? row2.rect.y : null,
          r2H: row2 ? row2.rect.h : null,
          r3Y: row3 ? row3.rect.y : null,
          r3H: row3 ? row3.rect.h : null,
          spX: data.space ? data.space.x : null,
          spY: data.space ? data.space.y : null,
          spW: data.space ? data.space.w : null,
          spH: data.space ? data.space.h : null,
          bezelY: data.bezel ? data.bezel.y : null,
          capsTab: data.capsTab,
          fretH: data.frets.length ? data.frets[0].h : null,
        };
        writeFileSync(join(OUT_DIR, 'geometry_default.json'), JSON.stringify(geometry, null, 2));
        geometryWritten = true;
      }
    } catch (err) {
      console.error(`  FAIL ${stem}: ${err.message}`);
      results.push({ stem, ok: false, error: err.message });
    }
  }

  await browser.close();

  console.log('\n=== skin_parity_ref summary ===');
  console.log(`combos requested: ${combos.length} (see script header re: the "27" vs 26 discrepancy)`);
  const okCount = results.filter((r) => r.ok).length;
  console.log(`ok: ${okCount}/${results.length}`);
  console.log('');
  console.log('stem'.padEnd(28), 'size'.padEnd(14), 'kbh'.padEnd(6), 'letters');
  for (const r of results) {
    if (r.ok) {
      console.log(r.stem.padEnd(28), `${r.width}x${r.height}`.padEnd(14), String(r.kbh).padEnd(6), r.letters);
    } else {
      console.log(r.stem.padEnd(28), 'FAILED:', r.error);
    }
  }

  if (okCount < results.length) process.exitCode = 1;
}

main().catch((err) => {
  console.error(err);
  process.exitCode = 1;
});
