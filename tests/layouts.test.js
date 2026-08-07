// P7.1 — regression guard for the LAYOUTS letter-remap table in keyboard.html.
// QWERTY/QWERTZ/AZERTY split the 26 alpha keys 10/9/7 the same way a real
// keyboard's letter-only key counts do (see docs/ARCHITECTURE_NOTES.md
// §11.1); Dvorak and Colemak needed a deliberate compaction to fit that same
// fixed shape and are the ones actually worth a regression guard — a typo in
// either literal could silently drop or duplicate a letter, which would be a
// real "some letter is simply unreachable" bug for anyone using that layout.
// Deliberately NOT wired through scripts/extract_logic.mjs (that pulls
// DOM-free, testable-in-isolation LOGIC out of keyboard.html; LAYOUTS is a
// plain data literal, cheaper and lower-risk to pull out here directly with
// a small marker-based slice than to route through the shared extraction
// pipeline for a single const).
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const srcPath = path.join(__dirname, '..', 'bb-keyboard/app/src/main/assets/keyboard.html');
const src = fs.readFileSync(srcPath, 'utf8');

const start = src.indexOf('const LAYOUTS={');
assert.notEqual(start, -1, 'LAYOUTS literal not found in keyboard.html — did it move/get renamed?');
const end = src.indexOf('\n};', start);
assert.notEqual(end, -1, 'LAYOUTS literal end marker not found');
const literal = src.slice(start, end + 3);

// eslint-disable-next-line no-eval
const LAYOUTS = (0, eval)(`(function(){ ${literal} return LAYOUTS; })()`);

const EXPECTED_LAYOUTS = ['qwerty', 'qwertz', 'azerty', 'dvorak', 'colemak'];

test('LAYOUTS defines exactly the expected set of layouts', () => {
  assert.deepEqual(Object.keys(LAYOUTS).sort(), [...EXPECTED_LAYOUTS].sort());
});

for (const name of EXPECTED_LAYOUTS) {
  test(`LAYOUTS.${name} is a valid 26-letter, 10/9/7-row partition of A-Z`, () => {
    const l = LAYOUTS[name];
    assert.ok(l, `layout "${name}" missing`);
    assert.equal(l.r1.length, 10, `${name}.r1 should have 10 letters`);
    assert.equal(l.r2.length, 9, `${name}.r2 should have 9 letters`);
    assert.equal(l.r3.length, 7, `${name}.r3 should have 7 letters`);
    const all = l.r1 + l.r2 + l.r3;
    assert.equal(all.length, 26, `${name} should total 26 letters`);
    const set = new Set(all.split(''));
    assert.equal(set.size, 26, `${name} must not repeat any letter`);
    for (const ch of 'ABCDEFGHIJKLMNOPQRSTUVWXYZ') {
      assert.ok(set.has(ch), `${name} is missing letter ${ch}`);
    }
  });
}
