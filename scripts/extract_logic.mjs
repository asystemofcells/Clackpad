#!/usr/bin/env node
// P0.4 — pulls a handful of self-contained, DOM-free logic blocks out of
// assets/keyboard.html (a single 4600+ line inline-<script> file) and
// concatenates them, plus a small harness-authored glue layer, into a
// CommonJS module that tests/ can `require()` from plain Node.
//
// Deliberately NOT a general HTML/JS bundler: each block below is located by
// an exact (start marker, end marker) text pair copied from the real source,
// verified against docs/ARCHITECTURE_NOTES.md §6.4's line-range recon. If a
// marker goes missing (the source was refactored), extraction fails loudly
// with the marker name rather than silently emitting a stale/empty chunk.
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const repoRoot = join(__dirname, '..');
const srcPath = join(repoRoot, 'bb-keyboard/app/src/main/assets/keyboard.html');
const outDir = join(repoRoot, 'tests/generated');
const outPath = join(outDir, 'logic.generated.cjs');

const src = readFileSync(srcPath, 'utf8');

/** Slice src from the start of `startMarker` up to (not including) `endMarker`. */
function slice(name, startMarker, endMarker) {
  const start = src.indexOf(startMarker);
  if (start === -1) throw new Error(`extract_logic: start marker not found for "${name}"`);
  const end = src.indexOf(endMarker, start + startMarker.length);
  if (end === -1) throw new Error(`extract_logic: end marker not found for "${name}"`);
  return src.slice(start, end);
}

// ── Region A: base English word list (keyboard.html "word list" section) ──
const wordsBlock = slice(
  'WORDS',
  'const WORDS=("the of and a to in is it that have for on are with he was as at be this but his by from "+',
  '").split(/\\s+/);'
) + '").split(/\\s+/);';

// ── Region B: optional add-on dictionary packs (6a/6d tech/slang/names) ──
// P1.4 moved these out of keyboard.html into standalone JSON so the WebView
// doesn't parse all 3 packs (~190 words) at cold boot when at most a handful
// are ever active — see assets/dicts/pack_*.json and keyboard.html's
// loadDictPacks()/fetchDictJson(). There's no inline literal left to slice
// out of the source, so build the same `const DICT_PACKS = {...}` shape the
// tests expect directly from those JSON files instead.
const dictsDir = join(repoRoot, 'bb-keyboard/app/src/main/assets/dicts');
const dictPackNames = ['tech', 'slang', 'names'];
const dictPacksObj = {};
for (const name of dictPackNames) {
  const p = join(dictsDir, `pack_${name}.json`);
  dictPacksObj[name] = JSON.parse(readFileSync(p, 'utf8'));
}
const dictPacksBlock = `const DICT_PACKS=${JSON.stringify(dictPacksObj)};`;

// ── Region C: code-aware quick-symbol row + long-press variant table (6a) ──
const codeVarsBlock = slice(
  'CODE_SYMS/CODE_VARS',
  "const CODE_SYMS=[",
  '};'
) + '};';

// ── Region D: autocorrect core — TYPO map through correctionFor() ──
// (editDistCap, bestCorrection, KEY_ADJ, BASE_WORDS/ACTIVE_WORDS/applyDict/
//  wordRank/wordSet, isAdjSub, fatFingerFix, correctionFor — contiguous in
//  the source, see ARCHITECTURE_NOTES.md §6.4.)
const autocorrectBlock = slice(
  'autocorrect core (TYPO..correctionFor)',
  'const TYPO={',
  '\nfunction autocorrectWord(){'
);

// ── Region E: auto-pair bracket/quote handling ──
const autoPairBlock = slice(
  'auto-pair (PAIRS/CLOSERS/autoPairHandle)',
  "const PAIRS={'(':')','[':']','{':'}'};",
  '\nconst N_KEYS='
);

// ── Region F: glide decode — resamplePoly() + decodeGlide() ──
// (glideLetterCenters/keyCenterOf are intentionally NOT extracted — they read
// live DOM key layout. The harness below supplies its own fixture
// glideLetterCenters() so decodeGlide can run headless. Extracted as two
// separate slices, NOT one contiguous range — P0.3's latency-metric hook
// (_frameMetricsTick / requestAnimationFrame) sits textually between the two
// functions and must not be swept in; it has no headless-DOM equivalent.)
const resamplePolyBlock = slice(
  'resamplePoly',
  'function resamplePoly(pts,n){',
  '\n  return out;\n}\n'
) + '\n  return out;\n}';
const decodeGlideBlock = slice(
  'decodeGlide',
  'function decodeGlide(visited){',
  '\nfunction showGlideRibbon('
);
const glideBlock = `${resamplePolyBlock}\n\n${decodeGlideBlock}`;

// ── Region G: P8.1 typed-content recovery — pure UI decision helpers ──
// (parseRecoveryPayload / recoveryCardState / recoveryEmptyText /
//  recoveryEnabled. Deliberately kept contiguous and DOM-free in the source
//  precisely so this slice can exist — the masking rule is the one piece of
//  that UI where a regression leaks plaintext, so it is worth a real test
//  rather than a review. The rest of renderRecoveryTab() builds DOM and is
//  covered by the manual checklist instead.)
const recoveryBlock = slice(
  'P8.1 recovery UI helpers',
  'function parseRecoveryPayload(raw){',
  '/* ── end P8.1 pure helpers ── */'
);

// NOTE on the 6e vernacular block (VERN_PROMOTE.. setFieldApp, including
// layer-2's VERN_PAIRS additions) and where it's extracted from: it needs NO
// slice of its own. It sits, in the real source, textually BETWEEN
// `BASE_WORDS`/`ACTIVE_WORDS` and `correctionFor`/`autocorrectWord` —
// entirely inside Region D's (autocorrectBlock's) existing TYPO..
// autocorrectWord() range above — so Region D's sweep already carries it
// into the generated module verbatim; duplicating it in a second slice()
// call here would double-declare every `const`/`let` in it (Node throws a
// SyntaxError on that, loudly, which is how this was caught). The names
// (vernObserve, vernObservePair, vernPromoted, vernPairPromoted,
// vernAttested, vernBucket, pairBucket, vernFlush, vernRebind, vernLoad,
// vernLang, vernAppOff, setFieldSensitive, setFieldApp, VERN_PROMOTE,
// PAIR_PROMOTE, PAIR_MAX, PAIR_APP_MAX, VERN_STORE, LEARNED, LEARNED_APP,
// VERN_PAIRS, VERN_PAIRS_APP, lastVernWord) are simply exported below, same
// as `applyDict`/`wordRank`/etc already are from this same sweep.

// ── Region H: layer-2 proofread protections — deterministic collapse +
// AI post-filter diff/revert. Both are pure text-in/text-out (or array-diff)
// functions; deterministicProofread's attested-pair hook and
// aiVernacularGuard's isVern hook default to the real vernAttested() (see
// the note above — already in scope via Region D) but tests override them,
// so neither needs the live LEARNED/VERN_PAIRS state wired up at all.
const aiGuardBlock = slice(
  'AI dialect-erasure guard (_diffWords/aiVernacularGuard)',
  '/* ── Layer 2 protection — AI: dialect-erasure guard',
  "\n/** [title] lets the P6.2 proofread flow reuse"
);
const deterministicProofreadBlock = slice(
  'deterministicProofread (repeated-word collapse + layer-2 exception)',
  'function deterministicProofread(text,isAttestedPair){',
  '\n\nfunction doDeterministicProofread(){'
);

const generated = `// GENERATED by scripts/extract_logic.mjs — do not edit by hand.
// Source: bb-keyboard/app/src/main/assets/keyboard.html
// Regenerate with: node scripts/extract_logic.mjs
'use strict';

/* ── extracted: word list ─────────────────────────────────────────── */
${wordsBlock}

/* ── extracted: dictionary packs ──────────────────────────────────── */
${dictPacksBlock}

/* ── extracted: code-mode variant table ───────────────────────────── */
${codeVarsBlock}

/* ── extracted: autocorrect core ──────────────────────────────────── */
${autocorrectBlock}

/* ── extracted: auto-pair ─────────────────────────────────────────── */
let curWord = '';
let typedBuffer = '';
${autoPairBlock}

/* ── extracted: glide decode ──────────────────────────────────────── */
let KEY_W_CUR = 100;
// Fixture centres for glide tests — a single-row a..z grid, 100 units apart.
// Deliberately NOT the real keyboard layout (which needs live DOM geometry);
// tests only assert relative ranking/shape behavior, not real key positions.
function glideLetterCenters(){
  const m = {};
  for (let i = 0; i < 26; i++) m[String.fromCharCode(97 + i)] = { x: i * 100, y: 0 };
  return m;
}
${glideBlock}

/* ── extracted: P8.1 recovery UI decision helpers ─────────────────── */
${recoveryBlock}

/* ── extracted: layer-2 proofread protections (the 6e vernacular block
   itself — VERN_PROMOTE.. setFieldApp, including layer-2's VERN_PAIRS
   additions — already arrived above as part of the autocorrect core sweep;
   see the note near this file's Region H) ─────────────────────────── */
${aiGuardBlock}
${deterministicProofreadBlock}

/* ── harness-only glue (not extracted from keyboard.html) ───────────── */
// Minimal CFG stub — only the keys the extracted functions above actually
// read (acStrength/dictPacks/userWords/noCorrect/autoPair, plus the layer-2
// keys: vernacular/vernPairs/lang2/codeMode). Tests mutate these fields
// directly (e.g. cfg.acStrength='aggressive') between cases.
const CFG = {
  acStrength: 'balanced',
  dictPacks: '',
  userWords: '',
  noCorrect: '',
  autoPair: true,
  vibrate: false,
  keySound: 'off',
  vernacular: true,
  vernPairs: true,
  lang2: 'off',
  codeMode: false,
};

// Bridge mock — records calls so auto-pair tests can assert on them, and
// lets tests script textAfterCursor's return value per case. Deliberately
// has NO learnedWords/saveLearnedWords by default — vernSave() no-ops
// without them (see keyboard.html), so vernacular tests don't leave a real
// 1200ms setTimeout pending after the test file finishes.
function _makeBridge() {
  const calls = [];
  return {
    calls,
    textAfterCursor: () => '',
    commitText(t) { calls.push(['commitText', t]); },
    moveCursor(n) { calls.push(['moveCursor', n]); },
    vibrate(t) { calls.push(['vibrate', t]); },
  };
}
let bridge = _makeBridge();

// updateSpaceGlyphs is a DOM-only status-glyph renderer (see keyboard.html);
// setFieldApp calls it unconditionally, so the harness needs a no-op stand-in
// the same way glideLetterCenters above stands in for live key geometry.
function updateSpaceGlyphs() {}

let glidePath = [];
function _setGlidePath(arr) { glidePath = arr; }
function _setActiveWords(arr) {
  ACTIVE_WORDS = arr;
  ACTIVE_SET = new Set(arr);
  ACTIVE_RANK = null;
  WORD_SET = ACTIVE_SET;
}
function _setKeyWidth(w) { KEY_W_CUR = w; }
function _resetAutoPairState() { curWord = ''; typedBuffer = ''; bridge = _makeBridge(); }
function _getBridge() { return bridge; }

// Resets every module-level vernacular/layer-2 binding between test cases —
// VERN_STORE/LEARNED*/VERN_PAIRS*/fieldApp/fieldSensitive/lastVernWord all
// persist across calls in the real keyboard (that's the point), so tests
// that don't want cross-contamination call this first.
function _resetVernState() {
  VERN_STORE = { _offApps: [], _pairs: {} };
  LEARNED = new Map(); LEARNED_APP = new Map();
  VERN_PAIRS = new Map(); VERN_PAIRS_APP = new Map();
  lastVernWord = ''; fieldApp = ''; fieldSensitive = false;
  clearTimeout(vernSaveT);
}

module.exports = {
  CFG, TYPO, KEY_ADJ, DICT_PACKS, CODE_SYMS, CODE_VARS, WORDS, PAIRS, CLOSERS,
  editDistCap, bestCorrection, applyDict, wordRank, wordSet, isAdjSub,
  fatFingerFix, correctionFor, autoPairHandle, resamplePoly, decodeGlide,
  parseRecoveryPayload, recoveryCardState, recoveryEmptyText, recoveryEnabled,
  VERN_PROMOTE, PAIR_PROMOTE, PAIR_MAX, PAIR_APP_MAX,
  vernObserve, vernObservePair, vernPromoted, vernPairPromoted, vernAttested,
  vernBucket, pairBucket, vernFlush, vernRebind, vernLoad, vernLang, vernAppOff,
  setFieldSensitive, setFieldApp,
  deterministicProofread, aiVernacularGuard, _diffWords,
  _setActiveWords, _setKeyWidth, _resetAutoPairState, _getBridge, _setGlidePath,
  _resetVernState,
  get VERN_STORE() { return VERN_STORE; },
  get LEARNED() { return LEARNED; },
  get LEARNED_APP() { return LEARNED_APP; },
  get VERN_PAIRS() { return VERN_PAIRS; },
  get VERN_PAIRS_APP() { return VERN_PAIRS_APP; },
  get lastVernWord() { return lastVernWord; },
  get curWord() { return curWord; },
  get typedBuffer() { return typedBuffer; },
};
`;

mkdirSync(outDir, { recursive: true });
writeFileSync(outPath, generated, 'utf8');
console.log(`extract_logic: wrote ${outPath} (${generated.length} bytes)`);
