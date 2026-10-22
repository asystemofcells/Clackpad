// Round 22 / E — the WebView keyboard's "Fix typos" chip.
//
// keyboard.html (the fallback engine) used to draw an unlabelled tick (PROOF_ICON) in the strip's right-hand slot at
// ALL times, while the native board (round 20) offers a labelled "Fix typos" chip only when the proofreader would
// change what was just typed. This pins the WebView's side of that rule: proofreadWouldChange / proofProbe are a
// port of VernacularGuard.proofreadWouldChange (Kotlin; ProofreadChipGateTest pins the same cases there), and the
// source scan pins the wiring that is not testable headlessly (it builds DOM).
'use strict';
const { test, beforeEach } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const path = require('node:path');
const logic = require('./generated/logic.generated.cjs');

const never = () => false;
const would = (s, atStart = true, attested = never, capitalise = true) =>
  logic.proofreadWouldChange(s, atStart, attested, capitalise);

beforeEach(() => {
  logic._resetVernState();
  logic.CFG.vernacular = true;
  logic.CFG.vernPairs = true;
  logic.CFG.codeMode = false;
  logic.CFG.lang2 = 'off';
});

/* ── the four faults deterministicProofread fixes raise the chip ─────────────────────────────────── */

test('chip rule: a repeated word raises the chip', () => {
  assert.equal(would('I said the the '), true);
});

test('chip rule: a doubled space raises the chip', () => {
  assert.equal(would('Hello  world '), true);
});

test('chip rule: a space before punctuation raises the chip', () => {
  assert.equal(would('Hello , world '), true);
});

test('chip rule: a sentence that does not start with a capital raises the chip (and so does the first word of a field)', () => {
  assert.equal(would('Hello world. this is a test '), true);
  assert.equal(would('hello '), true);
});

/* ── and nothing else does ───────────────────────────────────────────────────────────────────────── */

test('chip rule: clean text does not raise the chip', () => {
  assert.equal(would('Hello world. This is fine, really! '), false);
  assert.equal(would('I went to the store '), false);
  assert.equal(would('A'), false);
});

test('chip rule: an empty or blank window does not raise the chip', () => {
  assert.equal(would(''), false);
  assert.equal(would('   '), false);
  assert.equal(would('\n'), false);
  assert.equal(would(undefined), false);
});

test('chip rule: the chip is offered exactly when the tap would change something (same pass)', () => {
  for (const t of ['I said the the thing ', 'Hello  world ', 'hello , world ', 'ok. so it goes ', 'All fine here ', 'It is. Done ']) {
    assert.equal(would(t), logic.deterministicProofread(t) !== t, JSON.stringify(t));
  }
});

/* ── the window ──────────────────────────────────────────────────────────────────────────────────── */

test('chip rule: only the last PROOF_PROBE_TAIL characters are judged, so the chip withdraws a few words after the fault', () => {
  const fault = 'I said the the ';
  const clean = 'and then we all walked home together along the quiet river road ';
  assert.ok(clean.length >= logic.PROOF_PROBE_TAIL);
  assert.equal(would(fault), true);
  assert.equal(would(fault + clean), false);
});

test('chip rule: a window cut mid-text drops its first (possibly cut) word, so it never reads as "needs a capital"', () => {
  // 'lowercase' here is the tail end of an earlier sentence the window cut into: not a sentence start
  const mid = 'xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx tail of a sentence, and then more ';
  assert.equal(would(mid, false), false);
  // ... but a real fault further inside the same window still counts
  assert.equal(would(mid + 'and and ', false), true);
  // a cut window with no whitespace at all is one cut word: nothing to judge
  assert.equal(would('abcdefgh', false), false);
});

test('chip rule: a field-start window DOES treat its first word as a sentence start', () => {
  assert.equal(would('lowercase start of the field ', true), true);
  assert.equal(would('lowercase start of the field ', false), false);
});

/* ── the field / user switches ───────────────────────────────────────────────────────────────────── */

test('chip rule: capitalise=false takes the sentence-capital rule out of the question (search box / Auto-capitalise off)', () => {
  assert.equal(would('hello there ', true, never, true), true);
  assert.equal(would('hello there ', true, never, false), false);
  // the other three faults are unaffected by it
  assert.equal(would('hello  there ', true, never, false), true);
  assert.equal(would('hello the the ', true, never, false), true);
});

test('chip rule: capitalise=false also reaches the tap (deterministicProofread leaves sentence starts alone)', () => {
  assert.equal(logic.deterministicProofread('hello there', never, false), 'hello there');
  assert.equal(logic.deterministicProofread('hello there', never, true), 'Hello there');
  assert.equal(logic.deterministicProofread('hello there', never), 'Hello there', 'omitted = the old behaviour');
});

test('chip rule: code mode never capitalises, so a lowercase start there raises nothing', () => {
  logic.CFG.codeMode = true;
  assert.equal(would('foo.bar() '), false);
  assert.equal(would('foo  bar '), true);
});

test('chip rule: a user-attested doubled word ("different different") does not raise the chip; a plain "the the" still does', () => {
  const attested = (w) => w === 'different';
  assert.equal(would('I found different different things ', true, attested), false);
  assert.equal(would('I found the the things ', true, attested), true);
});

/* ── proofProbe: the probe over the keyboard's own typedBuffer mirror ────────────────────────────── */

test('probe: the half-typed word is taken off the end, so the chip does not flicker mid-word', () => {
  // "the the" with the second "the" still being typed is not yet a repeated pair ...
  assert.equal(logic.proofProbe('I said the', true, never, true), false);
  // ... it is the moment the word is closed
  assert.equal(logic.proofProbe('I said the the', true, never, true), false, 'second "the" still the half-typed word');
  assert.equal(logic.proofProbe('I said the the ', true, never, true), true);
  // a lone lowercase word being typed at the start of a field is not "needs a capital" yet either
  assert.equal(logic.proofProbe('hello', true, never, true), false);
  assert.equal(logic.proofProbe('hello ', true, never, true), true);
});

test('probe: only the last PROOF_READ characters of the mirror are read, and "from the start" only holds for a short buffer', () => {
  const longClean = ('Another clean sentence goes right here. ').repeat(5); // 200 chars
  assert.ok(longClean.length > logic.PROOF_READ);
  // a long mirror that began at the field start is no longer a field-start window ...
  assert.equal(logic.proofProbe('hello ' + longClean, true, never, true), false);
  // ... a short one still is
  assert.equal(logic.proofProbe('hello there ', true, never, true), true);
  // a short mirror that did NOT begin at the field start (caret context was truncated) never claims a sentence start
  assert.equal(logic.proofProbe('hello there ', false, never, true), false);
});

test('probe: a fault in the last few words of a long mirror is found', () => {
  const longClean = ('Another clean sentence goes right here. ').repeat(5);
  assert.equal(logic.proofProbe(longClean + 'and then the the ', false, never, true), true);
});

test('probe: apostrophes and non-ASCII letters belong to the half-typed word', () => {
  assert.equal(logic.proofProbe("We said don't", true, never, true), false);
  assert.equal(logic.proofProbe('We said café', true, never, true), false);
  assert.equal(logic.proofProbe('We said the the café', true, never, true), true, 'the closed pair before it still counts');
});

/* ── a candidate the chip would cut is withheld whole ────────────────────────────────────────────── */

test('behind the chip: an item whose TEXT would not end left of chipLeft-gap is withheld, whole', () => {
  // viewport px: chip at 900, gap 8 -> a text edge may be at 892 at most
  const item = (right, padR = 22) => ({ right, padR });
  assert.deepEqual(logic.proofBehindChipFlags([item(500), item(892 + 22), item(892 + 22 + 0.5), item(1200)], 900, 8), [false, false, true, true]);
});

test('behind the chip: the padding after the text does not count - a word whose text clears the chip stays', () => {
  // the box runs under the chip (right = 905) but the text inside it ends at 883
  assert.deepEqual(logic.proofBehindChipFlags([{ right: 905, padR: 22 }], 900, 8), [false]);
  // ... a bare separator has no padding: its own edge decides
  assert.deepEqual(logic.proofBehindChipFlags([{ right: 905, padR: 0 }, { right: 891, padR: 0 }], 900, 8), [true, false]);
});

test('behind the chip: the dock magnification is in the rendered pixels the caller passes - a shrunk neighbour counts by its drawn edge', () => {
  // a 0.62x item drawn out to 880 with 22*0.62 of padding: its text ends at 866
  assert.deepEqual(logic.proofBehindChipFlags([{ right: 880, padR: 22 * 0.62 }], 900, 8), [false]);
  // the same box at 1.12x reaching 912 with 22*1.12 padding: text ends at 887 - still clear
  assert.deepEqual(logic.proofBehindChipFlags([{ right: 912, padR: 22 * 1.12 }], 900, 8), [false]);
  assert.deepEqual(logic.proofBehindChipFlags([{ right: 925, padR: 22 * 1.12 }], 900, 8), [true]);
});

test('behind the chip: no chip (chipLeft Infinity) withholds nothing, and an empty strip is fine', () => {
  assert.deepEqual(logic.proofBehindChipFlags([{ right: 99999, padR: 0 }, { right: 5, padR: 0 }], Infinity, 8), [false, false]);
  assert.deepEqual(logic.proofBehindChipFlags([], 900, 8), []);
});

/* ── the wiring (DOM, so source-level) ───────────────────────────────────────────────────────────── */

const html = readFileSync(path.join(__dirname, '..', 'clackpad/app/src/main/assets/keyboard.html'), 'utf8');

function fnBody(name) {
  const start = html.indexOf(`function ${name}(`);
  assert.ok(start >= 0, `${name} not found`);
  const open = html.indexOf('{', start);
  let depth = 0;
  for (let i = open; i < html.length; i++) {
    if (html[i] === '{') depth++;
    else if (html[i] === '}' && --depth === 0) return html.slice(open, i + 1);
  }
  throw new Error(`${name} unbalanced`);
}

test('wiring: the chip is a labelled "Fix typos" pill and the bare tick icon is gone', () => {
  assert.match(html, /const PROOF_LABEL='Fix typos';/);
  assert.equal(/PROOF_ICON/.test(html), false, 'the unlabelled tick must not come back');
  const build = fnBody('buildAiUi');
  assert.match(build, /proofBtnEl\.textContent=PROOF_LABEL/);
  assert.match(build, /className='cpproof-btn'/);
  assert.match(build, /aria-label',PROOF_LABEL/);
  // the label is in the accessible name, so a screen reader hears what the chip does
});

test('wiring: nothing but syncProofChip() decides the chip\'s visibility, and it asks proofChipWanted()', () => {
  const sets = html.match(/proofBtnEl\.style\.display\s*=/g) || [];
  assert.equal(sets.length, 1, 'one place sets proofBtnEl.style.display');
  assert.match(fnBody('syncProofChip'), /proofBtnEl\.style\.display=show\?'flex':'none'/);
  const wanted = fnBody('proofChipWanted');
  assert.match(wanted, /proofProbe\(typedBuffer,proofBufFromStart/);
  for (const gate of ['PRIVATE_MODE', 'CFG.aiAvailable', 'CFG.localProofread===false', 'CFG.codeMode', 'PROOF_FIELD.raw', 'proofRibbonOrdinary']) {
    assert.ok(wanted.includes(gate), `proofChipWanted must gate on ${gate}`);
  }
});

test('wiring: the chip follows every strip rebuild, and only the ordinary candidate strip raises proofRibbonOrdinary', () => {
  const r = fnBody('refreshSugg');
  assert.match(r, /proofRibbonOrdinary=false;[\s\S]*refreshSuggBuild\(\);[\s\S]*syncProofChip\(\);/);
  const raised = html.match(/proofRibbonOrdinary=[^;]+;/g).filter((m) => m !== 'proofRibbonOrdinary=false;');
  assert.deepEqual(raised, ['proofRibbonOrdinary=!CFG.codeMode;']);
  // ... and that single assignment sits AFTER the pending-choice / punctuation / emoji / smart-chip / Complete-chip exits
  const build = fnBody('refreshSuggBuild');
  const at = build.indexOf('proofRibbonOrdinary=!CFG.codeMode;');
  for (const exit of ['renderPendingChoice();', 'renderCharStrip(PUNC_STRIP)', 'renderSmartActionChips(smartMatch)', 'maybeCompleteChip();', 'renderPasswordChip();', 'renderNumberRow();']) {
    const i = build.indexOf(exit);
    assert.ok(i >= 0 && i < at, `${exit} must come before the chip is allowed`);
  }
});

test('wiring: the strip hides what the chip would cut, whenever the chip toggles or the strip scrolls', () => {
  assert.match(fnBody('syncProofChip'), /hideBehindProofChip\(\);/);
  const hide = fnBody('hideBehindProofChip');
  assert.match(hide, /proofBehindChipFlags\(items,chipLeft,PROOF_CHIP_GAP\*zoom\)/);
  assert.match(hide, /style\.visibility=flags\[i\]\?'hidden':''/);
  // the layout is never touched: only visibility
  assert.equal(/style\.(display|width|left|marginLeft)\s*=/.test(hide), false);
  // the strip's own scroll listener re-runs it (the candidates move under a fixed chip)
  assert.match(html, /ribbonEl\.addEventListener\('scroll',\(\)=>\{ applyMag\(ribbonEl\); hideBehindProofChip\(\); \}/);
  // and the DOM function does not read the bridge either
  assert.equal(/bridge\./.test(hide), false);
});

test('wiring: the probe reads no InputConnection (no bridge call) on the keystroke path', () => {
  for (const fn of ['proofChipWanted', 'syncProofChip', 'proofProbe', 'proofreadWouldChange']) {
    assert.equal(/bridge\./.test(fnBody(fn)), false, `${fn} must not touch the bridge`);
  }
});
