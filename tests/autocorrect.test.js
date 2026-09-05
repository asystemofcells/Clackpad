// P0.4 — autocorrect regression baseline, all three CFG.acStrength levels.
// These snapshot *current* behavior (per CLACKPAD_BUILD_PLAN.md P0.4) — they
// are not a claim that the current corrections are ideal, just a tripwire
// for later phases.
'use strict';
const { test, beforeEach } = require('node:test');
const assert = require('node:assert/strict');
const logic = require('./generated/logic.generated.cjs');

beforeEach(() => {
  logic.CFG.acStrength = 'balanced';
  logic.CFG.dictPacks = '';
  logic.CFG.userWords = '';
  logic.CFG.noCorrect = '';
  logic.applyDict();
});

test('TYPO map always wins, regardless of strength', () => {
  logic.CFG.acStrength = 'gentle';
  assert.equal(logic.correctionFor('teh'), 'the');
  logic.CFG.acStrength = 'aggressive';
  assert.equal(logic.correctionFor('teh'), 'the');
});

test('gentle: no edit-distance correction beyond the TYPO map', () => {
  logic.CFG.acStrength = 'gentle';
  // "andd" is one deletion from the common word "and" but isn't a known typo.
  assert.equal(logic.correctionFor('andd'), null);
});

test('balanced: a confident single-edit fix toward a common word applies', () => {
  logic.CFG.acStrength = 'balanced';
  assert.equal(logic.correctionFor('andd'), 'and');
});

test('balanced: a two-edit fix does NOT apply (that is aggressive-only)', () => {
  logic.CFG.acStrength = 'balanced';
  // "pxozle" is a 2-substitution corruption of "people" (rank 59).
  assert.equal(logic.correctionFor('pxozle'), null);
});

test('aggressive: the same two-edit fix DOES apply for a common target', () => {
  logic.CFG.acStrength = 'aggressive';
  assert.equal(logic.correctionFor('pxozle'), 'people');
});

test('acStrength differentiates balanced vs aggressive on the same input', () => {
  logic.CFG.acStrength = 'balanced';
  const balanced = logic.correctionFor('pxozle');
  logic.CFG.acStrength = 'aggressive';
  const aggressive = logic.correctionFor('pxozle');
  assert.notEqual(balanced, aggressive);
});

test('noCorrect exclusion list overrides even the TYPO map', () => {
  logic.CFG.acStrength = 'gentle';
  logic.CFG.noCorrect = 'teh';
  logic.applyDict();
  assert.equal(logic.correctionFor('teh'), null);
});

test('short words (<4 chars) are never edit-distance corrected', () => {
  logic.CFG.acStrength = 'aggressive';
  // "hot"/"not" etc. are deliberately left alone per correctionFor's own
  // comment — too ambiguous at 3 letters. Use a 3-letter non-word that is
  // one edit from a common word to prove the length guard, not the dict.
  assert.equal(logic.correctionFor('nda'), null); // would-be transposition of "and"
});

test('a word already in the dictionary is never "corrected"', () => {
  logic.CFG.acStrength = 'aggressive';
  assert.equal(logic.correctionFor('the'), null);
});

test('Object.prototype names never resolve through the TYPO map', () => {
  // TYPO is a plain object literal; an unguarded TYPO[w] lookup resolves
  // Object.prototype's own members for a word that shares their name, and
  // those are functions — truthy, so an unguarded `if(TYPO[w])` falls
  // through as if it were a real correction. Typing "constructor" must never
  // hand back the Object constructor function (which the bridge would then
  // stringify into the user's text as "function Object() { [native code] }").
  for (const w of ['constructor', 'toString', 'hasOwnProperty', 'valueOf', '__proto__']) {
    const fix = logic.correctionFor(w);
    assert.notEqual(typeof fix, 'function');
  }
});
