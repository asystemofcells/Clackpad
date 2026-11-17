'use strict';
// Loads ubuntu-touch/qml/core/*.js the way QML's JS engine does, so the exact
// shipped files are tested. QML `.pragma library` scripts get their own scope; a
// `.import "X.js" as Y` binds Y to X's top-level exports. We emulate that with
// one vm context per file. No file is modified or transpiled.
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const CORE = path.join(__dirname, '..', 'qml', 'core');
const cache = new Map();

function load(name) {
  if (cache.has(name)) return cache.get(name);
  const src = fs.readFileSync(path.join(CORE, name), 'utf8');
  const sandbox = {};
  const body = src.split('\n').map((line) => {
    const m = line.match(/^\.import\s+"([^"]+)"\s+as\s+(\w+)\s*$/);
    if (m) { sandbox[m[2]] = load(m[1]); return ''; }
    if (/^\.pragma\s+library\s*$/.test(line)) return '';
    return line;
  }).join('\n');
  vm.createContext(sandbox);
  // Top-level `function`/`var` declarations become sandbox properties, which is
  // the QML library-script export surface. `const`/`let` would not (QML-JS has
  // none either at this level).
  vm.runInContext(body, sandbox, { filename: name });
  cache.set(name, sandbox);
  return sandbox;
}

module.exports = {
  Autocorrect: load('Autocorrect.js'),
  CasingRules: load('CasingRules.js'),
  ContractionRules: load('ContractionRules.js'),
  GlideDecoder: load('GlideDecoder.js'),
  KeyboardLayout: load('KeyboardLayout.js'),
  Suggest: load('Suggest.js'),
  TypingEngine: load('TypingEngine.js'),
  load,
};
