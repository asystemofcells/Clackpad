// P0.4 — code-aware mode's long-press variant table (JS side).
//
// NOTE: this does NOT cover HorizKeebService.kt's CODE_PACKAGES matcher
// (which decides whether code-aware mode auto-enables for a given app
// package). That matcher is Kotlin, out of reach for this Node harness, and
// docs/ARCHITECTURE_NOTES.md §7.6 already flags it as a plain substring
// match that should be replaced with a whole-segment matcher before P2.4/
// P5.3 build on it — that needs a Kotlin-side unit test when it's touched.
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const logic = require('./generated/logic.generated.cjs');

test('every code-mode long-press variant maps to its expected keyword', () => {
  assert.deepEqual(logic.CODE_VARS, {
    f: 'false',
    t: 'true',
    n: 'null',
    u: 'undefined',
    c: 'const',
    l: 'let',
    r: 'return',
    i: 'import',
    e: 'export',
  });
});

test('CODE_SYMS quick-symbol row has no duplicate entries', () => {
  assert.equal(new Set(logic.CODE_SYMS).size, logic.CODE_SYMS.length);
});
