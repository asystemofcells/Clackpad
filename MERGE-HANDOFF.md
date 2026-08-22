# Merge handoff — `claude/clackpad-bugs-0p7pcw` ⇄ `main`

**Written by:** the session on `claude/clackpad-bugs-0p7pcw` (tip `92ccd91`)
**For:** whichever session reconciles the two lines of work
**Status:** merge mechanics validated in a scratch worktree; conflicts characterised, not resolved

---

## 0. Read this first — the premise needs correcting

The working assumption was *"another session built on an older commit and needs to
rebase onto my branch."* The topology is not quite that, and the difference
changes what you should do.

```
                                        ┌── 148 commits ──► 92ccd91   claude/clackpad-bugs-0p7pcw
                                        │                              (NOT merged anywhere)
d8f543b ────────────────────────────────┤
 "§7 hygiene: normalize README"         │
 (common ancestor)                      └── 10 commits ───► 03969a0   main
                                                                       (already merged via PR #8, PR #9)
```

Both lines forked from the **same commit**, `d8f543b`. Neither is "based on an
older commit" than the other in git terms — they are siblings.

What *is* lopsided is the size. The other session added **10 commits / ~1,600
lines**. This branch added **148 commits**. So from `main`'s point of view this
branch is 148 commits of unseen work; from this branch's point of view `main` is
10 commits of unseen work. Both statements are true and both sets must survive.

**The consequence that matters:** `main` predates a lot of structural change on
this branch, so in almost every conflict the "theirs" side looks like an older
version of the same code rather than a competing idea. Details in §4.

---

## 1. The trap — do not run a plain `git merge` or `git rebase`

Commit `e7664e7` on this branch renamed the module directory and the package:

| Before (still what `main` has) | After (this branch) |
|---|---|
| `bb-keyboard/` | `clackpad/` |
| `com.clackpad.ime` | `xyz.mdhv.clackpad` |
| `mkBBkey`, `.bbrbn-item` | `mkCPkey`, `.cprbn-item` |

Git's default rename detection (50% similarity) **cannot follow those renames**,
because this branch also rewrote the files heavily. A plain merge produces:

```
CONFLICT (modify/delete): bb-keyboard/app/src/main/assets/keyboard.html
    deleted in HEAD and modified in origin/main.
    Version origin/main of ... left in tree.
CONFLICT (modify/delete): .../com/clackpad/ime/KbConfig.kt          (same)
CONFLICT (modify/delete): .../com/clackpad/ime/SettingsActivity.kt  (same)
CONFLICT (content):       clackpad/.../xyz/mdhv/clackpad/HorizKeebService.kt
```

Read that carefully. Three of the four files come back as **modify/delete**, and
git leaves `main`'s copy sitting in a resurrected `bb-keyboard/` directory. If
anyone resolves those by `git add`-ing what's in the tree, the result is:

- a dead `bb-keyboard/` directory that nothing builds,
- `clackpad/app/src/main/assets/keyboard.html` **completely untouched**, and
- **~1,600 lines of the other session's work silently absent from the build.**

It will look like a successful merge. It compiles. The features are just gone.
Only `HorizKeebService.kt` — the one file whose rename git happened to detect —
would actually merge.

---

## 2. The command that works

Lower the rename threshold so git follows all four renames:

```bash
git fetch origin
git checkout claude/clackpad-bugs-0p7pcw
git merge -X rename-threshold=15% origin/main
```

Verified result — every modify/delete becomes an ordinary content conflict, in
the **correct renamed path**:

```
CONFLICT (content): clackpad/app/src/main/assets/keyboard.html                    22 hunks
CONFLICT (content): clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/HorizKeebService.kt   8 hunks
CONFLICT (content): clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/KbConfig.kt           5 hunks
CONFLICT (content): clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/SettingsActivity.kt   5 hunks
```

**40 hunks total.** No `bb-keyboard/` resurrection, and zero `com.clackpad.ime`
references leak into the merged tree (checked). `.github/workflows/build-apk-release.yml`
and `STATE.md` auto-merge cleanly.

### Direction: merge `main` **into** this branch, not the reverse

Do **not** `git rebase origin/main` on this branch. That replays 148 commits, most
of which predate or perform the rename, so you would hit the same conflict class
over and over across a hundred-plus steps. One merge commit resolves it once.

Afterwards, open a PR from `claude/clackpad-bugs-0p7pcw` → `main`. Because `main`
is already an ancestor of the merge, everything converges with no second conflict.

---

## 3. What each side contributes

### `main` (must be preserved — these are new, this branch has none of them)

| Commit | Feature |
|---|---|
| `a3c19af` | Quick-pull clip gesture — hold the clipboard icon, pull down to glow-scroll the last 3 clips |
| `000ff2c` | Quick-pull glow follows the key colourway |
| `c1b493e` | Quick-pull on **all** strip icons + selectable reveal (fog / glow / material) |
| `509d48e` | **Your Vernacular** — on-device learning of the user's own words (6e) |
| `4bb4a9f` | Vernacular v2 — per-language and per-app scoping, spacebar quick toggles |
| `10a1d1c` | **Autocorrect overhaul** + spacebar slide-reveal (939 lines in keyboard.html) |
| `cff97f2` | Hardening — 33 audit-confirmed bugs incl. the ctrl-latch dead-keyboard |
| `03969a0` | CI: fix stale branch metadata on the debug APK release |

### This branch (must also be preserved — `main` has none of it)

Directory + package rename · 7 keycap styles incl. Stone · Pro gating and the
`proNow` clamps · the 118,708-word dictionary and the CORS fix that made the Full
tier actually load · voice ripple rebuild · tools-panel nav geometry · overlapping
clipboard coverflow · translate-as-you-type · auto-pair context rule ·
segment-aware code-app matching · the window-width sizing fix · TalkBack names ·
`FEATURES.md` · signed 1.0.2 (vc45) APK/AAB.

Full log: `git log --oneline d8f543b..92ccd91`.

---

## 4. The rule that governs almost every conflict

> **`main`'s side of a hunk is usually not a competing design — it is this
> branch's own code from 148 commits ago.** Never take "theirs" wholesale.

Evidence, straight out of the conflict markers:

| Hunk shows | Meaning |
|---|---|
| theirs `.bbrbn-item` / `mkBBkey` | pre-rebrand naming |
| theirs `alt_gesture` default `doubletap` | this branch deliberately moved to `hold` (400 ms) to stop symbol misfires |
| theirs `caps_mode` default `caps` | this branch moved to `battery` |
| theirs `if (it == "soft" \|\| it == "sharp" \|\| it == "angled")` | pre-dates Candy/Jelly/Holo/Stone; taking it deletes four key styles |
| theirs `chinText` with no Pro clamp | pre-dates Pro gating; taking it removes the paywall |
| theirs `mkFicon(IC.tools, …)` with no label | pre-dates the TalkBack accessibility names |

**Method:** treat *ours* as the base and port *their new feature* into it. In
practice most hunks are a union, not a choice.

---

## 5. Conflict map with recommended resolution

Read as: **OURS** = discard theirs · **THEIRS** = take theirs · **UNION** = keep
both · **CARE** = neither side is right alone, hand-merge.

> These readings come from the hunk headers and surrounding context, not a
> line-by-line audit of all 40. Verify each as you go.

### `keyboard.html` — 22 hunks

| # | Line | Area | Do |
|---|---|---|---|
| 1 | 2112 | ribbon CSS (`bbrbn` vs `cprbn`) | **CARE** — theirs is 38 lines vs our 2; it almost certainly carries new glide-ribbon CSS for `showGlideRibbon()`. Port it, renaming `bb*` → `cp*`. |
| 2 | 5106 | punctuation tap handler | **UNION** — keep our handler, add their `acObserveBoundary()` |
| 3 | 5220 | candidate words | **CARE** — ours interleaves the second language, theirs puts learned vernacular first. Both behaviours must survive. |
| 4 | 5257 | `TYPO` map | **UNION** — our contractions + their `arent→aren’t` set |
| 5 | 6077 | dictionary core | **CARE, biggest hunk.** Ours 34L = `FULL_DICT` lazy loader + the CORS fix. Theirs 219L = `VERN_STORE`, `WORDS_EXT`, `BASE_WORDS`. Both are load-bearing; neither can be dropped. |
| 6 | 6350 | `applyDict` tail | **UNION** — our `buildWordIndexes()` + their typo/vernacular guard |
| 7 | 6460 | post-correct | **UNION** — our undo-correct nudge (85L) + their `lastAc` bookkeeping |
| 8 | 7495 | **ctrl latch** | **CARE** — ours adds sticky ctrl-lock (double-tap); theirs is the dead-keyboard fix from `cff97f2`. Keep the lock, apply their release fix. Getting this wrong resurrects a keyboard-wide freeze. |
| 9 | 7612 | `typePunct` | **UNION** |
| 10 | 7844 | space commit | **UNION** — our `autocorrectWord()` + their `acObserveBoundary()` |
| 11 | 7883 | enter commit | **UNION** — our auto-indent + their boundary call |
| 12 | 8141 | `applyDict` | **THEIRS** — add `vernLoad()`, keep our `WORDS2_SET` line |
| 13 | 8189 | `resetForNewField` | **UNION** — theirs also clears `typedBuffer`/`curWord`/`lastAc`; that is a real fix |
| 14 | 8223 | `onFieldStart` num mode | **CARE** — inspect |
| 15 | 8512 | spacebar vertical pulls | **UNION** — ours is the short-gesture fallback, theirs is the new 6e language/pause toggle |
| 16 | 8602 | rebuild cleanup | **UNION** — our chin-canvas teardown + their `orbEngaged=false; glideActive=false` |
| 17 | 8705 | function-strip icons | **OURS** — theirs drops the accessibility labels |
| 18 | 8728 | strip icon wiring | **THEIRS** (26L quick-pull attach) — but keep our `'Punctuation'` a11y label |
| 19 | 8857 | `placeFk` | **CARE** — inspect |
| 20 | 9035 | spacebar comment | **OURS** — theirs still says `mkBBkey` |
| 21 | 9701 | clipboard render | **OURS** for the looping coverflow — then port their quick-pull glow-scroll on top |
| 22 | 11583 | `showGlideRibbon` | **THEIRS** — pure addition, ours is empty |

### `HorizKeebService.kt` — 8 hunks

| # | Line | Do |
|---|---|---|
| 1 | 1774 | **CARE** — ours rebuilds the Enter key after `applyConfig`; inspect |
| 2 | 1872 | **UNION** — keep `pushPasswordField`, add their `setFieldSensitive` vernacular plumbing |
| 3 | 2100 | **THEIRS** — per-field flag re-push |
| 4 | 2242 | **OURS** — Pro clamps |
| 5 | 2313 | **OURS** — `KbConfig.KEY_STYLES` (theirs deletes 4 key styles) |
| 6 | 2336 | **OURS** — `alt_gesture` = `hold` |
| 7 | 2346 | **OURS** — app-aware accent profiles |
| 8 | 2357 | **OURS** — `caps_mode` = `battery` |

### `KbConfig.kt` — 5 hunks

| # | Line | Do |
|---|---|---|
| 1 | 189 | **OURS** — Pro clamps |
| 2 | 259 | **OURS** — `KEY_STYLES` |
| 3 | 287 | **OURS** — `alt_gesture` |
| 4 | 303 | **OURS** — `caps_mode` |
| 5 | 352 | **UNION** — the config JSON string. Both sides added keys; every key from both must appear. |

### `SettingsActivity.kt` — 5 hunks

| # | Line | Do |
|---|---|---|
| 1 | 1249 | **THEIRS** — new "Quick-pull Reveal" section (keep our fret-colour row too) |
| 2 | 1631 | **THEIRS** — new "Click Buttons" section |
| 3 | 2364 | **UNION** |
| 4 | 2406 | **UNION** — "Your Vernacular" (theirs) **and** "Personal Dictionary" (ours) are different features; both stay |
| 5 | 5806 | **OURS** — ours is the refactored `applyConfigJsonText()`; theirs is the old inline JSON parse |

---

## 6. Verification — proving nothing was lost

### 6a. Structural

```bash
# No resurrected module, no stale package
test ! -d bb-keyboard && echo "OK: no bb-keyboard/"
! grep -rq "com\.clackpad\.ime" clackpad/ && echo "OK: no stale package refs"
! grep -rq "mkBBkey\|bbrbn-item" clackpad/app/src/main/assets/keyboard.html && echo "OK: no pre-rebrand names"
# No conflict markers left anywhere
! grep -rn '^<<<<<<<\|^>>>>>>>' clackpad/ && echo "OK: no conflict markers"
```

### 6b. Their features must be present

Every symbol below is introduced by `main` and must exist in the merged
`clackpad/app/src/main/assets/keyboard.html`:

```
acObserveBoundary   attachQuickPull    attachSpaceSlide   showGlideRibbon
multiAdjFix         offerConvert       applyTpLabels      updateSpaceGlyphs
langSwitch          setFieldApp        setFieldSensitive  onFieldStart
vernLoad   vernSave   vernFlush   vernObserve   vernBucket   vernLang
vernRebind vernPromoted vernMaybeRevert vernAppOff vernToggleApp
QP_SPECS   VERN_PROMOTE   VERN_STORE   WORDS_EXT   BASE_WORDS   LANG_NAMES   lastAc
```

In the Kotlin sources:

```
isSensitiveField   learnedWords   saveLearnedWords   setLang   lastLang
setTpClickMode     vernacularStore   vernacularWordList   vernacularWords
```

New preference keys that must round-trip through **both** config builders
(`HorizKeebService.buildConfigJson` *and* `KbConfig.buildPreviewJson` — they must
stay identical):

```
vernacular   vernacular_on   learned_words   lang   lang2_last
quick_pull_fx   tp_click_mode   state_glyphs
```

One-liner:

```bash
for s in acObserveBoundary attachQuickPull attachSpaceSlide showGlideRibbon \
         vernLoad vernSave vernObserve QP_SPECS VERN_STORE WORDS_EXT lastAc; do
  grep -q "$s" clackpad/app/src/main/assets/keyboard.html \
    && echo "  ok  $s" || echo "  MISSING  $s"
done
```

### 6c. Our features must survive

```bash
grep -c . clackpad/app/src/main/assets/dict_full_en.txt      # expect 118708
grep -q 'Access-Control-Allow-Origin' clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/HorizKeebService.kt
grep -q 'Access-Control-Allow-Origin' clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/SettingsActivity.kt
grep -q 'autoTranslate'  clackpad/app/src/main/assets/keyboard.html
grep -q 'renderWidthPx'  clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/HorizKeebService.kt
grep -q 'isCodeApp'      clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/HorizKeebService.kt
grep -q '"stone"'        clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/KbConfig.kt
grep -q 'cpvoice-ring'   clackpad/app/src/main/assets/keyboard.html
grep -q 'FLOW_FALLOFF'   clackpad/app/src/main/assets/keyboard.html
```

Behavioural checks that a grep can't cover:

- ~~**`dict_tier` default is `full`**~~ *(superseded: the dictionary-size tier was
  removed entirely in 1.0.4 — the full list is the only list. Kept here because
  this file is a record of that merge, not current guidance.)* in all four places (both config builders,
  `CFG.dictTier`, the Settings picker default). If the merge reverts any of them
  to `compact`, the "patent → parent" bug is back.
- **Pro clamps** still present in both builders — otherwise every paid perk is
  free.
- **`alt_gesture` default is `hold`, `caps_mode` default is `battery`.**
- **Back key** at the left of the tools nav, 166 × 175 units.

### 6d. Build and sweep

```bash
export ANDROID_HOME=/opt/android-sdk
cd clackpad && ./gradlew compileReleaseKotlin        # must be warning-free
```

Then re-run the browser sweeps (they live in the scratchpad of the originating
session; re-create if absent — each is ~30 lines of `playwright-core`):

| Script | Asserts |
|---|---|
| `sweep3.js` | 9 key styles × 2 orientations build; 10 tabs × 3 nav layouts; **zero page errors** |
| `sweep2.js` | Back key visible and correctly proportioned at 360 / 500 / 760 px |
| `dicttest.js` | Compact = 3,002 words and mis-corrects `patent`; Full = 118,708 and does not |
| `pair.js` | Auto-pair fires only at end-of-field / before whitespace / before closers |
| `atr2.js` | Auto-translate boundary detection across off / sentence / paragraph |

**Playwright gotcha:** stub `window.AndroidBridge` — *not* `window.bridge`.
`keyboard.html` reads `const bridge = window.AndroidBridge || null`. Stub the
wrong global and `buildPortrait()` never runs, `#portkb` stays invisible, and
every screenshot times out with "element is not visible".

```js
await page.addInitScript(() => {
  window.AndroidBridge = new Proxy({}, { get: () => () => {} });
});
```

### 6e. Finish

Bump `versionCode` 45 → 46 and `versionName` 1.0.2 → 1.0.3 in
`clackpad/app/build.gradle.kts`, rebuild the signed APK/AAB, and refresh
`clackpad/releases/` (delete the superseded vc45 pair — the directory is kept to
one build to stay under repo size limits).

Signing uses env vars, never committed:
`CLACKPAD_KEYSTORE`, `CLACKPAD_KEYSTORE_PASSWORD`, `CLACKPAD_KEY_ALIAS`,
`CLACKPAD_KEY_PASSWORD`. Correct signature is
`CN=Clackpad, OU=mdhv, O=mdhv.xyz, L=Unknown, ST=Unknown, C=IN`.

Finally, update `FEATURES.md` — it documents 1.0.2 and knows nothing about
Vernacular, quick-pull, or the autocorrect overhaul.

---

## 7. Two decisions worth escalating rather than guessing

1. **The autocorrect pipelines have to be reconciled, not concatenated.**
   `main` rewrote correction (`acObserveBoundary`, `lastAc`, `multiAdjFix`,
   `showGlideRibbon`); this branch changed what correction *runs against* —
   3,002 words → 118,708, plus the CORS fix that made the Full tier load at all.
   The overhaul was written and tuned against a 3,002-word list that was silently
   the only one ever active. Its thresholds may behave differently against 118,708
   words. **Re-tune and re-test after merging; don't assume either side's
   defaults still hold.** This is the single highest-risk item here.

2. **Vernacular vs Personal Dictionary vs Never-Correct.** Three overlapping
   ideas now coexist: their learned-words store, and this branch's user word list
   and never-correct list. They should probably become one coherent model with one
   Settings section. Worth a product decision rather than shipping all three side
   by side.

---

## 8. Quick reference

```
common ancestor      d8f543b
this branch tip      92ccd91   claude/clackpad-bugs-0p7pcw   (148 commits, unmerged)
main tip             03969a0   main                          (10 commits, merged via PR #8/#9)

merge command        git merge -X rename-threshold=15% origin/main
expected conflicts   40 hunks / 4 files
governing rule       ours is the base; port their features in; never take theirs wholesale
```
