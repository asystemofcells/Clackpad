// P8.1 — typed-content recovery buffer, UI-decision half.
//
// The buffer itself (capture eligibility, coalescing, bounding, eviction) lives
// in Kotlin by design — see docs/ARCHITECTURE_NOTES.md §11.7 for why it CANNOT
// live in JS and satisfy §11.5's re-entry item 3. This project has no Kotlin
// test source set and adding JUnit would be a new gradle dependency, so that
// half is covered by tests/recovery-source.test.js (a source-level invariant
// guard) plus docs/MANUAL_TEST_CHECKLIST.md §10 on a real device.
//
// What IS testable headlessly is every decision renderRecoveryTab() makes before
// it touches the DOM — extracted as a contiguous block by scripts/extract_logic.mjs.
// The masking rule is the reason this file exists: it is the one place in the
// feature where a regression puts recovered plaintext on screen (or, worse, into
// a screen reader) without the user having asked for it.
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const {
  parseRecoveryPayload, recoveryCardState, recoveryEmptyText, recoveryEnabled,
} = require('./generated/logic.generated.cjs');

const SECRET = 'my throwaway draft about something private';
const item = (over = {}) => Object.assign({ id: 'r1-0', text: SECRET, at: 1, kind: 'delete' }, over);

/* ── masking ─────────────────────────────────────────────────────────── */

test('recovery: every entry is masked by default — there is no unmasked case', () => {
  // Deliberately NO `sensitive` field is consulted: unlike a clip, a recovery
  // entry is never text the user chose to save, so ClipSensitivity's
  // "does this LOOK like a secret" question does not apply. Passing one must
  // change nothing.
  for (const extra of [{}, { sensitive: false }, { sensitive: true }]) {
    const st = recoveryCardState(item(extra), new Set());
    assert.equal(st.masked, true);
    assert.equal(st.body, '••••••••••');
  }
});

test('recovery: a masked card leaks no character of the text — body OR aria-label', () => {
  // The aria-label half is the important one: a masked card that reads its
  // contents aloud defeats masking for exactly the user who most depends on it.
  const st = recoveryCardState(item(), new Set());
  assert.equal(st.masked, true);
  assert.ok(!st.body.includes(SECRET));
  assert.ok(!st.label.includes(SECRET));
  // Not just the whole string — no meaningful fragment either.
  for (const word of SECRET.split(' ')) assert.ok(!st.label.includes(word), `label leaked "${word}"`);
  assert.equal(st.label, 'hidden recovered text, tap to reveal');
});

test('recovery: revealing is per-id, and only the revealed id unmasks', () => {
  const revealed = new Set(['r1-0']);
  const shown = recoveryCardState(item(), revealed);
  assert.equal(shown.masked, false);
  assert.equal(shown.body, SECRET);
  assert.ok(shown.label.startsWith('restore text: '));
  // A different entry in the same panel session stays masked.
  const other = recoveryCardState(item({ id: 'r2-0' }), revealed);
  assert.equal(other.masked, true);
  assert.equal(other.body, '••••••••••');
});

test('recovery: a revealed card truncates its aria-label to 60 chars of text', () => {
  const long = 'x'.repeat(500);
  const st = recoveryCardState(item({ text: long }), new Set(['r1-0']));
  assert.equal(st.label, 'restore text: ' + 'x'.repeat(60));
});

test('recovery: footer wording tells the user which gesture is live', () => {
  assert.match(recoveryCardState(item(), new Set()).foot, /tap to reveal/);
  // Swipe-up restores even while masked — that is deliberate (restoring a draft
  // you never displayed is the point of masking), so the masked footer must
  // still advertise it.
  assert.match(recoveryCardState(item(), new Set()).foot, /swipe up restores/);
  assert.match(recoveryCardState(item(), new Set(['r1-0'])).foot, /up restores · down deletes/);
});

test('recovery: an empty reveal set behaves as "nothing revealed", not as a crash', () => {
  for (const bad of [new Set(), undefined, null, {}]) {
    assert.equal(recoveryCardState(item(), bad).masked, true);
  }
});

/* ── payload parsing ─────────────────────────────────────────────────── */

test('recovery: a well-formed payload round-trips', () => {
  const raw = JSON.stringify([
    { id: 'a', text: 'one', at: 1, kind: 'delete' },
    { id: 'b', text: 'two', at: 2, kind: 'leave' },
  ]);
  const out = parseRecoveryPayload(raw);
  assert.equal(out.length, 2);
  assert.deepEqual(out.map(o => o.id), ['a', 'b']);
});

test('recovery: a malformed payload degrades to empty, never throws', () => {
  // The panel build must survive anything the bridge hands back — including the
  // "[]" that recoveryHistory() returns while a password field is focused.
  for (const bad of ['', '[]', 'not json', '{"nope":1}', 'null', '"a string"', '[1,2,3]', undefined]) {
    assert.deepEqual(parseRecoveryPayload(bad), [], `failed on ${JSON.stringify(bad)}`);
  }
});

test('recovery: entries missing an id or text are dropped, not rendered blank', () => {
  // An entry with no id could never be revealed, deleted or restored (all three
  // key off it), and an entry with no text is a card showing nothing.
  const raw = JSON.stringify([
    { id: 'ok', text: 'keep me', at: 1, kind: 'delete' },
    { text: 'no id', at: 1 },
    { id: 'no-text', at: 1 },
    { id: 'empty-text', text: '', at: 1 },
    null,
    'string entry',
  ]);
  const out = parseRecoveryPayload(raw);
  assert.equal(out.length, 1);
  assert.equal(out[0].id, 'ok');
});

/* ── on/off state ────────────────────────────────────────────────────── */

test('recovery: only the two known windows read as ON — everything else is OFF', () => {
  // Mirrors Kotlin's refreshRecoveryTtl(), which deliberately INVERTS
  // clipExpiryMillis()'s fail-to-a-default convention: for a store this
  // sensitive, an unrecognized value must fail to disabled.
  assert.equal(recoveryEnabled('60s'), true);
  assert.equal(recoveryEnabled('5m'), true);
  for (const off of ['off', '', undefined, null, '24h', '7d', 'on', 'true', '1h']) {
    assert.equal(recoveryEnabled(off), false, `"${off}" must read as off`);
  }
});

test('recovery: the empty-state names the window the user actually chose', () => {
  assert.match(recoveryEmptyText('60s'), /60 seconds/);
  assert.match(recoveryEmptyText('5m'), /5 minutes/);
});
