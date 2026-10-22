// Round 22 / D — the WebView keyboard's autocorrect and the two stems the old context-free map rewrote wrongly.
//
// keyboard.html's TYPO map used to hold `ill: "I’ll"` and `lets: "let’s"` with no context, so "I feel ill" and "she lets the dog out" were
// both "corrected". The native engine has read the previous word since round 19 (ContractionPolicy.kt: scripts/prediction_bench/mine_contractions.py
// counted the trigger words in the TRAIN split of the benchmark corpora); this ports exactly those two rules, nothing else. `thnx` also left
// the map (text-speak is never expanded). These tests pin the ported rules and the safe default (no context: the word stays as typed).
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

const ctx = (buf, w) => logic.wordCtxBefore(buf + w, w);

test('ill and lets are no longer in the context-free typo map, thnx neither', () => {
  for (const w of ['ill', 'lets', 'thnx']) assert.equal(Object.prototype.hasOwnProperty.call(logic.TYPO, w), false, w);
});

test('with no context to read, ill and lets stay as typed at every strength', () => {
  for (const s of ['gentle', 'balanced', 'aggressive']) {
    logic.CFG.acStrength = s;
    assert.equal(logic.correctionFor('ill'), null, 'ill ' + s);
    assert.equal(logic.correctionFor('lets'), null, 'lets ' + s);
  }
});

test('ill after an adjective announcer is the adjective and is left alone', () => {
  for (const before of ['i feel ', 'she was ', 'he looked ', 'very ', 'not ', 'a bit ', 'taken ', 'mentally ', 'the ', 'im ', "i'm ", 'i’m ', 'youre ', "you're ", 'isnt ', "isn't "]) {
    assert.equal(logic.correctionFor('ill', ctx(before, 'ill')), null, `"${before}ill" is the adjective`);
  }
  // "so" is the degree word only when a form of "be" stands before it
  for (const before of ['she was so ', 'im so ', "i'm so ", 'he looked so ']) {
    assert.equal(logic.correctionFor('ill', ctx(before, 'ill')), null, `"${before}ill"`);
  }
});

test('ill anywhere else is the contraction, in the shape it was typed', () => {
  for (const before of ['', 'and ', 'i think ', 'ok. ', 'text me so ', 'maybe ', 'hey, ']) {
    assert.equal(logic.correctionFor('ill', ctx(before, 'ill')), 'I’ll', `"${before}ill"`);
  }
});

test('lets is the contraction only at a sentence start or after the words that make it one', () => {
  for (const before of ['', 'ok. ', 'so ', 'now ', 'but ', 'ok ', 'on ']) {
    assert.equal(logic.correctionFor('lets', ctx(before, 'lets')), 'let’s', `"${before}lets"`);
  }
  for (const before of ['she ', 'the dog ', 'he never ', 'and ', 'as ']) {
    assert.equal(logic.correctionFor('lets', ctx(before, 'lets')), null, `"${before}lets" is the verb`);
  }
});

test('the never-correct list and the session list still win over the context rule', () => {
  logic.CFG.noCorrect = 'ill';
  logic.applyDict();
  assert.equal(logic.correctionFor('ill', ctx('and ', 'ill')), null);
});

test('every other apostrophe-less stem is still rewritten wherever it stands', () => {
  for (const [w, fix] of [['dont', 'don’t'], ['im', 'I’m'], ['ive', 'I’ve'], ['thats', 'that’s'], ['cant', 'can’t'], ['youre', 'you’re']]) {
    assert.equal(logic.correctionFor(w), fix, w);
    assert.equal(logic.correctionFor(w, ctx('so ', w)), fix, w + ' with context');
  }
});

// ── the context read from the typed buffer ──

test('wordCtxBefore reads the sentence start and the two words before', () => {
  assert.deepEqual(logic.wordCtxBefore('ill', 'ill'), { prev: '', prev2: '', sentenceStart: true });
  assert.deepEqual(logic.wordCtxBefore('Ok. ill', 'ill'), { prev: '', prev2: '', sentenceStart: true });
  assert.deepEqual(logic.wordCtxBefore('what?\nill', 'ill'), { prev: '', prev2: '', sentenceStart: true });
  assert.deepEqual(logic.wordCtxBefore('She was so ill', 'ill'), { prev: 'so', prev2: 'was', sentenceStart: false });
  assert.deepEqual(logic.wordCtxBefore('I’m ill', 'ill'), { prev: "i'm", prev2: '', sentenceStart: false });
  // a closing quote or bracket after the stop still leaves the next word opening a sentence; a comma is looked through, a digit ends the context
  assert.equal(logic.wordCtxBefore('He said "go." ill', 'ill').sentenceStart, true);
  assert.equal(logic.wordCtxBefore('yes, ill', 'ill').prev, 'yes');
  assert.equal(logic.wordCtxBefore('call 555 ill', 'ill').prev, '');
});
