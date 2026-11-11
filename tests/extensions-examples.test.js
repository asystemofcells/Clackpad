// The two installable example extensions (extensions/): valid, deterministic packs, an index that matches the built files.
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

const root = path.join(__dirname, '..');
const ext = path.join(root, 'extensions');
const sdk = path.join(root, 'clackpad', 'extensions-sdk');
const load = async () => ({ v: await import(path.join(sdk, 'validate.mjs')), p: await import(path.join(sdk, 'pack.mjs')) });
const dirs = ['blackberry-style-frets', 'send-to-obsidian'];
const sha = (b) => crypto.createHash('sha256').update(b).digest('hex');

for (const d of dirs) {
  test(`${d} validates, packs deterministically, and the packed file validates`, async () => {
    const { v, p } = await load();
    assert.deepEqual(v.validatePath(path.join(ext, d)), []);
    const a = p.zipFolder(path.join(ext, d)); const b = p.zipFolder(path.join(ext, d));
    assert.ok(a.equals(b));
    const m = JSON.parse(fs.readFileSync(path.join(ext, d, 'extension.json'), 'utf8'));
    const built = fs.readFileSync(path.join(ext, 'dist', `${m.id}-${m.version}.cpx`));
    assert.ok(a.equals(built), 'dist is stale: run extensions/build.sh');
    assert.deepEqual(v.validatePath(path.join(ext, 'dist', `${m.id}-${m.version}.cpx`)), []);
    for (const f of ['README.md', 'LICENSE', 'CHANGELOG.md', 'NOTICE.md', 'icon.png']) assert.ok(fs.existsSync(path.join(ext, d, f)), f);
  });

  test(`${d} contains no third-party marks`, () => {
    for (const f of fs.readdirSync(path.join(ext, d))) {
      if (!/\.(md|json)$|^LICENSE$/.test(f)) continue;
      const t = fs.readFileSync(path.join(ext, d, f), 'utf8').toLowerCase();
      assert.ok(!t.includes('blackberry') && !/\brim\b/.test(t), f);
    }
    assert.match(fs.readFileSync(path.join(ext, d, 'NOTICE.md'), 'utf8'), /not affiliated/i);
  });
}

test('index.json matches the built packages and the catalog schema shape', async () => {
  const idx = JSON.parse(fs.readFileSync(path.join(ext, 'index.json'), 'utf8'));
  assert.equal(idx.schema, 'clackpad-catalog/1');
  assert.equal(idx.extensions.length, 2);
  const ids = idx.extensions.map((e) => e.id);
  assert.deepEqual(ids, [...ids].sort());
  for (const e of idx.extensions) {
    const file = e.package.split('/').pop();
    assert.equal(e.package, `https://raw.githubusercontent.com/mbaliga/clackpad-extensions/main/dist/${file}`);
    assert.equal(e.sha256, sha(fs.readFileSync(path.join(ext, 'dist', file))));
    assert.match(e.sha256, /^[0-9a-f]{64}$/);
    assert.ok(['official', 'community', 'fan-made'].includes(e.status));
    assert.equal(e.noncommercial, true);
    assert.ok(e.description.length <= 140 && e.name.length <= 40);
  }
  assert.equal(idx.extensions.find((e) => e.id === 'dev.asystemofcells.frets.bbstyle').status, 'fan-made');
});

test('the validator understands the new template, append and surface rules', async () => {
  const { v } = await load();
  const m = JSON.parse(fs.readFileSync(path.join(ext, 'send-to-obsidian', 'extension.json'), 'utf8'));
  const errs = (f) => { const c = JSON.parse(JSON.stringify(m)); f(c); return v.validateManifest(c).errors; };
  assert.ok(errs((c) => { c.contributes.action[0].template = '{{#config.mode=new}}x'; }).some((e) => e.includes('never closed')));
  assert.ok(errs((c) => { c.contributes.action[0].appendWhen.in = ['nope']; }).some((e) => e.includes('is not an option')));
  assert.ok(errs((c) => { c.contributes.settingsPage.fields[3].default = '{{typed}}'; }).some((e) => e.includes('not allowed in an option template')));
  const f = JSON.parse(fs.readFileSync(path.join(ext, 'blackberry-style-frets', 'extension.json'), 'utf8'));
  const lk = JSON.parse(JSON.stringify(f));
  lk.contributes.suggestionSurface[0].look = 'neon';
  assert.ok(v.validateManifest(lk).errors.some((e) => e.includes('must be plate or text')));
  const lk2 = JSON.parse(JSON.stringify(f));
  lk2.contributes.settingsPage.fields.find((x) => x.key === 'look').options.push({ value: 'neon', label: 'Neon' });
  assert.ok(v.validateManifest(lk2).errors.some((e) => e.includes('is not valid for look')));
  assert.equal(f.contributes.suggestionSurface[0].look, 'plate');
  assert.equal(f.version, '1.1.0');
  f.contributes.suggestionSurface[0].fromConfig.gesture = 'count';
  assert.ok(v.validateManifest(f).errors.some((e) => e.includes('needs a choice option')));
});
