#!/usr/bin/env node
// Convert Hyle Design System tokens (W3C DTCG, tokens/*.json) into a Clackpad theme pack (.cptheme).
// Mirrors ThemeDtcg.kt (ThemePack.fromDtcg) step for step: same mapping file, same type conversions.
// The app re-validates on install (bounds, contrast auto-correction), so this only assembles the pack.
//
//   node scripts/hyle_tokens_to_theme.mjs <hyle tokens dir | hyle repo> <mapping.json> <out.cptheme|out.json>
//
// Does not read or write anything in the Hyle repo beyond reading tokens/*.json. No dependencies.
import { readFileSync, readdirSync, writeFileSync, existsSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { deflateRawSync } from 'node:zlib';

const FORMAT = 'clackpad-theme/1';

function loadTokens(dirArg) {
  const dir = existsSync(join(dirArg, 'tokens')) ? join(dirArg, 'tokens') : dirArg;
  const merged = {};
  for (const f of readdirSync(dir).filter((n) => n.endsWith('.json')).sort()) {
    Object.assign(merged, JSON.parse(readFileSync(join(dir, f), 'utf8'))); // top-level groups are disjoint
  }
  return merged;
}

function lookup(root, path) {
  let cur = root;
  for (const seg of path.split('.')) {
    if (cur === null || typeof cur !== 'object' || !(seg in cur)) return null;
    cur = cur[seg];
  }
  return cur && typeof cur === 'object' && '$value' in cur ? cur : null;
}

function convert(root, token, target, warnings) {
  let t = token;
  for (let hops = 0; ; hops++) {
    const raw = t.$value;
    if (typeof raw === 'string' && raw.startsWith('{') && raw.endsWith('}')) {
      if (hops >= 8) return null;
      t = lookup(root, raw.slice(1, -1));
      if (!t) return null;
    } else break;
  }
  const raw = t.$value;
  switch (t.$type ?? '') {
    case 'color': return typeof raw === 'string' ? raw : null;
    case 'dimension': case 'duration': case 'number': case 'fontWeight': {
      if (typeof raw === 'number') return raw;
      const n = parseFloat(String(raw).trim().replace(/px$|ms$/, ''));
      return Number.isNaN(n) ? null : n;
    }
    case 'shadow': {
      // "0 12px 24px -6px rgba(...)": the 3rd length is the blur radius.
      const lengths = String(raw).split('rgba')[0].split('#')[0];
      const nums = [...lengths.matchAll(/-?\d+(?:\.\d+)?/g)].map((m) => parseFloat(m[0]));
      return nums.length < 3 ? null : Math.min(1, Math.max(0, nums[2] / 32));
    }
    case 'fontFamily': {
      const first = String(raw).toLowerCase().split(',')[0];
      return first.includes('mono') ? 'mono' : first.includes('serif') && !first.includes('sans') ? 'serif' : 'sans';
    }
    default: warnings.push(`map: unsupported $type '${t.$type}' for ${target}`); return null;
  }
}

function setPath(root, path, v) {
  const segs = path.split('.');
  let cur = root;
  for (const s of segs.slice(0, -1)) {
    if (typeof cur[s] !== 'object' || cur[s] === null) cur[s] = {};
    cur = cur[s];
  }
  cur[segs.at(-1)] = v;
}

export function buildPack(tokens, mapping) {
  const warnings = [];
  const pack = { format: FORMAT };
  for (const k of ['id', 'name', 'author', 'version', 'description']) if (mapping.meta?.[k] !== undefined) pack[k] = mapping.meta[k];
  for (const [target, src] of Object.entries(mapping.map ?? {})) {
    const tok = lookup(tokens, src);
    if (!tok) { warnings.push(`map: token '${src}' not found (for ${target})`); continue; }
    const v = convert(tokens, tok, target, warnings);
    if (v === null) { warnings.push(`map: token '${src}' could not be converted for ${target}`); continue; }
    setPath(pack, target, v);
  }
  for (const [k, v] of Object.entries(mapping.set ?? {})) setPath(pack, k, v);
  if (pack.keys?.style && typeof pack.keys.style === 'object') {
    pack.keys.style.type ??= 'parametric';
    pack.keys.style.form ??= 'flat';
  }
  return { pack, warnings };
}

// ── minimal zip writer (single stored/deflated entry set), so there is no npm dependency ──
const CRC = new Int32Array(256).map((_, n) => { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; return c; });
const crc32 = (buf) => { let c = -1; for (const b of buf) c = CRC[(c ^ b) & 0xff] ^ (c >>> 8); return (c ^ -1) >>> 0; };

function zip(files) {
  const parts = []; const central = []; let offset = 0;
  for (const [name, data] of Object.entries(files)) {
    const nameBuf = Buffer.from(name); const comp = deflateRawSync(data); const crc = crc32(data);
    const h = Buffer.alloc(30); h.writeUInt32LE(0x04034b50, 0); h.writeUInt16LE(20, 4); h.writeUInt16LE(0x0800, 6); h.writeUInt16LE(8, 8);
    h.writeUInt16LE(0, 10); h.writeUInt16LE(0x21, 12); // fixed 1980-01-01 so output is reproducible
    h.writeUInt32LE(crc, 14); h.writeUInt32LE(comp.length, 18); h.writeUInt32LE(data.length, 22); h.writeUInt16LE(nameBuf.length, 26);
    parts.push(h, nameBuf, comp);
    const c = Buffer.alloc(46); c.writeUInt32LE(0x02014b50, 0); c.writeUInt16LE(20, 4); c.writeUInt16LE(20, 6); c.writeUInt16LE(0x0800, 8); c.writeUInt16LE(8, 10);
    c.writeUInt16LE(0, 12); c.writeUInt16LE(0x21, 14); c.writeUInt32LE(crc, 16); c.writeUInt32LE(comp.length, 20); c.writeUInt32LE(data.length, 24);
    c.writeUInt16LE(nameBuf.length, 28); c.writeUInt32LE(offset, 42);
    central.push(c, nameBuf);
    offset += 30 + nameBuf.length + comp.length;
  }
  const cd = Buffer.concat(central);
  const end = Buffer.alloc(22); end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(Object.keys(files).length, 8); end.writeUInt16LE(Object.keys(files).length, 10);
  end.writeUInt32LE(cd.length, 12); end.writeUInt32LE(offset, 16);
  return Buffer.concat([...parts, cd, end]);
}

if (process.argv[1] && import.meta.url === new URL(`file://${process.argv[1]}`).href) {
  const [tokensArg, mappingArg, outArg] = process.argv.slice(2);
  if (!tokensArg || !mappingArg || !outArg || !existsSync(tokensArg) || !statSync(tokensArg).isDirectory()) {
    console.error('usage: node scripts/hyle_tokens_to_theme.mjs <hyle repo | tokens dir> <mapping.json> <out.cptheme | out.json>');
    process.exit(2);
  }
  const { pack, warnings } = buildPack(loadTokens(tokensArg), JSON.parse(readFileSync(mappingArg, 'utf8')));
  warnings.forEach((w) => console.error('warning:', w));
  const json = JSON.stringify(pack, null, 2) + '\n';
  writeFileSync(outArg, outArg.endsWith('.json') ? json : zip({ 'theme.json': Buffer.from(json) }));
  console.error(`wrote ${outArg} (${pack.id})`);
}
