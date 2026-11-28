# Handoff — merge PR #7 into `claude/clackpad-bugs-0p7pcw`

**Written by** the session that shipped Clackpad 1.2.0 (vc49)
**Branch to work on** `claude/clackpad-bugs-0p7pcw` (tip `d6b02cd`)
**The job** merge `claude/build-out-x4gcad` (PR #7), then extract the graph module into Hyle-Design-System
**Measured against** tip `d6b02cd` on 2026-08-23. Re-measure before trusting any number here.

---

## 0. Repos to start the session with

| Repo | Why |
|---|---|
| **`mbaliga/Horizkeeb`** | The app. GitHub redirects it to `mbaliga/Clackpad` — both names work, the API answers as Clackpad. **Required.** |
| **`mbaliga/Hyle-Design-System`** | Where the shared graph module goes in step 2. Modules live at the repo root (`crash-recovery`, `field`, `fonts`, `hyle`, `hyle-probe`). **Required for step 2.** |
| `mbaliga/nooz` | *Optional.* PR #7's model catalogue reads Nooz's `models.json`. Only attach if that part misbehaves. |

---

## 1. Correcting the record before you start

Earlier in this project PR #7 was described as "GGUF inference, product flavors, vernacular phrasing, model catalogue." **That undersold it badly.** It is a nine-phase hardening programme, and a lot of it is safety work rather than features:

| Phase | What it adds |
|---|---|
| P0 | Source recon, latency/lifecycle instrumentation, a headless JS test harness, a `CLACKPAD_DEBUG_METRICS` build flag |
| P1 | **Fallback keyboard, renderer-crash recovery, WebView pre-warm**, lazy-loaded second-language and add-on dictionaries |
| P2 | **Privacy hardening** — private mode, sensitive-clipboard handling, per-app rules, a network-egress audit with a static allowlist guard and an on-keyboard indicator |
| P3 | Platform compliance — real-width keyboard sizing, predictive-back migration |
| P4 | **TalkBack-navigable keys** (roles, aria-labels, screen-reader gesture gating), reduced motion, hitbox expansion |
| P5 | Trackpad **editing mode** — select/delete word/line/paragraph, cursor jumps, selection-expansion drag |
| P6 | Personalization store, deterministic proofreading, adaptive touch calibration |
| P7 | Dvorak/Colemak, recent-emoji tray, automatic battery-saver reduced motion |
| P8 | **Floating keyboard mode** + typed-content recovery buffer |

Plus vernacular layer 2 (`VERN_PAIRS`, learned phrasing), the model-catalogue coverflow, local GGUF inference, the play/foss flavour split, and Play compliance.

Treat the crash-recovery, privacy and accessibility work as the reason to do this merge. The GGUF stuff is the least important part.

---

## 2. Topology

```
                            ┌── 157 commits ──► d6b02cd   claude/clackpad-bugs-0p7pcw   (1.2.0 / vc49)
                            │
03969a0 ────────────────────┤
 (main's tip; already an    │
  ancestor of both)         └──  31 commits ──► b242ea5   claude/build-out-x4gcad  (PR #7)
```

Common ancestor is `03969a0` — this branch already merged `main`. Both sides are 31 / 157 commits past it.

---

## 3. The hazard, and the command

Commit `e7664e7` on this branch renamed the module directory and package:

| PR #7 still has | This branch has |
|---|---|
| `bb-keyboard/` | `clackpad/` |
| `com.clackpad.ime` | `xyz.mdhv.clackpad` |

Git's default 50% rename detection cannot follow that, because both sides also rewrote the files. A **plain merge silently drops PR #7's work into a resurrected `bb-keyboard/` directory that nothing builds** — it compiles, it looks merged, the features are just absent. See `MERGE-HANDOFF.md` §1 for the same trap when `main` was merged.

Use:

```bash
git checkout claude/clackpad-bugs-0p7pcw
git merge -X rename-threshold=15% origin/claude/build-out-x4gcad
```

**Do not rebase.** That replays 157 commits, most of which predate or perform the rename.

Work in a throwaway worktree first (`git worktree add -f /tmp/m7 HEAD --detach`) so you can measure without dirtying the branch.

---

## 4. Conflict taxonomy — measured, not estimated

**47 unmerged paths**, but they are four very different jobs:

| Kind | Count | What it is | Effort |
|---|---|---|---|
| **file location** | 26 | New files PR #7 adds under `bb-keyboard/`. Git tells you the intended destination in the message. | Mechanical — `git mv` to `clackpad/…`, rewrite `com.clackpad.ime` → `xyz.mdhv.clackpad` in the Kotlin ones |
| **content** | 11 | The real hand-merge | The actual work |
| **rename/rename** | 3 | `AiEngine.kt`, `BillingManager.kt`, `InkRecognizer.kt` — PR #7 moves them into `app/src/play/`, this branch moved them to `clackpad/…/xyz/mdhv/` | Blocked on decision A below |
| **add/add** | 1 | `NOTICE.md` — both sides created one | Union the two |

The 26 relocations:

```
assets/dicts/lang_{de,es,fr,hi,id,it,nl,pl,pt,ro,tr}.json
assets/dicts/pack_{names,slang,tech}.json
assets/models_catalogue.json
res/drawable/ic_privacy.xml
kotlin/…/{AppPrivacyRules,ClipSensitivity,FallbackKeyboardView,FloatChromeView,
          LocalGgufAi,ModelCatalogue,ModelFitVerdict,NetworkAudit,
          NetworkIndicator,SystemBarInsets}.kt
```

The 11 content conflicts:

```
.github/workflows/build-aab-release.yml
.github/workflows/build-apk-release.yml
.gitignore
clackpad/build.gradle.kts
clackpad/app/build.gradle.kts
clackpad/app/src/main/AndroidManifest.xml
clackpad/app/src/main/res/values/themes.xml
clackpad/app/src/main/assets/keyboard.html          ← the big one
clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/HorizKeebService.kt
clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/KbConfig.kt
clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/SettingsActivity.kt
```

---

## 5. Two decisions to make before resolving anything

### Decision A — adopt the play/foss flavour split, or not?

This is the crux, and it is what creates the three rename/rename conflicts.

PR #7 splits the app into `play` (Play Billing + ML Kit) and `foss` (F-Droid-safe, neither) flavours, moving `AiEngine`, `BillingManager` and `InkRecognizer` into `app/src/play/` with stub twins in `app/src/foss/`.

- **Adopt it** only if F-Droid distribution is actually wanted. Then those three files land at `clackpad/app/src/play/kotlin/xyz/mdhv/clackpad/`, and the `foss` stubs need the same package rename. Output artifact names change (`playRelease`/`fossRelease`), so the release scripts and `releases/` naming move with them.
- **Skip it** and take the `main`-source variants of all three, discarding the flavour blocks from `app/build.gradle.kts`. Much less surface.

**Ask the user.** Do not infer it. Everything downstream is cheaper if the answer is "skip".

### Decision B — what to do about the version fields

**This branch is ahead and must win.** PR #7 sets `versionCode 43 / 1.0.1`; this branch is at **`versionCode 49 / 1.2.0`**. Take ours in every version conflict.

Likewise **targetSdk 36 + Billing 9.1.0 are already done here** (commit `0fa7f25`), independently of PR #7. Its `4759faf "Play compliance"` commit is redundant — but it will still surface as conflicts in `app/build.gradle.kts`. Keep ours; both arrived at AGP 8.13.2 / Gradle 8.14.3 / `billing` (not `billing-ktx`) anyway.

---

## 6. The rule that governs the content conflicts

> **PR #7's side of a hunk is frequently this branch's own code from many commits ago, not a competing design.** Never take "theirs" wholesale.

This exactly repeats what happened merging `main` (`MERGE-HANDOFF.md` §4). Watch for `bb*` class names (`bbrbn`, `bbqg`, `bbsp`, `bbspace`, `bbkb`), `mkBBkey`, and defaults this branch deliberately changed (`alt_gesture=hold`, `caps_mode=battery`, `dict_tier` — **which no longer exists at all**, the size tier was removed in 1.0.4).

**Method:** ours as the base, port their feature into it. Most hunks are a union, not a choice.

**Resolve by anchor text, never by hunk index.** Resolving one hunk renumbers the rest — that mistake was made and caught during the `main` merge. A resolver keyed on a unique string inside each hunk is immune.

Also expect a `bb*` → `cp*` rename sweep afterwards. Last time that was 77 occurrences across CSS *and* the JS that builds those elements. Beware: `bbc` and `bbs` are real dictionary words inside `keyboard.html`'s word list — rename exact class prefixes, not `bb`.

---

## 7. Things on this branch PR #7 knows nothing about — protect them

Its `keyboard.html` and `SettingsActivity.kt` predate all of this:

- The **dictionary-size tier is gone** (1.0.4). No `dict_tier`, no `CFG.dictTier`, no picker. The 118,708-word list always loads, kicked off at page boot.
- **`assets/defs/{a..z}.txt`** — WordNet definitions/thesaurus, and the JS `lookupWord`/`defCandidates`/`parseDefPayload` that read them.
- **`DictionaryActivity`, `ReviewActivity`, `Wordbook.kt`, `WordOfDay.kt`, `ClackpadWidgetProvider`, `GraphActivity`** — none exist on PR #7.
- **`assets/graph/*.tsv` + `assets/vendor/g6.min.js` + `graph.html`**.
- The **launcher alias** `DictionaryLauncher` in the manifest — the manifest conflict must not drop it. Check for **2** `LAUNCHER` categories in the merged manifest afterwards.
- The **WordNet + G6 notices** in `NOTICE.md` and in `SettingsActivity.buildAbout`. Legally load-bearing; the `add/add` on `NOTICE.md` must be a union, not a pick.

---

## 8. Verification

**Structural**

```bash
test ! -d bb-keyboard && echo "OK no bb-keyboard/"
! grep -rq "com\.clackpad\.ime" clackpad/ && echo "OK no stale package"
! grep -rn '^<<<<<<<\|^>>>>>>>' clackpad/ && echo "OK no markers"
grep -c 'android.intent.category.LAUNCHER' clackpad/app/src/main/AndroidManifest.xml   # expect 2
grep -c . clackpad/app/src/main/assets/dict_full_en.txt                                 # expect 118708
```

**Their features present** — every symbol PR #7 introduces must survive. Generate the list mechanically rather than by eye:

```bash
git diff 03969a0..origin/claude/build-out-x4gcad -- '*keyboard.html' \
  | grep '^+' | grep -oE '\bfunction [A-Za-z_]+' | sort -u
```

then grep each one in the merged file. Do the same for `fun ` in the Kotlin diff. **Compare occurrence COUNTS, not just presence** — a feature can survive as a definition while losing half its call sites. That check is what proved the `main` merge complete (32/32 symbols at identical counts).

**Both config builders must stay in lock-step.** `HorizKeebService.buildConfigJson` and `KbConfig.buildPreviewJson` must carry the same keys. A bug where four prefs reached only the preview shipped on `main` and was caught exactly this way — diff the key sets.

**Build**

```bash
cd clackpad && export ANDROID_HOME=/opt/android-sdk && ./gradlew assembleRelease
```
(`assembleRelease`, not just `compileReleaseKotlin` — it catches manifest and resource errors.)

**Browser sweeps.** Harnesses are in the originating session's scratchpad and will be gone; re-create them, each ~30 lines of `playwright-core`. Chromium is at `/opt/pw-browsers/chromium-1194/chrome-linux/chrome`.

> **Gotcha that costs an hour if missed:** stub `window.AndroidBridge`, *not* `window.bridge`. `keyboard.html` reads `const bridge = window.AndroidBridge || null`. Stub the wrong global and `buildPortrait()` never runs, `#portkb` stays invisible, and every screenshot times out with "element is not visible".
>
> ```js
> await page.addInitScript(() => {
>   window.AndroidBridge = new Proxy({}, { get: () => () => {} });
> });
> ```

Cover: 9 key styles × 2 orientations; 11 tools tabs × 3 nav layouts; **zero page errors**. Then the merged features — vernacular learning, quick-pull, spacebar pulls, auto-pair, auto-translate, glide decode, dictionary lookup, the graph.

**A second gotcha:** driving gestures with `page.mouse` gives false failures. The spacebar is ~32 px tall at test scale, so a 55 px mouse drag leaves the element and fires `mouseleave`, cancelling the gesture. Real touch is target-locked. Dispatch synthetic `TouchEvent`s instead.

**No emulator in this environment.** Everything Android-side is compile-clean and reasoned only. Say so rather than implying it was run.

---

## 9. Release

Signing is via env vars, never committed:
`CLACKPAD_KEYSTORE`, `CLACKPAD_KEYSTORE_PASSWORD`, `CLACKPAD_KEY_ALIAS`, `CLACKPAD_KEY_PASSWORD`.
Correct signature: `CN=Clackpad, OU=mdhv, O=mdhv.xyz, L=Unknown, ST=Unknown, C=IN`.
**Ask the user for the keystore** — it does not live in the repo and will not be in a fresh container.

`clackpad/releases/` is kept to a single build; delete the superseded pair. Verify the *artifact*, not the source: `aapt2 dump badging` for versionCode/targetSdk, `apksigner verify` for the signature.

---

## 10. Step 2 — extract the graph into Hyle-Design-System

Only possible after the merge, because the `includeBuild` wiring lives on PR #7's branch:

```kotlin
// clackpad/app/build.gradle.kts, after the merge
implementation("com.asystemofcells:crash-recovery:1.0.0")   // resolved via includeBuild of Hyle-Design-System
```

The graph was deliberately built self-contained so this is a move, not a rewrite:

```
clackpad/app/src/main/assets/graph.html
clackpad/app/src/main/assets/graph/{nodes,edges,words}.tsv
clackpad/app/src/main/assets/vendor/g6.min.js
clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/GraphActivity.kt
```

Its only couplings are the `Dict` lookup (for glosses) and the asset-interception pattern.

**One design decision to put to the user first:** Hyle-Design-System is a Gradle project of Android modules; G6 is JavaScript. So the shared unit is either an Android library module wrapping a WebView with the JS vendored inside it, or a shared JS asset package consumed by several apps. Those are different things. Decide deliberately rather than by accident.

---

## 11. Quick reference

```
work on            claude/clackpad-bugs-0p7pcw   (tip d6b02cd, 1.2.0 / vc49)
merge              origin/claude/build-out-x4gcad   (PR #7, 31 commits)
command            git merge -X rename-threshold=15% origin/claude/build-out-x4gcad
expect             47 unmerged paths = 26 relocations + 11 content + 3 rename/rename + 1 add/add
governing rule     ours is the base; port their features in; never take theirs wholesale
resolve by         unique anchor text, never hunk index
decide first       (A) adopt play/foss flavours? (B) ours wins on all version fields
protect            no bb-keyboard/, no com.clackpad.ime, 2 LAUNCHER entries, 118708 dict words,
                   the WordNet + G6 notices, defs/ graph/ vendor/, the Dictionary/Review/Graph
                   activities and the widget
```
