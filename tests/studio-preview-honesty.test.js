// item16-gap8 — regression guard for Studio's "this previews the legacy
// engine" honesty banner (web-config/studio.html, item10-k / item16-gap8).
//
// Two things this guards against:
//   1. The disclosure itself regressing — the always-on `.engine-tag` badge
//      burned onto the preview frame, and the matching disclosure in
//      #kbPreview's own `title` attribute for assistive tech, both being new
//      as of this round (see studio.html's item16-gap8 comment).
//   2. The banner's claims silently going stale in EITHER direction:
//        - the one currently-listed native no-op (portrait's swipe_across
//          only ever captures "glide", never "delete") no longer being real
//          (native fixed it, banner didn't get updated), or
//        - a *false* no-op claim creeping back in for layout_geometry=="custom"
//          or primary_effect/alt_effect, which THIS round's audit named as
//          examples and which grepping the current tree shows are already
//          fully wired natively (see the item16-gap8 comment in studio.html
//          for the full trail) — so the banner must keep NOT claiming them.
//
// Deliberately plain source-text assertions (no DOM/JSDOM), matching this
// repo's existing tests/*.test.js style (see layouts.test.js) — studio.html
// has no build step of its own (scripts/build_studio.mjs copies it verbatim).
'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const repoRoot = path.join(__dirname, '..');
const studioSrc = fs.readFileSync(path.join(repoRoot, 'web-config/studio.html'), 'utf8');
const nativeViewSrc = fs.readFileSync(
  path.join(repoRoot, 'clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/NativeKeyboardView.kt'),
  'utf8',
);

test('the preview frame carries an always-visible legacy-engine badge, not just the scrollable paragraph', () => {
  // Must live inside .preview-frame-shell (the same stacking context as
  // #kbPreview/#previewLoading), not floating loose elsewhere in the page.
  const shellMatch = studioSrc.match(/<div class="preview-frame-shell">([\s\S]*?)<\/div>\s*<p class="preview-hint">/);
  assert.ok(shellMatch, 'preview-frame-shell markup not found (structure changed?)');
  const shellHtml = shellMatch[1];
  assert.match(shellHtml, /<div class="engine-tag"[^>]*>[^<]*<\/div>/, 'no .engine-tag badge inside the preview frame shell');
  assert.match(shellHtml, /class="engine-tag"[^>]*>\s*LEGACY ENGINE/i, 'engine-tag badge text does not say "legacy engine"');

  // The badge must not be gated behind the same .hide/opacity toggle the
  // loading spinner uses — it should be visible even before/after loading.
  const tagCss = studioSrc.match(/\.engine-tag\{([^}]*)\}/);
  assert.ok(tagCss, '.engine-tag CSS rule not found');
  assert.doesNotMatch(tagCss[1], /opacity\s*:\s*0/, '.engine-tag should not default to invisible');
});

test('#kbPreview discloses the legacy engine in its own title attribute for assistive tech', () => {
  const iframeMatch = studioSrc.match(/<iframe id="kbPreview" title="([^"]*)">/);
  assert.ok(iframeMatch, '#kbPreview iframe tag not found (or title attribute missing)');
  assert.match(iframeMatch[1], /legacy/i, '#kbPreview title does not mention the legacy engine');
  assert.match(iframeMatch[1], /native/i, '#kbPreview title does not mention the native engine it cannot show');
});

test('the honesty banner still names swipe_across "Wipe to delete" as a native no-op, and that is still true', () => {
  assert.match(
    studioSrc,
    /Horizontal Swipe[\s\S]{0,400}Glide-type/,
    'banner no longer calls out the Horizontal Swipe / Glide-type exception',
  );
  // The native claim this banner rests on: portrait's touch path only ever
  // captures "glide", so "delete" silently behaves like "off" there.
  assert.match(
    nativeViewSrc,
    /glideEnabled\s*=\s*\(p\.getString\("swipe_across",\s*"glide"\)\s*\?:\s*"glide"\)\s*==\s*"glide"/,
    'NativeKeyboardView.kt no longer single-branches swipe_across on "glide" — the banner\'s claim may be stale (delete may now be wired, or removed the other way)',
  );
});

test('the banner does not (re-)claim Custom Grid Geometry or glyph effects as native no-ops, and both are in fact wired', () => {
  const gapsMatch = studioSrc.match(/<div class="eb-gaps">([\s\S]*?)<\/div>/);
  assert.ok(gapsMatch, 'engine-banner .eb-gaps block not found');
  const gapsText = gapsMatch[1];
  assert.doesNotMatch(gapsText, /custom grid/i, 'banner falsely lists Custom Grid Geometry as a native no-op — it is wired (see NativeKeyboardView.kt/PortraitKeyPlan.kt)');
  assert.doesNotMatch(gapsText, /glyph effect/i, 'banner falsely lists glyph effects as a native no-op — primary_effect/alt_effect are wired (see NativeKeyboardView.kt)');

  // Back the "not a no-op" claim with the actual wiring, so a future removal
  // of either from the native side is caught here rather than only in a
  // future manual audit.
  assert.match(
    nativeViewSrc,
    /customGridRows\s*=\s*if\s*\(layoutGeometryName\s*==\s*"custom"\)\s*KbConfig\.customGridRows\(p\)/,
    'NativeKeyboardView.kt no longer wires layout_geometry=="custom" through to customGridRows',
  );
  assert.match(nativeViewSrc, /primaryEffect\s*=\s*KbConfig\.primaryEffect\(p\)/, 'NativeKeyboardView.kt no longer reads primary_effect');
  assert.match(nativeViewSrc, /altEffect\s*=\s*KbConfig\.altEffect\(p\)/, 'NativeKeyboardView.kt no longer reads alt_effect');
});
