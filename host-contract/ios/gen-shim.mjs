// Generates apple/Shared/Resources/clackpad-ios-shim.js from host-contract.json + ios/capabilities.json.
// `node ios/gen-shim.mjs` writes it; `node ios/gen-shim.mjs --check` fails if the file is stale.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
export const OUT = path.resolve(here, '../../apple/Shared/Resources/clackpad-ios-shim.js');
export const ASSET_SCHEME = 'clackpad-asset';

export function build() {
  const contract = JSON.parse(fs.readFileSync(path.join(here, '../host-contract.json'), 'utf8'));
  const caps = JSON.parse(fs.readFileSync(path.join(here, 'capabilities.json'), 'utf8'));
  const tpl = fs.readFileSync(path.join(here, 'shim.runtime.js'), 'utf8');
  const methods = {};
  for (const name of Object.keys(contract.methods).sort()) {
    const m = contract.methods[name];
    methods[name] = { cls: m.class, cap: m.capability, ret: m.returns };
  }
  const known = new Set(Object.values(methods).map((m) => m.cap));
  for (const c of [...Object.keys(caps.supported), ...Object.keys(caps.hidden)]) {
    if (!known.has(c)) throw new Error('capabilities.json names unknown capability ' + c);
  }
  for (const c of known) {
    if (!(c in caps.supported) && !(c in caps.hidden)) throw new Error('capability ' + c + ' is neither supported nor hidden');
  }
  return tpl
    .replace('/*__METHODS__*/', JSON.stringify(methods))
    .replace('/*__SUPPORTED__*/', JSON.stringify(Object.keys(caps.supported).sort()))
    .replace('/*__ASSET_SCHEME__*/', JSON.stringify(ASSET_SCHEME));
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const out = build();
  if (process.argv.includes('--check')) {
    const cur = fs.existsSync(OUT) ? fs.readFileSync(OUT, 'utf8') : '';
    if (cur !== out) { console.error('clackpad-ios-shim.js is stale; run node ios/gen-shim.mjs'); process.exit(1); }
    console.log('shim up to date');
  } else {
    fs.mkdirSync(path.dirname(OUT), { recursive: true });
    fs.writeFileSync(OUT, out);
    console.log('wrote ' + OUT);
  }
}
