// ref_fonts.mjs — SHARED Roboto @font-face injection for the Playwright
// reference renderers (scripts/*_ref*.mjs). Factored out of
// scripts/skin_parity_ref.mjs's own "ROUND 5 / A: font parity" block (see
// that file for the full history/rationale) so every reference renderer
// scores keyboard.html's real font stack — `"Inter",ui-sans-serif,system-ui,
// -apple-system,sans-serif` (keyboard.html ~106) — against the SAME glyphs
// the phone actually shows (Android resolves that stack to Roboto, same as
// the native painters' own `Typeface.create("sans-serif"/"sans-serif-medium"/
// bold/"sans-serif-black")` calls), instead of headless Linux Chromium's
// default DejaVu/Liberation fallback.
//
// USAGE (see scripts/tools_panel_ref.mjs for a live caller):
//   import { loadRobotoFaces, injectRobotoFonts } from './ref_fonts.mjs';
//   const faces = loadRobotoFaces();               // reads the TTFs once
//   await injectRobotoFonts(page, faces);           // BEFORE page.goto()
//
// TTF SOURCE: same as skin_parity_ref.mjs's own copy — `pip download
// font-roboto` (PyPI, a data-only mirror of Google Fonts' Roboto build)
// unpacked under FONTS_DIR below; not vendored into the repo, a scratch
// asset like the Playwright browser install already is.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

export const FONTS_DIR = '/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/fonts';

/**
 * Reads the four Roboto weights every caller needs (regular/medium/bold/
 * black — the same four `KeycapPainter.kt`'s `Typeface.create()` calls use)
 * as base64 strings, from [dir] (default [FONTS_DIR]). Returns `null` (never
 * throws) if the TTFs aren't there, so a caller can fall back to "no fonts
 * injected, accept Chromium's default sans" the same way skin_parity_ref.mjs
 * itself does — this is a nice-to-have for glyph-width parity, not a
 * hard dependency any renderer should die over.
 */
export function loadRobotoFaces(dir = FONTS_DIR) {
  try {
    const b64 = (name) => readFileSync(join(dir, name)).toString('base64');
    return {
      regular: b64('Roboto-Regular.ttf'), // weight 400
      medium: b64('Roboto-Medium.ttf'), // weight 500
      bold: b64('Roboto-Bold.ttf'), // weight 600/700 (Android's Typeface.BOLD synthesis)
      black: b64('Roboto-Black.ttf'), // weight 800/900 (sans-serif-black)
    };
  } catch (err) {
    console.warn(
      `[ref_fonts] Roboto TTFs not found under ${dir} (${err.message}) — ` +
        "reference renders will use headless Chromium's fallback serif/sans " +
        '(DejaVu/Liberation), NOT Roboto — glyph widths will run narrower ' +
        'than the phone.'
    );
    return null;
  }
}

/**
 * The @font-face CSS text mapping every name in keyboard.html's font stack
 * that headless Chromium would actually try to resolve (all but the
 * Apple-only `-apple-system` keyword, which no Linux browser matches to
 * anything, so omitting it is a harmless no-op) to [faces], at the weight
 * buckets Android's Typeface family names collapse onto. Pure string
 * building — no page/browser dependency, so this half is unit-testable on
 * its own if that's ever useful.
 */
export function robotoFontFaceCss(faces) {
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

/**
 * Registers an `addInitScript` on [page] that injects [faces] (default:
 * freshly [loadRobotoFaces]'d) as a `<style data-ref-fonts-roboto="1">` tag
 * as early as possible — before `<head>` may even exist yet, hence the
 * DOMContentLoaded fallback — so the rules are already registered by the
 * time keyboard.html's own stylesheet resolves `font-family`. MUST be
 * called before `page.goto()` (that's what `addInitScript` requires to take
 * effect on the very first navigation). No-ops (logs a warning, does
 * nothing to the page) when [faces] is `null` — a caller can just always
 * call this and let [loadRobotoFaces]'s own fallback path decide.
 */
export async function injectRobotoFonts(page, faces = loadRobotoFaces()) {
  if (!faces) {
    console.warn('[ref_fonts] skipping @font-face injection — no Roboto faces loaded');
    return;
  }
  const css = robotoFontFaceCss(faces);
  await page.addInitScript((cssText) => {
    const inject = () => {
      const style = document.createElement('style');
      style.setAttribute('data-ref-fonts-roboto', '1');
      style.textContent = cssText;
      (document.head || document.documentElement).appendChild(style);
    };
    if (document.head) inject();
    else document.addEventListener('DOMContentLoaded', inject, { once: true });
  }, css);
}
