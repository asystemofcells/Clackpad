/**
 * ClackpadKeymapAdvice: advice for the Layers tab, never rules. Nothing here decides whether a keymap is valid (that is
 * keymap.js, pinned to KeymapModel.kt by the shared fixtures); it only helps the author make a keymap that is pleasant to use.
 *
 *  - liveRows(layout): the letter rows of the keyboard layout the user has today, so "convert the live board to explicit rows"
 *    gives them their own layout and not always QWERTY. tests/keymap-advice.test.js pins the table to KeyLayouts.kt.
 *  - transOverLive(draft): `trans` cells on a layer whose home is the live board, where pass-through resolves to nothing.
 *  - sizeAdvice(rows): whether a layer's grid makes keys too small to hit comfortably on a 360 dp wide phone.
 *  - landscapeFit(rows): whether a layer's grid fits the landscape board, or landscape keeps the live board for that layer.
 *
 * Works as a <script> (window.ClackpadKeymapAdvice) and as a CommonJS module (node tests).
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.ClackpadKeymapAdvice = factory();
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  /** The same five layouts, rows of upper-case letters, as KeyLayouts.LAYOUTS (a test compares the two). */
  const LAYOUTS = {
    qwerty: ['QWERTYUIOP', 'ASDFGHJKL', 'ZXCVBNM'],
    qwertz: ['QWERTZUIOP', 'ASDFGHJKL', 'YXCVBNM'],
    azerty: ['AZERTYUIOP', 'QSDFGHJKL', 'WXCVBNM'],
    dvorak: ['PYFGCRLWVZ', 'AOEUIDHTN', 'QJKXBMS'],
    colemak: ['QWFPGJLUYO', 'ARSTDHNEI', 'ZXCVBKM'],
  };

  /** The three letter rows of [layout] as arrays of one-letter cells; an unknown or empty name gives QWERTY, like the app. */
  function liveRows(layout) {
    const rows = Object.prototype.hasOwnProperty.call(LAYOUTS, layout) ? LAYOUTS[layout] : LAYOUTS.qwerty;
    return rows.map(r => r.split(''));
  }

  /** Cells that are `trans` on non-home layers while the home layer is the live board (rows null): [{li, r, c}]. */
  function transOverLive(draft) {
    const out = [];
    if (!draft || !Array.isArray(draft.layers) || !draft.layers.length || draft.layers[0].rows != null) return out;
    draft.layers.forEach((l, li) => {
      if (li === 0 || !l || !Array.isArray(l.rows)) return;
      l.rows.forEach((row, r) => { if (Array.isArray(row)) row.forEach((v, c) => { if (v === 'trans') out.push({ li, r, c }); }); });
    });
    return out;
  }

  // Estimates, not measurements: the grid is divided over about the area of the three letter rows of a 360 dp wide phone.
  const PHONE_W = 360, AREA_W = 352, AREA_H = 216, MIN_H = 44, MIN_W = 32;

  /** {cols, rows, keyW, keyH, tooShort, tooNarrow} for a layer's grid on a 360 dp phone, or null without rows. */
  function sizeAdvice(rows) {
    if (!Array.isArray(rows) || !rows.length) return null;
    const cols = Math.max(1, ...rows.map(r => (Array.isArray(r) ? r.length : 0)));
    const keyW = Math.round(AREA_W / cols), keyH = Math.round(AREA_H / rows.length);
    return { cols, rows: rows.length, keyW, keyH, tooShort: keyH < MIN_H, tooNarrow: keyW < MIN_W };
  }

  // Landscape lays a layer out in the two clusters either side of the trackpad, which hold fewer rows than portrait's board:
  // a layer over these limits is not drawn there: landscape keeps the live board, and a to:/tg: switch into it is left at once.
  const LAND_MAX_ROWS = 4, LAND_MAX_COLS = 12;

  /** {fits, rows, cols, reason} for a layer's grid in landscape, or null without rows (the live board is fine everywhere). */
  function landscapeFit(rows) {
    if (!Array.isArray(rows) || !rows.length) return null;
    const cols = Math.max(1, ...rows.map(r => (Array.isArray(r) ? r.length : 0)));
    const tooManyRows = rows.length > LAND_MAX_ROWS, tooManyCols = cols > LAND_MAX_COLS;
    const reason = tooManyRows ? 'rows' : tooManyCols ? 'columns' : null;
    return { fits: !reason, rows: rows.length, cols, reason };
  }

  return { LAYOUTS, liveRows, transOverLive, sizeAdvice, landscapeFit, LAND_MAX_ROWS, LAND_MAX_COLS, PHONE_W, MIN_H, MIN_W };
});
