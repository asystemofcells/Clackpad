// P0.4 — glide/swipe decode against a fixture stroke set.
//
// decodeGlide() normally scores candidates against REAL key positions from
// the live DOM layout (glideLetterCenters()/keyReg). That's not available
// headless, so scripts/extract_logic.mjs swaps in a fixture
// glideLetterCenters() (see tests/generated/logic.generated.cjs) mapping
// a..z onto a single-row 100-unit grid — NOT the real keyboard geometry.
// These tests assert the algorithm's *ranking/shape* behavior stays
// consistent, not real-layout key positions (that needs a device/emulator).
'use strict';
const { test, beforeEach } = require('node:test');
const assert = require('node:assert/strict');
const logic = require('./generated/logic.generated.cjs');

/** Build an evenly-sampled straight-line stroke between fixture letter centers. */
function strokeThrough(letters, samplesPerHop = 8) {
  const centers = letters.map((l) => ({ x: l.charCodeAt(0) - 97, y: 0 })).map((p) => ({ x: p.x * 100, y: p.y }));
  const path = [];
  for (let i = 0; i < centers.length - 1; i++) {
    const a = centers[i], b = centers[i + 1];
    for (let s = 0; s < samplesPerHop; s++) {
      const t = s / samplesPerHop;
      path.push({ x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t });
    }
  }
  path.push(centers[centers.length - 1]);
  return path;
}

beforeEach(() => {
  logic._setKeyWidth(100);
});

test('a straight a→b→c stroke resolves to "abc" over the shape-mismatched "acb"', () => {
  logic._setActiveWords(['abc', 'acb', 'bad', 'dab']);
  logic._setGlidePath(strokeThrough(['a', 'b', 'c']));
  const result = logic.decodeGlide([{ p: 'a' }, { p: 'b' }, { p: 'c' }]);
  assert.ok(result.length > 0, 'expected at least one candidate');
  assert.equal(result[0], 'abc');
});

test('a short direct hop with low letter coverage yields no candidates', () => {
  logic._setActiveWords(['abc', 'acb', 'bad', 'dab']);
  // Stroke jumps straight from "a" to "e", never crossing b/c — "abc"/"acb"
  // both fail the >=50% coverage gate.
  logic._setGlidePath(strokeThrough(['a', 'e']));
  const result = logic.decodeGlide([{ p: 'a' }, { p: 'e' }]);
  assert.deepEqual(result, []);
});

test('fewer than 2 visited keys always returns no candidates', () => {
  logic._setActiveWords(['abc']);
  logic._setGlidePath(strokeThrough(['a', 'b', 'c']));
  assert.deepEqual(logic.decodeGlide([{ p: 'a' }]), []);
});

test('a too-short glidePath (<3 points) always returns no candidates', () => {
  logic._setActiveWords(['abc']);
  logic._setGlidePath([{ x: 0, y: 0 }, { x: 100, y: 0 }]); // only 2 points
  assert.deepEqual(logic.decodeGlide([{ p: 'a' }, { p: 'b' }]), []);
});

test('results are capped at 4 candidates', () => {
  logic._setActiveWords(['ab', 'ac', 'ad', 'ae', 'af', 'ag']);
  // A short a→g sweep is a plausible (if messy) shape match for several of
  // the 2-letter "a?" candidates above — enough to exercise the cap.
  logic._setGlidePath(strokeThrough(['a', 'g']));
  const result = logic.decodeGlide([{ p: 'a' }, { p: 'g' }]);
  assert.ok(result.length <= 4);
});
