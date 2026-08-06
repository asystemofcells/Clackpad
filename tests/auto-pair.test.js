// P0.4 — auto-pair bracket/quote handling, including the step-over
// suppression case (typing a closer that's already next just moves past it
// instead of inserting a duplicate).
'use strict';
const { test, beforeEach } = require('node:test');
const assert = require('node:assert/strict');
const logic = require('./generated/logic.generated.cjs');

beforeEach(() => {
  logic.CFG.autoPair = true;
  logic._resetAutoPairState();
});

test('typing an opener inserts the closing partner and steps back inside it', () => {
  const consumed = logic.autoPairHandle('(');
  assert.equal(consumed, true);
  assert.deepEqual(logic._getBridge().calls, [
    ['commitText', '()'],
    ['moveCursor', -1],
  ]);
});

test('all three bracket pairs insert their correct partner', () => {
  for (const [open, close] of [['(', ')'], ['[', ']'], ['{', '}']]) {
    logic._resetAutoPairState();
    logic.autoPairHandle(open);
    assert.deepEqual(logic._getBridge().calls[0], ['commitText', open + close]);
  }
});

test('suppression: typing a closer when it is already next just steps over it', () => {
  logic._getBridge().textAfterCursor = () => ')';
  const consumed = logic.autoPairHandle(')');
  assert.equal(consumed, true);
  assert.deepEqual(logic._getBridge().calls, [['moveCursor', 1]]);
  // Must NOT have called commitText — that would insert a duplicate closer.
  assert.equal(logic._getBridge().calls.some((c) => c[0] === 'commitText'), false);
});

test('suppression only fires when the closer is immediately next', () => {
  logic._getBridge().textAfterCursor = () => 'x'; // something else follows
  const consumed = logic.autoPairHandle(')');
  // Not a pair-open char and nothing to step over — autoPairHandle has no
  // work to do for a bare closer with no adjacent match.
  assert.equal(consumed, false);
  assert.deepEqual(logic._getBridge().calls, []);
});

test('a non-bracket character is never consumed', () => {
  assert.equal(logic.autoPairHandle('a'), false);
  assert.deepEqual(logic._getBridge().calls, []);
});

test('disabled via CFG.autoPair=false: nothing is consumed or committed', () => {
  logic.CFG.autoPair = false;
  assert.equal(logic.autoPairHandle('('), false);
  assert.deepEqual(logic._getBridge().calls, []);
});
