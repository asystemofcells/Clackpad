/**
 * ClackpadKeymap — the web twin of clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/KeymapModel.kt (schema
 * `clackpad-keymap/1`, docs/KEYMAP.md). Same rules, same error codes, same canonical output.
 *
 * It is NOT a hand-kept copy that is merely "supposed" to agree: tests/keymap.test.js and KeymapModelTest.kt both run
 * clackpad/keymap-spec/fixtures/cases.json, whose cases spell out the exact canonical text, so a rule changed on one
 * side fails the other side's test. Change a rule by changing BOTH files and the fixtures in one commit.
 *
 * Works as a <script> (window.ClackpadKeymap) and as a CommonJS module (node tests).
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.ClackpadKeymap = factory();
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  const SCHEMA = 'clackpad-keymap/1';
  const PREF_KEY = 'keymap_v1';
  const PREF_ON = 'keymap_on';
  const MAX_LAYERS = 8, MAX_ROWS = 8, MAX_COLS = 12, MAX_CHARS = 32768, MAX_NAME = 40, MAX_LAYER_NAME = 24, MAX_DEPTH = 64;

  const TOKENS = ['space', 'bksp', 'enter', 'shift', 'tools', 'sym', 'ctrl', 'alt'];
  const PUNC_TOKENS = {
    comma: ',', period: '.', question: '?', exclaim: '!', apostrophe: "'",
    colon: ':', semicolon: ';', hyphen: '-', at: '@', hash: '#',
  };
  const LAYER_OPS = ['mo', 'tg', 'to', 'osl'];
  const LAYER_ID = /^[a-z][a-z0-9_-]{0,15}$/;
  const LAYER_CELL = /^(mo|tg|to|osl):([a-z][a-z0-9_-]{0,15})$/;
  const hasOwn = (o, k) => Object.prototype.hasOwnProperty.call(o, k);

  function isBadCodePoint(cp) {
    return cp <= 0x20 || (cp >= 0x7F && cp <= 0xA0) || cp === 0xAD || (cp >= 0x2000 && cp <= 0x200F) ||
      cp === 0x2028 || cp === 0x2029 || cp === 0x202F || cp === 0x205F || cp === 0x3000 || cp === 0xFEFF ||
      (cp >= 0xD800 && cp <= 0xDFFF);
  }

  /** One cell string to {kind, ...}, or null when invalid. kinds: blank none trans letter literal token switch. */
  function parseCell(s) {
    if (typeof s !== 'string') return null;
    if (s === '') return { kind: 'blank' };
    if (s === 'none') return { kind: 'none' };
    if (s === 'trans') return { kind: 'trans' };
    if (TOKENS.includes(s) || hasOwn(PUNC_TOKENS, s)) return { kind: 'token', name: s };
    const m = LAYER_CELL.exec(s);
    if (m) return { kind: 'switch', op: m[1], id: m[2] };
    const cps = Array.from(s);
    if (cps.length === 1) {
      const cp = cps[0].codePointAt(0);
      if (isBadCodePoint(cp)) return null;
      return cp >= 65 && cp <= 90 ? { kind: 'letter', ch: s } : { kind: 'literal', text: s };
    }
    return null;
  }

  function depthOk(v, d) {
    if (d > MAX_DEPTH) return false;
    if (Array.isArray(v)) return v.every(x => depthOk(x, d + 1));
    if (v && typeof v === 'object') return Object.values(v).every(x => depthOk(x, d + 1));
    return true;
  }

  function fail(code) { return { ok: false, error: code, keymap: null, repairs: 0, canonical: null }; }

  /** Validates a parsed value (an object as JSON.parse gives). Returns {ok, error, keymap, repairs, canonical}. */
  function validate(root) {
    if (root === null || typeof root !== 'object' || Array.isArray(root)) return fail('not_json');
    if (root.schema !== SCHEMA) return fail('schema');
    let name = '';
    if (root.name != null) {
      if (typeof root.name !== 'string') return fail('name');
      name = root.name;
    }
    if (name.length > MAX_NAME) return fail('name');
    const layersV = root.layers;
    if (!Array.isArray(layersV) || layersV.length < 1 || layersV.length > MAX_LAYERS) return fail('layers_count');

    const drafts = [];
    const ids = new Set();
    for (let i = 0; i < layersV.length; i++) {
      const l = layersV[i];
      if (l === null || typeof l !== 'object' || Array.isArray(l)) return fail('layer_shape');
      if (typeof l.id !== 'string' || !LAYER_ID.test(l.id)) return fail('layer_id');
      if (ids.has(l.id)) return fail('layer_dup');
      ids.add(l.id);
      let lname = '';
      if (l.name != null) {
        if (typeof l.name !== 'string') return fail('layer_name');
        lname = l.name;
      }
      if (lname.length > MAX_LAYER_NAME) return fail('layer_name');
      if (l.rows == null) {
        if (i !== 0) return fail('rows_required');
        drafts.push({ id: l.id, name: lname, rows: null });
      } else {
        if (!Array.isArray(l.rows) || l.rows.length < 1 || l.rows.length > MAX_ROWS) return fail('rows_shape');
        const rows = [];
        for (const r of l.rows) {
          if (!Array.isArray(r) || r.length < 1 || r.length > MAX_COLS) return fail('rows_shape');
          rows.push(r);
        }
        drafts.push({ id: l.id, name: lname, rows });
      }
    }

    let repairs = 0;
    const layers = drafts.map(d => ({
      id: d.id,
      name: d.name,
      rows: d.rows && d.rows.map(row => row.map(cell => {
        const a = parseCell(cell);
        const bad = a === null || (a.kind === 'switch' && (!ids.has(a.id) || (a.id === d.id && a.op !== 'tg')));
        if (bad) { repairs++; return { kind: 'blank' }; }
        return a;
      })),
    }));

    const home = layers[0];
    if (home.rows) {
      const seen = new Set();
      for (const row of home.rows) for (const a of row) {
        if (a.kind === 'letter') { if (seen.has(a.ch)) return fail('base_letters_dup'); seen.add(a.ch); }
      }
      if (seen.size !== 26) return fail('base_letters_missing');
    }

    const sticky = new Set();
    for (const l of layers) if (l.rows) for (const row of l.rows) for (const a of row) {
      if (a.kind === 'switch' && (a.op === 'to' || a.op === 'tg')) sticky.add(a.id);
    }
    for (let i = 1; i < layers.length; i++) {
      const l = layers[i];
      if (!sticky.has(l.id)) continue;
      const exit = l.rows.some(row => row.some(a => a.kind === 'switch' && (a.op === 'to' || (a.op === 'tg' && a.id === l.id))));
      if (!exit) return fail('no_exit');
    }

    const keymap = { name, layers };
    return { ok: true, error: null, keymap, repairs, canonical: toJson(keymap) };
  }

  function cellString(a) {
    switch (a.kind) {
      case 'blank': return '';
      case 'none': return 'none';
      case 'trans': return 'trans';
      case 'letter': return a.ch;
      case 'literal': return a.text;
      case 'token': return a.name;
      case 'switch': return a.op + ':' + a.id;
    }
    return '';
  }

  /** The canonical compact JSON of a validated keymap (what is stored and exported). */
  function toJson(km) {
    const layers = km.layers.map(l => {
      const o = { id: l.id };
      if (l.name) o.name = l.name;
      o.rows = l.rows ? l.rows.map(r => r.map(cellString)) : null;
      return o;
    });
    const root = { schema: SCHEMA };
    if (km.name) root.name = km.name;
    root.layers = layers;
    return JSON.stringify(root);
  }

  /** Parses and validates raw text. Never throws. */
  function parse(raw) {
    if (typeof raw !== 'string') return fail('not_json');
    if (raw.length > MAX_CHARS) return fail('too_large');
    let v;
    try { v = JSON.parse(raw); } catch (e) { return fail('not_json'); }
    if (!depthOk(v, 0)) return fail('not_json');
    return validate(v);
  }

  /** What a cell does on layer `layerIndex`, with 'trans' resolved to the home layer at the same row/col. */
  function resolve(km, layerIndex, row, col) {
    const blank = { kind: 'blank' };
    const l = km.layers[layerIndex];
    if (!l || !l.rows || !l.rows[row] || !l.rows[row][col]) return blank;
    const a = l.rows[row][col];
    if (a.kind !== 'trans') return a;
    if (layerIndex === 0) return blank;
    const h = km.layers[0].rows;
    const b = h && h[row] && h[row][col];
    return b && b.kind !== 'trans' ? b : blank;
  }

  /** A fresh single-layer keymap whose home layer is the live board (rows null) plus one empty "fn" layer. */
  function starter() {
    return {
      schema: SCHEMA,
      name: '',
      layers: [
        { id: 'base', name: 'Base', rows: null },
        { id: 'fn', name: 'Fn', rows: [
          ['1', '2', '3', '4', '5', '6', '7', '8', '9', '0'],
          ['!', '@', '#', '$', '%', '^', '&', '*', '(', ')'],
          ['trans', 'trans', 'trans', 'trans', 'trans', 'trans', 'trans', 'trans', 'tg:fn', 'bksp'],
        ] },
      ],
    };
  }

  return {
    SCHEMA, PREF_KEY, PREF_ON, MAX_LAYERS, MAX_ROWS, MAX_COLS, MAX_CHARS, MAX_NAME, MAX_LAYER_NAME,
    TOKENS, PUNC_TOKENS, LAYER_OPS, LAYER_ID, parseCell, cellString, validate, parse, toJson, resolve, starter,
  };
});
