// Layer 2 — learned PHRASING (VERN_PAIRS) headless coverage: pair-learning
// eligibility/caps, the deterministic repeated-word collapse's attested-pair
// exception, and the AI post-filter word-diff/revert guard. See
// docs/ARCHITECTURE_NOTES.md's layer-2 section for the design and the
// honest limit these tests hold to: bigrams are not grammar, this is
// pattern-matching on the user's own attested two-word sequences, nothing
// more.
'use strict';
const { test, beforeEach } = require('node:test');
const assert = require('node:assert/strict');
const logic = require('./generated/logic.generated.cjs');

beforeEach(() => {
  logic._resetVernState();
  logic.CFG.vernacular = true;
  logic.CFG.vernPairs = true;
  logic.CFG.codeMode = false;
  logic.CFG.lang2 = 'off';
  logic._setActiveWords(['the', 'and', 'different', 'hello', 'world', 'store']);
});

/* ── pair-learning eligibility ──────────────────────────────────────── */

test('pairs: the first word of a session forms no pair (no previous word yet)', () => {
  logic.vernObserve('different');
  assert.equal(logic.VERN_PAIRS.size, 0);
  assert.equal(logic.lastVernWord, 'different');
});

test('pairs: two consecutive words record a "prev word" pair', () => {
  logic.vernObserve('different');
  logic.vernObserve('different');
  assert.equal(logic.VERN_PAIRS.get('different different'), 1);
});

test('pairs: unlike single-word learning, a pair of ALREADY-known dictionary words is still tracked', () => {
  // "different" is in ACTIVE_WORDS (set in beforeEach) — single-word learning
  // would skip it (ACTIVE_SET.has(w) && !LEARNED.has(w)), but reduplication of
  // an ordinary word is exactly the case layer 2 exists for.
  logic.vernObserve('different');
  logic.vernObserve('different');
  assert.equal(logic.LEARNED.has('different'), false);
  assert.equal(logic.VERN_PAIRS.get('different different'), 1);
});

test('pairs: promotion requires PAIR_PROMOTE sightings, same threshold as words', () => {
  // N calls to the same word form N-1 "prev word" pair sightings (the very
  // first call has no previous word yet) — PAIR_PROMOTE calls land exactly
  // one sighting short of promotion.
  for (let i = 0; i < logic.PAIR_PROMOTE; i++) logic.vernObserve('different');
  assert.equal(logic.vernPairPromoted().length, 0);
  logic.vernObserve('different');   // the PAIR_PROMOTE-th sighting
  assert.ok(logic.vernPairPromoted().some(([k]) => k === 'different different'));
});

test('pairs: vernAttested() answers both single-word and pair lookups from the same hook', () => {
  for (let i = 0; i < logic.PAIR_PROMOTE + 1; i++) logic.vernObserve('different');
  assert.equal(logic.vernAttested('different different'), true);
  assert.equal(logic.vernAttested('the the'), false);
  assert.equal(logic.vernAttested(''), false);
  assert.equal(logic.vernAttested('one two three'), false); // more than two words — not a lookup shape
});

test('pairs: vernAttested() strips leading/trailing punctuation before lookup (clause/sentence boundary)', () => {
  // Learning always stores the clean word (VERN_RE has no punctuation), but
  // real text hands attested() words with punctuation still attached at a
  // clause/sentence end — the exact common case the protection exists for.
  for (let i = 0; i < logic.VERN_PROMOTE; i++) logic.vernObserve('deadass');
  assert.equal(logic.vernAttested('deadass'), true);
  assert.equal(logic.vernAttested('deadass.'), true);
  assert.equal(logic.vernAttested('deadass,'), true);
  assert.equal(logic.vernAttested('"deadass"'), true);
  assert.equal(logic.vernAttested('deadass!'), true);
});

test('pairs: vernAttested() strips punctuation on both halves of a pair lookup', () => {
  for (let i = 0; i < logic.PAIR_PROMOTE + 1; i++) logic.vernObserve('different');
  assert.equal(logic.vernAttested('different different.'), true);
  assert.equal(logic.vernAttested('different, different'), true);
});

test('pairs: CFG.vernacular=false blocks both word- and pair-learning', () => {
  logic.CFG.vernacular = false;
  logic.vernObserve('different');
  logic.vernObserve('different');
  assert.equal(logic.VERN_PAIRS.size, 0);
  assert.equal(logic.lastVernWord, ''); // gate failure resets the chain too
});

test('pairs: CFG.vernPairs=false blocks ONLY pair-learning, word-learning is unaffected', () => {
  logic.CFG.vernPairs = false;
  logic.vernObserve('zibblequonk');
  logic.vernObserve('zibblequonk');
  logic.vernObserve('zibblequonk');
  assert.equal(logic.VERN_PAIRS.size, 0);
  assert.equal(logic.LEARNED.get('zibblequonk'), 3); // still promoted at the word layer
});

test('pairs: fieldSensitive blocks learning and resets the pair chain', () => {
  logic.vernObserve('different');
  logic.setFieldSensitive(true);
  assert.equal(logic.lastVernWord, '');
  logic.vernObserve('different'); // observed while sensitive — dropped entirely
  assert.equal(logic.VERN_PAIRS.size, 0);
  logic.setFieldSensitive(false);
  logic.vernObserve('different'); // first word after re-enabling — no prev yet
  logic.vernObserve('different');
  assert.equal(logic.VERN_PAIRS.get('different different'), 1); // not 2 — the pre-sensitive word never counted
});

test('pairs: a paused app (vernAppOff) blocks learning entirely', () => {
  logic.setFieldApp('com.example.formal');
  logic.VERN_STORE._offApps.push('com.example.formal');
  logic.vernObserve('different');
  logic.vernObserve('different');
  assert.equal(logic.VERN_PAIRS.size, 0);
});

test('pairs: switching fields resets the chain — no pairing across a field boundary', () => {
  logic.setFieldApp('com.example.a');
  logic.vernObserve('different');
  logic.setFieldApp('com.example.b');
  logic.vernObserve('different');
  // "different different" must NOT have been recorded — the two occurrences
  // were never actually adjacent in anything the user typed.
  assert.equal(logic.VERN_PAIRS.get('different different'), undefined);
});

test('pairs: vernMaybeRevert-style trackPair=false does not fabricate a self-pair', () => {
  // Simulates vernMaybeRevert's "learn it hard" double call: first call is the
  // real boundary (pairs with whatever came before), the second is a pure
  // word-count bump and must not touch the pair chain.
  logic.vernObserve('hello');
  logic.vernObserve('teh', false);
  logic.vernObserve('teh', false);
  assert.equal(logic.VERN_PAIRS.size, 0);
  assert.equal(logic.LEARNED.get('teh'), 2);
  assert.equal(logic.lastVernWord, 'hello'); // untouched by the trackPair=false calls
});

test('pairs: eviction caps VERN_PAIRS near PAIR_MAX, keeping the highest-count entry', () => {
  // Build one strong pair well above the eventual eviction floor (51 calls
  // to the same word → 50 "prev word" sightings of "keep keep").
  for (let i = 0; i < 51; i++) logic.vernObserve('keep');
  assert.equal(logic.VERN_PAIRS.get('keep keep'), 50);
  logic.setFieldSensitive(true); logic.setFieldSensitive(false); // break the chain cleanly
  // Flood with distinct singleton pairs past the cap.
  for (let i = 0; i <= 700; i++) logic.vernObserve('w' + i);
  assert.ok(logic.VERN_PAIRS.size <= logic.PAIR_MAX, `size ${logic.VERN_PAIRS.size} exceeds PAIR_MAX`);
  assert.ok(logic.VERN_PAIRS.get('keep keep') >= 50, 'the strong pair must survive eviction');
  assert.equal(logic.VERN_PAIRS.has('w0 w1'), false, 'an old singleton pair should have been evicted');
});

test('pairs: pairBucket() only admits well-formed "word word" keys from a raw store', () => {
  logic._resetVernState();
  logic.VERN_STORE._pairs.en = {
    'different different': 5,   // valid
    'a b c': 3,                 // three words — rejected
    'BAD! word': 2,             // fails VERN_RE
    'x': 1,                     // no space at all — rejected
    'ok pair': 0,                // non-positive count — rejected
  };
  const m = logic.pairBucket('en');
  assert.deepEqual([...m.keys()], ['different different']);
});

test('pairs: vernFlush()/vernRebind() round-trip VERN_PAIRS through VERN_STORE._pairs', () => {
  logic.setFieldApp('com.example.app');
  for (let i = 0; i < 4; i++) logic.vernObserve('different');   // 4 calls → count 3
  logic.vernFlush();
  assert.equal(logic.VERN_STORE._pairs.en['different different'], 3);
  assert.ok('en@com.example.app' in logic.VERN_STORE._pairs);
  // Rebuild the live Maps purely from the persisted VERN_STORE._pairs shape
  // (what happens on the next vernLoad()/language switch) and confirm the
  // value survives the object round-trip.
  logic.vernRebind();
  assert.equal(logic.VERN_PAIRS.get('different different'), 3);
});

/* ── protection: deterministic repeated-word collapse ───────────────── */

test('proofread: an unattested doubled word still collapses ("the the" → "the")', () => {
  assert.equal(logic.deterministicProofread('I said the the thing'), 'I said the thing');
});

test('proofread: an attested pair survives the collapse ("different different")', () => {
  const attested = (w) => w === 'different';
  assert.equal(
    logic.deterministicProofread('I found different different things', attested),
    'I found different different things'
  );
});

test('proofread: mixed text collapses the unattested repeat and keeps the attested one', () => {
  const attested = (w) => w === 'different';
  // Rule 4 (sentence-start capitalization) still applies on top of the
  // repeated-word rule — "the" collapses and survives as the new sentence
  // start, so it gets capitalized like any other rule-4 case.
  assert.equal(
    logic.deterministicProofread('the the different different cat', attested),
    'The different different cat'
  );
});

test('proofread: default hook wiring uses the real vernAttested() when no override is passed', () => {
  for (let i = 0; i < logic.PAIR_PROMOTE + 1; i++) logic.vernObserve('different');
  assert.equal(logic.deterministicProofread('the the different different cat'), 'The different different cat');
});

test('proofread: other rules (double space, punctuation spacing, capitalization) are unaffected', () => {
  assert.equal(logic.deterministicProofread('hello   world'), 'Hello world');
  assert.equal(logic.deterministicProofread('hello , world !'), 'Hello, world!');
  assert.equal(logic.deterministicProofread('hello world. this is a test.'), 'Hello world. This is a test.');
});

test('proofread: capitalization rule is still skipped in code mode alongside the pair exception', () => {
  logic.CFG.codeMode = true;
  const attested = () => true;
  assert.equal(logic.deterministicProofread('foo.bar different different', attested), 'foo.bar different different');
});

/* ── protection: AI post-filter diff/revert ─────────────────────────── */

test('AI guard: identical input/output passes through untouched', () => {
  const t = 'nothing changed here';
  assert.equal(logic.aiVernacularGuard(t, t), t);
});

test('AI guard: a model REMOVAL of an attested word is reverted', () => {
  const isVern = (w) => w === 'deadass';
  const input = 'I am deadass tired today';
  const output = 'I am tired today'; // model dropped "deadass"
  assert.equal(logic.aiVernacularGuard(input, output, isVern), input);
});

test('AI guard: a model REWRITE of an attested pair reverts the whole span', () => {
  const isVern = (span) => span === 'different different';
  const input = 'I saw different different birds today';
  const output = 'I saw several distinct birds today'; // model rewrote the pair
  assert.equal(logic.aiVernacularGuard(input, output, isVern), input);
});

test('AI guard: an unrelated real fix (typo) is NOT reverted', () => {
  const isVern = () => false;
  const input = 'I recieve packages often';
  const output = 'I receive packages often';
  assert.equal(logic.aiVernacularGuard(input, output, isVern), output);
});

test('AI guard: a pure insertion (model added a word) is accepted — nothing was removed', () => {
  const isVern = () => false;
  const input = 'going store';
  const output = 'going to the store';
  assert.equal(logic.aiVernacularGuard(input, output, isVern), output);
});

test('AI guard: an ambiguous hunk touching attested vernacular favours the user, even mid-span', () => {
  // The model both drops an attested word AND fixes a real typo as ONE
  // contiguous change ("finna bred" → "bread") — the span is not
  // selectively un-diffable, so the whole hunk reverts to the user's
  // input (the typo fix is lost too), per "when ambiguous, favour the
  // user's own input" rather than trying to split the hunk.
  const isVern = (w) => w === 'finna';
  const input = 'I finna bred it';
  const output = 'I bread it'; // one hunk: del("finna","bred") + ins("bread")
  assert.equal(logic.aiVernacularGuard(input, output, isVern), input);
});

test('AI guard: empty input or output is returned as the output unchanged (no diff to do)', () => {
  assert.equal(logic.aiVernacularGuard('', 'hello'), 'hello');
  assert.equal(logic.aiVernacularGuard('hello', ''), '');
});

test('AI guard: multiple independent hunks are decided independently', () => {
  const isVern = (w) => w === 'lowkey';
  const input = 'I recieve it lowkey often';
  const output = 'I receive it often'; // typo fixed AND "lowkey" dropped — separate hunks
  assert.equal(logic.aiVernacularGuard(input, output, isVern), 'I receive it lowkey often');
});

test('AI guard: an attested word immediately followed by punctuation is still protected end-to-end', () => {
  // Exercises the real default hook (vernAttested), not an injected isVern —
  // this is the exact common case (word right before a clause/sentence
  // boundary) the punctuation-stripping fix in vernAttested() covers.
  for (let i = 0; i < logic.VERN_PROMOTE; i++) logic.vernObserve('deadass');
  const input = 'I am deadass. tired today';
  const output = 'I am tired today'; // model dropped "deadass."
  assert.equal(logic.aiVernacularGuard(input, output), input);
});

test('AI guard: multi-line input keeps its original whitespace when an unrelated span changes', () => {
  const isVern = () => false;
  const input = 'Hi team,\n\nI recieve the file today.\nThanks!';
  const output = 'Hi team,\n\nI receive the file today.\nThanks!'; // one word fixed
  assert.equal(logic.aiVernacularGuard(input, output, isVern), output);
});

test('AI guard: reverting a mid-text hunk still keeps the surrounding line breaks intact', () => {
  const isVern = (w) => w === 'deadass';
  const input = 'Hi team,\n\nI am deadass tired\ntoday.';
  const output = 'Hi team,\n\nI am tired\ntoday.'; // model dropped "deadass"
  assert.equal(logic.aiVernacularGuard(input, output, isVern), input);
});
