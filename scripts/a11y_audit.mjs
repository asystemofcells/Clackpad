#!/usr/bin/env node
// P4.1 — best-effort STATIC sanity check for "no unlabeled interactive nodes"
// (the plan's P4.1 DoD). This is NOT a real DOM audit: this repo's headless
// test harness (scripts/extract_logic.mjs / tests/*.test.js) only ever
// extracts small DOM-free logic blocks out of keyboard.html into a Node
// module — there is no actual DOM here to walk (no jsdom dependency, and the
// build-plan instructions say not to add new deps without strong
// justification). A real accessibility-tree audit needs a live browser/
// WebView; that's the manual TalkBack pass in docs/MANUAL_TEST_CHECKLIST.md,
// which a human must run on-device.
//
// What this script actually does instead: scans the raw keyboard.html source
// text for the shape "a variable is assigned a freshly created <div>/<button>
// element, and later (within a following window of lines) that SAME variable
// gets a click/pointer/touch listener attached" — i.e. "looks interactive".
// For every such variable, it then checks whether `role=` / `setAttribute
// ('role'` or `aria-label` / `setAttribute('aria-label'` also appears on that
// variable within the same window. Anything interactive-looking with neither
// is reported as a candidate gap.
//
// Known, accepted limitations of this heuristic (why it can both over- and
// under-report, and why its count is read as "roughly none/small", not an
// exact figure):
//  - It's line-proximity based, not a real parse: it doesn't understand
//    function/block scope, so a variable name reused in a different function
//    far enough away can spuriously "borrow" an aria-label that belongs to a
//    same-named variable elsewhere (or vice versa, missing one that's just
//    outside the window). The window is generous (40 lines) specifically to
//    reduce false positives at the cost of occasionally missing a real gap.
//  - It can't see labels applied INSIDE a shared factory function and then
//    reused via a stored element reference from many call sites (it handles
//    the common "assign → attribute → listener, all inline" shape well,
//    which is how this codebase's key builders are written after P4.1).
//  - Purely decorative divs (glows, spacers, backdrops) that never get a
//    click/pointer/touch listener are correctly excluded — that's the whole
//    point of requiring "looks interactive" first.
//
// Usage: node scripts/a11y_audit.mjs [--json]
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const repoRoot = join(__dirname, '..');
const srcPath = join(repoRoot, 'bb-keyboard/app/src/main/assets/keyboard.html');
const src = readFileSync(srcPath, 'utf8');
const lines = src.split('\n');

const WINDOW = 40; // lines to look ahead/around for listeners + a11y attrs

// Match "let/const X = document.createElement('div'|'button')" OR a bare
// reassignment "X = document.createElement(...)" (many of this file's
// module-level element vars are declared with `let x=null` far above and
// assigned later without a redundant const/let).
const CREATE_RE = /\b(?:(?:const|let)\s+)?([A-Za-z_$][\w$]*)\s*=\s*document\.createElement\(\s*['"](div|button)['"]\s*\)/g;
const LISTENER_RE = (name) => new RegExp(
  `\\b${name}\\.addEventListener\\(\\s*['"](click|pointerdown|pointerup|touchstart|touchend)['"]`
);
const ARIA_RE = (name) => new RegExp(
  `\\b${name}\\.setAttribute\\(\\s*['"](role|aria-label|aria-pressed)['"]`
);

const findings = [];
let m;
while ((m = CREATE_RE.exec(src))) {
  const varName = m[1];
  if (varName === 'd' && false) {} // placeholder, keep lint quiet
  const lineIdx = src.slice(0, m.index).split('\n').length - 1;
  const windowStart = Math.max(0, lineIdx - 5);
  const windowEnd = Math.min(lines.length, lineIdx + WINDOW);
  const windowText = lines.slice(windowStart, windowEnd).join('\n');
  const hasListener = LISTENER_RE(varName).test(windowText);
  if (!hasListener) continue; // not interactive-looking; skip (e.g. decorative divs)
  const hasAria = ARIA_RE(varName).test(windowText);
  if (!hasAria) {
    findings.push({ varName, line: lineIdx + 1 });
  }
}

const jsonMode = process.argv.includes('--json');
if (jsonMode) {
  process.stdout.write(JSON.stringify({ count: findings.length, findings }, null, 2) + '\n');
} else {
  console.log(`a11y_audit: scanned ${lines.length} lines of keyboard.html`);
  console.log(`a11y_audit: ${findings.length} interactive-looking div/button element(s) with no nearby role/aria-label/aria-pressed setAttribute call:`);
  for (const f of findings) {
    console.log(`  - ${f.varName} (created near line ${f.line})`);
  }
  if (findings.length === 0) {
    console.log('a11y_audit: none found by this heuristic.');
  }
}
process.exitCode = 0; // informational by default; tests/a11y-audit.test.js enforces the threshold
