'use strict';
// Node tests for the shipped QML core (ubuntu-touch/qml/core/*.js). These run for
// real on Linux with no Qt. They mirror ios/Tests/ClackpadCoreTests and prove the
// pure typing logic only; nothing here says anything about Maliit or a device.
const test = require('node:test');
const assert = require('node:assert/strict');
// Objects/arrays built inside the vm contexts have a foreign prototype, which
// strict deepEqual rejects; the legacy (loose) deepEqual compares structure only.
const deq = require('node:assert').deepEqual;
const fs = require('fs');
const path = require('path');
const C = require('./load-core');

const ROOT = path.join(__dirname, '..', '..');
const DATA = path.join(__dirname, '..', 'data');
const ANDROID = path.join(ROOT, 'clackpad', 'app', 'src', 'main', 'assets');

function ac(words) {
  const a = new C.Autocorrect.Autocorrect();
  a.setDictionary(words || ['the', 'and', 'you', 'hello', 'world', 'cane', 'come'], []);
  return a;
}

test('Autocorrect: typo map wins', () => {
  const a = ac();
  assert.equal(a.correctionFor('teh'), 'the');
  assert.equal(a.correctionFor('cant'), 'can’t');
});
test('Autocorrect: real dictionary word is never corrected', () => {
  assert.equal(ac(['come', 'cone', 'hot', 'not']).correctionFor('come'), null);
});
test('Autocorrect: short words untouched', () => {
  assert.equal(ac(['hot', 'not']).correctionFor('hot'), null);
});
test('Autocorrect: noCorrect list suppresses even the typo map', () => {
  const a = ac(); a.noCorrectWords = { teh: true };
  assert.equal(a.correctionFor('teh'), null);
});
test('Autocorrect: gentle uses only the typo maps', () => {
  const a = ac(['hello']); a.acStrength = 'gentle';
  assert.equal(a.correctionFor('helo'), null);
  assert.equal(a.correctionFor('teh'), 'the');
});
test('Autocorrect: balanced fixes a 1-edit slip', () => {
  assert.equal(ac(['hello']).correctionFor('helo'), 'hello');
});
test('Autocorrect: editDistCap', () => {
  const d = C.Autocorrect.editDistCap;
  assert.equal(d('cat', 'cat', 2), 0);
  assert.equal(d('cat', 'bat', 2), 1);
  assert.equal(d('cat', 'dog', 2), 3);
  assert.equal(d('', 'abc', 5), 3);
  assert.equal(d('abc', '', 1), 2);
});
test('Autocorrect: isAdjSub and fatFingerFix', () => {
  const a = ac(['cat', 'cot']);
  assert.equal(a.isAdjSub('cat', 'cst'), true);
  assert.equal(a.fatFingerFix('cst'), 'cat');
});
test('Autocorrect: parseTypoMap skips comments, blanks, degenerate rows', () => {
  deq(
    C.Autocorrect.parseTypoMap('# c\n\nfoo\tbar\nsame\tsame\n\tnokey\nnofix\t\n'), { foo: 'bar' });
});
test('Autocorrect: curated extraTypos apply at every strength', () => {
  const map = C.Autocorrect.parseTypoMap(fs.readFileSync(path.join(DATA, 'typo_map_en.txt'), 'utf8'));
  assert.ok(Object.keys(map).length > 50);
  assert.equal(map.actaully, 'actually');
  const a = ac(['actually', 'the']); a.extraTypos = map; a.acStrength = 'gentle';
  assert.equal(a.correctionFor('actaully'), 'actually');
});

test('ContractionRules: exact matches and deliberate omissions', () => {
  const f = C.ContractionRules.fixFor;
  assert.equal(f('cant'), 'can’t');
  assert.equal(f('howve'), 'how’ve');
  for (const w of ['its', 'your', 'were', 'whos', 'id', 'hello']) assert.equal(f(w), null, w);
});

test('CasingRules: parseTable + chat initialisms are never recased', () => {
  const rules = new C.CasingRules.CasingRules(
    C.CasingRules.parseTable(fs.readFileSync(path.join(DATA, 'casing_en.txt'), 'utf8')));
  for (const w of ['lol', 'omg', 'brb', 'tbh', 'imo', 'imho', 'wtf']) {
    assert.equal(rules.casingFixFor(w, true), null, w);
    assert.equal(rules.isCasingEntry(w), false, w);
  }
});

test('Suggest: prefix match in frequency order, rest list, matchCase, closest', () => {
  const s = new C.Suggest.Suggest(['the', 'there', 'them', 'theatre', 'cat']);
  deq(s.suggest('the', 3), ['there', 'them', 'theatre']);
  deq(new C.Suggest.Suggest(['the']).suggest('', 5), []);
  deq(new C.Suggest.Suggest([]).suggest('', 3, true), ['the', 'and', 'you']);
  assert.equal(C.Suggest.matchCase('Lond', 'london'), 'London');
  assert.equal(C.Suggest.matchCase('lond', 'london'), 'london');
  assert.equal(new C.Suggest.Suggest(['there', 'them']).suggest('the', 5, false, 'throb')[0], 'throb');
});

test('GlideDecoder: key sequence collapses repeats; decode; needs 2 points', () => {
  const centers = { h: { x: 0, y: 0 }, e: { x: 100, y: 0 }, y: { x: 200, y: 0 } };
  const p = (x) => ({ x, y: 0 });
  assert.equal(new C.GlideDecoder.GlideDecoder(centers, []).keySequence(
    [p(0), p(5), p(10), p(90), p(100), p(200)]), 'hey');
  assert.equal(new C.GlideDecoder.GlideDecoder(centers, ['hey', 'he', 'yeah'])
    .decode([p(0), p(100), p(200)], 5)[0], 'hey');
  deq(new C.GlideDecoder.GlideDecoder(centers, ['hey']).decode([p(0)]), []);
});

test('KeyboardLayout: numeric keypad only for number/phone fields', () => {
  const L = C.KeyboardLayout;
  assert.equal(L.wantsNumericKeypad(true, false), true);
  assert.equal(L.wantsNumericKeypad(false, true), true);
  assert.equal(L.wantsNumericKeypad(false, false), false);
  assert.equal(L.LETTERS_ROWS[0].length, 10);
});

function engine(dict) {
  dict = dict || ['the', 'and', 'you', 'hello', 'world'];
  const a = ac(dict);
  const casing = new C.CasingRules.CasingRules(
    C.CasingRules.parseTable('claude\tClaude\talways\nsonnet\tSonnet\tcontext'));
  return new C.TypingEngine.TypingEngine(a, casing, new C.Suggest.Suggest(dict));
}
const type = (e, s) => { for (const ch of s) e.onCharacter(ch); };

test('TypingEngine: sentence start autocapitalises', () => {
  const e = engine();
  deq(e.onCharacter('h'), { type: 'insert', text: 'H' });
  assert.equal(e.currentWord, 'H');
  assert.equal(e.onCharacter('i'), null);
  assert.equal(e.currentWord, 'Hi');
});
test('TypingEngine: no autocap mid sentence', () => {
  const e = engine(); e.reset(false);
  assert.equal(e.onCharacter('h'), null);
  assert.equal(e.currentWord, 'h');
});
test('TypingEngine: contraction fix at boundary', () => {
  const e = engine(); e.reset(false); type(e, 'cant');
  deq(e.onWordBoundary(' '), { type: 'replace', deleteCount: 4, text: 'can’t ' });
  assert.equal(e.currentWord, '');
});
test('TypingEngine: sentence-ending punctuation arms autocap', () => {
  const e = engine(); e.reset(false); type(e, 'hello'); e.onWordBoundary('.');
  deq(e.onCharacter('w'), { type: 'insert', text: 'W' });
});
test('TypingEngine: double space becomes period; no-op without a word', () => {
  const e = engine(); e.reset(false); type(e, 'hello');
  assert.equal(e.onWordBoundary(' '), null);
  deq(e.onSecondSpace(), { type: 'replace', deleteCount: 1, text: '. ' });
  assert.equal(engine().onSecondSpace(), null);
});
test('TypingEngine: casing context signal carries across a boundary', () => {
  const e = engine(); e.reset(false); type(e, 'claude'); e.onWordBoundary(' ');
  type(e, 'sonnet');
  deq(e.onWordBoundary(' '), { type: 'replace', deleteCount: 6, text: 'Sonnet ' });
});
test('TypingEngine: backspace keeps tracked word in sync', () => {
  const e = engine(); e.reset(false); type(e, 'helo'); e.onBackspaceWithinWord();
  assert.equal(e.currentWord, 'hel');
});

// ---- drift guards -----------------------------------------------------------
test('bundled data is byte-identical to the Android assets', (t) => {
  for (const n of ['dict_full_en.txt', 'casing_en.txt', 'typo_map_en.txt']) {
    const a = path.join(ANDROID, n);
    if (!fs.existsSync(a)) { t.diagnostic('skip ' + n + ': Android assets absent'); continue; }
    assert.ok(fs.readFileSync(path.join(DATA, n)).equals(fs.readFileSync(a)), n + ' drifted');
  }
});
test('typo and contraction tables match the Swift core', (t) => {
  const swiftDir = path.join(ROOT, 'ios', 'Sources', 'ClackpadCore', 'Lexicon');
  if (!fs.existsSync(swiftDir)) return t.diagnostic('skip: ios/ absent');
  const pairs = (src, re) => {
    const o = {}; let m; while ((m = re.exec(src))) o[m[1]] = m[2]; return o;
  };
  const sw = fs.readFileSync(path.join(swiftDir, 'Autocorrect.swift'), 'utf8');
  const block = sw.slice(sw.indexOf('static let TYPO:'), sw.indexOf('static let TYPO_KEYS'));
  // Android/iOS keep contractions in ContractionPolicy, so the Swift typo table is a subset of this core's TYPO:
  // every Swift pair must match here, and the contraction map (below) must be identical.
  const swTypo = pairs(block, /"([^"]+)":\s*"([^"]+)"/g);
  assert.ok(Object.keys(swTypo).length > 20, 'Swift typo table not parsed');
  for (const k of Object.keys(swTypo)) assert.equal(C.Autocorrect.TYPO[k], swTypo[k], 'typo drift: ' + k);
  const cs = fs.readFileSync(path.join(swiftDir, 'ContractionRules.swift'), 'utf8');
  deq(pairs(cs, /"([^"]+)":\s*"([^"]+)"/g), C.ContractionRules.MAP);
});
