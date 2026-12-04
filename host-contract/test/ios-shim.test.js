import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import { build, OUT } from '../ios/gen-shim.mjs';

const contract = JSON.parse(fs.readFileSync(new URL('../host-contract.json', import.meta.url), 'utf8'));
const caps = JSON.parse(fs.readFileSync(new URL('../ios/capabilities.json', import.meta.url), 'utf8'));

function load({ withWebkit = true } = {}) {
  const sent = [];
  const fetched = [];
  const win = { fetch: (u) => { fetched.push(String(u)); return Promise.resolve('ok'); } };
  if (withWebkit) win.webkit = { messageHandlers: { clackpad: { postMessage: (m) => sent.push(m) } } };
  win.window = win;
  vm.createContext(win);
  vm.runInContext(fs.readFileSync(OUT, 'utf8'), win);
  return { win, sent, fetched, b: win.AndroidBridge, h: win.__clackpadHost };
}

test('checked-in shim is generated from the contract', () => {
  assert.equal(fs.readFileSync(OUT, 'utf8'), build());
});

test('every capability is classified as supported or hidden, never both', () => {
  const all = new Set(Object.values(contract.methods).map((m) => m.capability));
  for (const c of all) assert.ok((c in caps.supported) !== (c in caps.hidden), c);
});

test('every contract method exists on the bridge', () => {
  const { b } = load();
  for (const name of Object.keys(contract.methods)) assert.equal(typeof b[name], 'function', name);
});

test('hot-path reads come from the pushed cache, bounded by n', () => {
  const { b, h } = load();
  h.setContext('hello wor', 'ld again');
  assert.equal(b.textBeforeCursor(3), 'wor');
  assert.equal(b.textBeforeCursor(500), 'hello wor');
  assert.equal(b.textAfterCursor(1), 'l');
  assert.equal(b.pointerReady(), false);
});

test('commands are posted and the cache is updated before the next keystroke', () => {
  const { b, h, sent } = load();
  h.setContext('ab', '');
  b.commitText('c');
  assert.equal(b.textBeforeCursor(10), 'abc');
  b.deleteBack();
  b.deleteBack();
  assert.equal(b.textBeforeCursor(10), 'a');
  b.pressEnter();
  assert.equal(b.textBeforeCursor(10), 'a\n');
  assert.deepEqual(sent.map((m) => m.m), ['commitText', 'deleteBack', 'deleteBack', 'pressEnter']);
  assert.deepEqual([...sent[0].a], ['c']);
});

test('cursor moves shift text between the halves, grapheme-safe', () => {
  const { b, h } = load();
  h.setContext('a😀b', 'cd');
  b.moveCursor(-2);
  assert.equal(b.textBeforeCursor(10), 'a');
  assert.equal(b.textAfterCursor(10), '😀bcd');
  b.moveCursor(3);
  assert.equal(b.textBeforeCursor(10), 'a😀bc');
  b.wordJump(1);
  assert.equal(b.textAfterCursor(10), '');
});

test('word delete and word move', () => {
  const { b, h } = load();
  h.setContext('one two ', 'three four');
  b.deleteWord(-1);
  assert.equal(b.textBeforeCursor(20), 'one ');
  b.deleteWord(1);
  assert.equal(b.textAfterCursor(20), ' four');
});

test('hidden capabilities are dropped, never posted, and reads are empty', () => {
  const { b, sent } = load();
  b.keyCombo('ctrl+c'); b.selectAll(); b.startVoice(); b.insertGifOnline('x'); b.openUri('https://example.com');
  b.aiRewrite('a', 'b'); b.copyToClipboard('x'); b.padMove(1, 2);
  assert.equal(sent.length, 0);
  assert.equal(b.clipHistory(), '[]');
  assert.equal(b.recoveryHistory(), '[]');
  assert.equal(b.gifList(), '[]');
  assert.equal(b.aiSupported(), false);
  assert.equal(b.setFloatMode(true), '');
});

test('supported non-edit commands reach the host', () => {
  const { b, sent } = load();
  b.vibrate('key'); b.hideKeyboard(); b.keyboardReady('port'); b.setColorway('x');
  assert.deepEqual(sent.map((m) => m.m), ['vibrate', 'hideKeyboard', 'keyboardReady', 'setColorway']);
});

test('works without webkit (plain browser): messages are kept, nothing throws', () => {
  const { b, h } = load({ withWebkit: false });
  b.commitText('x');
  assert.equal(h._posted.length, 1);
});

test('asset rewrite: only the three virtual hosts, fetch and img.src', async () => {
  const { h, win, fetched } = load();
  assert.equal(h.rewrite('https://dict.clackpad.local/full_en.txt'), 'clackpad-asset://dict/full_en.txt');
  assert.equal(h.rewrite('https://dict.clackpad.local/ml/de/s01.txt'), 'clackpad-asset://dict/ml/de/s01.txt');
  assert.equal(h.rewrite('https://gifs.clackpad.local/a%20b.gif'), 'clackpad-asset://gifs/a%20b.gif');
  assert.equal(h.rewrite('https://stickers.clackpad.local/s.png'), 'clackpad-asset://stickers/s.png');
  assert.equal(h.rewrite('https://example.com/x'), 'https://example.com/x');
  assert.equal(h.rewrite('https://dict.clackpad.local.evil.com/x'), 'https://dict.clackpad.local.evil.com/x');
  await win.fetch('https://dict.clackpad.local/defs/a.txt');
  assert.deepEqual(fetched, ['clackpad-asset://dict/defs/a.txt']);
});

test('shim contains no network primitives of its own', () => {
  const src = fs.readFileSync(OUT, 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  for (const bad of ['XMLHttpRequest', 'WebSocket', 'sendBeacon', 'EventSource', 'importScripts']) {
    assert.ok(!src.includes(bad), bad);
  }
});
