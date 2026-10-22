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
const srcPath = join(repoRoot, 'clackpad/app/src/main/assets/keyboard.html');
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
// Anchored on the DECLARATION, not on the first words of the list. The marker
// used to be a long prefix of the literal itself, which made this script break
// the moment the list was edited — and it duly broke on the PR#7 merge, where
// this branch's own (differently ordered) list won the conflict. `const WORDS=("`
// is unique: the only other WORDS-ish declaration is `const WORDS_EXT=("`.
const wordsBlock = slice(
  'WORDS',
  'const WORDS=("',
  '").split(/\\s+/);'
) + '").split(/\\s+/);';

// ── Region B: optional add-on dictionary packs (6a/6d tech/slang/names) ──
// P1.4 moved these out of keyboard.html into standalone JSON so the WebView
// doesn't parse all 3 packs (~190 words) at cold boot when at most a handful
// are ever active — see assets/dicts/pack_*.json and keyboard.html's
// loadDictPacks()/fetchDictJson(). There's no inline literal left to slice
// out of the source, so build the same `const DICT_PACKS = {...}` shape the
// tests expect directly from those JSON files instead.
const dictsDir = join(repoRoot, 'clackpad/app/src/main/assets/dicts');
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
// End-anchored on commitGlideWord, the function that now directly follows
// decodeGlide. It used to be anchored on showGlideRibbon, which the PR#7 merge
// dropped: that was PR#7's own dead code (zero call sites), superseded on this
// branch by the already-integrated renderPendingChoice()/glideChoice flow.
// Start-anchored on pathLength, decodeGlide's own length-mismatch helper
// (declared immediately above it in the source) rather than on decodeGlide
// itself — decodeGlide calls it directly, so leaving it out throws
// "pathLength is not defined" the moment the length gate runs.
const decodeGlideBlock = slice(
  'decodeGlide',
  'function pathLength(pts){',
  '\nfunction commitGlideWord('
);
// decodeGlide ranks its candidates through FREQ_RANK, which is declared BELOW it
// in the source (fine in the browser — one script, called after parse). Slice it
// too, rather than stubbing an empty Map: with no ranking the decoder still
// returns candidates but in meaningless order, which would make the glide tests
// assert nothing useful.
const freqRankBlock = slice(
  'FREQ_RANK',
  'const FREQ_RANK=new Map(',
  '\n'
);
const glideBlock = `${freqRankBlock}\n\n${resamplePolyBlock}\n\n${decodeGlideBlock}`;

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
  'function deterministicProofread(text,isAttestedPair',   // prefix: the signature grew a 3rd parameter in round 22
  '\n\nfunction doDeterministicProofread(){'
);

const generated = `// GENERATED by scripts/extract_logic.mjs — do not edit by hand.
// Source: clackpad/app/src/main/assets/keyboard.html
// Regenerate with: node scripts/extract_logic.mjs
'use strict';

/* Browser-global shim. The extracted regions are browser code, and some of them
   contain \`window.foo=foo\` export lines (keyboard.html hands a few functions to
   the Kotlin bridge that way — showDefinition is one, and it sits inside the
   autocorrect sweep). Node has no \`window\`, so without this the very first such
   line throws ReferenceError and takes the whole generated module — and every
   test that requires it — down with it. Aliasing to globalThis makes those
   assignments harmless. */
const window = globalThis;

/* fetch() stub. The extracted regions carry keyboard.html's lazy dictionary
   loaders (the 118k full word list, the defs shards, the lang2 packs), which
   fetch over the WebView's fake asset hosts — dict.clackpad.local and friends.
   Those names resolve inside the Android WebView's request interceptor and
   nowhere else, so under Node they become real DNS lookups that never come
   back: the socket and its timer sit on the event loop forever and
   \`node --test\` hangs long after every assertion has already passed.
   Resolving locally keeps the loaders' .then() chains intact while leaving the
   event loop clean.
   The full-dictionary URL is special-cased to SUCCEED (with BASE_WORDS' own
   word list standing in for the real 118k-word asset) rather than 404 like
   every other stubbed host: loadFullDict() correctly treats a failed fetch as
   "retry on the next applyDict() call" (see its own comment), and applyDict()
   itself unconditionally re-triggers loadFullDict() while FULL_DICT is still
   null — so leaving it 404 forever turns every applyDict() call (each test's
   beforeEach) into an endless synchronous refetch->fail->retry microtask
   loop that never lets \`node --test\` finish. A one-time success is also
   just correct: it's what real usage looks like once the WebView interceptor
   actually serves the asset. The other stubbed hosts (defs shards, lang2
   packs, gifs) don't share this retry-forever shape, so they stay 404 — the
   packs any test needs are supplied directly as DICT_PACKS above. */
globalThis.fetch = (url) => {
  if (typeof url === 'string' && url.includes('dict.clackpad.local/full_en.txt')) {
    return Promise.resolve({
      ok: true, status: 200,
      text: () => Promise.resolve(BASE_WORDS.join('\\n')),
      json: () => Promise.resolve(BASE_WORDS),
    });
  }
  return Promise.resolve({
    ok: false, status: 404,
    text: () => Promise.resolve(''),
    json: () => Promise.resolve([]),
  });
};

/* ── extracted: word list ─────────────────────────────────────────── */
${wordsBlock}

/* ── extracted: dictionary packs ──────────────────────────────────── */
${dictPacksBlock}

/* ── extracted: code-mode variant table ───────────────────────────── */
${codeVarsBlock}

/* ── module state the autocorrect sweep expects from outside its range ──
   correctionFor() consults sessionNoCorrect (words the user explicitly reverted
   via the choice UI), but that Set is declared far above Region D's start in the
   real source, so the sweep does not carry it. Declared here for the same reason
   curWord/typedBuffer are declared for auto-pair below: the harness supplies the
   surrounding state, the slice supplies the logic under test. */
let sessionNoCorrect = new Set();
/* Second-language dictionary + its membership mirror. correctionFor() checks
   WORDS2_SET ("already a real word in the other language — don't 'fix' it") and
   decodeGlide reads WORDS2, but both are declared with the lazy lang2 loader,
   well above Region D. Empty here = "no second language configured", which is
   the default the English-only autocorrect tests want. */
let WORDS2 = [];
let WORDS2_SET = new Set();

/* isAdjSub()/bestCorrection() (inside the autocorrect sweep below) read
   KEY_ADJ, which keyboard.html now builds at runtime via deriveKeyAdjacency()
   — a DOM/live-geometry function (reads COL_X_CUR/R1_Y/etc., all set by
   computeLayout(), which never runs in this headless harness) — so, same as
   the KEY_W_CUR=100 / glideLetterCenters() stand-ins below for the glide
   block, it is not extracted from source. Seeded here with exactly what
   deriveKeyAdjacency() computes for CFG.layout='qwerty' at this app's real
   default geometry (KEY_W_CUR=138, COL_GAP=14, NEIGHBOR_DIST_MULT=1.5) — see
   the diff-fidelity comment above deriveKeyAdjacency() in keyboard.html for
   how this compares to the old hand-authored table it replaced. */
let KEY_ADJ = {"q":"was","w":"qeasd","e":"wrsdf","r":"etdfg","t":"ryfgh","y":"tughj","u":"yihjk","i":"uojkl","o":"ipkl","p":"ol","a":"qwszx","s":"qweadzxc","d":"wersfxcv","f":"ertdgcv","g":"rtyfhv","h":"tyugjb","j":"yuihkbn","k":"uiojlbnm","l":"iopknm","z":"asx","x":"asdzc","c":"sdfxv","v":"dfgc","b":"hjkn","n":"jklbm","m":"kln"};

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
  fatFingerFix, correctionFor, contractionCtxFix, wordCtxBefore, autoPairHandle, resamplePoly, decodeGlide,
  parseRecoveryPayload, recoveryCardState, recoveryEmptyText, recoveryEnabled,
  VERN_PROMOTE, PAIR_PROMOTE, PAIR_MAX, PAIR_APP_MAX,
  vernObserve, vernObservePair, vernPromoted, vernPairPromoted, vernAttested,
  vernBucket, pairBucket, vernFlush, vernRebind, vernLoad, vernLang, vernAppOff,
  setFieldSensitive, setFieldApp,
  deterministicProofread, proofreadWouldChange, proofProbe, proofBehindChipFlags, PROOF_READ, PROOF_PROBE_TAIL, aiVernacularGuard, _diffWords,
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
