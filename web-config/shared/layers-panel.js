/**
 * ClackpadLayersPanel — the Studio "Layers" tab: a QMK/VIA-style keymap editor for `clackpad-keymap/1` (docs/KEYMAP.md).
 *
 * Layer chips, a grid per layer, click a key then pick what it does. Every edit is validated with ClackpadKeymap (the same
 * rules the app runs, pinned by shared fixtures); a valid keymap is stored canonical in the profile's `keymap_v1` pref, an
 * invalid one is NOT stored and the reason is shown. The grid is the preview: the app divides a layer's rows evenly over the
 * letter area, so cells here are equal-sized too. (keyboard.html, the live preview on the left, cannot draw layers.)
 *
 * Usage: ClackpadLayersPanel.build({el, section, val, setVal, showToast}) -> [section elements]
 */
window.ClackpadLayersPanel = (function () {
  'use strict';
  const K = window.ClackpadKeymap;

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
    no_exit: 'A layer you can switch to with to: or tg: needs a key that leaves it (to:… or tg: of itself).',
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
.km-chips{display:flex;flex-wrap:wrap;gap:6px;margin:4px 0 10px}
.km-chip{border:1px solid var(--line);background:var(--panel2);color:var(--sub);border-radius:999px;padding:7px 14px;font-size:13px;font-weight:600;cursor:pointer;min-height:36px}
.km-chip.on{color:#fff;border-color:var(--accent);background:rgba(142,123,255,.18)}
.km-grid{display:grid;gap:4px;margin:8px 0}
.km-cell{border:1px solid var(--line);background:var(--panel2);color:var(--text);border-radius:8px;min-height:44px;padding:2px;font-size:13px;font-weight:600;cursor:pointer;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.km-cell:hover{border-color:var(--accent2)}
.km-cell.sel{border-color:var(--accent);box-shadow:0 0 0 2px var(--accent)}
.km-cell.blank{color:var(--sub);opacity:.55}
.km-cell.ghost{background:transparent;border-style:dashed;opacity:.35}
.km-cell.trans{color:var(--accent2)}
.km-cell.layer{color:var(--good)}
.km-cell.tok{color:#ffd166}
.km-pal{display:flex;flex-wrap:wrap;gap:5px;margin:6px 0}
.km-key{border:1px solid var(--line);background:var(--panel2);color:var(--text);border-radius:8px;min-width:40px;min-height:40px;padding:4px 9px;font-size:13px;cursor:pointer}
.km-key:hover{border-color:var(--accent)}
.km-key:disabled{opacity:.35;cursor:not-allowed}
.km-bar{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin:6px 0}
.km-status{font-size:13px;margin:8px 0;padding:8px 10px;border-radius:8px;border:1px solid var(--line)}
.km-status.ok{border-color:var(--good);color:var(--good)}
.km-status.bad{border-color:var(--bad);color:var(--bad)}
.km-status.warn{border-color:#ffd166;color:#ffd166}
.km-in{background:var(--panel2);color:var(--text);border:1px solid var(--line);border-radius:8px;padding:7px 9px;font-size:13px;min-height:36px}
`;
    document.head.appendChild(s);
  }

  function clone(o) { return JSON.parse(JSON.stringify(o)); }

  function build(h) {
    injectStyles();
    const { el, section, val, setVal, showToast } = h;

    function loadDraft() {
      const raw = String(val('keymap_v1') || '');
      if (!raw) return null;
      const r = K.parse(raw);
      return r.ok ? JSON.parse(r.canonical) : null;
    }

    let draft = loadDraft();
    let li = 0;           // selected layer
    let sel = null;       // {r, c} selected cell
    let palTab = 'letters';
    let status = null;    // last validate() result, or {fileError}

    const host = el('div');

    function persist() {
      if (!draft) { setVal('keymap_v1', ''); status = null; return; }
      status = K.validate(draft);
      if (status.ok) setVal('keymap_v1', status.canonical);
    }

    /** After a structural change, take the validated, repaired form back as the draft (drops dangling references). */
    function normalize() {
      persist();
      if (status && status.ok) { draft = JSON.parse(status.canonical); if (li >= draft.layers.length) li = draft.layers.length - 1; }
    }

    const layer = () => draft.layers[li];
    const homeId = () => draft.layers[0].id;
    const newRow = (len, fill) => new Array(len).fill(fill);
    const fillFor = () => (li === 0 ? '' : 'trans');

    function cellClass(v) {
      if (v === '') return 'blank';
      if (v === 'trans') return 'trans';
      if (/^(mo|tg|to|osl):/.test(v)) return 'layer';
      if (K.TOKENS.includes(v) || Object.prototype.hasOwnProperty.call(K.PUNC_TOKENS, v)) return 'tok';
      return '';
    }
    function cellText(v) {
      if (v === '') return '·';
      if (v === 'trans') return '▽';
      if (v === 'none') return '∅';
      const m = /^(mo|tg|to|osl):(.*)$/.exec(v);
      if (m) return m[1].toUpperCase() + ' ' + m[2];
      if (Object.prototype.hasOwnProperty.call(K.PUNC_TOKENS, v)) return K.PUNC_TOKENS[v];
      return v;
    }

    function paint() {
      host.innerHTML = '';
      host.appendChild(paintTop());
      if (!draft) return;
      host.appendChild(paintChips());
      host.appendChild(paintLayer());
      host.appendChild(paintStatus());
    }

    function paintTop() {
      const box = el('div');
      if (!draft) {
        box.appendChild(el('p', 'field-note', 'No keymap yet. A keymap is a list of layers: a home layer (the live keyboard, or your own grid) plus layers you reach with a layer key, like QMK or VIA. Off by default on the phone until you switch it on.'));
        const b = el('button', 'btn primary', 'Start from an example');
        b.type = 'button';
        b.addEventListener('click', () => { draft = clone(K.starter()); li = 0; sel = null; normalize(); paint(); });
        const imp = importButton();
        const bar = el('div', 'km-bar'); bar.appendChild(b); bar.appendChild(imp.btn); bar.appendChild(imp.input);
        box.appendChild(bar);
        return box;
      }
      const bar = el('div', 'km-bar');
      const sw = el('label', 'switch');
      const input = document.createElement('input'); input.type = 'checkbox'; input.checked = !!val('keymap_on');
      const track = el('span', 'track'); track.appendChild(el('span', 'knob'));
      sw.appendChild(input); sw.appendChild(track);
      input.addEventListener('change', () => setVal('keymap_on', input.checked));
      bar.appendChild(sw);
      bar.appendChild(el('span', 'field-note', 'Use layers on the keyboard (Settings > Keys & Layout > Layers keymap)'));
      box.appendChild(bar);

      const nameBar = el('div', 'km-bar');
      const nm = document.createElement('input'); nm.type = 'text'; nm.className = 'km-in'; nm.placeholder = 'Keymap name'; nm.maxLength = 40;
      nm.value = draft.name || '';
      nm.addEventListener('input', () => { draft.name = nm.value; persist(); paintStatusOnly(); });
      nameBar.appendChild(nm);
      const exp = el('button', 'btn small', 'Download .cpkeymap.json'); exp.type = 'button';
      exp.addEventListener('click', exportFile);
      nameBar.appendChild(exp);
      const imp = importButton();
      nameBar.appendChild(imp.btn); nameBar.appendChild(imp.input);
      const del = el('button', 'btn small danger', 'Remove keymap'); del.type = 'button';
      del.addEventListener('click', () => { if (!confirm('Remove the keymap from this profile?')) return; draft = null; sel = null; li = 0; setVal('keymap_on', false); persist(); paint(); });
      nameBar.appendChild(del);
      box.appendChild(nameBar);
      return box;
    }

    function importButton() {
      const input = document.createElement('input'); input.type = 'file'; input.accept = '.json,application/json'; input.style.display = 'none';
      const btn = el('button', 'btn small', 'Import keymap file'); btn.type = 'button';
      btn.addEventListener('click', () => input.click());
      input.addEventListener('change', () => {
        const f = input.files && input.files[0]; if (!f) return;
        const rd = new FileReader();
        rd.onload = () => {
          const r = K.parse(String(rd.result || ''));
          if (!r.ok) { showToast('Not imported: ' + (ERR[r.error] || r.error), 'bad'); return; }
          draft = JSON.parse(r.canonical); li = 0; sel = null; normalize(); paint();
          showToast('Keymap imported' + (r.repairs ? ' (' + r.repairs + ' unusable key' + (r.repairs === 1 ? '' : 's') + ' blanked)' : '') + '.', 'ok');
        };
        rd.readAsText(f);
        input.value = '';
      });
      return { btn, input };
    }

    function exportFile() {
      const r = K.validate(draft);
      if (!r.ok) { showToast('Fix the keymap first: ' + (ERR[r.error] || r.error), 'bad'); return; }
      const blob = new Blob([r.canonical], { type: 'application/json' });
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = ((draft.name || 'keymap').replace(/[^A-Za-z0-9_-]+/g, '-').replace(/^-+|-+$/g, '') || 'keymap') + '.cpkeymap.json';
      document.body.appendChild(a); a.click(); a.remove();
      setTimeout(() => URL.revokeObjectURL(a.href), 1000);
    }

    function paintChips() {
      const wrap = el('div', 'km-chips');
      draft.layers.forEach((l, i) => {
        const b = el('button', 'km-chip' + (i === li ? ' on' : ''), (i === 0 ? '⌂ ' : '') + (l.name || l.id));
        b.type = 'button';
        b.addEventListener('click', () => { li = i; sel = null; paint(); });
        wrap.appendChild(b);
      });
      if (draft.layers.length < K.MAX_LAYERS) {
        const add = el('button', 'km-chip', '+ Layer'); add.type = 'button';
        add.addEventListener('click', addLayer);
        wrap.appendChild(add);
      }
      return wrap;
    }

    function addLayer() {
      let n = draft.layers.length, id;
      do { id = 'layer' + n++; } while (draft.layers.some(l => l.id === id));
      draft.layers.push({ id, name: '', rows: [newRow(10, 'trans'), newRow(10, 'trans'), newRow(10, 'trans')] });
      li = draft.layers.length - 1; sel = null; normalize(); paint();
    }

    function paintLayer() {
      const box = el('div');
      const L = layer();

      // id / name / delete
      const meta = el('div', 'km-bar');
      const idIn = document.createElement('input'); idIn.type = 'text'; idIn.className = 'km-in'; idIn.maxLength = 16; idIn.value = L.id; idIn.title = 'Layer id (a-z, 0-9, _ -)';
      idIn.addEventListener('change', () => renameLayer(idIn.value));
      const nmIn = document.createElement('input'); nmIn.type = 'text'; nmIn.className = 'km-in'; nmIn.maxLength = 24; nmIn.placeholder = 'Label'; nmIn.value = L.name || '';
      nmIn.addEventListener('input', () => { L.name = nmIn.value; persist(); paintStatusOnly(); });
      nmIn.addEventListener('change', () => paint());
      meta.appendChild(el('span', 'field-note', 'id'));
      meta.appendChild(idIn); meta.appendChild(nmIn);
      if (li > 0) {
        const d = el('button', 'btn small danger', 'Delete layer'); d.type = 'button';
        d.addEventListener('click', () => { draft.layers.splice(li, 1); li = Math.max(0, li - 1); sel = null; normalize(); paint(); });
        meta.appendChild(d);
      }
      box.appendChild(meta);

      if (L.rows === null) {
        box.appendChild(el('p', 'field-note', 'The home layer is your live keyboard: its letters, geometry and custom grid come from the Keys & Legends settings. Other layers can use it as their "trans" source only once it is a grid.'));
        const b = el('button', 'btn small primary', 'Edit the home layer as a grid'); b.type = 'button';
        b.addEventListener('click', () => { L.rows = clone(QWERTY); sel = null; normalize(); paint(); });
        box.appendChild(b);
        return box;
      }

      // grid
      const cols = Math.max(...L.rows.map(r => r.length));
      const grid = el('div', 'km-grid');
      grid.style.gridTemplateColumns = 'repeat(' + cols + ', minmax(0, 1fr))';
      L.rows.forEach((row, r) => {
        for (let c = 0; c < cols; c++) {
          const exists = c < row.length;
          const v = exists ? row[c] : '';
          const b = el('button', 'km-cell ' + (exists ? cellClass(v) : 'ghost') + (sel && sel.r === r && sel.c === c ? ' sel' : ''), exists ? cellText(v) : '');
          b.type = 'button';
          b.title = exists ? (v === '' ? 'no key' : v) : 'add a key here';
          b.setAttribute('aria-label', 'Row ' + (r + 1) + ' column ' + (c + 1) + ': ' + (exists ? (v === '' ? 'empty' : v) : 'not present'));
          b.addEventListener('click', () => {
            if (!exists) { while (L.rows[r].length <= c) L.rows[r].push(fillFor()); persist(); }
            sel = { r, c }; paint();
          });
          grid.appendChild(b);
        }
      });
      box.appendChild(grid);

      // grid controls
      const ctl = el('div', 'km-bar');
      const mk = (txt, fn, dis) => { const b = el('button', 'btn small', txt); b.type = 'button'; b.disabled = !!dis; b.addEventListener('click', fn); ctl.appendChild(b); };
      mk('+ Row', () => { L.rows.push(newRow(cols, fillFor())); sel = null; persist(); paint(); }, L.rows.length >= K.MAX_ROWS);
      mk('− Row', () => { L.rows.pop(); sel = null; persist(); paint(); }, L.rows.length <= 1);
      mk('+ Column', () => { L.rows.forEach(r => { while (r.length < cols + 1) r.push(fillFor()); }); persist(); paint(); }, cols >= K.MAX_COLS);
      mk('− Column', () => { L.rows.forEach(r => { if (r.length >= cols) r.pop(); }); L.rows = L.rows.filter(r => r.length > 0); if (!L.rows.length) L.rows = [['']]; sel = null; persist(); paint(); }, cols <= 1);
      if (li === 0) mk('Back to the live keyboard', () => { L.rows = null; sel = null; normalize(); paint(); });
      box.appendChild(ctl);

      box.appendChild(paintPalette());
      return box;
    }

    function renameLayer(raw) {
      const id = String(raw).trim();
      const L = layer();
      if (id === L.id) return;
      if (!K.LAYER_ID.test(id)) { showToast('Layer ids use a-z, 0-9, _ or -, start with a letter, 16 characters at most.', 'bad'); paint(); return; }
      if (draft.layers.some(l => l.id === id)) { showToast('Another layer already uses that id.', 'bad'); paint(); return; }
      const old = L.id;
      draft.layers.forEach(l => { if (l.rows) l.rows = l.rows.map(r => r.map(v => { const m = /^(mo|tg|to|osl):(.*)$/.exec(v); return m && m[2] === old ? m[1] + ':' + id : v; })); });
      L.id = id; normalize(); paint();
    }

    function assign(v) {
      if (!sel) { showToast('Click a key in the grid first.', 'warn'); return; }
      layer().rows[sel.r][sel.c] = v;
      persist(); paint();
    }

    function paintPalette() {
      const box = el('div');
      const tabs = el('div', 'km-chips');
      [['letters', 'Letters'], ['digits', 'Digits'], ['symbols', 'Symbols'], ['keys', 'Keys'], ['layers', 'Layers'], ['special', 'Blank / none / trans'], ['custom', 'Any character']].forEach(([id, label]) => {
        const b = el('button', 'km-chip' + (palTab === id ? ' on' : ''), label); b.type = 'button';
        b.addEventListener('click', () => { palTab = id; paint(); });
        tabs.appendChild(b);
      });
      box.appendChild(tabs);
      const pal = el('div', 'km-pal');
      const key = (txt, v, title) => { const b = el('button', 'km-key', txt); b.type = 'button'; b.title = title || v; b.disabled = !sel; b.addEventListener('click', () => assign(v)); pal.appendChild(b); };
      if (palTab === 'letters') 'ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split('').forEach(ch => key(ch, ch));
      else if (palTab === 'digits') '0123456789'.split('').forEach(ch => key(ch, ch));
      else if (palTab === 'symbols') SYMBOLS.forEach(ch => key(ch, ch));
      else if (palTab === 'keys') {
        K.TOKENS.forEach(t => key(t, t));
        Object.keys(K.PUNC_TOKENS).forEach(t => key(K.PUNC_TOKENS[t] + '  ' + t, t));
      } else if (palTab === 'layers') {
        const others = draft.layers.filter((l, i) => i !== li);
        if (!others.length) pal.appendChild(el('p', 'field-note', 'Add another layer first.'));
        [['mo', 'hold'], ['tg', 'toggle'], ['to', 'go to'], ['osl', 'next key']].forEach(([op, word]) => {
          others.forEach(l => {
            // A layer cannot hold, one-shot or "go to" itself; toggling itself is the exit key.
            key(word + ' ' + (l.name || l.id), op + ':' + l.id, op + ':' + l.id);
          });
        });
        // tg of itself: the exit key for a sticky layer
        if (li > 0) key('toggle off (this layer)', 'tg:' + layer().id);
      } else if (palTab === 'special') {
        key('blank (no key)', ''); key('none (inert key)', 'none'); key('trans (home layer\'s key)', 'trans');
      } else if (palTab === 'custom') {
        const inp = document.createElement('input'); inp.type = 'text'; inp.className = 'km-in'; inp.placeholder = 'one character'; inp.maxLength = 4;
        const ok = el('button', 'btn small primary', 'Set'); ok.type = 'button'; ok.disabled = !sel;
        ok.addEventListener('click', () => {
          const cps = Array.from(inp.value);
          if (cps.length !== 1 || !K.parseCell(cps[0])) { showToast('Enter exactly one visible character.', 'bad'); return; }
          assign(cps[0]);
        });
        pal.appendChild(inp); pal.appendChild(ok);
      }
      box.appendChild(pal);
      if (!sel) box.appendChild(el('p', 'field-note', 'Click a key in the grid, then choose what it does.'));
      return box;
    }

    let statusEl = null;
    function statusText() {
      if (!status) return ['', ''];
      if (!status.ok) return ['bad', 'Not saved: ' + (ERR[status.error] || status.error)];
      const km = status.keymap;
      const base = 'Saved: ' + km.layers.length + ' layer' + (km.layers.length === 1 ? '' : 's') + (status.repairs ? '' : '.');
      return status.repairs ? ['warn', base + ' ' + status.repairs + ' unusable key' + (status.repairs === 1 ? '' : 's') + ' will be blank.'] : ['ok', base];
    }
    function paintStatus() {
      statusEl = el('div', 'km-status');
      paintStatusOnly();
      return statusEl;
    }
    function paintStatusOnly() {
      if (!statusEl) return;
      const [cls, txt] = statusText();
      statusEl.className = 'km-status' + (cls ? ' ' + cls : '');
      statusEl.textContent = txt || 'Valid.';
      statusEl.setAttribute('role', 'status');
    }

    // initial status
    if (draft) status = K.validate(draft);
    paint();

    return [section('Layers', [
      el('p', 'field-note', 'QMK/VIA-style layers for the Clackpad keyboard. Layer keys: hold (mo), toggle (tg), go to (to), next key only (osl). "▽" shows the home layer\'s key at that spot. Stored in the profile as keymap_v1 and exported with it; the app reads it when you switch Layers on. This grid is the preview: the live keyboard on the left cannot draw layers.'),
      host,
    ])];
  }

  return { build, ERR };
}());
