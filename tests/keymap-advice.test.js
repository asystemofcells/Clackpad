// Advice for the Layers tab (web-config/shared/keymap-advice.js). The layout table is pinned to KeyLayouts.kt so "convert the live
// board" gives the user their real layout; the rest is plain logic.
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const A = require('../web-config/shared/keymap-advice.js');
const K = require('../web-config/shared/keymap.js');

test('the layout table equals KeyLayouts.kt, name for name', () => {
  const kt = fs.readFileSync(path.join(__dirname, '..', 'clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/KeyLayouts.kt'), 'utf8');
  const found = {};
  for (const m of kt.matchAll(/"([a-z]+)"\s+to\s+Layout\("([A-Z]+)",\s*"([A-Z]+)",\s*"([A-Z]+)"\)/g)) found[m[1]] = [m[2], m[3], m[4]];
  assert.deepEqual(A.LAYOUTS, found);
});

test('every layout converts to a home layer the validator accepts (each letter once)', () => {
  for (const name of Object.keys(A.LAYOUTS)) {
    const r = K.validate({ schema: K.SCHEMA, layers: [{ id: 'base', rows: A.liveRows(name) }] });
    assert.equal(r.ok, true, name + ': ' + r.error);
    assert.equal(r.repairs, 0);
  }
});

test('an unknown layout name falls back to QWERTY, like the app', () => {
  assert.deepEqual(A.liveRows('nope'), A.liveRows('qwerty'));
  assert.deepEqual(A.liveRows(undefined), A.liveRows('qwerty'));
});

test('transOverLive finds trans cells only when home is the live board', () => {
  const live = { layers: [{ id: 'base', rows: null }, { id: 'fn', rows: [['1', 'trans'], ['trans', 'none']] }] };
  assert.deepEqual(A.transOverLive(live), [{ li: 1, r: 0, c: 1 }, { li: 1, r: 1, c: 0 }]);
  const grid = { layers: [{ id: 'base', rows: [['Q']] }, { id: 'fn', rows: [['trans']] }] };
  assert.deepEqual(A.transOverLive(grid), []);
  assert.deepEqual(A.transOverLive(null), []);
  assert.deepEqual(A.transOverLive({ layers: [] }), []);
});

test('sizeAdvice: three rows is comfortable, many rows are too short, a dozen columns are narrow', () => {
  const grid = (rows, cols) => Array.from({ length: rows }, () => Array(cols).fill('1'));
  const ok = A.sizeAdvice(grid(3, 10));
  assert.equal(ok.tooShort, false); assert.equal(ok.tooNarrow, false);
  assert.equal(A.sizeAdvice(grid(4, 10)).tooShort, false);
  assert.equal(A.sizeAdvice(grid(5, 10)).tooShort, true);
  assert.equal(A.sizeAdvice(grid(8, 12)).tooShort, true);
  assert.equal(A.sizeAdvice(grid(3, 12)).tooNarrow, true);
  assert.equal(A.sizeAdvice(grid(3, 11)).tooNarrow, false);
  assert.equal(A.sizeAdvice(null), null);
  assert.equal(A.sizeAdvice([]), null);
});

test('landscapeFit: up to 4 rows and 12 columns fit, more falls back to the live landscape board', () => {
  const grid = (rows, cols) => Array.from({ length: rows }, () => Array(cols).fill('1'));
  assert.deepEqual(A.landscapeFit(grid(3, 10)), { fits: true, rows: 3, cols: 10, reason: null });
  assert.equal(A.landscapeFit(grid(4, 12)).fits, true);
  assert.deepEqual(A.landscapeFit(grid(5, 10)), { fits: false, rows: 5, cols: 10, reason: 'rows' });
  assert.equal(A.landscapeFit(grid(8, 12)).reason, 'rows');
  assert.equal(A.landscapeFit(null), null);
  assert.equal(A.landscapeFit([]), null);
  assert.equal(A.LAND_MAX_ROWS, 4); assert.equal(A.LAND_MAX_COLS, 12);
});
