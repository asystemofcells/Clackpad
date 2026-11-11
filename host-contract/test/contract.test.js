// K0.1 / K0.2: the host contract must match what actually ships. Fails on any
// @JavascriptInterface method that is missing from host-contract.json, or that the
// real bridge has and docs/BRIDGE.md does not document, and on stale contract rows.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { inventory } from '../inventory.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const contract = JSON.parse(readFileSync(resolve(here, '../host-contract.json'), 'utf8'));
const inv = inventory();
const rows = contract.methods;
const CLASSES = Object.keys(contract.classes);

test('the parser finds the bridge surface (guards against a silent regex miss)', () => {
  assert.equal(inv.real.length, 88, 'HorizKeebService @JavascriptInterface count');
  assert.ok(inv.preview.length > 40, 'PreviewBridge @JavascriptInterface count');
  assert.equal(new Set(inv.realNames).size, inv.real.length, 'no overloads: names are the contract key');
});

test('every annotated method is in the contract', () => {
  const missing = inv.union.filter((n) => !rows[n]);
  assert.deepEqual(missing, [], 'annotated methods missing from host-contract.json');
});

test('the contract has no row for a method that no longer exists', () => {
  const stale = Object.keys(rows).filter((n) => !inv.union.includes(n));
  assert.deepEqual(stale, [], 'host-contract.json rows with no Kotlin method');
});

test('every real-bridge method is documented in docs/BRIDGE.md', () => {
  const docs = new Set(inv.doc);
  assert.deepEqual(inv.realNames.filter((n) => !docs.has(n)), []);
});

test('BRIDGE.md documents no method the real bridge lacks', () => {
  assert.deepEqual(inv.doc.filter((n) => !inv.realNames.includes(n)), []);
});

test('BRIDGE.md rows are unique and its headline count matches the source', () => {
  assert.equal(new Set(inv.doc).size, inv.doc.length, 'duplicate BRIDGE.md row');
  const text = readFileSync(resolve(here, '../../docs/BRIDGE.md'), 'utf8');
  const m = /Current surface \((\d+) `@JavascriptInterface` methods/.exec(text);
  assert.ok(m, 'BRIDGE.md headline must state the measured count');
  assert.equal(Number(m[1]), inv.real.length);
});

test('presence flags and signatures agree with the Kotlin sources', () => {
  const real = new Map(inv.real.map((m) => [m.name, m]));
  const prev = new Map(inv.preview.map((m) => [m.name, m]));
  const docs = new Set(inv.doc);
  for (const [name, row] of Object.entries(rows)) {
    assert.equal(row.on_real_bridge, real.has(name), `${name}.on_real_bridge`);
    assert.equal(row.on_preview_bridge, prev.has(name), `${name}.on_preview_bridge`);
    assert.equal(row.documented_in_bridge_md, docs.has(name), `${name}.documented_in_bridge_md`);
    const src = real.get(name) || prev.get(name);
    assert.deepEqual(row.args, src.args, `${name}.args`);
    assert.equal(row.returns, src.returns, `${name}.returns`);
  }
});

test('where both bridges declare a method they agree on arguments', () => {
  const real = new Map(inv.real.map((m) => [m.name, m]));
  for (const p of inv.preview) {
    const r = real.get(p.name);
    if (!r) continue;
    // Known divergence, on main: the preview no-op declares setVoiceHoldMode(mode: String)
    // while the real bridge takes (on: Boolean). Harmless in the preview (empty body), kept
    // as main has it; remove this line if PreviewBridge is aligned.
    if (p.name === 'setVoiceHoldMode') continue;
    assert.deepEqual(p.args.map((a) => a.type), r.args.map((a) => a.type), `${p.name} arg types`);
  }
});

test('every row is classified, with a capability and a privacy block', () => {
  for (const [name, row] of Object.entries(rows)) {
    assert.ok(CLASSES.includes(row.class), `${name}: class ${row.class}`);
    assert.match(row.capability, /^[a-z][a-z0-9-]*$/, `${name}.capability`);
    assert.equal(typeof row.privacy.reads_field_text, 'boolean', `${name}.privacy.reads_field_text`);
    assert.equal(typeof row.privacy.gated_by_private_mode, 'boolean', `${name}.privacy.gated_by_private_mode`);
    assert.equal(typeof row.privacy.network, 'string', `${name}.privacy.network`);
  }
});

test('a Unit method is a command; a value-returning one is not', () => {
  for (const [name, row] of Object.entries(rows)) {
    assert.equal(row.class === 'command', row.returns === 'Unit', `${name}: ${row.class} vs ${row.returns}`);
  }
});

test('hot-path reads are the ones the plan names', () => {
  const hot = Object.keys(rows).filter((n) => rows[n].class === 'hot-path-read').sort();
  assert.deepEqual(hot, ['pointerReady', 'textAfterCursor', 'textBeforeCursor']);
});

test('async callbacks named in the contract exist as Kotlin to JS pushes', () => {
  const html = readFileSync(resolve(here, '../../clackpad/app/src/main/assets/keyboard.html'), 'utf8');
  for (const [name, row] of Object.entries(rows)) {
    for (const cb of row.async_callbacks || []) {
      assert.match(html, new RegExp(`\\b${cb}\\b`), `${name} -> ${cb} not defined in keyboard.html`);
    }
  }
});

test('called_by_keyboard_html matches the keyboard source', () => {
  const html = readFileSync(resolve(here, '../../clackpad/app/src/main/assets/keyboard.html'), 'utf8');
  for (const [name, row] of Object.entries(rows)) {
    assert.equal(row.called_by_keyboard_html, new RegExp(`\\bbridge\\.${name}\\b`).test(html), name);
  }
});
