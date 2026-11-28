#!/usr/bin/env node
// item10-l — builds the self-contained static bundle GitHub Pages (or any
// static host) actually serves for the web configurator, at `dist/`.
//
// WHY THIS EXISTS: studio.html's live preview fetches the real keyboard
// source with a RELATIVE path — `../clackpad/app/src/main/assets/keyboard.html`
// (see that fetch() call in web-config/studio.html) — because the preview
// must run the exact production file, not a copy hand-maintained in
// web-config/. That path only resolves when `web-config/` and `clackpad/`
// are SIBLINGS on whatever is serving the page. Publishing the whole repo
// as-is would technically satisfy that (web-config/ and clackpad/ ARE
// siblings at the repo root) but would also publish web-config's PNG
// evidence directories (verification-p1/p3/p4/dict/dict-multi — screenshots
// from prior verification passes, megabytes each) and the entire Android
// source tree, neither of which belongs in a public static-site artifact.
//
// So this script reproduces JUST the sibling relationship the fetch needs,
// inside a small `dist/` directory:
//
//   dist/
//     studio/
//       index.html         (web-config/index.html, verbatim)
//       studio.html         (web-config/studio.html, verbatim)
//       shared/             (web-config/shared/*, verbatim)
//     clackpad/app/src/main/assets/keyboard.html   (the real production file)
//
// `dist/studio/studio.html`'s `../clackpad/app/src/main/assets/keyboard.html`
// resolves to `dist/clackpad/app/src/main/assets/keyboard.html` — the exact
// same relative depth as the source tree, just rooted at `dist/` instead of
// the repo root. Serving `dist/` (not the repo root) as the Pages artifact
// is what "the repo-root dependency is gone" (this item's own verify step)
// means: `dist/` is deployable in isolation, with nothing else from the
// repo riding along.
//
// Usage: node scripts/build_studio.mjs [--out <dir>]
// Then:  npx http-server dist  (or python3 -m http.server, from dist/)
//        -> open /studio/studio.html and confirm the preview renders.

import { existsSync, mkdirSync, cpSync, rmSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = resolve(__dirname, '..');

function outDirFromArgs() {
  const i = process.argv.indexOf('--out');
  if (i >= 0 && process.argv[i + 1]) return resolve(process.cwd(), process.argv[i + 1]);
  return join(REPO_ROOT, 'dist');
}

const OUT = outDirFromArgs();
const STUDIO_OUT = join(OUT, 'studio');
const KEYBOARD_SRC = join(REPO_ROOT, 'clackpad/app/src/main/assets/keyboard.html');
const KEYBOARD_OUT = join(OUT, 'clackpad/app/src/main/assets/keyboard.html');

function must(path, what) {
  if (!existsSync(path)) {
    console.error(`build_studio: missing ${what} at ${path}`);
    process.exit(1);
  }
}

must(join(REPO_ROOT, 'web-config/index.html'), 'web-config/index.html');
must(join(REPO_ROOT, 'web-config/studio.html'), 'web-config/studio.html');
must(join(REPO_ROOT, 'web-config/shared'), 'web-config/shared/');
must(KEYBOARD_SRC, 'clackpad/app/src/main/assets/keyboard.html');

rmSync(OUT, { recursive: true, force: true });
mkdirSync(STUDIO_OUT, { recursive: true });
mkdirSync(dirname(KEYBOARD_OUT), { recursive: true });

// Only these three — NOT the whole web-config/ directory (verification-p1,
// verification-p3, verification-p4, verification-dict, verification-dict-multi
// are PNG evidence dirs, not part of the shipped page — see this file's own
// header comment).
cpSync(join(REPO_ROOT, 'web-config/index.html'), join(STUDIO_OUT, 'index.html'));
cpSync(join(REPO_ROOT, 'web-config/studio.html'), join(STUDIO_OUT, 'studio.html'));
// Extension Studio imports the SDK's own pure modules from ../clackpad/extensions-sdk/ (the same relative place as in the repo),
// so it applies exactly the rules `node validate.mjs` does. Only what the page loads, not the CLI scripts.
cpSync(join(REPO_ROOT, 'web-config/extension-studio.html'), join(STUDIO_OUT, 'extension-studio.html'));
const SDK_SRC = join(REPO_ROOT, 'clackpad/extensions-sdk');
const SDK_OUT = join(OUT, 'clackpad/extensions-sdk');
for (const f of ['validate-core.mjs', 'zip-core.mjs']) { must(join(SDK_SRC, f), `clackpad/extensions-sdk/${f}`); }
mkdirSync(SDK_OUT, { recursive: true });
cpSync(join(SDK_SRC, 'validate-core.mjs'), join(SDK_OUT, 'validate-core.mjs'));
cpSync(join(SDK_SRC, 'zip-core.mjs'), join(SDK_OUT, 'zip-core.mjs'));
cpSync(join(SDK_SRC, 'templates'), join(SDK_OUT, 'templates'), { recursive: true });
cpSync(join(REPO_ROOT, 'web-config/shared'), join(STUDIO_OUT, 'shared'), { recursive: true });

// The real production keyboard, at the same relative depth studio.html's
// fetch() expects — see the header comment for the exact path arithmetic.
cpSync(KEYBOARD_SRC, KEYBOARD_OUT);

console.log(`build_studio: wrote ${OUT}`);
console.log('  dist/studio/index.html');
console.log('  dist/studio/studio.html');
console.log('  dist/studio/extension-studio.html');
console.log('  dist/clackpad/extensions-sdk/ (validate-core, zip-core, templates)');
console.log('  dist/studio/shared/');
console.log('  dist/clackpad/app/src/main/assets/keyboard.html');
