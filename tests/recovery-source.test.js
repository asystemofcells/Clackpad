// P8.1 — source-level invariant guard for the Kotlin half of the typed-content
// recovery buffer.
//
// WHY THIS FILE IS A TEXT SCAN AND NOT A UNIT TEST. The buffer lives in
// HorizKeebService.kt because §11.5's re-entry item 3 requires the privacy gate
// to be enforced in Kotlin at the point of capture, not in JS (see
// docs/ARCHITECTURE_NOTES.md §11.7). This project has no Kotlin test source set,
// and adding JUnit + Robolectric to unit-test an InputMethodService would be two
// new gradle dependencies for one feature — which the project's rules do not
// allow without strong justification, and which would not actually be the
// strongest available check anyway.
//
// The strongest available check is this: the design's central claim is a
// STRUCTURAL one — "the recovery buffer cannot contain text the keyboard did not
// author, because it has no code path that reads the field." That claim is not a
// property of any single function's return value; it is a property of the whole
// capture path, and it is falsified the moment somebody adds a getTextBeforeCursor
// to it during an unrelated refactor. A text scan catches exactly that, cheaply,
// with zero new dependencies. Runtime behaviour is covered by
// docs/MANUAL_TEST_CHECKLIST.md §10 on a real device (re-entry item 5).
//
// If one of these fails, DO NOT relax the assertion — re-read §11.7 first. Each
// one is load-bearing for a specific objection §11.5 raised.
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const path = require('node:path');

const KT = path.join(__dirname, '..', 'clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/HorizKeebService.kt');
const src = readFileSync(KT, 'utf8');
const HTML = path.join(__dirname, '..', 'clackpad/app/src/main/assets/keyboard.html');
const html = readFileSync(HTML, 'utf8');

/**
 * Blank out comments and string-literal contents, preserving byte offsets and
 * line structure so slices/regexes below still line up with the real file.
 *
 * This matters more than it looks. The P8.1 block's own kdoc says, in prose,
 * "not one capture site calls getExtractedText" and "there is deliberately no
 * `pinned` flag" — so a naive text scan for those words finds them in the
 * documentation that promises their absence and fails. Scanning CODE only is
 * what makes these assertions mean what they say.
 */
function stripCommentsAndStrings(text) {
  const out = text.split('');
  let i = 0;
  const blank = (from, to) => { for (let k = from; k < to && k < out.length; k++) if (out[k] !== '\n') out[k] = ' '; };
  while (i < text.length) {
    const two = text.substr(i, 2);
    if (two === '//') { const nl = text.indexOf('\n', i); const end = nl === -1 ? text.length : nl; blank(i, end); i = end; }
    else if (two === '/*') { const end = text.indexOf('*/', i + 2); const stop = end === -1 ? text.length : end + 2; blank(i, stop); i = stop; }
    else if (text.substr(i, 3) === '"""') {
      const end = text.indexOf('"""', i + 3); const stop = end === -1 ? text.length : end + 3;
      blank(i + 3, stop - 3); i = stop;   // keep the delimiters, blank the contents
    } else if (text[i] === '"') {
      let j = i + 1;
      while (j < text.length && text[j] !== '"' && text[j] !== '\n') { if (text[j] === '\\') j++; j++; }
      blank(i + 1, j); i = j + 1;
    } else i++;
  }
  return out.join('');
}

/** Code-only view of the file (comments + string contents blanked). */
const code = stripCommentsAndStrings(src);

/** RAW text of the P8.1 block — for the few checks where the thing being
 *  asserted IS a string literal (pref keys, metric names), which the code-only
 *  view deliberately blanks out. */
function recoveryBlockRaw() {
  const start = src.indexOf('// P8.1 — typed-content recovery buffer.');
  const end = src.indexOf('private fun jsonStringArray', start);
  return src.slice(start, end);
}

/** The contiguous P8.1 core block: the ledger, the capture funnel, the sweep.
 *  Located in the RAW source (the marker is a comment) but returned from the
 *  code-only view, at the same offsets. */
function recoveryBlock() {
  const start = src.indexOf('// P8.1 — typed-content recovery buffer.');
  assert.notEqual(start, -1, 'P8.1 block header not found — was the block renamed?');
  const end = src.indexOf('private fun jsonStringArray', start);
  assert.notEqual(end, -1, 'P8.1 block end marker not found');
  return code.slice(start, end);
}

/** Body of a named private fun, from the code-only view. Handles both block
 *  bodies (`fun f() { … }`) and expression bodies (`fun f(): T = …`) — several
 *  of the gates below are one-line expression functions. */
function funBody(name, prefix = 'private fun ') {
  const sig = code.indexOf(`${prefix}${name}(`);
  assert.notEqual(sig, -1, `function ${name} not found`);
  const brace = code.indexOf('{', sig);
  const eq = code.indexOf('=', sig);
  const nl = code.indexOf('\n', sig);
  // Expression body: an '=' appears before any '{' and on the signature's own line.
  if (eq !== -1 && (brace === -1 || eq < brace) && eq < nl) return code.slice(sig, nl);
  assert.notEqual(brace, -1, `function ${name} has neither a block nor an expression body`);
  let depth = 0;
  for (let i = brace; i < code.length; i++) {
    if (code[i] === '{') depth++;
    else if (code[i] === '}' && --depth === 0) return code.slice(brace, i + 1);
  }
  throw new Error(`unbalanced braces in ${name}`);
}

/** Name of the innermost `fun` declared before [offset], in the code-only view.
 *  Good enough to attribute a call site to its enclosing method here: every
 *  function in this file is declared with a plain `fun name(`, and none of the
 *  call sites below sit inside a nested local function. */
function enclosingFun(offset) {
  const before = code.slice(0, offset);
  const m = [...before.matchAll(/\bfun\s+(\w+)\s*\(/g)].pop();
  return m ? m[1] : '<top level>';
}

/** Every call site of [name] (declarations excluded), as enclosing-function
 *  names, sorted and de-duplicated. */
function callSitesOf(name) {
  const out = new Set();
  for (const m of code.matchAll(new RegExp(`\\b${name}\\(`, 'g'))) {
    // Skip the declaration itself.
    if (/\bfun\s+$/.test(code.slice(Math.max(0, m.index - 24), m.index))) continue;
    out.add(enclosingFun(m.index));
  }
  return [...out].sort();
}

/* ── objection 3: the buffer cannot read the field ───────────────────── */

test('P8.1: no capture site reads the field — the whole objection-3 answer', () => {
  // This is THE test. §11.5's objection 3 was that any honest trigger design
  // would end up snapshotting field content (pasted, autofilled and pre-existing
  // text included). The answer was to invert the data flow: destructive ops
  // report a LENGTH, and the characters come from the authorship ledger. That is
  // only true for as long as this stays true.
  const block = recoveryBlock();
  for (const forbidden of ['getExtractedText', 'getTextBeforeCursor', 'getTextAfterCursor', 'getSelectedText']) {
    assert.ok(!block.includes(forbidden),
      `P8.1 block calls ${forbidden} — the recovery buffer must never read the field. ` +
      `If a capture genuinely needs field text, the design is wrong, not the test.`);
  }
});

test('P8.1: every noteAuthored() call site is an AUTHORSHIP site, enumerated here', () => {
  // Deliberately scoped to the WHOLE FILE, not recoveryBlock(). The critical
  // review that produced this test found the buffer's headline guarantee ("it
  // cannot contain text the keyboard did not author") broken from OUTSIDE the
  // block: clearField() read the whole field with getExtractedText and returned
  // it to JS, JS handed it straight back through bridge.commitText() for the
  // Undo, and commitText() called noteAuthored() unconditionally — so
  // pre-existing / autofilled / host-app-pasted text was promoted into the
  // ledger and could then be captured. Both ends of that path live outside
  // recoveryBlock(), which is why every earlier assertion in this file missed
  // it. noteAuthored is the provenance boundary; adding a call site is a
  // PRIVACY DECISION, so the set is pinned by name.
  //
  // Before adding one, ask: did the KEYBOARD produce these characters? Text
  // coming from the clipboard panel, the recovery panel or the scrub-clear Undo
  // did not — that is commitPastedText (→ clearAuthored). The swipe-delete
  // put-back is restoreChar (→ noteRestored).
  // Since the native tools panel landed, the bridge methods and the ToolsHost
  // implementation share one private body each (doCommitText / doTypeKey), so
  // the authorship boundary is those shared bodies, not the @JavascriptInterface
  // wrappers.
  //
  // RECOVERY-NATIVE — onChar/onSuggestionPicked are HorizKeebService's own
  // NativeKeyboardListener overrides, the default (WebView-free) keyboard's
  // equivalent of the bridge's doTypeKey/doCommitText: a character or a picked
  // suggestion typed on the native boards is text THIS KEYBOARD produced,
  // exactly as much as one typed through the WebView, so it belongs in the
  // same authorship ledger — a user who enables Settings → Recovery (or opens
  // the native Recovery tools tab) gets a working feature regardless of which
  // engine is running, not a silently-inert one on the engine that ships by
  // default. This was a deliberate correction to an earlier version of this
  // list that had the native listener call clearAuthored() unconditionally
  // instead (P8.1's original design predates the native keyboard); adding
  // these two call sites is what makes native recovery entries possible at
  // all, not a leak to guard against.
  //
  // glide-wipes-recovery-ledger — applyEngineOps is EngineHost.apply's own
  // body: an autocorrect fix, a glide commit, or a glide-alternative swap
  // used to run clearAuthored() UNCONDITIONALLY here (RECOVERY-NATIVE never
  // touched this path), wiping any in-progress ledger every time the user
  // glide-typed a word. EditOp.Replace/Commit now carry the corrected/
  // glide-typed text as `authored` for exactly those three call sites (see
  // their own docs), and applyEngineOps calls noteAuthored(op.authored) —
  // the corrected/glide-typed word is keyboard-authored, same reasoning as
  // onSuggestionPicked's picked word above.
  //
  // item2/item15 — onFixLoneI is HorizKeebService's atomic replacement for
  // the old, unsafe onBackspace()+onChar("I") pair (see NativeKeyboardView.
  // fixLoneI's own doc): a lone "i" the user just typed is auto-capitalized
  // to "I" as a single beginBatchEdit/deleteSurroundingText/commitText/
  // endBatchEdit. Ledger discipline mirrors onSuggestionPicked: the "i" is
  // a loss (noteBackwardLoss), and the "I" that replaces it is keyboard-
  // authored (noteAuthored) — same reasoning as every other programmatic
  // correction on this list, not a new kind of exposure.
  assert.deepEqual(callSitesOf('noteAuthored'), [
    'applyEngineOps',       // native keyboard, autocorrect fix / glide commit / glide-alt swap — see the note above
    'commitVoiceText',      // dictation THROUGH this keyboard is authored by it
    'doCommitText',         // the ordinary typing path (bridge + native panel)
    'doDefineSheetReplace', // native strip Define/Similar sheet: a tapped synonym replaces the typed word (deleted prefix = backward loss, inserted word = authored), same rule as the Dictionary tab's synonym tap
    'doTypeKey',            // digits/letters sent as real KeyEvents (bridge + native panel)
    'onChar',               // native keyboard, per-character commit — see the note above
    'onFixLoneI',           // native keyboard, lone-i auto-cap correction — see the note above
    'onMidWordSuggestionPicked', // round 29: a chip tapped with the caret inside a word; same ledger rule as onSuggestionPicked (prefix = loss, picked word = authored)
    'onSuggestionPicked',   // native keyboard, suggestion accept — see the note above
    'performEnter',        // a newline is an ordinary authored character (×2 branches)
  ]);
  // The un-record path is reachable ONLY from the explicit swipe-restore bridge
  // method. If it ever becomes reachable from the generic commit path, the
  // "delete a run, then retype it" case starts eating real recovery entries.
  assert.deepEqual(callSitesOf('noteRestored'), ['restoreChar']);
});

test('P8.1: foreign text reaches the field WITHOUT touching the ledger', () => {
  // The Kotlin half: a commit variant whose ledger effect is clearAuthored().
  // The shared body behind both AndroidBridge.commitPastedText and
  // ToolsHost.commitPastedText.
  const paste = funBody('doCommitPastedText');
  assert.match(paste, /clearAuthored\(\)/, 'doCommitPastedText must drop the ledger');
  assert.ok(!paste.includes('noteAuthored'), 'doCommitPastedText must never feed the ledger');
  // …and both public entry points route through it, never through doCommitText.
  const bridgePaste = funBody('commitPastedText', '@JavascriptInterface\n        fun ');
  assert.match(bridgePaste, /doCommitPastedText\(/);
  assert.ok(!bridgePaste.includes('doCommitText('), 'bridge commitPastedText must not use the ledgered body');

  // The JS half: the four call sites that insert text this keyboard did not
  // author must not pass it to bridge.commitText. Pinned by the exact
  // expressions, because the variables ARE the foreign-text carriers:
  //   `old`       — clearField()'s whole-field snapshot, behind the Undo flash
  //   `txt`       — a clip card / recovered entry in the tools panel
  //   `item.text` — a clip in the trackpad edit panel's strip
  for (const bad of ['bridge.commitText(old)', 'bridge.commitText(txt)', 'bridge.commitText(item.text)']) {
    assert.ok(!html.includes(bad),
      `keyboard.html still routes foreign text through ${bad} — it must use commitForeign() ` +
      `(→ bridge.commitPastedText), or the recovery buffer can end up holding pasted, ` +
      `autofilled or pre-existing text, which docs/privacy.md promises is impossible.`);
  }
  // …and the helper they must use has no silent commitText fallback, which would
  // re-introduce exactly the defect above.
  const helper = html.slice(html.indexOf('function commitForeign('),
                            html.indexOf('\n}', html.indexOf('function commitForeign(')));
  assert.ok(helper.includes('bridge.commitPastedText'));
  assert.ok(!helper.includes('bridge.commitText'),
    'commitForeign must not fall back to the ledgered commit path');
  // Swipe-to-delete's restore half must announce itself rather than be guessed at.
  assert.equal((html.match(/bridge\.restoreChar\(ch\)/g) || []).length, 2,
    'both swipe-delete gestures (portrait + landscape) must restore via bridge.restoreChar');
});

test('P8.1: the ledger is the only thing that ever feeds an entry', () => {
  // pushRecoveryLocked is the single funnel. Its callers must be the three
  // ledger-sourced paths and nothing else.
  const callers = [...code.matchAll(/pushRecoveryLocked\(/g)];
  assert.equal(callers.length, 3, // 1 declaration + 2 call sites
    'pushRecoveryLocked gained or lost a call site — every entry must come from the ledger');
});

/* ── re-entry item 3: gated in Kotlin, at capture ────────────────────── */

test('P8.1: every capture entry point is privacy-gated', () => {
  // recoveryArmed() folds currentPrivateMode (which itself already folds P2.4's
  // force-incognito app rule, see computePrivateMode) together with the
  // feature-off check.
  const armed = funBody('recoveryArmed');
  assert.match(armed, /currentPrivateMode/, 'recoveryArmed must consult currentPrivateMode');
  assert.match(armed, /recoveryTtlMs\s*!=\s*0L/, 'recoveryArmed must consult the on/off state');

  for (const fn of ['noteAuthored', 'noteRestored', 'noteBackwardLoss', 'noteSelectionLoss']) {
    assert.match(funBody(fn), /!recoveryArmed\(\)/, `${fn} must open with the recoveryArmed() gate`);
  }
  // The single funnel re-checks both gates itself rather than trusting callers.
  const push = funBody('pushRecoveryLocked');
  assert.match(push, /currentPrivateMode/, 'pushRecoveryLocked must re-check currentPrivateMode');
  assert.match(push, /recoveryTtlMs\s*==\s*0L/, 'pushRecoveryLocked must re-check the on/off state');
  // The leave path gates inline (it must seal before deciding).
  assert.match(funBody('captureFieldLeave'), /!currentPrivateMode/, 'captureFieldLeave must gate on privacy');
});

test('P8.1: JS cannot initiate a capture — the bridge is read/forget only', () => {
  // If a capture method ever appears on the bridge, currentPrivateMode stops
  // being the only boundary and JS's (documented "best-effort") gating becomes
  // load-bearing. The three methods below are the entire surface.
  const iface = [...code.matchAll(/@JavascriptInterface\s+fun\s+(recovery\w*)/g)].map(m => m[1]).sort();
  assert.deepEqual(iface, ['recoveryClear', 'recoveryDelete', 'recoveryHistory']);
});

test('P8.1: entries are scoped to the app they were typed in', () => {
  // Without this, a draft captured in a messaging app is revealable AND
  // insertable from inside any other app — which no doc, hint or explainer
  // discloses, and which the feature's own framing reads as excluded. It also
  // gives P2.4's force-incognito apps no protection from having some OTHER
  // app's captured draft painted inside them.
  assert.match(funBody('pushRecoveryLocked'), /currentFieldPkg/,
    'every entry must record the package it was captured in');
  assert.match(funBody('recoveryHistoryJson'), /it\.pkg\s*==\s*here/,
    'recoveryHistoryJson must only serialise entries from the currently focused app');
});

test('P8.1: recoveryHistory() refuses to paint plaintext in a private field', () => {
  const body = funBody('recoveryHistoryJson');
  assert.ok(!body.includes('getExtractedText'));
  // The gate lives in the bridge method. Checked on the code-only view (so the
  // literal it returns is blanked) over the method's WHOLE body — not a fixed
  // character window, which would silently start passing/failing as comments are
  // edited around it. What matters is that the FIRST statement is an
  // unconditional early return on currentPrivateMode.
  // The gate lives in the shared body behind AndroidBridge.recoveryHistory and
  // ToolsHost.recoveryHistory.
  const bridge = funBody('doRecoveryHistory');
  assert.match(bridge, /^\{\s*if\s*\(currentPrivateMode\)\s*return/,
    'doRecoveryHistory() must OPEN by returning [] while a private/incognito field is focused');
  // …and that it re-reads the on/off state rather than trusting a stale field.
  assert.match(bridge, /refreshRecoveryTtl\(\)/);
  assert.match(code, /fun recoveryHistory\(\): String = doRecoveryHistory\(\)/,
    'the bridge entry point must be a pure delegate to doRecoveryHistory');
});

/* ── re-entry item 4: invisible to the settings backup ───────────────── */

test('P8.1: the buffer is never persisted — nothing for configJson() to export', () => {
  const block = recoveryBlock();
  // configJson() iterates prefs.all unscoped, so ANY SharedPreferences write
  // here would land in an exported backup file (which is already what happens to
  // clip_history). Memory-only makes re-entry items 3 and 4 the same requirement.
  assert.ok(!/prefs\(\)\s*\.\s*edit\(\)/.test(block),
    'P8.1 block writes to SharedPreferences — the buffer must stay in process memory');
  assert.ok(!block.includes('putString'), 'P8.1 block must not persist entries');
  // The one pref it may READ is the on/off setting, which is not content.
  const reads = [...recoveryBlockRaw().matchAll(/prefs\(\)\.getString\("([^"]+)"/g)].map(m => m[1]);
  assert.deepEqual(reads, ['recovery_window']);
});

test('P8.1: an unknown retention value fails to OFF, inverting the clip convention', () => {
  // Raw, not the code-only view: what is being asserted here IS the set of
  // recognized string literals.
  const raw = recoveryBlockRaw();
  const body = raw.slice(raw.indexOf('private fun refreshRecoveryTtl'), raw.indexOf('private fun recoveryArmed'));
  assert.match(body, /"60s"\s*->/);
  assert.match(body, /"5m"\s*->/);
  assert.match(body, /else\s*->\s*0L/,
    'the else branch must be 0L (off). clipExpiryMillis fails to 24h; this must NOT.');
});

/* ── re-entry item 2: bounded, and default off ───────────────────────── */

test('P8.1: the bounds are the documented ones', () => {
  const consts = {
    RECOVERY_MAX_ENTRIES: '5',
    RECOVERY_LEDGER_MAX: '2000',
    RECOVERY_MIN_DELETE: '12',
    RECOVERY_MIN_LEAVE: '40',
    RECOVERY_COALESCE_MS: '1200L',
  };
  for (const [name, val] of Object.entries(consts)) {
    const m = src.match(new RegExp(`const val ${name}\\s*=\\s*([\\w]+)`));
    assert.ok(m, `${name} not found`);
    assert.equal(m[1], val, `${name} changed — update docs/ARCHITECTURE_NOTES.md §11.7 and the Settings hint too`);
  }
  // A leave must be harder to trigger than a delete: it is the one trigger that
  // can retain text the host app did not actually discard.
  assert.ok(Number(consts.RECOVERY_MIN_LEAVE) > Number(consts.RECOVERY_MIN_DELETE));
  // Visibly below clip history's 20.
  assert.ok(Number(consts.RECOVERY_MAX_ENTRIES) < 20);
});

test('P8.1: eviction is bounded and there is no pin to escape expiry', () => {
  const push = funBody('pushRecoveryLocked');
  assert.match(push, /while\s*\(recoveryItems\.size\s*>\s*RECOVERY_MAX_ENTRIES\)\s*recoveryItems\.removeLast\(\)/,
    'entries must be evicted down to the cap on every push');
  assert.match(push, /purgeExpiredRecoveryLocked\(\)/, 'push is one of the three sweep points');
  // clipPin's own kdoc reasons that pinning lets a secret outlive its expiry
  // window. Here that applies to every entry, so the escape hatch is not built.
  assert.ok(!recoveryBlock().includes('pinned'), 'the recovery buffer must have no pinning concept');
  const purge = funBody('purgeExpiredRecoveryLocked');
  assert.match(purge, /if\s*\(ttl\s*<=\s*0L\)\s*\{\s*recoveryItems\.clear\(\)/,
    'turning the feature off must WIPE the buffer, not merely pause it');
});

test('P8.1: the shipped default is off, in both config builders and Settings', () => {
  const settings = readFileSync(
    path.join(__dirname, '..', 'clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/SettingsActivity.kt'), 'utf8');
  assert.match(settings, /carSelect\((?:"Text recovery"|getString\(R\.string\.s_text_recovery\)),\s*"recovery_window",\s*"off"/,
    'the Settings control must default to off');
  const kbconfig = readFileSync(
    path.join(__dirname, '..', 'clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/KbConfig.kt'), 'utf8');
  // Two-builder invariant (ARCHITECTURE_NOTES §7.1): both must carry the key,
  // both must default to "off".
  for (const [name, text] of [['HorizKeebService', src], ['KbConfig', kbconfig], ['SettingsActivity', settings]]) {
    // EVERY read of the pref must default to "off" — not merely one of them.
    // The enforcement path (refreshRecoveryTtl) and the CFG builders read it
    // separately, and a single stray "60s" default in any of them would ship the
    // feature on. Checked exhaustively rather than by a first-match, because a
    // first-match assertion passes happily while a later site disagrees.
    const defaults = [...text.matchAll(/getString\("recovery_window",\s*"([^"]*)"\)/g)].map(m => m[1]);
    for (const d of defaults) {
      assert.equal(d, 'off', `${name} has a recovery_window read defaulting to "${d}" — must be "off"`);
    }
    if (name !== 'SettingsActivity') {
      assert.ok(defaults.length > 0, `${name} must read recovery_window`);
      assert.match(text, /"recoveryWindow":"\$recoveryWin"/, `${name} must emit the recoveryWindow CFG key`);
    }
  }
});

/* ── the "never regress typing latency" rule ─────────────────────────── */

test('P8.1: the delete/commit paths add no IPC and no new handler.post', () => {
  // The backspace auto-repeat floor is 26 ms (~38 deletes/sec). A capture that
  // re-fetched the deleted character would be ~38 extra synchronous binder round
  // trips per second on the hottest path in the app. Each hook below rides a
  // handler.post that was already happening.
  for (const fn of ['noteAuthored', 'noteRestored', 'noteBackwardLoss', 'noteSelectionLoss',
                    'clearAuthored', 'captureFieldLeave', 'appendAuthoredLocked']) {
    const body = funBody(fn);
    assert.ok(!body.includes('handler.post'), `${fn} must not add a handler.post`);
    assert.ok(!body.includes('currentInputConnection'), `${fn} must not touch the InputConnection`);
  }
});

test('P8.1: instrumentation costs nothing in release builds', () => {
  const block = recoveryBlock();
  // Every timestamp read must itself be behind the flag, not just the emit —
  // otherwise release builds still pay for System.nanoTime() on the delete path.
  // A statement is considered guarded if the flag appears on its own line or on
  // the line immediately above (the `if (FLAG)\n    stmt` shape used here).
  // Both the TIMESTAMP READS and the emits must be guarded: guarding only the
  // emit would still leave release builds paying for System.nanoTime() on the
  // delete path, which is the exact cost this rule exists to prevent.
  const lines = block.split('\n');
  const guarded = (i) => /BuildConfig\.CLACKPAD_DEBUG_METRICS/.test((lines[i - 1] || '') + lines[i]);
  let stamps = 0;
  lines.forEach((line, i) => {
    if (line.includes('System.nanoTime()')) {
      stamps++;
      assert.ok(guarded(i), `unguarded System.nanoTime() on a capture path: ${line.trim()}`);
    }
    if (line.includes('clackMetric(')) {
      assert.ok(guarded(i), `clackMetric emitted without a visible debug guard: ${line.trim()}`);
    }
  });
  assert.ok(stamps > 0, 'expected some instrumentation in the P8.1 block');
  // The two spans this feature promises PERF_BUDGETS.md.
  const rawBlock = recoveryBlockRaw();
  assert.ok(rawBlock.includes('"recovery_capture"'), 'recovery_capture span missing');
  assert.ok(rawBlock.includes('"recovery_read"'), 'recovery_read span missing');
});
