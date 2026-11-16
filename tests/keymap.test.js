// Keymap schema `clackpad-keymap/1` (docs/KEYMAP.md): the web twin web-config/shared/keymap.js against the SHARED fixtures
// that clackpad/app/src/test/kotlin/xyz/mdhv/clackpad/KeymapModelTest.kt runs against KeymapModel.kt. Each fixture spells out
// the exact canonical text, so changing a rule on one side only fails the other side's test. Change both in one commit.
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const K = require('../web-config/shared/keymap.js');

const fixtures = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'clackpad/keymap-spec/fixtures/cases.json'), 'utf8'));

function rawOf(c) {
  if (c.raw !== undefined) return c.raw;
  if (c.raw_repeat) { const r = c.raw_repeat; return r.prefix + r.open.repeat(r.count) + r.close.repeat(r.count) + r.suffix; }
  return JSON.stringify(c.input);
}

test('fixtures: every case produces exactly the expected result', () => {
  assert.ok(fixtures.cases.length >= 50, 'fixture file looks truncated');
  for (const c of fixtures.cases) {
    const r = K.parse(rawOf(c));
    assert.equal(r.ok, c.expect.ok, c.name + ': ok');
    assert.equal(r.error, c.expect.error, c.name + ': error');
    assert.equal(r.repairs, c.expect.repairs, c.name + ': repairs');
    assert.equal(r.canonical, c.expect.canonical, c.name + ': canonical');
    if (c.expect.unknown !== undefined) assert.equal(r.unknown, c.expect.unknown, c.name + ': unknown');
    if (c.expect.dropped !== undefined) assert.equal(r.dropped, c.expect.dropped, c.name + ': dropped');
  }
});

test('canonical output is a fixed point (parsing it again changes nothing, no repairs)', () => {
  for (const c of fixtures.cases) {
    if (!c.expect.ok) continue;
    const again = K.parse(c.expect.canonical);
    assert.equal(again.ok, true, c.name);
    assert.equal(again.canonical, c.expect.canonical, c.name);
    assert.equal(again.repairs, 0, c.name);
    assert.equal(again.dropped, 0, c.name + ': nothing is dropped the second time');
    assert.equal(again.unknown, c.expect.unknown || 0, c.name + ': unknown cells survive a round trip');
  }
});

test('every error code the model can return is covered by a fixture', () => {
  const want = ['too_large', 'not_json', 'schema', 'name', 'layers_count', 'layer_shape', 'layer_id', 'layer_dup', 'layer_name',
    'rows_required', 'rows_shape', 'base_letters_dup', 'base_letters_missing', 'no_exit'];
  const seen = new Set(fixtures.cases.map(c => c.expect.error).filter(Boolean));
  for (const code of want) assert.ok(seen.has(code), 'no fixture for ' + code);
  for (const code of seen) assert.ok(want.includes(code), 'fixture uses unknown code ' + code);
});

test('the punctuation words are the same ten as KbConfig.CUSTOM_GRID_PUNC_TOKENS, and tokens match KeymapModel.kt', () => {
  const kb = fs.readFileSync(path.join(__dirname, '..', 'clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/KbConfig.kt'), 'utf8');
  const start = kb.indexOf('val CUSTOM_GRID_PUNC_TOKENS');
  const block = kb.slice(start, kb.indexOf(')', kb.indexOf('"hash"', start)));
  const kt = {};
  for (const m of block.matchAll(/"([a-z]+)"\s+to\s+"(.)"/g)) kt[m[1]] = m[2];
  assert.deepEqual(kt, K.PUNC_TOKENS);
  const km = fs.readFileSync(path.join(__dirname, '..', 'clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/KeymapModel.kt'), 'utf8');
  const toks = /val TOKENS: List<String> = listOf\(([^)]*)\)/.exec(km)[1].match(/"[a-z]+"/g).map(s => s.slice(1, -1));
  assert.deepEqual(toks, K.TOKENS);
});

test('resolve(): trans falls through to the home layer at the same position', () => {
  const r = K.parse(JSON.stringify({
    schema: K.SCHEMA,
    layers: [
      { id: 'base', rows: [['Q','W','E','R','T','Y','U','I','O','P'], ['A','S','D','F','G','H','J','K','L','bksp'], ['Z','X','C','V','B','N','M','shift','space','enter']] },
      { id: 'fn', rows: [['1', 'trans', 'trans'], ['trans', 'to:base'], ['trans', 'trans', 'trans', 'trans', 'trans', 'trans', 'trans', 'trans', 'trans', 'trans', 'trans']] },
    ],
  }));
  assert.ok(r.ok);
  const km = r.keymap;
  assert.deepEqual(K.resolve(km, 1, 0, 0), { kind: 'literal', text: '1' });
  assert.deepEqual(K.resolve(km, 1, 0, 1), { kind: 'letter', ch: 'W' });
  assert.deepEqual(K.resolve(km, 1, 1, 0), { kind: 'letter', ch: 'A' });
  assert.deepEqual(K.resolve(km, 1, 2, 9), { kind: 'token', name: 'enter' });
  assert.deepEqual(K.resolve(km, 1, 2, 10), { kind: 'blank' }, 'home grid has no 11th column');
  assert.deepEqual(K.resolve(km, 1, 5, 0), { kind: 'blank' }, 'outside the layer');
  assert.deepEqual(K.resolve(km, 0, 0, 0), { kind: 'letter', ch: 'Q' });
});

test('resolve(): a live-board home layer (rows null) leaves trans as a blank; trans on home is blank', () => {
  const km = K.parse(JSON.stringify({ schema: K.SCHEMA, layers: [{ id: 'base' }, { id: 'fn', rows: [['trans', 'to:base']] }] })).keymap;
  assert.deepEqual(K.resolve(km, 1, 0, 0), { kind: 'blank' });
  const km2 = K.parse(JSON.stringify({ schema: K.SCHEMA, layers: [{ id: 'base', rows: null }] })).keymap;
  assert.deepEqual(K.resolve(km2, 0, 0, 0), { kind: 'blank' });
});

test('starter() is a valid keymap with nothing repaired', () => {
  const r = K.validate(K.starter());
  assert.equal(r.ok, true);
  assert.equal(r.repairs, 0);
});

test('parse never throws on hostile input', () => {
  for (const x of [undefined, null, 5, {}, [], '\u0000', '{', '{"schema":', '{"layers":[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]}']) {
    assert.doesNotThrow(() => K.parse(x));
    assert.equal(K.parse(x).ok, false);
  }
});

test('forward compatibility: a future cell kind and future keys survive import then export', () => {
  const future = JSON.stringify({
    schema: 'clackpad-keymap/1', future_top: { a: [1, 2] },
    layers: [{ id: 'base', rows: null }, { id: 'fn', future_layer: 'x', rows: [['lt:base:A', 'to:base']] }],
  });
  const once = K.parse(future);
  assert.equal(once.ok, true);
  assert.equal(once.unknown, 1);
  assert.equal(once.keymap.layers[1].rows[0][0].kind, 'unknown');
  const twice = K.parse(once.canonical);
  assert.equal(twice.canonical, once.canonical);
  assert.ok(once.canonical.includes('lt:base:A') && once.canonical.includes('future_top') && once.canonical.includes('future_layer'));
});

test('an unknown cell resolves to itself (an inert key), and trans may fall through to one', () => {
  const r = K.parse(JSON.stringify({ schema: 'clackpad-keymap/1', layers: [{ id: 'base', rows: null }, { id: 'fn', rows: [['txt:hi', 'to:base']] }] }));
  assert.equal(K.resolve(r.keymap, 1, 0, 0).kind, 'unknown');
});

test('docs/samples/layers-test.cpkeymap.json (the device-test keymap) is valid and needs no repairs', () => {
  const t = fs.readFileSync(path.join(__dirname, '..', 'docs/samples/layers-test.cpkeymap.json'), 'utf8');
  const r = K.parse(t);
  assert.equal(r.ok, true, String(r.error));
  assert.equal(r.repairs, 0);
  const ops = new Set();
  for (const l of r.keymap.layers) if (l.rows) for (const row of l.rows) for (const a of row) if (a.kind === 'switch') ops.add(a.op);
  assert.deepEqual([...ops].sort(), ['mo', 'osl', 'tg', 'to'], 'one of each layer operation');
  const dense = r.keymap.layers.find(l => l.id === 'dense');
  assert.equal(dense.rows.length, 5); assert.equal(Math.max(...dense.rows.map(x => x.length)), 10);
});
