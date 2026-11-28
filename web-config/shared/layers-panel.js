/**
 * ClackpadLayersPanel — the Studio "Layers" tab: a QMK/VIA-style keymap editor for `clackpad-keymap/1` (docs/KEYMAP.md).
 *
 * Layer chips, a keyboard-shaped grid per layer; select a key then pick from the docked picker (search, type a character, or browse
 * groups), with copy/swap, undo/redo, revert, an unreachable-layer warning, Export/Import of .cpkeymap.json, and two starting points
 * (an example home grid, or import). Every edit is validated with ClackpadKeymap (the same rules the app runs, pinned by shared
 * fixtures); a valid keymap is stored canonical in the profile's `keymap_v1` pref, an invalid one is NOT stored and the reason is
 * shown. The grid is the preview (keyboard.html, the live preview on the left, cannot draw layers). Deferred features: web-config/STUDIO.md.
 *
 * Usage: ClackpadLayersPanel.build({el, section, val, setVal, showToast, scope}) -> [section elements]
 *
 * CONVENTIONS (follow in every later change):
 *  - Test hooks are data attributes, never visible text: cells data-km="cell" data-r data-c; layer chips data-km="chip" data-i;
 *    the add-layer chip data-km="addlayer" (opens the inline .km-menu[data-km=addmenu]); the "Layer ⋯" row is .km-menu[data-km=layermenu]; Layers-tab key types data-km="op" data-op; status text data-km="status"; action buttons data-km-act="<name>". The classes
 *    .km-chip, .km-cell, .km-key, .km-status stay.
 *  - SECURITY: the Studio's el(tag, cls, html) sets innerHTML. Layer names, keymap names, ids and cell values come from imported
 *    files, so ANY text that includes user or file data is created with tx(tag, cls, text) (textContent), never el().
 *  - Focus: every painted control has data-fk ('cell:r:c', 'chip:i', 'chip:add', 'ptab:id', 'pal:value', 'act:name', 'in:name|id|label|char'); paint() restores focus by that key. The grid is a roving-tabindex group with arrow/type-to-assign keys on ONE listener on the grid (no document-level key listeners).
 *  - Copy/swap: session.mode = null | {kind:'paste', value} | {kind:'swap', from:{li, r, c, id}}; bar .km-mode[data-km=mode]; cleared by undo/redo, Revert, import, Remove keymap and when the swap source vanishes.
 *  - Every draft mutation goes through commit() (undo/redo + persist + paint). Every new control is >= 44px high, has an
 *    accessible name and a data-fk focus key.
 *  - The draft lives in the module-level `session` (memory only), so an invalid draft survives a Studio tab switch; a profile
 *    switch or an external change of keymap_v1 discards it.
 */
window.ClackpadLayersPanel = (function () {
  'use strict';
  const K = window.ClackpadKeymap;
  const ADV = window.ClackpadKeymapAdvice || null;

  const ERR = {
    too_large: 'Too large (over 32,768 characters).',
    not_json: 'Not valid JSON.',
    schema: 'Not a clackpad-keymap/1 keymap.',
    name: 'The keymap name must be text of 40 characters or fewer.',
    layers_count: 'A keymap needs 1 to 8 layers.',
    layer_shape: 'A layer is not an object.',
    layer_id: 'Layer ids use a-z, 0-9, _ or -, start with a letter and have at most 16 characters.',
    layer_dup: 'Two layers share an id.',
    layer_name: 'A layer name is 24 characters or fewer.',
    rows_required: 'Only the home layer can be the live keyboard: give this layer rows.',
    rows_shape: 'A layer has 1 to 8 rows of 1 to 12 keys.',
    base_letters_dup: 'Home layer: a letter appears twice.',
    base_letters_missing: 'Home layer: every letter A-Z must appear once (or switch it back to the live keyboard).',
    no_exit: 'A layer you switch to and stay on needs an exit key.',
  };

  const QWERTY = [
    ['Q', 'W', 'E', 'R', 'T', 'Y', 'U', 'I', 'O', 'P'],
    ['A', 'S', 'D', 'F', 'G', 'H', 'J', 'K', 'L'],
    ['Z', 'X', 'C', 'V', 'B', 'N', 'M'],
  ];
  const SYMBOLS = '! @ # $ % ^ & * ( ) - _ = + [ ] { } \\ | ; : \' " , . / ? < > ` ~ € £ ¥ • ° ©'.split(' ');

  let stylesDone = false;
  function injectStyles() {
    if (stylesDone) return; stylesDone = true;
    const s = document.createElement('style');
    s.textContent = `
.km-root{--km-edge:#6b6e80}
.km-chips{display:flex;flex-wrap:wrap;gap:6px;margin:-1px 0 5px;padding:5px;align-items:center}
.km-chip{border:1px solid var(--km-edge);background:var(--panel2);color:var(--sub);border-radius:999px;padding:7px 14px;font-size:13px;font-weight:600;cursor:pointer;min-height:36px;flex:0 0 auto;white-space:nowrap}
.km-chip:disabled{cursor:not-allowed;border-style:dashed}
.km-root .btn{border-color:var(--km-edge)}
.km-root .btn:disabled{opacity:.6;cursor:not-allowed}
.km-n{color:var(--sub);font-weight:500}
.km-chip.on .km-n{color:var(--text)}
.km-count{flex:0 0 auto;font-size:12px;color:var(--sub);white-space:nowrap;padding:0 4px}
.km-menu{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin:0 0 10px}
.km-lbl{font-size:13px;color:var(--sub)}
.km-err{flex:1 1 100%;font-size:12px;color:var(--bad);margin:2px 0 0}
.km-ops{display:flex;flex-wrap:wrap;gap:5px;margin:6px 0}
.km-op{text-align:left}
.km-op[aria-checked=true]{border-color:var(--accent);background:rgba(142,123,255,.18);color:#fff}
.km-op .km-ksub{white-space:nowrap}
.km-dest .km-n{margin-right:2px}
@media (max-width:700px){.km-chips{flex-wrap:nowrap;overflow-x:auto}}
.km-chip.on{color:#fff;border-color:var(--accent);background:rgba(142,123,255,.18)}
.km-board{overflow-x:auto;padding:5px}
.km-grid{display:grid;gap:4px;margin:8px auto}
.km-cell,.km-add{min-height:48px;border:1px solid var(--km-edge);border-radius:8px;display:flex;flex-direction:column;align-items:center;justify-content:center;padding:2px;overflow:hidden;min-width:0;background:var(--panel2);color:var(--text);font-size:13px;font-weight:600;cursor:pointer}
.km-cell:hover{border-color:var(--accent2)}
.km-mode{display:flex;flex-wrap:wrap;align-items:center;gap:8px;min-height:44px;box-sizing:border-box;padding:4px 10px;margin:6px 0;border:1px solid var(--accent);border-radius:8px;background:rgba(142,123,255,.12);font-size:13px;color:var(--text)}
.km-mode span{flex:1 1 180px;min-width:0}
.km-board.km-mode-paste .km-cell:hover,.km-board.km-mode-swap .km-cell:hover{outline:2px dashed var(--accent);outline-offset:2px}
.km-board.km-mode-paste .km-cell:focus-visible,.km-board.km-mode-swap .km-cell:focus-visible{border-style:dashed;border-color:var(--accent)}
.km-root .km-cell.src{border-color:var(--accent2);border-style:dashed;border-width:2px;box-shadow:0 0 0 2px var(--accent2)}
.km-cap{font-size:10px;line-height:12px;color:var(--sub);font-weight:500;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.km-main{font-size:13px;line-height:16px;font-weight:700;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.km-main.km-lay{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;line-clamp:2;white-space:normal;overflow-wrap:anywhere;text-align:center;font-size:11px;line-height:13px}
.km-cell.blank{background:transparent;border-style:dashed;color:var(--sub)}
.km-cell.none{color:var(--sub)}
.km-cell.trans{color:var(--accent2)}
.km-cell.trans.inh .km-main{color:var(--sub)}
.km-cell.trans.dead{border-style:dashed;color:var(--sub)}
.km-cell.layer{color:var(--good)}
.km-cell.tok{color:#ffd166}
.km-root .km-cell.sel{border-color:var(--accent);box-shadow:0 0 0 2px var(--accent);background:rgba(142,123,255,.18)}
.km-root .km-cell.sel .km-cap,.km-root .km-cell.sel.trans.inh .km-main,.km-root .km-cell.sel.none,.km-root .km-cell.sel.blank,.km-root .km-cell.sel.trans.dead{color:var(--text)}
.km-cell.sp-l{border-right-width:0;border-top-right-radius:0;border-bottom-right-radius:0}
.km-cell.sp-m{border-left-width:0;border-right-width:0;border-radius:0;margin-left:-4px}
.km-cell.sp-r{border-left-width:0;border-top-left-radius:0;border-bottom-left-radius:0;margin-left:-4px}
.km-add{background:transparent;border-style:dashed;color:var(--sub);font-size:18px}
.km-add:hover{border-color:var(--accent2);color:var(--text)}
.km-pal{display:flex;flex-wrap:wrap;gap:5px;margin:6px 0}
.km-key{border:1px solid var(--km-edge);background:var(--panel2);color:var(--text);border-radius:8px;min-width:44px;min-height:44px;padding:4px 9px;font-size:13px;cursor:pointer}
.km-key:hover{border-color:var(--accent)}
.km-picker{margin:10px 0}
.km-insp{display:flex;align-items:center;justify-content:space-between;gap:8px;min-height:44px;font-size:13px;color:var(--sub)}
.km-insp span{flex:1 1 auto;min-width:0}
.km-picker .km-in[type=search]{width:100%;box-sizing:border-box;margin:4px 0}
.km-results,.km-pin{display:flex;flex-wrap:wrap;gap:5px;margin:6px 0}
.km-hide{display:none!important}
.km-tabs{display:flex;flex-wrap:wrap;gap:2px;border-bottom:1px solid var(--line);margin-top:6px}
.km-tab{border:0;border-bottom:2px solid transparent;background:none;color:var(--sub);min-height:44px;padding:0 12px;font-size:13px;font-weight:600;cursor:pointer}
.km-tab[aria-selected=true]{color:#fff;border-bottom-color:var(--accent)}
.km-palrow{display:block;white-space:nowrap;overflow-x:auto;margin:1px 0 0;padding:5px}
.km-palrow .km-key{display:inline-block;margin:0 5px 5px 0;min-width:44px}
.km-key .km-kmain{display:block;font-weight:700;line-height:16px}
.km-key .km-ksub{display:block;font-size:10px;line-height:12px;color:var(--sub)}
.km-key.cur{border-color:var(--accent);box-shadow:0 0 0 2px var(--accent)}
.km-root{--km-sheet:min(45vh,280px)}
.km-root :is(button,input,summary,label,.km-cell){scroll-margin-bottom:var(--km-sheet)}
.km-picker.open{position:sticky;bottom:0;z-index:5;max-height:var(--km-sheet);overflow:auto;background:var(--panel);border-top:1px solid var(--km-edge);padding:8px 0 calc(8px + env(safe-area-inset-bottom))}
@media (max-width:700px){
.km-picker:not(.open)>:not(.km-insp){display:none}
.km-tabs{flex-wrap:nowrap;overflow-x:auto;scrollbar-width:none}
.km-tab{flex:0 0 auto;padding:0 10px;white-space:nowrap}
.km-ops{flex-wrap:nowrap}
.km-ops .km-op{flex:1 1 0;min-width:0;padding-left:6px;padding-right:6px}
.km-ops .km-op .km-ksub{white-space:normal;font-size:9px;line-height:11px}
.km-statusbar{position:sticky;top:var(--km-top,0px);z-index:6;background:var(--panel);margin:0;padding:8px 0}
}
.km-advance{display:inline-flex;align-items:center;gap:8px;min-height:44px;padding:0 8px;font-size:13px;color:var(--sub);cursor:pointer}
.km-advance input{width:20px;height:20px;margin:0}
.km-adv{flex:1 1 100%;font-size:13px;color:var(--sub)}
.km-adv summary{min-height:44px;display:flex;align-items:center;gap:6px;cursor:pointer}
.km-adv summary::before{content:'▸'}
.km-adv[open] summary::before{content:'▾'}
.km-adv .km-row{display:flex;flex-wrap:wrap;gap:8px;align-items:center;padding-bottom:6px}
.km-bar{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin:6px 0}
.km-statusbar{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin:8px 0}
.km-status{flex:1 1 220px;font-size:13px;padding:8px 10px;border-radius:8px;border:1px solid var(--km-edge)}
.km-status.ok{border-color:var(--good);color:var(--good)}
.km-status.bad{border-color:var(--bad);color:var(--bad)}
.km-status.warn{border-color:#ffd166;color:#ffd166}
.km-root .km-in{background:var(--panel2);color:var(--text);border:1px solid var(--km-edge);border-radius:8px;padding:7px 9px;font-size:13px;min-height:36px}
.km-root .km-chip,.km-root .km-key,.km-root .km-tab,.km-root .km-in,.km-root .btn{min-height:44px}
.km-root .km-key{min-width:44px}
.km-root button:focus-visible,.km-root input:focus-visible,.km-root summary:focus-visible,.km-root .km-cell:focus-visible,.km-root .km-add:focus-visible{outline:2px solid #fff;outline-offset:2px}
.km-root .switch input:focus-visible + .track{outline:2px solid #fff;outline-offset:2px}
.km-chip.err,.km-chip.err.on{border-color:var(--bad)}
.km-chip.warn{border:1px dashed #ffd166}
.km-bang{color:var(--bad);font-weight:700}
.km-cell.err{outline:2px solid var(--bad);outline-offset:-1px}
.km-cell.rep{outline:2px solid #ffd166;outline-offset:-1px}
.km-cell.to-here{outline:2px solid var(--accent2);outline-offset:1px}
.km-reach{display:flex;flex-wrap:wrap;align-items:center;gap:8px;margin:6px 0}
.km-reach span{flex:1 1 200px;min-width:0}
.km-root .km-in::placeholder{color:var(--sub)}
.km-root .switch::after{content:'';position:absolute;inset:-9px 0}
.km-root label.field-note{min-height:44px;display:inline-flex;align-items:center;cursor:pointer}
.km-root .km-lbl{display:inline-flex;align-items:center;min-height:44px}
.km-head{border-top:1px solid var(--line);padding-top:8px;gap:8px}
.km-namebox{display:flex;align-items:center;gap:8px;flex:1 1 240px;min-width:0}
.km-namebox .km-in{flex:1 1 auto;min-width:0}
.km-head [data-km-act=remove]{margin-left:auto}
.km-picker{border-top:1px solid var(--line);padding-top:8px}
`;
    document.head.appendChild(s);
  }

  const SYM_NAMES = {
    '!': ['exclamation', 'bang'], '@': ['at'], '#': ['hash', 'pound', 'number'], '$': ['dollar'], '%': ['percent'], '^': ['caret'],
    '&': ['ampersand', 'and'], '*': ['asterisk', 'star'], '(': ['open paren', 'bracket'], ')': ['close paren', 'bracket'],
    '-': ['minus', 'hyphen', 'dash'], '_': ['underscore'], '=': ['equals'], '+': ['plus'], '[': ['square bracket', 'open bracket'],
    ']': ['square bracket', 'close bracket'], '{': ['brace', 'curly'], '}': ['brace', 'curly'], '\\': ['backslash'], '|': ['pipe', 'bar'],
    ';': ['semicolon'], ':': ['colon'], "'": ['apostrophe', 'quote'], '"': ['double quote', 'quote'], ',': ['comma'],
    '.': ['period', 'dot', 'full stop'], '/': ['slash'], '?': ['question'], '<': ['less'], '>': ['greater'], '`': ['backtick', 'grave'],
    '~': ['tilde'], '€': ['euro'], '£': ['pound', 'sterling'], '¥': ['yen'], '•': ['bullet'], '°': ['degree'], '©': ['copyright'],
  };
  const TOKEN_NAMES = {
    space: ['space', ['spacebar']], bksp: ['backspace', ['bksp', 'delete', 'erase']], enter: ['enter', ['return', 'newline']],
    shift: ['shift', ['caps']], tools: ['tools', []], sym: ['symbols', ['sym', '123']], ctrl: ['control', ['ctrl']], alt: ['alt', ['option']],
  };
  const OP_WORDS = { mo: ['hold', ['momentary']], tg: ['toggle', []], to: ['go to', ['switch']], osl: ['next key', ['one shot', 'once']] };

  /** Every key the picker can offer for layer `li`: [{v, label, aliases[]}]. Pure: depends only on the draft. */
  function catalog(draft, li) {
    const out = [];
    const add = (v, label, aliases) => out.push({ v, label, aliases: aliases || [] });
    'ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split('').forEach(ch => add(ch, ch));
    '0123456789'.split('').forEach(ch => add(ch, ch));
    SYMBOLS.forEach(ch => { const n = SYM_NAMES[ch] || []; add(ch, n[0] || ch, n.slice(1)); });
    K.TOKENS.forEach(t => { const n = TOKEN_NAMES[t] || [t, []]; add(t, n[0], n[1].concat(n[0] === t ? [] : [t])); });
    Object.keys(K.PUNC_TOKENS).forEach(t => add(t, t + ' key', [t, K.PUNC_TOKENS[t]]));
    add('trans', 'transparent', ['trans', 'inherit']);
    add('none', 'disabled', ['nothing', 'noop']);
    add('', 'no key', ['blank', 'empty', 'gap']);
    const own = draft.layers[li];
    ['mo', 'tg', 'to', 'osl'].forEach(op => {
      draft.layers.forEach((l, i) => {
        if (i === li) return;   // a layer cannot hold, one-shot or "go to" itself
        const name = l.name || l.id;
        add(op + ':' + l.id, OP_WORDS[op][0] + ' ' + name, [op, 'layer', name, l.id].concat(OP_WORDS[op][1]));
      });
    });
    if (li > 0 && own) add('tg:' + own.id, 'exit this layer', ['exit', 'back', 'leave', 'tg']);
    return out;
  }

  /** Search the catalog: exact value/alias matches first, then substring matches in catalog order; at most 40. */
  function searchCatalog(cat, raw) {
    const t = String(raw).trim();
    const q = t.toLowerCase();
    if (!q) return [];
    const exact = [], rest = [];
    cat.forEach(e => {
      const names = [e.label].concat(e.aliases).map(x => String(x).toLowerCase());
      if (e.v.toLowerCase() === q || names.some(n => n === q)) exact.push(e);
      else if (e.v.toLowerCase().includes(q) || names.some(n => n.includes(q))) rest.push(e);
    });
    let out = exact.concat(rest);
    if (Array.from(t).length === 1) {
      const ch = /^[a-z]$/.test(t) ? t.toUpperCase() : t;
      if (K.parseCell(ch)) out = [{ v: ch, label: 'Character ' + ch, aliases: [] }].concat(out.filter(e => e.v !== ch));
    }
    return out.slice(0, 40);
  }

  function clone(o) { return JSON.parse(JSON.stringify(o)); }
  function tx(tag, cls, text) { const e = document.createElement(tag); if (cls) e.className = cls; e.textContent = text == null ? '' : String(text); return e; }
  const LAYER_REF = /^(mo|tg|to|osl):(.*)$/;
  const UNDO_CAP = 50;

  // Edit session: {scope, baseRaw, draft, li, sel, undo[], redo[]}. Memory only; see CONVENTIONS above.
  let session = null;

  /** The shape of the layer ops a cell string denotes, or null. A to:/mo:/osl: of its own layer or an unknown id is repaired to blank by the validator, so it is ignored here too. */
  function swOf(v, L, ids) {
    const a = K.parseCell(v);
    if (!a || a.kind !== 'switch') return null;
    if (!ids.has(a.id) || (a.id === L.id && a.op !== 'tg')) return null;
    return a;
  }
  const layersOf = d => (d && Array.isArray(d.layers) ? d.layers.filter(l => l && typeof l === 'object') : []);
  const rowsOk = l => Array.isArray(l.rows) && l.rows.every(r => Array.isArray(r));

  /**
   * Where is the problem? Re-derives the spot from the validator's error code. Annotation only: it never decides validity.
   * -> {layers:[i], cells:[{li,r,c}], detail, fix} or null.
   */
  function locate(draft, status) {
    if (!draft || !status || status.ok) return null;
    const layers = layersOf(draft), err = status.error;
    const name = i => 'Layer ' + i + ': ';
    if (err === 'no_exit') {
      const ids = new Set(layers.map(l => l.id)), sticky = new Set();
      layers.forEach(l => { if (rowsOk(l)) l.rows.forEach(r => r.forEach(v => { const a = swOf(v, l, ids); if (a && (a.op === 'to' || a.op === 'tg')) sticky.add(a.id); })); });
      for (let i = 1; i < layers.length; i++) {
        const l = layers[i];
        if (!sticky.has(l.id) || !rowsOk(l)) continue;
        const exit = l.rows.some(r => r.some(v => { const a = swOf(v, l, ids); return a && (a.op === 'to' || (a.op === 'tg' && a.id === l.id)); }));
        if (!exit) return { layers: [i], cells: [], detail: 'Layer "' + (l.name || l.id) + '" has no way out.', fix: { kind: 'exit', li: i } };
      }
      return null;
    }
    if (err === 'layer_dup') {
      const seen = {};
      for (let i = 0; i < layers.length; i++) {
        const id = layers[i].id;
        if (typeof id !== 'string') continue;
        if (Object.prototype.hasOwnProperty.call(seen, id)) return { layers: [seen[id], i], cells: [], detail: 'Two layers share the id "' + id + '".', fix: null };
        seen[id] = i;
      }
      return null;
    }
    if (err === 'rows_required') {
      const i = layers.findIndex((l, j) => j > 0 && l.rows == null);
      return i < 0 ? null : { layers: [i], cells: [], detail: name(i) + ERR.rows_required, fix: null };
    }
    if (err === 'rows_shape') {
      const i = layers.findIndex(l => l.rows != null && (!Array.isArray(l.rows) || l.rows.length < 1 || l.rows.length > K.MAX_ROWS ||
        l.rows.some(r => !Array.isArray(r) || r.length < 1 || r.length > K.MAX_COLS)));
      return i < 0 ? null : { layers: [i], cells: [], detail: name(i) + ERR.rows_shape, fix: null };
    }
    if (err === 'layer_id') {
      const i = layers.findIndex(l => typeof l.id !== 'string' || !K.LAYER_ID.test(l.id));
      return i < 0 ? null : { layers: [i], cells: [], detail: name(i) + ERR.layer_id, fix: null };
    }
    if (err === 'layer_name') {
      const i = layers.findIndex(l => typeof l.name === 'string' && l.name.length > K.MAX_LAYER_NAME);
      return i < 0 ? null : { layers: [i], cells: [], detail: name(i) + ERR.layer_name, fix: null };
    }
    if (err === 'base_letters_dup' || err === 'base_letters_missing') {
      const home = layers[0];
      if (!home || !rowsOk(home)) return null;
      const count = {}, at = {};
      home.rows.forEach((r, ri) => r.forEach((v, ci) => {
        const a = K.parseCell(v);
        if (a && a.kind === 'letter') { count[a.ch] = (count[a.ch] || 0) + 1; (at[a.ch] = at[a.ch] || []).push({ li: 0, r: ri, c: ci }); }
      }));
      if (err === 'base_letters_dup') {
        const dups = Object.keys(count).filter(ch => count[ch] > 1).sort();
        if (!dups.length) return null;
        let cells = [];
        dups.forEach(ch => { cells = cells.concat(at[ch]); });
        return { layers: [0], cells, detail: 'Home layer: ' + dups.join(', ') + (dups.length === 1 ? ' appears' : ' appear') + ' twice.', fix: null };
      }
      const missing = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split('').filter(ch => !count[ch]);
      if (!missing.length) return null;
      return { layers: [0], cells: [], detail: 'Home layer: every letter A-Z must appear once. Missing: ' + missing.join(' ') + '.', fix: null };
    }
    return null;
  }

  /** Ids of the layers reachable from layer 0 by following mo/tg/to/osl keys through layers that have rows. A live-keyboard home leads nowhere. */
  function reach(draft) {
    const layers = layersOf(draft), out = new Set();
    if (!layers.length) return out;
    const ids = new Set(layers.map(l => l.id)), byId = {};
    layers.forEach(l => { if (!Object.prototype.hasOwnProperty.call(byId, l.id)) byId[l.id] = l; });
    const todo = [layers[0]];
    out.add(layers[0].id);
    while (todo.length) {
      const l = todo.pop();
      if (!rowsOk(l)) continue;
      l.rows.forEach(r => r.forEach(v => {
        const a = swOf(v, l, ids);
        if (a && !out.has(a.id)) { out.add(a.id); todo.push(byId[a.id]); }
      }));
    }
    return out;
  }

  /** The example: a home grid with a hold key to Fn, so nothing is unreachable. (keymap.js starter() is the live-home variant.) */
  function starterDraft() {
    const row = s => s.split('');
    return {
      schema: K.SCHEMA,
      name: '',
      layers: [
        { id: 'base', name: 'Base', rows: [row('QWERTYUIOP'), row('ASDFGHJKL'), row('ZXCVBNM').concat(['mo:fn'])] },
        { id: 'fn', name: 'Fn', rows: [
          row('1234567890'),
          ['!', '@', '#', '$', '%', '^', '&', '*', '(', ')'],
          ['trans', 'trans', 'trans', 'trans', 'trans', 'trans', 'trans', 'trans', 'tg:fn', 'bksp'],
        ] },
      ],
    };
  }

  function build(h) {
    injectStyles();
    const { el, section, val, setVal, showToast } = h;
    const scope = String(h.scope || '');

    function loadDraft() {
      const raw = String(val('keymap_v1') || '');
      if (!raw) return null;
      const r = K.parse(raw);
      return r.ok ? JSON.parse(r.canonical) : null;
    }

    const rawNow = String(val('keymap_v1') || '');
    if (session && session.scope === scope && session.baseRaw === rawNow) {
      if (session.draft) session.li = Math.max(0, Math.min(session.li, session.draft.layers.length - 1)); else session.li = 0;
    } else {
      session = { scope, baseRaw: rawNow, draft: loadDraft(), li: 0, sel: null, undo: [], redo: [], advance: true, palTab: 'basic', layerOp: 'mo', mode: null };
    }
    const S = session;
    if (S.mode === undefined) S.mode = null;
    if (!S.palTab) S.palTab = 'basic';
    if (!S.layerOp) S.layerOp = 'mo';
    let addOpen = false, menuOpen = false, advOpen = false;   // inline rows; build-level so they survive paint()
    let idErr = null;   // {layerId, msg, value} for the Layer id field
    let qv = '';   // search query; kept here so a repaint restores it
    let pk = null;   // {results, tabs, panel} of the current picker
    let status = S.draft ? K.validate(S.draft) : null;   // last validate() result

    const root = el('div', 'km-root');
    const hostTop = el('div');
    const statusBar = el('div', 'km-statusbar');
    const hostMain = el('div');

    // Persistent status bar: created once, never recreated, so screen readers keep one live region.
    const statusEl = tx('div', 'km-status', '');
    statusEl.setAttribute('data-km', 'status');
    statusEl.setAttribute('role', 'status');
    statusEl.setAttribute('aria-live', 'polite');
    statusEl.setAttribute('aria-atomic', 'true');
    // Persistent polite regions (never recreated, text written only when it changes) for the copy/swap mode and the search result count.
    const mkLive = name => {
      const d = tx('div', '', ''); d.setAttribute('data-km', name);
      d.setAttribute('role', 'status'); d.setAttribute('aria-live', 'polite'); d.setAttribute('aria-atomic', 'true');
      d.style.cssText = 'position:absolute;width:1px;height:1px;overflow:hidden;clip:rect(0 0 0 0);white-space:nowrap';
      return d;
    };
    const modeLive = mkLive('mode-live'), resLive = mkLive('results-live');
    const setLive = (node, txt) => { if (node.textContent !== txt) node.textContent = txt; };
    const mkAct = (txt, act, fk) => {
      const b = tx('button', 'btn small', txt); b.type = 'button';
      b.setAttribute('data-km-act', act); b.setAttribute('data-fk', fk);
      return b;
    };
    const undoBtn = mkAct('Undo', 'undo', 'act:undo');
    const redoBtn = mkAct('Redo', 'redo', 'act:redo');
    const revertBtn = mkAct('Revert', 'revert', 'act:revert');
    revertBtn.setAttribute('aria-label', 'Revert to the last saved keymap');
    undoBtn.addEventListener('click', () => travel(S.undo, S.redo));
    redoBtn.addEventListener('click', () => travel(S.redo, S.undo));
    revertBtn.addEventListener('click', () => commit('Revert', () => { S.draft = loadDraft(); S.li = 0; S.sel = null; S.mode = null; }, { structural: true }));
    const showBtn = mkAct('Show', 'show', 'act:show');
    showBtn.setAttribute('aria-label', 'Show the problem');
    const exitBtn = mkAct('Add exit key', 'fix-exit', 'act:fix-exit');
    const onBtn = mkAct('Turn layers on', 'turnon', 'act:turnon');
    showBtn.addEventListener('click', showProblem);
    exitBtn.addEventListener('click', fixExit);
    onBtn.addEventListener('click', () => { setVal('keymap_on', true); paint('act:on'); });
    statusBar.appendChild(statusEl); statusBar.appendChild(showBtn); statusBar.appendChild(exitBtn); statusBar.appendChild(onBtn); statusBar.appendChild(undoBtn); statusBar.appendChild(redoBtn); statusBar.appendChild(revertBtn);
    root.appendChild(modeLive); root.appendChild(resLive); root.appendChild(hostTop); root.appendChild(statusBar); root.appendChild(hostMain);

    // Keep keyboard focus clear of the docked phone sheet: controls outside it scroll above it.
    root.addEventListener('focusin', e => {
      const t = e.target;
      if (!t || !t.scrollIntoView || t.closest('.km-picker, .km-cell')) return;
      const sheet = root.querySelector('.km-picker.open');
      if (!sheet || getComputedStyle(sheet).position !== 'sticky') return;
      const top = sheet.getBoundingClientRect().top;
      if (t.getBoundingClientRect().bottom > top) t.scrollIntoView({ block: 'nearest' });
    });

    root.addEventListener('keydown', e => {
      if (!(e.ctrlKey || e.metaKey) || e.altKey) return;
      const t = e.target && e.target.tagName;
      if (t === 'INPUT' || t === 'TEXTAREA' || t === 'SELECT') return;
      const k = String(e.key).toLowerCase();
      if (k === 'z' && !e.shiftKey) { e.preventDefault(); travel(S.undo, S.redo); }
      else if ((k === 'z' && e.shiftKey) || (k === 'y' && e.ctrlKey)) { e.preventDefault(); travel(S.redo, S.undo); }
    });

    function persist() {
      const prev = status;
      S.repaired = null;   // any edit, undo or redo retires the import's repair highlights
      if (!S.draft) { setVal('keymap_v1', ''); status = null; }
      else {
        status = K.validate(S.draft);
        if (status.ok) setVal('keymap_v1', status.canonical);
      }
      S.baseRaw = String(val('keymap_v1') || '');
      // The not-saved reason is announced by the persistent status region; no toast on top of it.
    }

    /** After a structural change, take the validated, repaired form back as the draft (drops dangling references). */
    function normalize() {
      persist();
      if (status && status.ok) { S.draft = JSON.parse(status.canonical); if (S.li >= S.draft.layers.length) S.li = S.draft.layers.length - 1; }
    }

    /** `on` (the keymap switch) is recorded only for steps that change it (Remove keymap); other steps leave it alone. */
    function snapshot(label, withOn) {
      const s = { label, draft: S.draft ? clone(S.draft) : null, li: S.li, sel: S.sel && { r: S.sel.r, c: S.sel.c } };
      if (withOn) s.on = !!val('keymap_on');
      return s;
    }
    function pushUndo(label, withOn) {
      S.undo.push(snapshot(label, withOn));
      if (S.undo.length > UNDO_CAP) S.undo.shift();
      S.redo = [];
    }
    /** The one edit pipeline: snapshot, mutate, validate/persist (or normalize), repaint. */
    function commit(label, fn, opts) {
      pushUndo(label, opts && opts.withOn);
      fn();
      if (opts && opts.structural) normalize(); else persist();
      paint(opts && opts.focus ? opts.focus() : undefined);
    }
    function travel(from, to) {
      if (!from.length) return;
      const snap = from.pop();
      to.push(snapshot(snap.label, 'on' in snap));
      S.draft = snap.draft ? clone(snap.draft) : null;
      S.li = S.draft ? Math.max(0, Math.min(snap.li, S.draft.layers.length - 1)) : 0;
      S.sel = null; S.mode = null;
      if (S.draft && snap.sel && S.draft.layers[S.li].rows) {
        const rows = S.draft.layers[S.li].rows;
        if (snap.sel.r < rows.length) S.sel = { r: snap.sel.r, c: snap.sel.c };
      }
      if ('on' in snap && !!val('keymap_on') !== snap.on) setVal('keymap_on', snap.on);
      persist();
      paint();
    }
    /** One undo snapshot per typing burst: the first `input` after each focus. */
    function typing(inp, label, apply, after) {
      let armed = true;
      inp.addEventListener('focus', () => { armed = true; });
      inp.addEventListener('input', () => {
        if (armed) { armed = false; pushUndo(label); }
        apply(inp.value); persist(); paintStatusOnly(); if (after) after();
      });
    }

    const layer = () => S.draft.layers[S.li];
    const newRow = (len, fill) => new Array(len).fill(fill);
    const homeRows = () => S.draft && S.draft.layers[0].rows;
    /** The live board as explicit rows: the user's own keyboard layout (QWERTZ, Dvorak, ...), QWERTY if unknown. */
    const liveHomeRows = () => (ADV ? ADV.liveRows(String(val('layout') || 'qwerty')) : clone(QWERTY));
    const fillFor = () => (S.li === 0 ? '' : (homeRows() ? 'trans' : 'none'));
    const layerLabel = id => { const l = S.draft.layers.find(x => x.id === id); return l ? (l.name || l.id) : id; };
    const TOKEN_LEGEND = { bksp: ['⌫', 'backspace'], enter: ['⏎', 'enter'], shift: ['⇧', 'shift'], space: ['␣', 'space'], tools: ['tools', 'tools'], sym: ['sym', 'symbols'], ctrl: ['ctrl', 'control'], alt: ['alt', 'alt'] };
    const OP_CAP = { mo: 'hold', tg: 'toggle', to: 'go to', osl: 'once' };
    /** What a key looks like and says: {cap, main, cls, words}. `trans` looks at the home layer like K.resolve does. */
    function legend(v, li, r, c) {
      if (v === '') return { cap: '', main: '', cls: 'blank', words: 'no key' };
      if (v === 'none') return { cap: '', main: '✕', cls: 'none', words: 'disabled key' };
      if (v === 'trans') {
        const hr = homeRows();
        const h = li > 0 && hr && hr[r] && c < hr[r].length ? hr[r][c] : '';
        if (h !== '' && h !== 'trans') {
          const hl = legend(h, 0, r, c);
          return { cap: '▽', main: hl.main, lay: hl.lay, cls: 'trans inh', words: 'transparent, uses ' + hl.words + ' from home' };
        }
        return { cap: '', main: '▽', cls: 'trans dead', words: 'transparent, nothing here' };
      }
      const m = LAYER_REF.exec(v);
      if (m) {
        const lab = layerLabel(m[2]);
        const own = S.draft.layers[li] && S.draft.layers[li].id === m[2];
        if (m[1] === 'tg' && own) return { cap: 'exit', main: '↩', cls: 'layer', words: 'exit this layer' };
        const words = m[1] === 'osl' ? lab + ' for the next key' : OP_CAP[m[1]] + ' ' + lab;
        const ix = S.draft.layers.findIndex(x => x.id === m[2]);
        return { cap: OP_CAP[m[1]], main: (ix >= 0 ? ix + ' ' : '') + lab, lay: true, cls: 'layer', words };
      }
      if (TOKEN_LEGEND[v]) return { cap: '', main: TOKEN_LEGEND[v][0], cls: 'tok', words: TOKEN_LEGEND[v][1] };
      if (Object.prototype.hasOwnProperty.call(K.PUNC_TOKENS, v)) return { cap: '', main: K.PUNC_TOKENS[v], cls: 'tok', words: v };
      return { cap: '', main: v, cls: '', words: v };
    }

    const curLoc = () => (S.draft && status && !status.ok ? locate(S.draft, status) : null);
    function showProblem() {
      const loc = curLoc();
      if (!loc || !loc.layers.length) return;
      const li = loc.layers[0], L = S.draft.layers[li];
      addOpen = false; menuOpen = false;
      S.li = li; S.sel = null; S.mode = null;
      let fk = 'chip:' + li;
      if (L && L.rows) {
        const hit = loc.cells.find(x => x.li === li);
        const r0 = L.rows.findIndex(r => r.length);
        const t = hit ? { r: hit.r, c: hit.c } : (r0 >= 0 ? { r: r0, c: 0 } : null);
        if (t) { S.sel = t; fk = 'cell:' + t.r + ':' + t.c; }
      }
      paint(fk);
    }
    function fixExit() {
      const loc = curLoc();
      if (!loc || !loc.fix || loc.fix.kind !== 'exit') return;
      const li = loc.fix.li, L = S.draft.layers[li];
      if (!L || !L.rows) return;
      commit('Add exit key', () => {
        const ri = L.rows.length - 1, row = L.rows[ri];
        let ci = -1;
        for (let i = row.length - 1; i >= 0; i--) if (row[i] === 'trans' || row[i] === 'none' || row[i] === '') { ci = i; break; }
        if (ci < 0 && row.length < K.MAX_COLS) { row.push(''); ci = row.length - 1; }
        if (ci < 0) ci = row.length - 1;
        row[ci] = 'tg:' + L.id;
        S.li = li; S.sel = { r: ri, c: ci }; S.mode = null;
      }, { focus: () => 'cell:' + S.sel.r + ':' + S.sel.c });
    }
    function addHoldKey(id) {
      const hr = homeRows();
      if (!hr) return;
      const ri = hr.length - 1, row = hr[ri];
      let ci = row.findIndex(v => v === '' || v === 'none');
      if (ci < 0 && row.length >= K.MAX_COLS) { showToast('No free key on the last home row.', 'err'); return; }
      commit('Add hold key', () => {
        if (ci < 0) { row.push(''); ci = row.length - 1; }
        row[ci] = 'mo:' + id;
      }, { focus: () => 'act:fix-reach' });
    }
    const byKey = key => Array.prototype.find.call(root.querySelectorAll('[data-fk]'), e => e.getAttribute('data-fk') === key && !e.disabled && e.offsetParent !== null);
    /** Rebuild the panel. Focus is restored by data-fk: to focusKey if given, else to where it was. Never pulls focus in from outside. */
    function paint(focusKey) {
      const ae = document.activeElement;
      const inside = !!(ae && ae !== root && root.contains(ae));
      const was = inside ? ae.getAttribute('data-fk') : null;
      let caret = null;
      if (inside && typeof ae.selectionStart === 'number') { try { caret = [ae.selectionStart, ae.selectionEnd]; } catch (e) { /* not a text input */ } }
      checkMode();
      const free = !ae || ae === document.body;   // nothing focused (e.g. a browser that does not focus buttons on click)
      const oldStrip = hostTop.querySelector('.km-chips');
      const stripX = oldStrip ? oldStrip.scrollLeft : 0;
      hostTop.innerHTML = '';
      hostMain.innerHTML = '';
      hostTop.appendChild(paintTop());
      if (S.draft) {
        hostTop.appendChild(paintChips());
        hostMain.appendChild(paintLayer());
        // The strip scrolls sideways on phones: keep its position across repaints, then reveal the active chip.
        const strip = hostTop.querySelector('.km-chips');
        if (strip) {
          strip.scrollLeft = stripX;
          const cur = strip.querySelector('.km-chip.on, .km-chip[aria-expanded="true"]');
          if (cur) {
            const sr = strip.getBoundingClientRect(), cr = cur.getBoundingClientRect();
            if (cr.left < sr.left) strip.scrollLeft += cr.left - sr.left - 6;
            else if (cr.right > sr.right) strip.scrollLeft += cr.right - sr.right + 6;
          }
        }
      }
      paintStatusOnly();
      if (S.draft && selCell()) {
        const sc = root.querySelector('[data-fk="cell:' + S.sel.r + ':' + S.sel.c + '"]');
        if (sc && sc.scrollIntoView) sc.scrollIntoView({ block: 'nearest', inline: 'nearest' });
      }
      if (!inside && !(free && focusKey)) return;
      const t = (focusKey && byKey(focusKey)) || (was && byKey(was)) ||
        (S.draft && selCell() && byKey('cell:' + S.sel.r + ':' + S.sel.c)) || (S.draft && byKey('chip:' + S.li)) || (S.draft && byKey('act:undo')) || byKey('act:example');
      if (!t) return;
      t.focus({ preventScroll: true });
      if (caret && t.getAttribute('data-fk') === was) { try { t.setSelectionRange(caret[0], caret[1]); } catch (e) { /* ignore */ } }
    }
    /** Drop a copy/swap mode that can no longer apply (no keymap, or the swap source is gone). */
    function checkMode() {
      const M = S.mode;
      if (!M) return;
      if (!S.draft) { S.mode = null; return; }
      if (M.kind === 'paste') {
        const m = LAYER_REF.exec(M.value);
        if (m && !S.draft.layers.some(x => x.id === m[2])) S.mode = null;   // its layer was deleted
      } else if (M.kind === 'swap') {
        const f = M.from, L = S.draft.layers[f.li];
        if (!L || L.id !== f.id || !L.rows || !L.rows[f.r] || f.c >= L.rows[f.r].length) S.mode = null;
      }
    }
    const modeWords = (v, f) => (v === 'trans' ? 'transparent' : legend(v, f ? f.li : S.li, f ? f.r : -1, f ? f.c : -1).words);
    function paintModeBar() {
      const M = S.mode, paste = M.kind === 'paste';
      const bar = el('div', 'km-mode');
      bar.setAttribute('data-km', 'mode');
      const w = paste ? modeWords(M.value) : modeWords(S.draft.layers[M.from.li].rows[M.from.r][M.from.c], M.from);
      const msg = paste ? 'Pasting ' + w + ': tap keys.' : 'Swapping ' + w + ': tap the other key.';
      bar.appendChild(tx('span', '', msg));
      setLive(modeLive, msg);
      const d = tx('button', 'btn small', 'Done'); d.type = 'button';
      d.setAttribute('data-km-act', 'done'); d.setAttribute('data-fk', 'act:done');
      d.setAttribute('aria-label', paste ? 'Stop pasting' : 'Cancel swap');
      d.addEventListener('click', () => { S.mode = null; paint(); });
      bar.appendChild(d);
      return bar;
    }
    /** A cell (or an add-key slot, append=true) was activated while a mode is active. */
    function modeActivate(r, c, append) {
      const M = S.mode, L = layer(), fk = () => 'cell:' + S.sel.r + ':' + S.sel.c;
      if (M.kind === 'swap' && !append && M.from.li === S.li && M.from.r === r && M.from.c === c) {
        S.mode = null; S.sel = { r, c }; paint('cell:' + r + ':' + c); return;
      }
      // A layer op the target layer cannot hold (unknown id, or itself unless tg) would be dropped on reload: refuse it.
      const fits = (v, li) => {
        const m = LAYER_REF.exec(v);
        if (!m) return true;
        const t = S.draft.layers.find(x => x.id === m[2]);
        return !!t && !(S.draft.layers[li].id === m[2] && m[1] !== 'tg');
      };
      const there = append ? fillFor() : L.rows[r][c];
      const ok = M.kind === 'paste' ? fits(M.value, S.li)
        : fits(S.draft.layers[M.from.li].rows[M.from.r][M.from.c], S.li) && fits(there, M.from.li);
      if (!ok) { showToast('That key cannot go on this layer.', 'err'); return; }
      commit(M.kind === 'paste' ? 'Paste key' : 'Swap keys', () => {
        if (append) { L.rows[r].push(fillFor()); c = L.rows[r].length - 1; }
        if (M.kind === 'paste') L.rows[r][c] = M.value;
        else {
          const src = S.draft.layers[M.from.li].rows;
          const a = src[M.from.r][M.from.c];
          src[M.from.r][M.from.c] = L.rows[r][c]; L.rows[r][c] = a;
          S.mode = null;
        }
        S.sel = { r, c };
      }, { focus: fk });
    }
    /** The selection if it points at an existing cell of the current layer, else null. */
    function selCell() {
      const L = S.draft && layer();
      if (!S.sel || !L || !L.rows) return null;
      const row = L.rows[S.sel.r];
      return row && S.sel.c < row.length ? S.sel : null;
    }

    function paintTop() {
      const box = el('div');
      if (!S.draft) {
        box.appendChild(el('p', 'field-note', 'No keymap yet. Start from an example or import one.'));
        const b = el('button', 'btn primary', 'Start from an example');
        b.type = 'button'; b.setAttribute('data-km-act', 'example'); b.setAttribute('data-fk', 'act:example');
        b.addEventListener('click', () => commit('New keymap', () => { S.draft = starterDraft(); S.li = 0; S.sel = null; }, { structural: true }));
        const lv = el('button', 'btn', 'Keep my live keyboard');
        lv.type = 'button'; lv.setAttribute('data-km-act', 'start-live'); lv.setAttribute('data-fk', 'act:start-live');
        lv.addEventListener('click', () => commit('New keymap', () => { S.draft = clone(K.starter()); S.li = 0; S.sel = null; }, { structural: true }));
        const imp = importButton();
        const bar = el('div', 'km-bar'); bar.appendChild(b); bar.appendChild(lv); bar.appendChild(imp.btn); bar.appendChild(imp.input);
        box.appendChild(bar);
        return box;
      }
      const bar = el('div', 'km-bar km-head');
      const sw = el('label', 'switch');
      const input = document.createElement('input'); input.type = 'checkbox'; input.checked = !!val('keymap_on'); input.id = 'km-on';
      input.setAttribute('aria-label', 'Use layers on the keyboard'); input.title = 'On the phone: Settings > Keys & Layout > Layers keymap';
      input.setAttribute('data-fk', 'act:on');
      const track = el('span', 'track'); track.appendChild(el('span', 'knob'));
      sw.appendChild(input); sw.appendChild(track);
      input.addEventListener('change', () => setVal('keymap_on', input.checked));
      bar.appendChild(sw);
      const onLbl = tx('label', 'field-note', 'Use layers on the keyboard'); onLbl.htmlFor = 'km-on';
      bar.appendChild(onLbl);
      const nmLbl = tx('label', 'km-lbl', 'Keymap name'); nmLbl.htmlFor = 'km-name';
      const nm = document.createElement('input'); nm.type = 'text'; nm.className = 'km-in'; nm.id = 'km-name'; nm.placeholder = 'Keymap name'; nm.maxLength = 40;
      nm.setAttribute('data-fk', 'in:name');
      nm.value = S.draft.name || '';
      typing(nm, 'Rename keymap', v => { S.draft.name = v; });
      const nbox = el('div', 'km-namebox'); nbox.appendChild(nmLbl); nbox.appendChild(nm); bar.appendChild(nbox);
      const exp = el('button', 'btn small', 'Export'); exp.type = 'button';
      exp.setAttribute('aria-label', 'Export keymap file');
      exp.setAttribute('data-km-act', 'export'); exp.setAttribute('data-fk', 'act:export');
      exp.addEventListener('click', exportFile);
      bar.appendChild(exp);
      const imp = importButton();
      bar.appendChild(imp.btn); bar.appendChild(imp.input);
      const del = el('button', 'btn small danger', 'Remove keymap'); del.type = 'button';
      del.setAttribute('data-km-act', 'remove'); del.setAttribute('data-fk', 'act:remove');
      del.addEventListener('click', () => {
        if (!confirm('Remove the keymap from this profile?')) return;
        commit('Remove keymap', () => { S.draft = null; S.sel = null; S.mode = null; S.li = 0; setVal('keymap_on', false); }, { withOn: true });
      });
      bar.appendChild(del);
      box.appendChild(bar);
      return box;
    }

    /** Cells the importer blanked: raw file vs canonical form, cell by cell. Annotation only. -> [{li,r,c,was,where}] */
    function importRepairs(text, canonical) {
      const out = [];
      try {
        const raw = JSON.parse(text), canon = JSON.parse(canonical);
        const rl = layersOf(raw), cl = layersOf(canon);
        cl.forEach((cLayer, li) => {
          const byId = rl.find(x => x.id === cLayer.id), rLayer = byId || rl[li];
          if (!rLayer || !rowsOk(rLayer) || !rowsOk(cLayer)) return;
          cLayer.rows.forEach((row, r) => row.forEach((v, c) => {
            const was = rLayer.rows[r] && rLayer.rows[r][c];
            if (v === '' && was !== '' && was != null) out.push({ li, r, c, was: typeof was === 'string' ? was : JSON.stringify(was), where: (cLayer.name || cLayer.id) + ' row ' + (r + 1) + ' key ' + (c + 1) });
          }));
        });
      } catch (e) { /* the validator already accepted it; nothing to annotate */ }
      return out;
    }

    function importButton() {
      const input = document.createElement('input'); input.type = 'file'; input.accept = '.json,application/json'; input.style.display = 'none';
      input.setAttribute('aria-label', 'Keymap file'); input.setAttribute('data-km', 'importfile');
      const btn = el('button', 'btn small', 'Import'); btn.type = 'button'; btn.setAttribute('aria-label', 'Import keymap file');
      btn.setAttribute('data-km-act', 'import'); btn.setAttribute('data-fk', 'act:import');
      btn.addEventListener('click', () => input.click());
      input.addEventListener('change', () => {
        const f = input.files && input.files[0]; if (!f) return;
        const rd = new FileReader();
        rd.onload = () => {
          const r = K.parse(String(rd.result || ''));
          if (!r.ok) { showToast('Not imported: ' + (ERR[r.error] || r.error), 'err'); return; }
          const fixed = importRepairs(String(rd.result || ''), r.canonical);
          commit('Import', () => { S.draft = JSON.parse(r.canonical); S.li = 0; S.sel = null; S.mode = null; }, { structural: true });
          if (fixed.length) {
            S.repaired = fixed; S.li = fixed[0].li; S.sel = { r: fixed[0].r, c: fixed[0].c };
            paint();
          }
          showToast('Keymap imported' + (r.repairs ? ' (' + r.repairs + ' unusable key' + (r.repairs === 1 ? '' : 's') + ' blanked)' : '') + '.', 'ok');
        };
        rd.readAsText(f);
        input.value = '';
      });
      return { btn, input };
    }

    function exportFile() {
      const r = K.validate(S.draft);
      if (!r.ok) { showToast('Fix the keymap first: ' + (ERR[r.error] || r.error), 'err'); return; }
      const blob = new Blob([r.canonical], { type: 'application/json' });
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = ((S.draft.name || 'keymap').replace(/[^A-Za-z0-9_-]+/g, '-').replace(/^-+|-+$/g, '') || 'keymap') + '.cpkeymap.json';
      document.body.appendChild(a); a.click(); a.remove();
      setTimeout(() => URL.revokeObjectURL(a.href), 1000);
    }

    const labelOf = l => l.name || l.id;
    /** Chip content: home = "⌂ label", others = "<index> label". Used by paint and by in-place updates while typing. */
    function fillChip(b, i, l) {
      b.textContent = '';
      if (i === 0) b.appendChild(document.createTextNode('⌂ ' + labelOf(l)));
      else { b.appendChild(tx('span', 'km-n', i)); b.appendChild(document.createTextNode(' ' + labelOf(l))); }
      if (b.classList.contains('err')) { const bang = tx('span', 'km-bang', ' !'); bang.setAttribute('aria-hidden', 'true'); b.appendChild(bang); }
      b.setAttribute('aria-label', (i === 0 ? 'Layer 0: ' + labelOf(l) + ', home layer' : 'Layer ' + i + ': ' + labelOf(l)) +
        (b.classList.contains('err') ? ', has a problem' : '') + (b.classList.contains('warn') ? ', no key leads here' : ''));
    }
    const menuBtn = (txt, act, fk, fn, dis, cls) => {
      const b = tx('button', 'btn small' + (cls ? ' ' + cls : ''), txt); b.type = 'button'; b.disabled = !!dis;
      b.setAttribute('data-km-act', act); b.setAttribute('data-fk', fk);
      b.addEventListener('click', fn);
      return b;
    };
    function closeRow(which) {
      if (which === 'add') { addOpen = false; paint('chip:add'); }
      else { menuOpen = false; paint('act:layermenu'); }
    }
    const escKey = which => e => { if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); closeRow(which); } };

    function paintChips() {
      const box = el('div');
      const wrap = el('div', 'km-chips');
      wrap.setAttribute('role', 'group'); wrap.setAttribute('aria-label', 'Layers');
      const n = S.draft.layers.length, full = n >= K.MAX_LAYERS;
      const loc = curLoc(), rch = reach(S.draft);
      S.draft.layers.forEach((l, i) => {
        const bad = !!(loc && loc.layers.indexOf(i) >= 0), unr = i > 0 && !rch.has(l.id);
        const b = tx('button', 'km-chip' + (i === S.li ? ' on' : '') + (bad ? ' err' : '') + (unr ? ' warn' : ''), '');
        b.type = 'button'; fillChip(b, i, l);
        b.setAttribute('data-km', 'chip'); b.setAttribute('data-i', String(i)); b.setAttribute('data-fk', 'chip:' + i);
        if (i === S.li) b.setAttribute('aria-current', 'true');
        b.addEventListener('click', () => { S.li = i; S.sel = null; addOpen = false; menuOpen = false; paint('chip:' + i); });
        const lit = on => root.querySelectorAll('.km-cell').forEach(cell => {
          const m = LAYER_REF.exec(cell.getAttribute('data-v') || '');
          cell.classList.toggle('to-here', !!(on && m && m[2] === l.id));
        });
        b.addEventListener('mouseenter', () => lit(true)); b.addEventListener('focus', () => lit(true));
        b.addEventListener('mouseleave', () => lit(false)); b.addEventListener('blur', () => lit(false));
        wrap.appendChild(b);
      });
      const open = addOpen && !full;
      const add = tx('button', 'km-chip', '+ Layer'); add.type = 'button'; add.disabled = full;
      add.setAttribute('data-km', 'addlayer'); add.setAttribute('data-fk', 'chip:add');
      add.setAttribute('aria-label', 'Add a layer'); add.setAttribute('aria-expanded', open ? 'true' : 'false');
      add.addEventListener('click', () => { addOpen = !addOpen; if (addOpen) menuOpen = false; paint('chip:add'); });
      if (open) add.addEventListener('keydown', escKey('add'));
      wrap.appendChild(add);
      wrap.appendChild(tx('span', 'km-count', n + ' of ' + K.MAX_LAYERS));
      box.appendChild(wrap);
      if (open) box.appendChild(paintAddMenu());
      return box;
    }

    function paintAddMenu() {
      const m = el('div', 'km-menu');
      m.setAttribute('data-km', 'addmenu'); m.setAttribute('role', 'group'); m.setAttribute('aria-label', 'New layer');
      const cur = layer();
      m.appendChild(menuBtn('Blank', 'add-blank', 'add:blank', () => addLayer('blank')));
      m.appendChild(menuBtn('Copy of ' + labelOf(cur), 'add-copy', 'add:copy', () => addLayer('copy'), cur.rows === null));
      m.appendChild(menuBtn('Numbers & symbols', 'add-numbers', 'add:numbers', () => addLayer('numbers')));
      m.addEventListener('keydown', escKey('add'));
      return m;
    }

    const nonHomeFill = () => (homeRows() ? 'trans' : 'none');
    function newLayerId() {
      let n = S.draft.layers.length, id;
      do { id = 'layer' + n++; } while (S.draft.layers.some(l => l.id === id));
      return id;
    }
    /** Add a layer: 'blank' (end), 'copy' (right after the current one; also Duplicate) or 'numbers' (end). */
    function addLayer(kind) {
      if (S.draft.layers.length >= K.MAX_LAYERS) return;
      const src = layer();
      if (kind === 'copy' && !src.rows) return;
      addOpen = false; menuOpen = false;
      commit(kind === 'copy' ? 'Duplicate layer' : 'Add layer', () => {
        const id = newLayerId();
        const hr = homeRows();
        let L, at = S.draft.layers.length;
        if (kind === 'copy') {
          const rows = clone(src.rows).map(r => r.map(v => (v === 'tg:' + src.id ? 'tg:' + id : v)));
          L = { id, name: (labelOf(src) + ' copy').slice(0, 24), rows };
          at = S.li + 1;
        } else if (kind === 'numbers') {
          const f = nonHomeFill();
          L = { id, name: 'Numbers', rows: [
            '1234567890'.split(''),
            '!@#$%^&*()'.split(''),
            [f, f, f, f, f, f, f, f, 'tg:' + id, 'bksp'],
          ] };
        } else {
          const shape = hr ? hr.map(r => r.length) : [10, 10, 10];
          L = { id, name: 'Layer ' + at, rows: shape.map(n => newRow(n, nonHomeFill())) };
        }
        S.draft.layers.splice(at, 0, L);
        S.li = at; S.sel = null;
      }, { structural: true, focus: () => 'chip:' + S.li });
    }

    function moveLayer(dir) {
      menuOpen = false;
      commit('Move layer', () => {
        const a = S.draft.layers, i = S.li, j = i + dir;
        const t = a[i]; a[i] = a[j]; a[j] = t;
        S.li = j;
      }, { structural: true, focus: () => 'chip:' + S.li });
    }

    function clearLayer() {
      menuOpen = false;
      commit('Clear layer', () => {
        const f = fillFor();
        layer().rows = layer().rows.map(r => r.map(() => f));
        S.sel = null;
      }, { structural: true, focus: () => 'act:layermenu' });
    }

    function deleteLayer() {
      const L = layer();
      const id = L.id, label = L.name || L.id;
      let n = 0;
      menuOpen = false;
      commit('Delete layer', () => {
        // Keys that pointed at this layer become inert ('none') rather than blank, so the grid keeps its shape.
        S.draft.layers.forEach((l, i) => {
          if (i === S.li || !l.rows) return;
          l.rows = l.rows.map(r => r.map(v => { const m = LAYER_REF.exec(v); if (m && m[2] === id) { n++; return 'none'; } return v; }));
        });
        S.draft.layers.splice(S.li, 1); S.li = Math.max(0, S.li - 1); S.sel = null;
      }, { structural: true, focus: () => 'chip:' + S.li });
      showToast('Layer "' + label + '" deleted' + (n ? '. ' + n + ' key' + (n === 1 ? '' : 's') + ' pointed at it' : '') + '. Undo restores it.', 'ok');
    }

    /** The "Layer ⋯" action row. */
    function paintLayerMenu(L) {
      const m = el('div', 'km-menu');
      m.setAttribute('data-km', 'layermenu'); m.setAttribute('role', 'group'); m.setAttribute('aria-label', 'Layer actions');
      const n = S.draft.layers.length, live = L.rows === null;
      m.appendChild(menuBtn('Duplicate', 'dup', 'lm:dup', () => addLayer('copy'), n >= K.MAX_LAYERS || live));
      m.appendChild(menuBtn('Move left', 'left', 'lm:left', () => moveLayer(-1), S.li <= 1));
      m.appendChild(menuBtn('Move right', 'right', 'lm:right', () => moveLayer(1), S.li === 0 || S.li >= n - 1));
      const cl = menuBtn('Clear', 'clear', 'lm:clear', clearLayer, live);
      cl.setAttribute('aria-label', 'Clear all keys on this layer');
      m.appendChild(cl);
      if (S.li > 0) m.appendChild(menuBtn('Delete', 'delete', 'lm:delete', deleteLayer, false, 'danger'));
      if (S.li === 0 && !live) {
        m.appendChild(menuBtn('Use the live keyboard', 'livehome', 'lm:livehome',
          () => { menuOpen = false; commit('Use the live keyboard', () => { L.rows = null; S.sel = null; }, { structural: true, focus: () => 'act:layermenu' }); }));
      }
      const det = document.createElement('details'); det.className = 'km-adv'; det.open = advOpen || !!(idErr && idErr.layerId === L.id);
      det.addEventListener('toggle', () => { advOpen = det.open; });
      det.appendChild(tx('summary', '', 'Advanced'));
      const row = el('div', 'km-row');
      const lbl = tx('label', 'km-lbl', 'Layer id'); lbl.htmlFor = 'km-layer-id';
      const idIn = document.createElement('input'); idIn.type = 'text'; idIn.className = 'km-in'; idIn.id = 'km-layer-id'; idIn.maxLength = 16;
      idIn.setAttribute('data-fk', 'in:id');
      const bad = idErr && idErr.layerId === L.id ? idErr : null;
      idIn.value = bad ? bad.value : L.id;
      row.appendChild(lbl); row.appendChild(idIn);
      if (bad) {
        idIn.setAttribute('aria-invalid', 'true'); idIn.setAttribute('aria-describedby', 'km-id-err');
        const er = tx('p', 'km-err', bad.msg); er.id = 'km-id-err'; row.appendChild(er);
      }
      idIn.addEventListener('change', () => {
        // Defer: rebuilding the DOM during the blur would detach the Tab target and drop focus to BODY.
        const v = idIn.value;
        requestAnimationFrame(() => renameLayer(v));
      });
      det.appendChild(row);
      m.appendChild(det);
      m.addEventListener('keydown', escKey('menu'));
      return m;
    }

    function paintLayer() {
      const box = el('div');
      const L = layer();

      // name + layer actions
      const meta = el('div', 'km-bar');
      const nmLbl = tx('label', 'km-lbl', 'Name'); nmLbl.htmlFor = 'km-layer-name';
      const nmIn = document.createElement('input'); nmIn.type = 'text'; nmIn.className = 'km-in'; nmIn.id = 'km-layer-name'; nmIn.maxLength = 24; nmIn.value = L.name || '';
      nmIn.setAttribute('data-fk', 'in:label');
      const follow = () => {
        const chip = root.querySelector('[data-km=chip][data-i="' + S.li + '"]'); if (chip) fillChip(chip, S.li, L);
        const g = root.querySelector('.km-grid'); if (g) g.setAttribute('aria-label', labelOf(L) + ' keys');
      };
      typing(nmIn, 'Rename layer', v => { L.name = v; }, follow);
      // No rebuild on change: the blur that fires it may be the mousedown of a click on a cell, which a rebuild would swallow.
      nmIn.addEventListener('change', follow);
      meta.appendChild(nmLbl); meta.appendChild(nmIn);
      const mb = tx('button', 'btn small', 'Layer ⋯'); mb.type = 'button';
      mb.setAttribute('data-km-act', 'layermenu'); mb.setAttribute('data-fk', 'act:layermenu');
      mb.setAttribute('aria-label', 'Layer actions'); mb.setAttribute('aria-expanded', menuOpen ? 'true' : 'false');
      mb.addEventListener('click', () => { menuOpen = !menuOpen; if (menuOpen) addOpen = false; paint('act:layermenu'); });
      if (menuOpen) mb.addEventListener('keydown', escKey('menu'));
      meta.appendChild(mb);
      box.appendChild(meta);
      if (menuOpen) box.appendChild(paintLayerMenu(L));

      if (L.rows === null) {
        box.appendChild(el('p', 'field-note', 'Home is your live keyboard. Make it a grid to place layer keys on it.'));
        const b = el('button', 'btn small primary', 'Edit the home layer as a grid'); b.type = 'button';
        b.setAttribute('data-km-act', 'edit-grid'); b.setAttribute('data-fk', 'act:edit-grid');
        b.addEventListener('click', () => commit('Edit the home layer as a grid', () => { layer().rows = liveHomeRows(); S.sel = null; }, { structural: true }));
        box.appendChild(b);
        if (S.mode) box.appendChild(paintModeBar());
        return box;
      }

      const rl = reachLine(L);
      if (rl) box.appendChild(rl);

      // grid
      const loc = curLoc();
      const bad = {};
      if (loc) loc.cells.forEach(x => { if (x.li === S.li) bad[x.r + ':' + x.c] = true; });
      const cols = Math.max(...L.rows.map(r => r.length));
      const board = el('div', 'km-board' + (S.mode ? ' km-mode-' + S.mode.kind : ''));
      if (S.mode) box.appendChild(paintModeBar());
      const grid = el('div', 'km-grid');
      grid.setAttribute('role', 'group'); grid.setAttribute('aria-label', (L.name || L.id) + ' keys');
      const stop = selCell() || { r: 0, c: 0 };   // roving tabindex: the one tab stop
      grid.style.gridTemplateColumns = 'repeat(' + cols + ', minmax(44px, 1fr))';
      grid.style.maxWidth = 'calc(' + cols + ' * 76px)';
      const srcHere = (r, c) => S.mode && S.mode.kind === 'swap' && S.mode.from.li === S.li && S.mode.from.r === r && S.mode.from.c === c;
      let dead = false;
      L.rows.forEach((row, r) => {
        row.forEach((v, c) => {
          const g = legend(v, S.li, r, c);
          if (g.cls === 'trans dead') dead = true;
          const isSel = S.sel && S.sel.r === r && S.sel.c === c;
          let sp = '';
          if (v === 'space') {
            const pl = c > 0 && row[c - 1] === 'space', nx = c + 1 < row.length && row[c + 1] === 'space';
            sp = pl ? (nx ? ' sp-m' : ' sp-r') : (nx ? ' sp-l' : '');
          }
          const b = el('button', 'km-cell' + (g.cls ? ' ' + g.cls : '') + sp + (isSel ? ' sel' : '') + (srcHere(r, c) ? ' src' : '') + (bad[r + ':' + c] ? ' err' : '') + (S.repaired && S.repaired.some(x => x.li === S.li && x.r === r && x.c === c) ? ' rep' : ''));
          b.setAttribute('data-v', v);
          if (bad[r + ':' + c]) b.setAttribute('aria-invalid', 'true');
          if (g.cap) b.appendChild(tx('span', 'km-cap', g.cap));
          b.appendChild(tx('span', 'km-main' + (g.lay ? ' km-lay' : ''), g.main));
          b.type = 'button';
          b.style.gridRow = String(r + 1); b.style.gridColumn = String(c + 1);
          b.setAttribute('data-km', 'cell'); b.setAttribute('data-r', String(r)); b.setAttribute('data-c', String(c));
          b.setAttribute('data-fk', 'cell:' + r + ':' + c);
          b.tabIndex = stop.r === r && stop.c === c ? 0 : -1;
          b.setAttribute('aria-pressed', isSel ? 'true' : 'false');
          b.title = g.words + (v && v !== g.words ? ' (' + v + ')' : '');
          b.setAttribute('aria-label', 'Row ' + (r + 1) + ' key ' + (c + 1) + ': ' + g.words);
          b.addEventListener('click', () => {
            if (S.mode) { modeActivate(r, c, false); return; }
            S.sel = { r, c }; paint('cell:' + r + ':' + c);
          });
          grid.appendChild(b);
        });
        if (row.length < cols) {
          const a = tx('button', 'km-add', '+'); a.type = 'button'; a.tabIndex = -1;
          a.style.gridRow = String(r + 1); a.style.gridColumn = String(row.length + 1);
          a.setAttribute('data-km-act', 'keyappend'); a.setAttribute('data-r', String(r)); a.setAttribute('data-fk', 'act:append:' + r);
          a.setAttribute('aria-label', 'Row ' + (r + 1) + ': add a key'); a.title = 'Add a key to row ' + (r + 1);
          a.addEventListener('click', () => S.mode ? modeActivate(r, 0, true) : commit('Add key', () => { L.rows[r].push(fillFor()); S.sel = { r, c: L.rows[r].length - 1 }; }, { focus: () => 'cell:' + S.sel.r + ':' + S.sel.c }));
          grid.appendChild(a);
        }
      });
      grid.addEventListener('keydown', onGridKey);
      board.appendChild(grid);
      box.appendChild(board);
      const nt = tx('p', 'field-note', '▽ transparent   ✕ disabled   dashed = no key'); nt.style.whiteSpace = 'pre-wrap'; box.appendChild(nt);
      if (dead) box.appendChild(tx('p', 'field-note', 'Some transparent keys have nothing under them on the home layer.'));
      if (ADV && !homeRows() && S.li > 0 && ADV.transOverLive(S.draft).some(x => x.li === S.li)) {
        box.appendChild(tx('p', 'field-note warn', 'Transparent keys do nothing while Home is your live keyboard. Convert it to a grid and they will use its keys.'));
        const cv = tx('button', 'btn small', 'Convert the live keyboard to a grid'); cv.type = 'button';
        cv.setAttribute('data-km-act', 'convert-live'); cv.setAttribute('data-fk', 'act:convert-live');
        cv.addEventListener('click', () => commit('Convert the live keyboard to a grid', () => { S.draft.layers[0].rows = liveHomeRows(); }, { structural: true }));
        box.appendChild(cv);
      }
      const lf = ADV && ADV.landscapeFit(L.rows);
      if (lf && !lf.fits) {
        box.appendChild(tx('p', 'field-note warn', 'In landscape this layer has too many ' + lf.reason + ' (' + (lf.reason === 'rows' ? lf.rows : lf.cols) +
          '; landscape takes at most ' + (lf.reason === 'rows' ? ADV.LAND_MAX_ROWS : ADV.LAND_MAX_COLS) + '), so landscape keeps your live board instead of drawing it (a switch into it is left at once). Portrait is unaffected.'));
      }
      const sz = ADV && ADV.sizeAdvice(L.rows);
      if (sz && (sz.tooShort || sz.tooNarrow)) {
        box.appendChild(tx('p', 'field-note warn', 'On a 360 dp wide phone these keys come out about ' + sz.keyW + ' by ' + sz.keyH + ' dp' +
          (sz.tooShort ? ' (fewer rows make taller keys)' : ' (fewer columns make wider keys)') + ', below a comfortable touch size (about 44 dp). It still works.'));
      }

      // key and row tools
      const ctl = el('div', 'km-bar');
      ctl.setAttribute('role', 'group'); ctl.setAttribute('aria-label', 'Rows and keys');
      const sc = selCell();
      const mk = (txt, act, aria, label, fn, dis, opts) => {
        const b = tx('button', 'btn small', txt); b.type = 'button'; b.disabled = !!dis;
        b.setAttribute('aria-label', aria);
        b.setAttribute('data-km-act', act); b.setAttribute('data-fk', 'act:' + act);
        b.addEventListener('click', () => commit(label, fn, opts)); ctl.appendChild(b);
        return b;
      };
      mk('Key +', 'keyadd', 'Add a key after the selected key', 'Add key',
        () => { L.rows[sc.r].splice(sc.c + 1, 0, fillFor()); S.sel = { r: sc.r, c: sc.c + 1 }; },
        !sc || L.rows[sc.r].length >= K.MAX_COLS);
      mk('Key −', 'keydel', 'Remove the selected key', 'Remove key',
        () => { const row = L.rows[sc.r]; row.splice(sc.c, 1); S.sel = { r: sc.r, c: Math.min(sc.c, row.length - 1) }; },
        !sc || L.rows[sc.r].length <= 1);
      mk('Row +', 'rowadd', 'Add a row below', 'Add row',
        () => { const at = sc ? sc.r : L.rows.length - 1; L.rows.splice(at + 1, 0, newRow(L.rows[at].length, fillFor())); },
        L.rows.length >= K.MAX_ROWS);
      mk('Row −', 'rowdel', 'Remove this row', 'Remove row',
        () => { L.rows.splice(sc ? sc.r : L.rows.length - 1, 1); S.sel = null; },
        L.rows.length <= 1);
      const adv = el('label', 'km-advance');
      const advIn = document.createElement('input'); advIn.type = 'checkbox'; advIn.checked = S.advance !== false;
      advIn.setAttribute('data-km-act', 'advance'); advIn.setAttribute('data-fk', 'act:advance');
      advIn.addEventListener('change', () => { S.advance = advIn.checked; });
      adv.appendChild(advIn); adv.appendChild(tx('span', '', 'Advance after each key'));
      ctl.appendChild(adv);
      box.appendChild(ctl);

      box.appendChild(paintPalette());
      return box;
    }

    /** The one-line advisory above the board of a layer no key leads to, with its one-tap fix. */
    function reachLine(L) {
      if (S.li === 0 || reach(S.draft).has(L.id)) return null;
      const d = el('div', 'km-reach');
      d.setAttribute('data-km', 'reach');
      d.appendChild(tx('span', 'field-note', 'No key in this keymap leads to this layer.'));
      if (homeRows()) {
        const b = tx('button', 'btn small', 'Add a hold key on Home'); b.type = 'button';
        b.setAttribute('data-km-act', 'fix-reach'); b.setAttribute('data-fk', 'act:fix-reach');
        b.addEventListener('click', () => addHoldKey(L.id));
        d.appendChild(b);
      } else {
        const b = tx('button', 'btn small', 'Make Home a grid'); b.type = 'button';
        b.setAttribute('data-km-act', 'fix-homegrid'); b.setAttribute('data-fk', 'act:fix-homegrid');
        b.addEventListener('click', () => commit('Edit the home layer as a grid', () => { S.draft.layers[0].rows = liveHomeRows(); }, { structural: true, focus: () => 'act:fix-reach' }));
        d.appendChild(b);
      }
      return d;
    }

    function renameLayer(raw) {
      const id = String(raw).trim();
      const L = layer();
      if (id === L.id) { if (idErr) { idErr = null; paint(); } return; }
      const fail = msg => { idErr = { layerId: L.id, msg, value: String(raw) }; advOpen = true; paint('in:id'); };
      if (!K.LAYER_ID.test(id)) { fail('Use a-z, 0-9, _ or -, starting with a letter, 16 characters at most.'); return; }
      if (S.draft.layers.some(l => l.id === id)) { fail('Another layer already uses that id.'); return; }
      idErr = null;
      commit('Rename layer id', () => {
        const old = L.id;
        S.draft.layers.forEach(l => { if (l.rows) l.rows = l.rows.map(r => r.map(v => { const m = LAYER_REF.exec(v); return m && m[2] === old ? m[1] + ':' + id : v; })); });
        L.id = id;
        if (S.mode && S.mode.kind === 'paste') { const m = LAYER_REF.exec(S.mode.value); if (m && m[2] === old) S.mode.value = m[1] + ':' + id; }
      }, { structural: true });
    }

    /** Next existing cell after (r,c): along the row, then the first cell of the next row; the last cell stays. */
    function nextCell(r, c) {
      const rows = layer().rows;
      if (c + 1 < rows[r].length) return { r, c: c + 1 };
      for (let i = r + 1; i < rows.length; i++) if (rows[i].length) return { r: i, c: 0 };
      return { r, c };
    }
    /** Set the selected key (the first cell when nothing is selected), then advance, move left, or stay. */
    function assign(v, opts) {
      const o = opts || {};
      const rows = layer().rows;
      if (!rows) return;
      if (!selCell()) {
        const r0 = rows.findIndex(x => x.length);
        if (r0 < 0) return;
        S.sel = { r: r0, c: 0 };
      }
      const { r, c } = S.sel;
      commit('Set key', () => {
        layer().rows[r][c] = v;
        if (o.left) S.sel = { r, c: Math.max(0, c - 1) };
        else if (!o.stay && S.advance !== false) S.sel = nextCell(r, c);
      }, { focus: () => 'cell:' + S.sel.r + ':' + S.sel.c });
    }

    function onGridKey(e) {
      const t = e.target;
      if (!t || !t.classList || !t.classList.contains('km-cell') || e.isComposing || e.altKey) return;
      const r = Number(t.getAttribute('data-r')), c = Number(t.getAttribute('data-c'));
      const L = S.draft && layer();
      if (!L || !L.rows || !L.rows[r] || c >= L.rows[r].length) return;
      if (e.ctrlKey || e.metaKey) {
        const lk = String(e.key).toLowerCase();
        if (e.shiftKey || (lk !== 'c' && lk !== 'v')) return;
        if (lk === 'c') { e.preventDefault(); S.mode = { kind: 'paste', value: L.rows[r][c] }; S.sel = { r, c }; paint('cell:' + r + ':' + c); }
        else if (S.mode && S.mode.kind === 'paste') { e.preventDefault(); modeActivate(r, c, false); }
        return;
      }
      const rows = L.rows, k = e.key;
      const go = (nr, nc) => { e.preventDefault(); S.sel = { r: nr, c: nc }; paint('cell:' + nr + ':' + nc); };
      if (k === 'ArrowLeft') go(r, Math.max(0, c - 1));
      else if (k === 'ArrowRight') go(r, Math.min(rows[r].length - 1, c + 1));
      else if (k === 'ArrowUp' || k === 'ArrowDown') {
        const nr = r + (k === 'ArrowUp' ? -1 : 1);
        if (nr < 0 || nr >= rows.length || !rows[nr].length) go(r, c); else go(nr, Math.min(c, rows[nr].length - 1));
      }
      else if (k === 'Home') go(r, 0);
      else if (k === 'End') go(r, rows[r].length - 1);
      else if (k === 'Escape' && S.mode) { e.preventDefault(); S.mode = null; paint('cell:' + r + ':' + c); }
      else if (S.mode && (k === 'Enter' || k === ' ')) return;   // activates the cell (click)
      else if (S.mode) return;   // type-to-assign, Delete and Backspace are suspended
      else if (k === 'Enter' && S.sel && S.sel.r === r && S.sel.c === c) {
        const si = byKey('in:search');
        if (si) { e.preventDefault(); si.focus(); }
      }
      else if (k === 'Escape') { e.preventDefault(); S.sel = null; paint('cell:' + r + ':' + c); }
      else if (k === 'Delete') { e.preventDefault(); S.sel = { r, c }; assign(fillFor(), { stay: true }); }
      else if (k === 'Backspace') { e.preventDefault(); S.sel = { r, c }; assign(fillFor(), { left: true }); }
      else if (Array.from(k).length === 1 && k !== ' ') {
        const v = /^[a-z]$/.test(k) ? k.toUpperCase() : k;
        if (!K.parseCell(v)) return;
        e.preventDefault(); S.sel = { r, c }; assign(v);
      }
    }

    /** Roving tabindex over the palette keys inside `host`: one tab stop, arrows/Home/End move, Escape returns to the board cell. */
    function rovePalette(host) {
      const keys = () => Array.from(host.querySelectorAll('.km-key:not(.km-op)'));
      const sync = (focusEl) => {
        const ks = keys();
        const stop = focusEl || ks.find(k => k.getAttribute('aria-current') === 'true') || ks[0];
        ks.forEach(k => { k.tabIndex = k === stop ? 0 : -1; });
      };
      sync();
      if (host.__roveBound) return;
      host.__roveBound = true;
      host.addEventListener('focusin', e => { if (e.target.classList && e.target.classList.contains('km-key') && !e.target.classList.contains('km-op')) sync(e.target); });
      host.addEventListener('keydown', e => {
        const t = e.target;
        if (!t || !t.classList || !t.classList.contains('km-key') || t.classList.contains('km-op') || e.isComposing || e.altKey || e.ctrlKey || e.metaKey) return;
        const ks = keys(), i = ks.indexOf(t);
        if (i < 0) return;
        let n = -1;
        if (e.key === 'ArrowRight' || e.key === 'ArrowDown') n = Math.min(ks.length - 1, i + 1);
        else if (e.key === 'ArrowLeft' || e.key === 'ArrowUp') n = Math.max(0, i - 1);
        else if (e.key === 'Home') n = 0;
        else if (e.key === 'End') n = ks.length - 1;
        else if (e.key === 'Escape') {
          const sc = selCell();
          if (sc) { e.preventDefault(); const c = byKey('cell:' + sc.r + ':' + sc.c); if (c) c.focus(); }
          return;
        }
        else return;
        e.preventDefault();
        if (host === (pk && pk.results) && e.key === 'ArrowUp' && i === 0) { const si = byKey('in:search'); if (si) si.focus(); return; }
        sync(ks[n]); ks[n].focus();
      });
    }

    const PTABS = [['basic','Letters & digits'], ['symbols', 'Symbols'], ['keys', 'Keys'], ['layers', 'Layers']];

    function paintPalette() {
      const sc = selCell();
      const curV = sc ? layer().rows[sc.r][sc.c] : null;
      const box = el('div', 'km-picker' + (sc && !S.mode ? ' open' : ''));
      box.setAttribute('data-km', 'picker'); box.setAttribute('role', 'region'); box.setAttribute('aria-label', 'Key picker');

      // inspector line
      const insp = el('div', 'km-insp');
      insp.appendChild(tx('span', '', sc ? 'Row ' + (sc.r + 1) + ', key ' + (sc.c + 1) + ': ' + legend(curV, S.li, sc.r, sc.c).words : 'Pick a key on the board.'));
      if (sc) {
        const rm = LAYER_REF.exec(curV);
        const ti = rm ? S.draft.layers.findIndex(l => l.id === rm[2]) : -1;
        if (ti >= 0 && ti !== S.li) {
          const jb = tx('button', 'btn small', 'Open ' + labelOf(S.draft.layers[ti])); jb.type = 'button';
          jb.setAttribute('data-km-act', 'jump'); jb.setAttribute('data-fk', 'act:jump');
          jb.addEventListener('click', () => { S.li = ti; S.sel = null; addOpen = false; menuOpen = false; paint('chip:' + ti); });
          insp.appendChild(jb);
        }
        if (!S.mode) {
          const cp = tx('button', 'btn small', 'Copy'); cp.type = 'button';
          cp.setAttribute('aria-label', 'Copy this key, then tap keys to paste it'); cp.setAttribute('data-km-act', 'copy'); cp.setAttribute('data-fk', 'act:copy');
          cp.addEventListener('click', () => { S.mode = { kind: 'paste', value: curV }; paint('cell:' + sc.r + ':' + sc.c); });
          insp.appendChild(cp);
          const sw = tx('button', 'btn small', 'Swap'); sw.type = 'button';
          sw.setAttribute('aria-label', 'Swap this key with another'); sw.setAttribute('data-km-act', 'swap'); sw.setAttribute('data-fk', 'act:swap');
          sw.addEventListener('click', () => { S.mode = { kind: 'swap', from: { li: S.li, r: sc.r, c: sc.c, id: layer().id } }; paint('cell:' + sc.r + ':' + sc.c); });
          insp.appendChild(sw);
        }
        const done = tx('button', 'btn small', 'Done'); done.type = 'button';
        done.setAttribute('aria-label', 'Close the key picker'); done.setAttribute('data-km-act', 'pickdone'); done.setAttribute('data-fk', 'act:pickdone');
        done.addEventListener('click', () => { const fk = 'cell:' + sc.r + ':' + sc.c; S.sel = null; paint(fk); });
        insp.appendChild(done);
      }
      box.appendChild(insp);

      const mk = (v, label, fk, fill) => {
        const b = el('button', 'km-key' + (curV === v ? ' cur' : '')); b.type = 'button';
        fill(b);
        b.title = v || label; b.setAttribute('aria-label', label); b.setAttribute('data-fk', fk);
        if (curV === v) b.setAttribute('aria-current', 'true');
        b.addEventListener('click', () => { qv = ''; assign(v); });
        return b;
      };
      const legendKey = (v, label, fk) => mk(v, label, fk, b => {
        const main = legend(v, S.li, -1, -1).main || v;
        if (!label || label === main) { b.textContent = main; return; }
        b.appendChild(tx('span', 'km-kmain', main));
        b.appendChild(tx('span', 'km-ksub', label));
      });
      const textKey = (v, text, label, fk) => mk(v, label, fk, b => { b.textContent = text; });

      // search
      const si = document.createElement('input'); si.type = 'search'; si.className = 'km-in';
      si.placeholder = 'Search keys'; si.autocomplete = 'off'; si.value = qv;
      si.setAttribute('aria-label', 'Search keys or type one character'); si.setAttribute('data-km', 'search'); si.setAttribute('data-fk', 'in:search');
      const results = el('div', 'km-results'); results.setAttribute('role', 'group'); results.setAttribute('aria-label', 'Search results');
      box.appendChild(si); box.appendChild(results);

      // pinned row
      const pin = el('div', 'km-pin'); pin.setAttribute('role', 'group'); pin.setAttribute('aria-label', 'Special keys');
      pin.appendChild(textKey('trans', 'Transparent ▽', 'Transparent', 'pin:trans'));
      pin.appendChild(textKey('none', 'Disabled ✕', 'Disabled', 'pin:none'));
      pin.appendChild(textKey('', 'No key', 'No key', 'pin:'));
      box.appendChild(pin);

      // tabs
      const tabs = el('div', 'km-tabs'); tabs.setAttribute('role', 'tablist'); tabs.setAttribute('aria-label', 'Key groups');
      PTABS.forEach(([id, label]) => {
        const on = S.palTab === id;
        const b = tx('button', 'km-tab', label); b.type = 'button'; b.id = 'km-ptab-' + id;
        b.setAttribute('role', 'tab'); b.setAttribute('aria-selected', on ? 'true' : 'false'); b.tabIndex = on ? 0 : -1;
        b.setAttribute('data-km', 'ptab'); b.setAttribute('data-fk', 'ptab:' + id);
        b.addEventListener('click', () => { S.palTab = id; paint('ptab:' + id); showDest(); });
        tabs.appendChild(b);
      });
      tabs.addEventListener('keydown', e => {
        if (e.key !== 'ArrowRight' && e.key !== 'ArrowLeft') return;
        e.preventDefault();
        const i = PTABS.findIndex(t => t[0] === S.palTab);
        S.palTab = PTABS[(i + (e.key === 'ArrowRight' ? 1 : PTABS.length - 1)) % PTABS.length][0];
        paint('ptab:' + S.palTab);
      });
      box.appendChild(tabs);

      const panel = el('div', 'km-pal'); panel.setAttribute('role', 'tabpanel'); panel.setAttribute('aria-labelledby', 'km-ptab-' + S.palTab);
      const row = chars => { const r = el('div', 'km-palrow'); chars.split('').forEach(ch => r.appendChild(legendKey(ch, ch, 'pal:' + ch))); panel.appendChild(r); };
      if (S.palTab === 'basic') { row('1234567890'); row('QWERTYUIOP'); row('ASDFGHJKL'); row('ZXCVBNM'); }
      else if (S.palTab === 'symbols') SYMBOLS.forEach(ch => panel.appendChild(legendKey(ch, (SYM_NAMES[ch] || [ch])[0], 'pal:' + ch)));
      else if (S.palTab === 'keys') {
        K.TOKENS.forEach(t => { const g = TOKEN_LEGEND[t]; const txt = g[0] === g[1] ? g[1] : g[0] + ' ' + g[1]; panel.appendChild(textKey(t, txt, txt, 'pal:' + t)); });
        Object.keys(K.PUNC_TOKENS).forEach(t => { const txt = K.PUNC_TOKENS[t] + ' ' + t; panel.appendChild(textKey(t, txt, txt, 'pal:' + t)); });
      } else {
        layerKeys(panel, curV, mk);
      }
      box.appendChild(panel);
      rovePalette(pin); rovePalette(panel); rovePalette(results);

      pk = { results, tabs, panel, legendKey };
      const cat = catalog(S.draft, S.li);
      si.addEventListener('input', () => { qv = si.value; paintResults(); });
      si.addEventListener('keydown', e => {
        if (e.isComposing) return;
        if (e.key === 'Enter') {
          const first = searchCatalog(cat, qv)[0];
          e.preventDefault();
          if (first) { qv = ''; assign(first.v); }
        } else if (e.key === 'ArrowDown') {
          const f = results.querySelector('.km-key');
          if (f) { e.preventDefault(); f.focus(); }
        } else if (e.key === 'Escape') {
          e.preventDefault(); qv = '';
          const s2 = selCell();
          paint(s2 ? 'cell:' + s2.r + ':' + s2.c : 'in:search');
        }
      });
      pk.cat = cat;
      paintResults();
      return box;
    }

    const OPS = ['mo', 'tg', 'to', 'osl'];
    const OP_TITLE = { mo: 'Hold', tg: 'Toggle', to: 'Go to', osl: 'Once' };
    const OP_SUB = { mo: 'while held', tg: 'tap on, tap off', to: 'switch and stay', osl: 'next key only' };
    /** Replace only the picker (no commit, no grid repaint) and focus `fk` in it. */
    function repaintPicker(fk) {
      const old = root.querySelector('[data-km=picker]'); if (!old) return;
      old.replaceWith(paintPalette());
      const t = byKey(fk); if (t) t.focus({ preventScroll: true });
    }
    /** On a phone the picker is a short sheet: bring the destination layers (step 2) into view. */
    function showDest() {
      if (!window.matchMedia('(max-width:700px)').matches) return;
      const d = root.querySelector('[aria-label="Destination layer"]');
      if (d && d.scrollIntoView) d.scrollIntoView({ block: 'nearest' });
    }
    /** Layers tab: step 1 the kind of layer key, step 2 the destination layer. */
    function layerKeys(panel, curV, mk) {
      const others = S.draft.layers.map((l, i) => ({ l, i })).filter(x => x.i !== S.li);
      if (!others.length) {
        panel.appendChild(tx('p', 'field-note', 'Add another layer first.'));
        const ab = tx('button', 'btn small', 'Add a layer'); ab.type = 'button';
        ab.setAttribute('data-km-act', 'addfirst'); ab.setAttribute('data-fk', 'act:addfirst');
        ab.addEventListener('click', () => { addOpen = true; menuOpen = false; paint('add:blank'); });
        panel.appendChild(ab);
        return;
      }
      const op = OPS.indexOf(S.layerOp) >= 0 ? S.layerOp : 'mo';
      const rg = el('div', 'km-ops');
      rg.setAttribute('role', 'radiogroup'); rg.setAttribute('aria-label', 'Layer key type');
      OPS.forEach(o => {
        const b = el('button', 'km-key km-op'); b.type = 'button';
        b.appendChild(tx('span', 'km-kmain', OP_TITLE[o])); b.appendChild(tx('span', 'km-ksub', OP_SUB[o]));
        b.setAttribute('role', 'radio'); b.setAttribute('aria-checked', o === op ? 'true' : 'false'); b.tabIndex = o === op ? 0 : -1;
        b.setAttribute('data-km', 'op'); b.setAttribute('data-op', o); b.setAttribute('data-fk', 'op:' + o);
        b.addEventListener('click', () => { S.layerOp = o; repaintPicker('op:' + o); showDest(); });
        rg.appendChild(b);
      });
      rg.addEventListener('keydown', e => {
        if (e.key !== 'ArrowRight' && e.key !== 'ArrowLeft') return;
        e.preventDefault();
        S.layerOp = OPS[(OPS.indexOf(op) + (e.key === 'ArrowRight' ? 1 : OPS.length - 1)) % OPS.length];
        repaintPicker('op:' + S.layerOp);
      });
      panel.appendChild(rg);
      const dest = el('div', 'km-pal'); dest.setAttribute('role', 'group'); dest.setAttribute('aria-label', 'Destination layer');
      if (S.li > 0) {
        const own = 'tg:' + layer().id;
        const x = mk(own, 'Exit this layer', 'pal:' + own, b => { b.textContent = 'Exit this layer'; });
        x.setAttribute('data-km-act', 'exitkey'); dest.appendChild(x);
      }
      others.forEach(({ l, i }) => {
        const v = op + ':' + l.id;
        const k = mk(v, OP_TITLE[op] + ' ' + labelOf(l), 'pal:' + v, b => {
          b.appendChild(tx('span', 'km-n', i === 0 ? '⌂' : i)); b.appendChild(document.createTextNode(' ' + labelOf(l)));
        });
        k.classList.add('km-dest'); k.title = v;
        dest.appendChild(k);
      });
      panel.appendChild(dest);
    }

    /** Refill only the results (and show/hide tabs); the search input itself is never touched, so it keeps focus and caret. */
    function paintResults() {
      if (!pk) return;
      const found = searchCatalog(pk.cat, qv);
      const active = qv.trim() !== '';
      pk.results.innerHTML = '';
      setLive(resLive, active ? (found.length ? found.length + (found.length === 1 ? ' key matches.' : ' keys match.') : 'No key matches.') : '');
      pk.results.classList.toggle('km-hide', !active);
      pk.tabs.classList.toggle('km-hide', active);
      pk.panel.classList.toggle('km-hide', active);
      if (!active) return;
      if (!found.length) { pk.results.appendChild(tx('p', 'field-note', 'No key matches.')); return; }
      found.forEach(e => pk.results.appendChild(pk.legendKey(e.v, e.label, 'pal:' + e.v)));
      rovePalette(pk.results);
    }

    function statusText() {
      if (!status) return ['', ''];
      const kept = val('keymap_v1') ? ' Your last valid keymap is still in use.' : '';
      if (!status.ok) {
        const loc = curLoc();
        return ['bad', 'Not saved: ' + (loc ? loc.detail : (ERR[status.error] || status.error)) + kept];
      }
      const km = status.keymap;
      let txt = 'Saved: ' + km.layers.length + ' layer' + (km.layers.length === 1 ? '' : 's') + '.';
      let cls = 'ok';
      if (S.repaired && S.repaired.length) {
        const f = S.repaired, n = f.length;
        txt += ' ' + f[0].where + ': ' + f[0].was + ' was blanked' + (n > 1 ? '; ' + f[1].where + ': ' + f[1].was + ' was blanked' : '') + (n > 2 ? ' (+' + (n - 2) + ' more)' : '') + '.';
        cls = 'warn';
      }
      if (status.repairs) { txt += ' ' + status.repairs + ' unusable key' + (status.repairs === 1 ? '' : 's') + ' will be blank.'; cls = 'warn'; }
      if (S.draft) {
        const rch = reach(S.draft), n = S.draft.layers.filter((l, i) => i > 0 && !rch.has(l.id)).length;
        if (n) { txt += ' ' + n + ' layer' + (n === 1 ? '' : 's') + ' cannot be reached.'; cls = 'warn'; }
      }
      return [cls, txt];
    }
    function paintStatusOnly() {
      const [cls, txt] = statusText();
      statusEl.className = 'km-status' + (cls ? ' ' + cls : '');
      if (statusEl.textContent !== txt) statusEl.textContent = txt;
      if (!S.mode) setLive(modeLive, '');
      statusEl.style.display = S.draft ? '' : 'none';
      statusBar.style.display = (S.draft || S.undo.length || S.redo.length) ? '' : 'none';
      const setStack = (btn, stack, word) => {
        btn.disabled = !stack.length;
        btn.setAttribute('aria-label', stack.length ? word + ': ' + stack[stack.length - 1].label : word);
      };
      setStack(undoBtn, S.undo, 'Undo');
      setStack(redoBtn, S.redo, 'Redo');
      revertBtn.style.display = (status && !status.ok && val('keymap_v1')) ? '' : 'none';
      const loc = curLoc();
      showBtn.style.display = loc && loc.layers.length ? '' : 'none';
      exitBtn.style.display = loc && loc.fix && loc.fix.kind === 'exit' ? '' : 'none';
      onBtn.style.display = S.draft && status && status.ok && !val('keymap_on') ? '' : 'none';
    }

    // Phone: the status bar sticks just under the sticky Studio header.
    function syncTop() {
      const hd = document.querySelector('header.top');
      root.style.setProperty('--km-top', (hd ? Math.ceil(hd.getBoundingClientRect().height) : 0) + 'px');
    }
    syncTop();
    window.addEventListener('resize', syncTop);
    if (window.ResizeObserver) { const hd = document.querySelector('header.top'); if (hd) new ResizeObserver(syncTop).observe(hd); }

    paint();

    return [section('Layers', [
      el('p', 'field-note', 'Layers for the Clackpad keyboard. The preview on the left does not show them.'),
      root,
    ])];
  }

  return { build, ERR, locate, reach };
}());
