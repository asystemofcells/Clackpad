#!/usr/bin/env node
// Pack an extension folder into a .cpx (a zip) and print its size and sha256. Zero dependencies.
//   node pack.mjs <folder> [out.cpx]
// Validates first (same rules as validate.mjs) and refuses to write an invalid package.
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { validatePath } from './validate.mjs';

const TABLE = (() => { const t = new Uint32Array(256); for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; t[n] = c >>> 0; } return t; })();
const crc32 = (b) => { let c = 0xffffffff; for (let i = 0; i < b.length; i++) c = TABLE[(c ^ b[i]) & 0xff] ^ (c >>> 8); return (c ^ 0xffffffff) >>> 0; };

export function zipFolder(dir) {
  const names = [];
  const walk = (d) => { for (const e of fs.readdirSync(d, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))) { if (e.name.startsWith('.')) continue; const f = path.join(d, e.name); if (e.isDirectory()) walk(f); else names.push(path.relative(dir, f).split(path.sep).join('/')); } };
  walk(dir);
  const local = []; const central = []; let offset = 0;
  for (const name of names) {
    const data = fs.readFileSync(path.join(dir, name)); const comp = zlib.deflateRawSync(data, { level: 9 });
    const nb = Buffer.from(name, 'utf8'); const crc = crc32(data);
    const lh = Buffer.alloc(30); lh.writeUInt32LE(0x04034b50, 0); lh.writeUInt16LE(20, 4); lh.writeUInt16LE(0x0800, 6); lh.writeUInt16LE(8, 8);
    lh.writeUInt16LE(0, 10); lh.writeUInt16LE(0x21, 12); lh.writeUInt32LE(crc, 14); lh.writeUInt32LE(comp.length, 18); lh.writeUInt32LE(data.length, 22); lh.writeUInt16LE(nb.length, 26);
    local.push(lh, nb, comp);
    const ch = Buffer.alloc(46); ch.writeUInt32LE(0x02014b50, 0); ch.writeUInt16LE((3 << 8) | 20, 4); ch.writeUInt16LE(20, 6); ch.writeUInt16LE(0x0800, 8); ch.writeUInt16LE(8, 10);
    ch.writeUInt16LE(0, 12); ch.writeUInt16LE(0x21, 14); ch.writeUInt32LE(crc, 16); ch.writeUInt32LE(comp.length, 20); ch.writeUInt32LE(data.length, 24); ch.writeUInt16LE(nb.length, 28);
    ch.writeUInt32LE((0o100644 << 16) >>> 0, 38); ch.writeUInt32LE(offset, 42);
    central.push(ch, nb);
    offset += 30 + nb.length + comp.length;
  }
  const cd = Buffer.concat(central);
  const end = Buffer.alloc(22); end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(names.length, 8); end.writeUInt16LE(names.length, 10); end.writeUInt32LE(cd.length, 12); end.writeUInt32LE(offset, 16);
  return Buffer.concat([...local, cd, end]);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [dir, outArg] = process.argv.slice(2);
  if (!dir) { console.error('usage: node pack.mjs <folder> [out.cpx]'); process.exit(2); }
  const errors = validatePath(dir);
  if (errors.length) { console.error(`not packing: ${errors.length} problem(s)`); for (const e of errors) console.error(`  - ${e}`); process.exit(1); }
  const id = JSON.parse(fs.readFileSync(path.join(dir, 'extension.json'), 'utf8'));
  const out = outArg || `${id.id}-${id.version}.cpx`;
  const buf = zipFolder(dir);
  if (buf.length > 5 * 1024 * 1024) { console.error('package is larger than 5 MB'); process.exit(1); }
  fs.writeFileSync(out, buf);
  const again = validatePath(out);
  if (again.length) { console.error('packed file failed validation:', again); process.exit(1); }
  console.log(`${out}  ${buf.length} bytes\nsha256 ${crypto.createHash('sha256').update(buf).digest('hex')}`);
}
