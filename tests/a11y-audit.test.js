// P4.1 — best-effort STATIC sanity check for "no unlabeled interactive nodes"
// on the main typing surface (keyboard.html). See scripts/a11y_audit.mjs's
// own header comment for exactly what this heuristic can and can't see —
// short version: it's a proximity-based text scan, NOT a real DOM/accessibility-
// tree walk (this repo has no DOM available headlessly and the build plan says
// not to add a new dependency like jsdom without strong justification), so
// this test is a regression GUARD on top of that heuristic, not a proof of
// full TalkBack correctness. Real verification is the manual pass in
// docs/MANUAL_TEST_CHECKLIST.md's Phase 4 section, on a real device.
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { execFileSync } = require('node:child_process');
const path = require('node:path');

function runAudit() {
  const scriptPath = path.join(__dirname, '..', 'scripts', 'a11y_audit.mjs');
  const out = execFileSync('node', [scriptPath, '--json'], { encoding: 'utf8' });
  return JSON.parse(out);
}

// P4.1 covered every real key-builder path (mkBBkey, mkLPKey, mkKey/mkFn, the
// suggestion-strip/ribbon builders in both portrait's refreshSugg and
// landport's updateLandStrip, the shift/alt/ctrl/mode-toggle buttons, the
// trackpad/joystick controls) — those all now carry role/aria-label and show
// 0 findings. What's left in this baseline is the settings-preview-only
// clipboard/GIF/symbols-tab/voice/sticker-editor "tools panel" (CFG.chinEdit
// sticker dragging, clipboard search box, clip cards, symbol/GIF grids, voice
// mic) — a deliberately deferred, separately-scoped gap (see the P4.1 build
// report / docs/REMAINING.md), NOT part of this plan item's enumerated
// "portrait letters / symbols+numpad / landscape split halves / emoji-mode
// key grid / punctuation row / adaptive row / code-mode symbol row" list.
// This baseline exists so that list staying at 0 doesn't silently regress —
// if this number INCREASES, something on the MAIN typing surface most likely
// just lost its label; investigate with `node scripts/a11y_audit.mjs` before
// raising the baseline. If it decreases, lower the baseline to match (don't
// leave slack) — someone made real progress on the deferred panel.
//
// 23 → 21: the tools-panel tab factory (mkTab in buildClipboard) now sets
// role/aria-label/aria-selected, which labels all NINE tabs at once — including
// the two P8/P8.1 added ('Recovery', 'Float'). Worth recording why that matters
// beyond the number: the audit keys on the VARIABLE NAME the element is built
// under, so every tab collapsed into a single `t` finding and adding tabs
// through that factory could never have moved the count. The count staying flat
// was not evidence about those two elements; labelling them at the factory is.
// 21 → 19 (merge of the parallel vernacular/quick-pull line): the merge brought
// main's sticker world-editor with a second unlabeled el/del/handle trio (+1 to
// 22); labelling that NEW trio at its factory — rather than bumping the
// baseline — dropped the count to 19. Per the rule above, lowered to match.
const BASELINE = 19;

test('a11y_audit: interactive-looking elements without role/aria-label stay at or below the known baseline', () => {
  const { count, findings } = runAudit();
  assert.ok(
    count <= BASELINE,
    `a11y_audit found ${count} unlabeled interactive-looking element(s), ` +
    `expected <= ${BASELINE}. New/changed elements:\n` +
    findings.map(f => `  - ${f.varName} near line ${f.line}`).join('\n') +
    `\nIf this is a NEW gap on the main typing surface (not the deferred tools ` +
    `panel), add role/aria-label at the source instead of raising BASELINE.`
  );
});
