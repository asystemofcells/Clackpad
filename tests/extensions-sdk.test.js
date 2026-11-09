// Extensions SDK: the Node validator and packer agree with the app's rules (docs/EXTENSIONS.md).
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const sdk = path.join(__dirname, '..', 'clackpad', 'extensions-sdk');
const hello = path.join(sdk, 'templates', 'hello');
const load = async () => ({ v: await import(path.join(sdk, 'validate.mjs')), p: await import(path.join(sdk, 'pack.mjs')) });
const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), 'cpx-'));
const copyHello = () => { const d = tmp(); fs.cpSync(hello, d, { recursive: true }); return d; };
const mutate = (d, f) => { const p = path.join(d, 'extension.json'); const m = JSON.parse(fs.readFileSync(p, 'utf8')); f(m); fs.writeFileSync(p, JSON.stringify(m)); return d; };

test('the hello starter validates, packs, and the packed file validates', async () => {
  const { v, p } = await load();
  assert.deepEqual(v.validatePath(hello), []);
  const buf = p.zipFolder(hello);
  const out = path.join(tmp(), 'hello.cpx'); fs.writeFileSync(out, buf);
  assert.deepEqual(v.validatePath(out), []);
  assert.ok(v.readZip(buf).has('pages/about.html'));
});

test('schemas are valid JSON and list the same vocabulary as the validator', async () => {
  const { v } = await load();
  const ext = JSON.parse(fs.readFileSync(path.join(sdk, 'schemas', 'extension.schema.json'), 'utf8'));
  JSON.parse(fs.readFileSync(path.join(sdk, 'schemas', 'catalog.schema.json'), 'utf8'));
  const text = JSON.stringify(ext);
  for (const p of v.FIXED_PERMS) assert.ok(text.includes(p), p);
  for (const s of v.URI_SCHEMES) assert.ok(text.includes(s), s);
  for (const t of ['insertText', 'openUri', 'saveToFolder', 'share', 'copyToClipboard', 'launchExtensionPage']) assert.ok(text.includes(t), t);
});

const bad = [
  ['unknown permission', (m) => { m.permissions = ['root']; }, 'unknown permission'],
  ['bad semver', (m) => { m.version = '1.0'; }, 'semver'],
  ['bad id', (m) => { m.id = 'Hello'; }, 'reverse-DNS'],
  ['unknown key', (m) => { m.evil = 1; }, 'unknown key'],
  ['typed without permission', (m) => { m.contributes.action[0].template = '{{typed}}'; }, 'typed:read'],
  ['unknown variable', (m) => { m.contributes.action[0].template = '{{nope}}'; }, 'unknown template variable'],
  ['hostile uri scheme', (m) => { m.contributes.action.push({ id: 'x', type: 'openUri', uriTemplate: 'javascript:alert(1)' }); }, 'literal scheme'],
  ['unknown action type', (m) => { m.contributes.action.push({ id: 'x', type: 'runShell', template: 'ls' }); }, 'unknown action type'],
  ['button to missing action', (m) => { m.contributes.toolsTab[0].ui.push({ type: 'button', label: 'x', action: 'nope' }); }, 'unknown action'],
  ['page traversal', (m) => { m.contributes.action[1].page = '../x.html'; }, 'safe relative path'],
  ['icon not png', (m) => { m.icon = 'icon.jpg'; }, '.png'],
  ['fret surface with an unknown look', (m) => { m.permissions.push('suggestions:surface'); m.contributes.suggestionSurface = [{ surface: 'frets', look: 'neon' }]; }, 'must be plate or text'],
  ['fret surface without permission', (m) => { m.contributes.suggestionSurface = [{ surface: 'frets' }]; }, 'suggestions:surface'],
];
for (const [name, f, frag] of bad) {
  test(`rejects: ${name}`, async () => {
    const { v } = await load();
    const errs = v.validatePath(mutate(copyHello(), f));
    assert.ok(errs.some((e) => e.includes(frag)), `${frag} not in ${JSON.stringify(errs)}`);
  });
}

test('missing referenced files and native code are refused', async () => {
  const { v } = await load();
  const d = copyHello(); fs.rmSync(path.join(d, 'pages', 'about.html'));
  assert.ok(v.validatePath(d).some((e) => e.includes('referenced by the manifest')));
  const d2 = copyHello(); fs.writeFileSync(path.join(d2, 'classes.dex'), 'x');
  assert.ok(v.validatePath(d2).some((e) => e.includes('forbidden file type')));
  const d3 = copyHello(); fs.writeFileSync(path.join(d3, 'blob.dat'), Buffer.from([0x7f, 0x45, 0x4c, 0x46, 2]));
  assert.ok(v.validatePath(d3).some((e) => e.includes('native or Dalvik')));
});

test('zip hazards: traversal, too many entries, bombs', async () => {
  const { v, p } = await load();
  const evil = p.zipFolder(hello);
  const patched = Buffer.from(evil.toString('latin1').split('pages/about.js').join('../es/about.js'), 'latin1');
  assert.throws(() => v.readZip(patched), /traversal|safe relative/);
  const many = tmp(); for (let i = 0; i < 201; i++) fs.writeFileSync(path.join(many, `f${i}.txt`), 'x');
  assert.throws(() => v.readZip(p.zipFolder(many)), /more than 200/);
  const bomb = tmp(); for (let i = 0; i < 4; i++) fs.writeFileSync(path.join(bomb, `z${i}.bin`), Buffer.alloc(5 * 1024 * 1024));
  const z = p.zipFolder(bomb); assert.ok(z.length < 100000);
  assert.throws(() => v.readZip(z), /more than 16 MB/);
  assert.throws(() => v.readZip(Buffer.alloc(6 * 1024 * 1024)), /larger than 5 MB/);
  assert.throws(() => v.readZip(Buffer.from('hello world, definitely not a zip')), /not a zip/);
});

test('minClackpad is checked against --host-version', async () => {
  const { v } = await load();
  assert.deepEqual(v.validatePath(hello, { hostVersion: 50 }), []);
  assert.ok(v.validatePath(hello, { hostVersion: 10 }).some((e) => e.includes('needs Clackpad build 50')));
});
