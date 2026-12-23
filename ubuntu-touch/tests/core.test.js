'use strict';
// Node tests for the board layout (qml/core/KeyboardLayout.js, the shipped file) and drift guards for the
// data and tables shared with Android and iOS. The typing engine is C++: see core_*_test.cpp.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ROOT = path.join(__dirname, '..', '..');
const UT = path.join(__dirname, '..');
const read = (...p) => fs.readFileSync(path.join(...p), 'utf8');

const Board = {};
vm.createContext(Board);
vm.runInContext(read(UT, 'qml', 'core', 'KeyboardLayout.js').replace(/^\.pragma library$/m, ''), Board);
const plain = (v) => JSON.parse(JSON.stringify(v));

const LAYERS = ['letters', 'symbols1', 'symbols2', 'number', 'phone'];

test('every layer has Backspace, Return and a way to every other page', () => {
  for (const layer of LAYERS) {
    const kinds = Board.rowsFor(layer, 0).flat().map((k) => k.kind);
    assert.ok(kinds.includes('back'), layer + ' has no Backspace');
    assert.ok(kinds.includes('enter'), layer + ' has no Return');
    assert.ok(kinds.some((k) => k.startsWith('layer:')), layer + ' is a dead end');
  }
  const seen = new Set(['letters']);
  for (const layer of seen) {
    for (const k of Board.rowsFor(layer, 0).flat()) if (k.kind.startsWith('layer:')) seen.add(k.kind.slice(6));
  }
  assert.deepEqual([...seen].sort(), ['letters', 'symbols1', 'symbols2']);
});

test('no key types the name of an action', () => {
  for (const layer of LAYERS) {
    for (const k of Board.rowsFor(layer, 0).flat()) if (k.kind === 'char') assert.equal([...k.text].length, 1, k.text);
  }
});

test('keys fill the board, never overlap and are found where they are drawn', () => {
  for (const layer of LAYERS) {
    for (const [w, h] of [[360, 220], [1280, 300], [280, 180]]) {
      const { keys } = Board.place(layer, 0, w, h);
      let area = 0;
      for (const [i, k] of keys.entries()) {
        assert.ok(k.x >= -1e-6 && k.x + k.width <= w + 1e-6 && k.y + k.height <= h + 1e-6, layer + ' ' + k.text);
        assert.ok(k.capX >= k.x - 1e-6 && k.capX + k.capWidth <= k.x + k.width + 1e-6, 'drawn outside its own cell');
        assert.equal(Board.keyAt(keys, k.capX + k.capWidth / 2, k.y + k.height / 2), i);
        area += k.width * k.height;
      }
      assert.ok(Math.abs(area - w * h) < 1, layer + ' leaves dead space');
      assert.equal(Board.keyAt(keys, -5, 5), -1);
    }
  }
});

test('the letters are all there, with a centre each for the glide decoder', () => {
  const centers = plain(Board.letterCenters(Board.place('letters', 0, 400, 240).keys));
  assert.equal(Object.keys(centers).sort().join(''), 'abcdefghijklmnopqrstuvwxyz');
  assert.ok(centers.q[0] < centers.w[0] && centers.q[1] < centers.a[1] && centers.a[1] < centers.z[1]);
});

test('the pad and the bottom row follow the field', () => {
  assert.equal(Board.layerForField(1), 'number');
  assert.equal(Board.layerForField(2), 'phone');
  for (const kind of [0, 3, 4]) assert.equal(Board.layerForField(kind), 'letters');
  const bottom = (kind) => Board.rowsFor('letters', kind)[3].map((k) => k.text);
  assert.ok(bottom(3).includes('@'));
  assert.ok(bottom(4).includes('/'));
  const phone = Board.rowsFor('phone', 2).flat().map((k) => k.text);
  for (const c of ['+', '*', '#', '0']) assert.ok(phone.includes(c), c);
});

test('held keys offer single characters, with capitals under shift', () => {
  for (const base of Object.keys(Board.ALTERNATES)) {
    for (const c of Board.alternatesFor({ kind: 'char', text: base }, true)) assert.equal(c.length, 1, base + ' ' + c);
  }
  const e = { kind: 'char', text: 'e' };
  assert.deepEqual(plain(Board.alternatesFor(e, false)).slice(0, 2), ['3', 'é']);
  assert.ok(Board.alternatesFor(e, true).includes('É'));
  assert.equal(Board.alternatesFor({ kind: 'space', text: '' }, false).length, 0);
});

test('the bars between the rows belong to the keys under them', () => {
  const plainBoard = Board.place('letters', 0, 400, 252, 0), { keys, frets, rowHeight } = Board.place('letters', 0, 400, 252, 9);
  assert.equal(plainBoard.frets, 0);
  assert.equal(frets, 3);
  assert.ok(Math.abs(rowHeight * 4 + 27 - 252) < 1e-6);
  let area = 0;
  for (const [i, k] of keys.entries()) {
    assert.ok(Math.abs(k.capY + k.capHeight - k.y - k.height) < 1e-6);
    assert.ok(Math.abs(k.capHeight - rowHeight) < 1e-6);
    assert.equal(Board.keyAt(keys, k.capX + 1, k.y + 1), i); // on the bar
    area += k.width * k.height;
  }
  assert.ok(Math.abs(area - 400 * 252) < 1);
});

// ---- looks and emoji ------------------------------------------------------------------------------

const load = (file) => {
  const box = {};
  vm.createContext(box);
  vm.runInContext(read(UT, 'qml', 'core', file).replace(/^\.pragma library$/m, ''), box);
  return box;
};

test('every look is painted, complete and readable', () => {
  const { ALL, of } = load('Looks.js');
  const painted = read(UT, 'src', 'BoardArt.cpp');
  const light = (hex) => {
    const c = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255).map((v) => (v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4));
    return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
  };
  const contrast = (a, b) => (Math.max(light(a), light(b)) + 0.05) / (Math.min(light(a), light(b)) + 0.05);
  assert.deepEqual([...ALL].map((l) => l.id), ['classic', 'ortho', 'fast', 'vintage', 'chalk']);
  for (const l of ALL) {
    assert.deepEqual(Object.keys(l), Object.keys(ALL[0]), l.id);
    if (l.id !== 'classic') assert.ok(painted.includes('"' + l.id + '"'), l.id + ' is not painted');
    assert.equal(l.dark, light(l.page) < 0.5, l.id);
    assert.ok(contrast(l.ink, l.page) >= 7, l.id + ' ink');
    for (const c of ['dim', 'accent', 'danger']) assert.ok(contrast(l[c], l.page) >= 4.5, l.id + ' ' + c + ' ' + contrast(l[c], l.page));
    for (const c of ['popup', 'chosen']) assert.ok(contrast(l.popupInk, l[c]) >= 3, l.id + ' ' + c + ' ' + contrast(l.popupInk, l[c]));
  }
  assert.equal(of('fast').id, 'fast');
  assert.equal(of('no such look').id, 'classic');
});

test('the emoji are those of the Android and iOS apps', () => {
  const swift = read(ROOT, 'ios', 'Sources', 'ClackpadCore', 'Tools', 'EmojiSymbols.swift');
  const { RECENT, PAGES } = load('Emoji.js');
  const line = (name) => words(between(swift, 'public static let ' + name, '\n'));
  assert.deepEqual([RECENT, ...[...PAGES].map((p) => p.icon)], line('categoryIcons'));
  assert.deepEqual([...PAGES].map((p) => p.name), line('categoryNames').slice(1));
  assert.deepEqual([...PAGES].flatMap((p) => [...p.emoji]), words(between(swift, 'literalCategories: [[String]]', '\n    ]')));
});

// ---- drift guards ----------------------------------------------------------------------------------

test('bundled data is byte-identical to the Android assets', () => {
  const android = path.join(ROOT, 'clackpad', 'app', 'src', 'main', 'assets');
  for (const n of fs.readdirSync(path.join(UT, 'data'))) {
    assert.ok(fs.readFileSync(path.join(UT, 'data', n)).equals(fs.readFileSync(path.join(android, n))), n + ' drifted');
  }
});

const pairs = (src, re) => Object.fromEntries([...src.matchAll(re)].map((m) => [m[1], m[2].replace(/\\\(A\)/g, '’')]));
const between = (src, from, to) => {
  const a = src.indexOf(from);
  assert.ok(a >= 0, from);
  return src.slice(a, src.indexOf(to, a + from.length));
};
const words = (src) => [...src.matchAll(/"([^"]+)"/g)].map((m) => m[1]);
const SWIFT = path.join(ROOT, 'ios', 'Sources', 'ClackpadCore', 'Lexicon');
const cpp = (n) => read(UT, 'core', n);

test('typo, contraction and glide tables match the iOS core', () => {
  const typo = pairs(between(read(SWIFT, 'Autocorrect.swift'), 'static let TYPO:', '\n    ]'), /"(\w+)": "([^"]+)"/g);
  assert.equal(Object.keys(typo).length, 31);
  assert.deepEqual(pairs(between(cpp('Autocorrect.cpp'), 'Autocorrect::typos()', '\n    };'), /\{"(\w+)", "([^"]+)"\}/g), typo);

  const policy = read(SWIFT, 'ContractionPolicy.swift');
  const always = pairs(between(policy, 'ALWAYS_PAIRS', '\n    ]'), /\("(\w+)", "([^"]+)"\)/g);
  assert.ok(Object.keys(always).length > 50);
  const mine = cpp('ContractionPolicy.cpp');
  assert.deepEqual(pairs(between(mine, 'alwaysPairs()', '\n    };'), /\{"(\w+)", "([^"]+)"\}/g), always);
  for (const [swift, own] of [['WONT_NOT_AFTER:', 'wontNotAfter()'], ['ILL_ADJECTIVE_AFTER:', 'illAdjectiveAfter()'], ['BE_WITHOUT_APOSTROPHE:', 'beWithoutApostrophe()']]) {
    assert.deepEqual(words(between(mine, 'const Set &' + own, '\n    };')), words(between(policy, swift, ']\n')), swift);
  }
  assert.deepEqual(words(between(mine, 'contextual()', '\n    };')),
    words(between(policy, 'CONTEXTUAL:', '\n    ]')).map((w) => w.replace(/\\\(A\)/g, '’')));

  const glide = read(SWIFT, 'GlideDecoder.swift');
  assert.equal(words(between(cpp('GlideDecoder.cpp'), 'FREQ_WORDS =', ';')).join(''), words(between(glide, 'FREQ_WORDS =', '///')).join(''));
});
