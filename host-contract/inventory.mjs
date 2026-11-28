// K0.1 inventory: derive the JS-callable bridge surface from the Kotlin sources and
// BRIDGE.md, so the host contract can be checked against what actually ships.
// Pure text parsing; no Android SDK, no network, no listener.
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
export const repoRoot = resolve(here, '..');
const kt = (f) => resolve(repoRoot, 'clackpad/app/src/main/kotlin/xyz/mdhv/clackpad', f);

// The two bridges K0 covers. GameActivity.kt carries a separate, game-only bridge
// (4 methods) that keyboard.html never calls; it is reported but not part of the contract.
export const SOURCES = {
  real: kt('HorizKeebService.kt'),
  preview: kt('PreviewBridge.kt'),
};
export const OUT_OF_SCOPE = { game: kt('GameActivity.kt') };

/** Remove // and block comments so an annotation named in KDoc is not counted. */
function stripComments(src) {
  let out = '';
  let i = 0;
  while (i < src.length) {
    const c = src[i];
    const n = src[i + 1];
    if (c === '"' && src.startsWith('"""', i)) {
      const end = src.indexOf('"""', i + 3);
      const stop = end < 0 ? src.length : end + 3;
      out += src.slice(i, stop);
      i = stop;
    } else if (c === '"') {
      let j = i + 1;
      while (j < src.length && src[j] !== '"' && src[j] !== '\n') j += src[j] === '\\' ? 2 : 1;
      out += src.slice(i, j + 1);
      i = j + 1;
    } else if (c === '/' && n === '/') {
      while (i < src.length && src[i] !== '\n') i++;
    } else if (c === '/' && n === '*') {
      const end = src.indexOf('*/', i + 2);
      const stop = end < 0 ? src.length : end + 2;
      out += src.slice(i, stop).replace(/[^\n]/g, ' ');
      i = stop;
    } else {
      out += c;
      i++;
    }
  }
  return out;
}

/** Read the parameter list starting at the "(" index, balancing nested parens. */
function readParams(s, open) {
  let depth = 0;
  for (let i = open; i < s.length; i++) {
    if (s[i] === '(') depth++;
    else if (s[i] === ')' && --depth === 0) return [s.slice(open + 1, i), i + 1];
  }
  throw new Error('unbalanced parameter list');
}

function splitTop(list) {
  const parts = [];
  let depth = 0;
  let cur = '';
  for (const ch of list) {
    if ('<([{'.includes(ch)) depth++;
    if ('>)]}'.includes(ch)) depth--;
    if (ch === ',' && depth === 0) { parts.push(cur); cur = ''; } else cur += ch;
  }
  if (cur.trim()) parts.push(cur);
  return parts.map((p) => p.trim()).filter(Boolean);
}

/** Every @JavascriptInterface method in one Kotlin source, in file order. */
export function parseKotlinBridge(path) {
  const src = stripComments(readFileSync(path, 'utf8'));
  const re = /@JavascriptInterface\s+fun\s+(\w+)\s*\(/g;
  const methods = [];
  let m;
  while ((m = re.exec(src))) {
    const open = m.index + m[0].length - 1;
    const [params, after] = readParams(src, open);
    const ret = /^\s*:\s*([\w.<>?, ]+?)\s*(?:=|\{|$)/m.exec(src.slice(after, after + 80));
    methods.push({
      name: m[1],
      args: splitTop(params).map((p) => {
        const [name, type] = p.split(/:\s*/);
        return { name: name.trim(), type: (type || '').replace(/\s*=.*$/, '').trim(), optional: /=/.test(p) };
      }),
      returns: ret && !/^\s*[=({]/.test(src.slice(after, after + 3)) ? ret[1].trim() : 'Unit',
    });
  }
  return methods;
}

/** Method names that BRIDGE.md documents as table rows, before its Kotlin->JS section. */
export function parseBridgeDoc(path = resolve(repoRoot, 'docs/BRIDGE.md')) {
  const text = readFileSync(path, 'utf8');
  const cut = text.indexOf('## Kotlin → JS pushes');
  const region = cut < 0 ? text : text.slice(0, cut);
  const names = [];
  for (const line of region.split('\n')) {
    const m = /^\|\s*`(\w+)`\s*\|/.exec(line);
    if (m) names.push(m[1]);
  }
  return names;
}

export function inventory() {
  const real = parseKotlinBridge(SOURCES.real);
  const preview = parseKotlinBridge(SOURCES.preview);
  const game = parseKotlinBridge(OUT_OF_SCOPE.game);
  const doc = parseBridgeDoc();
  const unique = (xs) => [...new Set(xs)];
  const realNames = unique(real.map((x) => x.name));
  const previewNames = unique(preview.map((x) => x.name));
  return {
    real, preview, game, doc,
    realNames, previewNames,
    union: unique([...realNames, ...previewNames]).sort(),
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const inv = inventory();
  console.log(`HorizKeebService @JavascriptInterface methods : ${inv.real.length} (${inv.realNames.length} unique)`);
  console.log(`PreviewBridge   @JavascriptInterface methods : ${inv.preview.length} (${inv.previewNames.length} unique)`);
  console.log(`Union of unique names (contract scope)        : ${inv.union.length}`);
  console.log(`BRIDGE.md method rows                         : ${inv.doc.length}`);
  console.log(`GameActivity (out of scope)                   : ${inv.game.length}`);
}
