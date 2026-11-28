package xyz.mdhv.clackpad

/**
 * WAVE D — THE TOOLS-PANEL HOST CONTRACT.
 *
 * [ToolsHost] is the native replacement for `HorizKeebService.AndroidBridge`
 * (the `@JavascriptInterface` surface `keyboard.html`'s tools-panel tabs call
 * today — see that class, ~992-3200) as seen from the panel side: a plain
 * Kotlin interface a tab can call directly, no WebView / JSON-over-a-
 * JavaBridge-thread round trip involved. It exists so the Wave D tab authors
 * (working AFTER this file, against this file) have one exact, documented
 * surface to code to, instead of each re-deriving it from `HorizKeebService`
 * (which they must not edit — see the wave's house rules) or from
 * `keyboard.html` (which speaks JSON strings, not Kotlin types).
 *
 * NAMING RULE: every method below has the SAME NAME as its
 * `AndroidBridge`/`keyboard.html` counterpart wherever one exists, and (where
 * the method exchanges structured data as a JSON string rather than a Kotlin
 * type) the SAME JSON SHAPE that side already parses/produces — so a tab
 * built against this interface behaves exactly like its WebView predecessor
 * for anyone diffing the two. The two exceptions ([saveStickerPng] and
 * [insertSignaturePng]) are called out individually below: native has no
 * `<canvas>` to base64-encode a `data:` URL from, so those two take raw
 * [ByteArray]s instead — everything else keeps the string/JSON shape as-is.
 *
 * WHO IMPLEMENTS THIS. Not this file. A later wave wires a concrete
 * `HorizKeebToolsHost` (or similar) that delegates to the same private
 * methods `HorizKeebService.AndroidBridge` already calls — this wave only
 * defines the contract and the panel frame that calls it (see
 * [NativeToolsPanel]). Tests in this wave use a fake.
 *
 * THREADING. Exactly like `AndroidBridge`: assume every method may be called
 * from the panel's own (main/UI) thread, and implementations are responsible
 * for hopping to whatever thread the real work needs (InputConnection calls
 * must run on the IME's main thread) — same discipline as `AndroidBridge`'s
 * `post {}` wrapper. This interface makes no promise about which thread a
 * call lands on; it only promises the call is safe to make from the tab's
 * own View code (i.e. the UI thread), matching how `keyboard.html` calls the
 * WebView bridge from its own single JS thread today.
 */
interface ToolsHost {

    // ── Text editing (mirrors AndroidBridge.commitText/commitPastedText/speak,
    //    getSelectionInfo, textBeforeCursor/textAfterCursor) ──────────────────

    /**
     * Commit authored, printable text into the focused field — same call as
     * a keystroke. Mirrors `AndroidBridge.commitText(text)`
     * (HorizKeebService.kt ~996): the text is added to the P8.1 authorship
     * ledger ([noteAuthored]) so a later backspace over it can land in the
     * Recovery buffer. Use this ONLY for text the user is being credited with
     * having typed (e.g. a Macro's expansion, a Transform tab's rewritten
     * text going back in as "what the user typed").
     */
    fun commitText(text: String)

    /** Send an Android key code (F1 to F12, Esc, Tab, Home and so on) to the focused field as a real key event, not as text. */
    fun sendKeyCode(keyCode: Int) {}

    /**
     * Commit text the keyboard did NOT author — a pasted clip, a recovered
     * fragment, a password-generator result, an AI rewrite the user chose to
     * insert. Mirrors `AndroidBridge.commitPastedText(text)`
     * (HorizKeebService.kt ~1056-1075): identical InputConnection call to
     * [commitText], but it clears the authorship ledger instead of extending
     * it, so this text can never later be "recovered" as if the keyboard had
     * typed it (P8.1's structural privacy guarantee). This is the method the
     * Clipboard/Recovery/pwgen/AI/Transform tabs should call for anything
     * that came FROM stored data rather than a live keystroke.
     */
    fun commitPastedText(text: String)

    /** Rich haptic + key-sound feedback. Mirrors `AndroidBridge.vibrate(type)`
     *  (HorizKeebService.kt ~2659); `type` is the same vocabulary
     *  `HorizKeebService.doVibrate()` accepts ("key" default, "action",
     *  "suggest", …). Fire-and-forget. */
    fun vibrate(type: String = "key")

    /** Launch Clackpad's Settings activity at its top level. Mirrors
     *  `AndroidBridge.openSettings()` (= `openSettingsSection("")`). */
    fun openSettings()

    /** Launch Settings deep-linked to a section id (e.g. "ai"). Mirrors
     *  `AndroidBridge.openSettingsSection(section)` (HorizKeebService.kt
     *  ~2600) — an empty [section] behaves like [openSettings]. */
    fun openSettingsSection(section: String)

    /** Launch Settings scrolled to the Clackpad Pro card, with the same
     *  "[feature] is part of Clackpad Pro" toast Settings' own Pro gate
     *  shows — for a Pro-locked control tapped in the panel. The default
     *  (test fakes) just opens the section that card lives in. */
    fun openProSettings(feature: String) = openSettingsSection("advanced")

    /** Launch Settings' GIFs section and straight into the system file picker, so adding a GIF is one tap from the
     *  panel's "Add GIF" tile. The default (test fakes) just opens the section. */
    fun openGifPicker() = openSettingsSection("gifs")

    /**
     * The current selection, as JSON. Mirrors
     * `AndroidBridge.getSelectionInfo()` (HorizKeebService.kt ~1956) exactly,
     * field for field:
     * ```
     * {"start":Int,"end":Int,"hasSelection":Boolean,"lineStart":Int,"lineEnd":Int}
     * ```
     * `start`/`end` are absolute character offsets in the field; `lineStart`/
     * `lineEnd` are the offsets of the start/end of the line the selection
     * sits on (both -1 when unknown). When nothing can be read (no
     * InputConnection, or the extraction failed) every field is `-1`/`false`:
     * `{"start":-1,"end":-1,"hasSelection":false,"lineStart":-1,"lineEnd":-1}`.
     * NOTE: no `keyboard.html` tab currently reads this (there is no JS
     * consumer to cite) — it exists on the bridge for a native-only caller;
     * a Wave D tab needing raw selection bounds (e.g. a smarter Transform or
     * Macro tab) is the first real consumer.
     */
    fun getSelectionInfo(): String

    /** Up to [n] characters immediately before the cursor (AI/context use).
     *  Mirrors `AndroidBridge.textBeforeCursor(n)` (HorizKeebService.kt
     *  ~2696); returns `""` while the field is in Private Mode
     *  ([ToolsCapabilities.privateMode]), same as the bridge. [n] is clamped
     *  to 1..2000 by the implementation, same as the bridge. */
    fun textBeforeCursor(n: Int): String

    /** Up to [n] characters immediately after the cursor. Mirrors
     *  `AndroidBridge.textAfterCursor(n)` (HorizKeebService.kt ~2704); same
     *  Private Mode / clamp behaviour as [textBeforeCursor]. */
    fun textAfterCursor(n: Int): String

    /** Speak [text] via on-device TTS (the Voice tab's optional echo).
     *  Mirrors `AndroidBridge.speak(text)` (HorizKeebService.kt ~1133);
     *  no-ops on blank text. */
    fun speak(text: String)

    // ── Clipboard (mirrors AndroidBridge.clipHistory/clipPin/clipDelete/clipClear) ──

    /**
     * On-device clipboard history, newest first, as a JSON array. Mirrors
     * `AndroidBridge.clipHistory()` (HorizKeebService.kt ~2358), which
     * purges expired entries (per the `clip_expiry` setting) before
     * returning — pinned items are exempt from that purge. Exact shape,
     * per item (`clipHistoryJson()`, HorizKeebService.kt ~4260):
     * ```
     * {"id":String,"text":String,"at":Long,"sensitive":Boolean,"pinned":Boolean}
     * ```
     * `id` is a locally-minted, opaque id (NOT derived from the text) — use
     * it, never the text, as the key for [clipPin]/[clipDelete]. `at` is the
     * capture time in epoch ms. `sensitive` means the text matched a
     * card-number/OTP/high-entropy heuristic and must be rendered masked
     * with an explicit reveal tap (same UI rule `keyboard.html`'s
     * `buildClipboard()` / `revealedClipIds` follow) before it may be pinned
     * unmasked — see [clipPin]'s `revealed` parameter.
     */
    fun clipHistory(): String

    /**
     * Pin or unpin a clip by [id]. Mirrors `AndroidBridge.clipPin(id,
     * pinned, revealed)` (HorizKeebService.kt ~2483): pinning a
     * `sensitive` clip is refused unless [revealed] is `true` (the caller's
     * honest report that the panel has already unmasked it this session —
     * Kotlin independently re-checks this rather than trusting the caller,
     * a defense-in-depth backstop, not a guarantee). Unpinning is always
     * allowed regardless of [revealed].
     */
    fun clipPin(id: String, pinned: Boolean, revealed: Boolean)

    /** Remove one clip by its [id] (never its text). Mirrors
     *  `AndroidBridge.clipDelete(id)` (HorizKeebService.kt ~2431). */
    fun clipDelete(id: String)

    /** Wipe the whole clipboard history, including pinned items — a
     *  deliberate, explicit, user-initiated "clear everything" action.
     *  Mirrors `AndroidBridge.clipClear()` (HorizKeebService.kt ~2452). */
    fun clipClear()

    // ── My GIFs (local, import-your-own) + online search (BYO key, opt-in) ──

    /** Imported GIF file names, newest first, as a JSON array of strings —
     *  e.g. `["party.gif","wave.gif"]`. Mirrors `AndroidBridge.gifList()`
     *  (HorizKeebService.kt ~2863). Pass one of these names to [insertGif]. */
    fun gifList(): String

    /** Insert the named local GIF via `commitContent` (rich media). Mirrors
     *  `AndroidBridge.insertGif(name)` (HorizKeebService.kt ~2873); silently
     *  no-ops if the field doesn't accept `image/gif` or the file is gone
     *  (a Toast is shown by the implementation in the field-rejects case,
     *  same as the bridge). */
    fun insertGif(name: String)

    /**
     * Search Tenor with the user's own BYO API key for [query]. Mirrors
     * `AndroidBridge.gifSearchOnline(query)` (HorizKeebService.kt ~2915).
     * ASYNC: results arrive via [ToolsHostCallbacks.onGifSearchResults] /
     * [ToolsHostCallbacks.onGifSearchError] — there is no return value. A
     * no-op call (feature off, or no key configured — see
     * [ToolsCapabilities.onlineGifAllowed]) still resolves via
     * [ToolsHostCallbacks.onGifSearchResults] with `"[]"`, mirroring the
     * bridge exactly.
     */
    fun gifSearchOnline(query: String)

    /** Download the online GIF at [url], cache it alongside local GIFs (so
     *  it plays offline afterward too) and insert it exactly like a local
     *  GIF. Mirrors `AndroidBridge.insertGifOnline(url)`
     *  (HorizKeebService.kt ~2940). Fire-and-forget; no callback on
     *  failure (mirrors the bridge, which silently drops a failed fetch). */
    fun insertGifOnline(url: String)

    // ── My Stickers (local, import-your-own) ──────────────────────────────

    /** Imported sticker file names, newest first, as a JSON array of
     *  strings (`.png`/`.webp`/`.jpg`/`.jpeg`) — e.g. `["sticker_123.png"]`.
     *  Mirrors `AndroidBridge.stickerList()` (HorizKeebService.kt ~2967). */
    fun stickerList(): String

    /** Insert the named sticker via `commitContent`. Mirrors
     *  `AndroidBridge.insertSticker(name)` (HorizKeebService.kt ~2978); MIME
     *  type is inferred from the file extension, same as the bridge. */
    fun insertSticker(name: String)

    /**
     * NATIVE REPLACEMENT for `AndroidBridge.saveSticker(dataUrl: String)`
     * (HorizKeebService.kt ~3064). `keyboard.html`'s Sticker Editor
     * flattens a `<canvas>` (base + text + emoji + ink) to a `data:` URL and
     * hands Kotlin the base64 payload after the comma; a native sticker
     * editor has no canvas/data-URL step at all, so this takes the already-
     * encoded PNG [bytes] directly.
     *
     * SYNCHRONOUS, unlike the old bridge call: the write is a plain file
     * write with nothing to await, so rather than invent a
     * `ToolsHostCallbacks.onStickerSaved(name)` push for a result that is
     * available immediately, this returns the new file's name (as it will
     * appear in a future [stickerList]) directly, or `""` if the write
     * failed. A tab should refresh its grid from [stickerList] after a
     * non-empty return, same effect as the old "saved, please re-list"
     * dance would have had.
     */
    fun saveStickerPng(bytes: ByteArray): String

    // ── Sign mode (draw a signature, insert as an image) ──────────────────

    /**
     * NATIVE REPLACEMENT for `AndroidBridge.insertSignature(dataUrl:
     * String)` (HorizKeebService.kt ~3019) — same reasoning as
     * [saveStickerPng]: a native Sign tab renders its own canvas and can
     * encode straight to PNG [bytes], no `data:` URL needed. Inserts via
     * `commitContent` exactly like the old bridge call (mime `image/png`);
     * clears the P8.1 authorship ledger afterward (a commitContent media
     * span has no known character length — see `AndroidBridge.insertGif`'s
     * doc for why that forces a ledger drop).
     */
    fun insertSignaturePng(bytes: ByteArray)

    // ── Draw mode (on-device handwriting → text, ML Kit Digital Ink) ───────

    /**
     * Recognise [payload] as handwritten ink. Mirrors
     * `AndroidBridge.recognizeInk(payload)` (HorizKeebService.kt ~3085) and
     * [InkRecognizer.recognize]'s documented shape, unchanged:
     * ```
     * {"w":Int,"h":Int,"strokes":[[[x,y,t],...],...]}
     * ```
     * `w`/`h` are the drawing canvas size the stroke coordinates are in;
     * each stroke is an array of `[x,y,t]` points (`t` is ignored by the
     * current recognizer — only x/y are read). ASYNC: the result arrives
     * via exactly one of [ToolsHostCallbacks.onInkResult] (recognised text)
     * or [ToolsHostCallbacks.onInkError] (`reason` one of `"parse"` —
     * `payload` didn't parse — `"download"` — the language model isn't
     * available (offline / no Play Services) — `"recognize"` — the ML Kit
     * call itself failed — or `"blank"` — recognition succeeded with empty
     * text). NOTE: no `keyboard.html` tab currently calls this (there is no
     * live "Draw" tab wired into the WebView UI today — the bridge method
     * exists but is unused there); a native Draw/Sign tab is free to be its
     * first real caller.
     */
    fun recognizeInk(payload: String)

    // ── AI (on-device GenAI, BYO-remote, or a bundled local model) ─────────

    /** Whether AI rewrite/tone/complete/translate is available right now
     *  (on-device GenAI, a configured BYO remote LLM, or a bundled local
     *  model). Mirrors `AndroidBridge.aiSupported()` (HorizKeebService.kt
     *  ~2674); also mirrored, for the value at panel-open time, by
     *  [ToolsCapabilities.aiAvailable]. */
    fun aiSupported(): Boolean

    /**
     * Rewrite [text] in tone [tone] (`"rephrase"|"shorten"|"formal"|
     * "casual"|"grammar"`, the same vocabulary `keyboard.html`'s
     * `AI_ICONS`/tone buttons use). Mirrors `AndroidBridge.aiRewrite(text,
     * tone)` (HorizKeebService.kt ~2713). ASYNC, and — like
     * [translateText] below — the result always arrives on the SAME shared
     * channel: [ToolsHostCallbacks.onAiRewrite] (success) or
     * [ToolsHostCallbacks.onAiError] (failure, human-readable message).
     * There is no tone/request id in the callback; a tab that has more than
     * one AI request in flight must track "which one is this" itself
     * (`keyboard.html`'s own `aiPendingTone`/`aiPending` globals do exactly
     * this on the WebView side — see `showAiSheet`/`onAiRewrite` there).
     */
    fun aiRewrite(text: String, tone: String)

    /**
     * Sentence-completion suggestions for [context] (the text so far).
     * Mirrors `AndroidBridge.aiComplete(context)` (HorizKeebService.kt
     * ~2816). ASYNC: result arrives via
     * [ToolsHostCallbacks.onAiComplete] as a JSON array of strings, e.g.
     * `["and see you there!"]` — empty (`"[]"`) when nothing was generated,
     * the perk isn't unlocked, or Private Mode is active (never an error
     * callback for this one, mirroring the bridge).
     */
    fun aiComplete(context: String)

    /**
     * Translate [text] into the user's configured target language
     * (Settings' `translate_lang`). Mirrors `AndroidBridge.translateText
     * (text)` (HorizKeebService.kt ~2751) — routes through BYO-remote, a
     * bundled local model, or on-device ML Kit Translate, in that
     * preference order, exactly like the bridge.
     *
     * IMPORTANT — SHARED RESULT CHANNEL: this is NOT a separate
     * "translate result" callback. Exactly like the bridge (whose own doc
     * says "reusing the exact same preview+insert flow as AI rewrite"),
     * the result arrives via the SAME [ToolsHostCallbacks.onAiRewrite] /
     * [ToolsHostCallbacks.onAiError] pair [aiRewrite] uses. There is no
     * `onTranslated` — a tab distinguishes "this was a translate, not a
     * rewrite" the same way `keyboard.html` does: by tracking, on its own
     * side, which request it most recently issued.
     */
    fun translateText(text: String)

    /**
     * Fire-and-forget auto-translate-as-you-type (Pro). Mirrors
     * `AndroidBridge.autoTranslate(source)` (HorizKeebService.kt ~2790).
     * UNLIKE [translateText], this has NO callback at all, on success or
     * failure: a successful translation is swapped into the field in place
     * by the host itself (`applyAutoTranslation`), and a failure is
     * silently dropped (an unsupported pair or a still-downloading model
     * must not interrupt typing with an error nobody asked for) — same as
     * the bridge. Not part of any Wave D tab's UI; included here only
     * because it is one of the bridge methods this interface mirrors.
     */
    fun autoTranslate(source: String)

    // ── Your Vernacular — on-device learned lexicon ────────────────────────

    /** Mark [w] as "never autocorrect this" (the always-on typed-vs-fixed
     *  revert). Mirrors `AndroidBridge.addNeverCorrectWord(w)`
     *  (HorizKeebService.kt ~2219); silently ignored unless [w] is
     *  1-32 lowercase letters/apostrophes. */
    fun addNeverCorrectWord(w: String)

    /**
     * The learned personal lexicon (Your Vernacular), as JSON. Mirrors
     * `AndroidBridge.learnedWords()` (HorizKeebService.kt ~2500) — Kotlin
     * only validates "is this a JSON object", never the shape below; the
     * shape is entirely `keyboard.html`'s own contract
     * (`VERN_STORE`/`vernLoad()`/`vernFlush()`, ~6706-6787):
     * ```
     * {
     *   "_offApps": [pkg, ...],              // apps where learning is paused
     *   "_pairs": {                          // layer 2 — learned two-word phrasing
     *     "<lang>":       {"prev word": count, ...},
     *     "<lang>@<pkg>": {"prev word": count, ...}
     *   },
     *   "<lang>":       {word: count, ...},  // language-wide counts (promotion)
     *   "<lang>@<pkg>": {word: count, ...}   // this app's own usage (ranking)
     * }
     * ```
     * A legacy flat `{word: count}` store (no language keys at all) is
     * migrated by the READER (`vernLoad()`) into `{"en": <that object>}` —
     * this method itself returns whatever was last saved, unmigrated.
     */
    fun learnedWords(): String

    /** Persist the learned lexicon — see [learnedWords] for the shape.
     *  Mirrors `AndroidBridge.saveLearnedWords(json)`
     *  (HorizKeebService.kt ~2516): validated as parseable JSON and
     *  size-capped (131072 chars) by the implementation; an invalid or
     *  oversized payload is silently dropped, same as the bridge. */
    fun saveLearnedWords(json: String)

    /** item5-x4 — the package name of the app the FOCUSED field belongs to,
     *  or "" when nothing is focused. Mirrors `AndroidBridge.setFieldApp`'s
     *  own source (`EditorInfo.packageName`) rather than adding a second
     *  concept of "current app" — the same string [VernacularStore]'s
     *  `"<lang>@<pkg>"` bucket keys and item5-c's `_offApps` list use.
     *  Default-bodied (like [onTokenLongPress]/`onProofread` on
     *  [NativeKeyboardListener]) so the many existing test fakes
     *  implementing [ToolsHost] keep compiling unchanged. */
    fun currentAppPackage(): String = ""

    /**
     * vern-pause-second-writer — pause/resume the vernacular layer for
     * [pkg], the way the Tools tab's own Pause/Resume button
     * ([VernacularTabView]) should do it. That button used to call
     * [VernacularStore.togglePause]/[saveLearnedWords] straight against
     * prefs itself, bypassing [NativeTypingEngine.toggleVernPauseHere]'s
     * synchronous read-modify-write entirely — a SECOND writer to the exact
     * flag [NativeVernacular.togglePauseHere]'s own "vern-pause-not-
     * persisted" doc already explains cannot tolerate one: the live engine
     * only re-reads `_offApps` from prefs on process start
     * ([NativeTypingEngine]'s `baseWordsLoaded` guard), so it never sees
     * this tab's direct write, and a later debounced [NativeVernacular.
     * flushAndSave] of learned words can overwrite this tab's write right
     * back with the engine's own stale in-memory copy.
     *
     * The real [HorizKeebService] implementation routes through
     * [NativeTypingEngine.toggleVernPauseHere] so the SAME instance whose
     * `flushAndSave` will eventually run is the one that just toggled —
     * see that method's own doc. This default body is the fallback for
     * every [ToolsHost] test fake with no live engine to route through: the
     * old direct-prefs toggle, kept so those fakes keep compiling and
     * behaving exactly as before. Returns the NEW paused state, same as
     * [VernacularStore.togglePause]; a blank [pkg] is a no-op returning
     * false, matching [NativeVernacular.togglePauseHere]'s own "no app in
     * focus" early return.
     */
    fun toggleVernPause(pkg: String): Boolean {
        if (pkg.isEmpty()) return false
        val s = runCatching { org.json.JSONObject(learnedWords()) }.getOrDefault(org.json.JSONObject())
        val now = VernacularStore.togglePause(s, pkg)
        saveLearnedWords(s.toString())
        return now
    }

    // ── Voice dictation ─────────────────────────────────────────────────────

    /** Toggle voice dictation on/off (tap-to-talk mode). Mirrors
     *  `AndroidBridge.startVoice()` (HorizKeebService.kt ~2619); no-ops in
     *  Private Mode. State changes arrive via
     *  [ToolsHostCallbacks.onVoiceState]. */
    fun startVoice()

    /** Press-and-hold mode: pointer-down. Mirrors
     *  `AndroidBridge.holdVoiceStart()` (HorizKeebService.kt ~2635). Use
     *  this + [holdVoiceStop] instead of [startVoice] when the tab's mic
     *  button is a hold-to-talk control, not a tap-to-toggle one. */
    fun holdVoiceStart()

    /** Press-and-hold mode: pointer-up. Mirrors
     *  `AndroidBridge.holdVoiceStop()` (HorizKeebService.kt ~2645);
     *  idempotent if not currently listening. */
    fun holdVoiceStop()

    /** Persist the tap-to-talk vs press-and-hold preference. Mirrors
     *  `AndroidBridge.setVoiceHoldMode(on)` (HorizKeebService.kt ~2251). */
    fun setVoiceHoldMode(on: Boolean)

    // ── P8.1 typed-content recovery buffer ─────────────────────────────────

    /**
     * Recoverable text fragments lost to backspace in the CURRENTLY
     * FOCUSED app, newest first, as a JSON array. Mirrors
     * `AndroidBridge.recoveryHistory()` (HorizKeebService.kt ~2394), which
     * returns `"[]"` outright while Private Mode is on or the feature's TTL
     * is 0 (off). Exact shape, per item (`recoveryHistoryJson()`,
     * HorizKeebService.kt ~4736):
     * ```
     * {"id":String,"text":String,"at":Long,"kind":String}
     * ```
     * `id` is a locally-minted opaque id (use it, never the text, for
     * [recoveryDelete]). Already scoped server-side to the focused app's
     * package — entries from other apps are filtered out before this
     * returns, not merely hidden.
     */
    fun recoveryHistory(): String

    /** Forget one recovery entry by [id]. Mirrors
     *  `AndroidBridge.recoveryDelete(id)` (HorizKeebService.kt ~2408). */
    fun recoveryDelete(id: String)

    /** Wipe the whole recovery buffer (including the open coalescing
     *  window). Mirrors `AndroidBridge.recoveryClear()`
     *  (HorizKeebService.kt ~2425). */
    fun recoveryClear()

    // ── Floating keyboard mode / one-handed ─────────────────────────────────

    /**
     * Request floating keyboard mode on/off. Mirrors
     * `AndroidBridge.setFloatMode(on)` (HorizKeebService.kt ~2281) exactly,
     * INCLUDING its return value — a status token, not a plain boolean, so
     * a refusal can be explained in one call: `"ok"` (applied), or a
     * refusal reason such as `"screen_reader"` or `"fallback"` (see
     * `floatBlockReason()` for the full set). Only meaningful to call when
     * [ToolsCapabilities.canFloat] is true.
     */
    fun setFloatMode(on: Boolean): String

    /** Floating size preset: `0` small · `1` medium · `2` large. No-op
     *  unless currently floating. Mirrors `AndroidBridge.setFloatPreset(i)`
     *  (HorizKeebService.kt ~2298); [i] is clamped to 0..2 by the
     *  implementation. */
    fun setFloatPreset(i: Int)

    /** Persist the one-handed rail: [mult] is a width multiplier (`0`
     *  = off), [side] is `"left"|"right"`. Mirrors
     *  `AndroidBridge.setOneHand(mult, side)` (HorizKeebService.kt ~2238). */
    fun setOneHand(mult: Int, side: String)

    // ── Languages (Dictionary tab lookup language / spacebar second language) ──

    /** Persist the Dictionary tab's lookup language (a code from
     *  `MultiLangDict.LANGS`) — deliberately independent of [setLang2]
     *  (typing language vs. "the language of the word I'm looking up").
     *  Mirrors `AndroidBridge.setDictLang(v)` (HorizKeebService.kt ~2561). */
    fun setDictLang(v: String)

    /** The Dictionary tab's CURRENTLY saved lookup language (a code from
     *  `MultiLangDict.LANGS`, default `MultiLangDict.ENGLISH`) -- the read
     *  side of [setDictLang]. Lets a tab reopen on whatever language the
     *  user left it on last time, instead of always defaulting to English
     *  (item9-c). Default-bodied at `"en"` (`MultiLangDict.ENGLISH`) like
     *  its siblings above ([translateTargetLabel], [aiModels], …) — most
     *  test fakes and any real host that never touched a non-English
     *  Dictionary tab want exactly this value; only a host with a real
     *  saved-language store needs to override it. */
    fun dictLang(): String = "en"

    // ── round-5/item1 (generalised round-7/item4) — HAND A SEARCH OVER TO
    //    THE REAL KEYBOARD ───────────────────────────────────────────────

    /**
     * round-7/item4 — what a tab hands [openKeyboardSearch] for the four
     * kinds that keep their OWN data/loaders rather than the host running
     * the search ([KeyboardSearchKind.CLIP]/[KeyboardSearchKind.STICKERS]/
     * [KeyboardSearchKind.GIF]/[KeyboardSearchKind.TEXT] — see that enum's
     * own doc for the EMOJI/DICT vs. these four split). The host does no
     * more than relay the board's three query-mode events here; every real
     * decision (what matches, what a tap does, what "done" means) stays in
     * the tab that opened the search, exactly as it did when that logic
     * lived behind an in-panel mini keyboard.
     *
     * Default-bodied (all three) so a fake host, or a tab that only cares
     * about one of the three, never has to implement all of them.
     */
    interface KeyboardSearchCallback {
        /** The query buffer changed (a keystroke, a backspace, or the empty
         *  seed [openKeyboardSearch] itself fires). Recompute matches and
         *  push them back with [setKeyboardSearchResults]. */
        fun onQueryChanged(query: String) {}
        /** The result at [index] into the list last pushed to
         *  [setKeyboardSearchResults] was tapped — apply it (paste the clip,
         *  send the sticker/GIF) THROUGH THE NORMAL PATH for that action,
         *  same as a tap on the tab's own grid does today. The host exits
         *  query mode right after this returns (these four kinds are all
         *  one-shot picks, unlike [KeyboardSearchKind.EMOJI]'s "stay open for
         *  another"). */
        fun onResultTap(index: Int) {}
        /** Enter, or [KeyboardSearchKind.TEXT]'s own results-row "Done" chip
         *  — the query is FINAL; hand it back to the field it belongs to.
         *  The host exits query mode right after this returns. */
        fun onDone(query: String) {}
    }

    /**
     * Close this panel and put the REAL keyboard into query mode for [kind]
     * — the board keeps its own keys, layout and skin and simply routes them
     * into a query buffer, showing the query where the suggestions normally
     * are and the results where the trackpad row normally is (see
     * [NativeKeyboardView.openSearch]).
     *
     * [tabId] is the calling tab's own id (its [NativeToolsPanel]
     * registration id, e.g. `ToolsTabClip.ID`) — round-7/item4's own
     * addition, since [KeyboardSearchKind.TEXT] is opened by more than one
     * tab (the Macro tab's naming field, the sticker editor's caption) and
     * the host needs to know which one to hand a bare "done" back to.
     * [placeholder] is shown in the strip while the query is empty (a tab
     * knows its own copy — "Search clips" vs. "Type a macro name" — better
     * than a shared table would; [SearchModeMath.placeholder] remains this
     * method's own default so the ORIGINAL two callers below don't need to
     * pass one). [initialQuery] seeds the buffer from whatever the tab's own
     * field/search box already held, so reopening the same search resumes it
     * rather than starting blank. [callback] is required for
     * [KeyboardSearchKind.CLIP]/[KeyboardSearchKind.STICKERS]/
     * [KeyboardSearchKind.GIF]/[KeyboardSearchKind.TEXT] (ignored for
     * [KeyboardSearchKind.EMOJI]/[KeyboardSearchKind.DICT], which the host
     * still runs itself end to end).
     *
     * Returns TRUE if that actually happened. A host that cannot host query
     * mode on its currently docked board must return false rather than close
     * the panel and leave the user staring at a keyboard that isn't
     * searching — the calling tab then keeps its own UI up and says so. Both
     * the portrait ([NativeKeyboardView]) and landscape
     * ([NativeLandscapeKeyboardView]) boards can host a search; the only
     * refusal case left is no board being mounted at all.
     *
     * Default-bodied `false` — every test fake and the Settings live preview
     * has no keyboard to hand a search to, and "no" is the truthful answer
     * there.
     */
    fun openKeyboardSearch(
        kind: KeyboardSearchKind,
        tabId: String,
        placeholder: String = SearchModeMath.placeholder(kind),
        initialQuery: String = "",
        callback: KeyboardSearchCallback? = null,
    ): Boolean = false

    /**
     * round-7/item4 — push the current match list for the search
     * [openKeyboardSearch] handed to [KeyboardSearchCallback]. [labels] are
     * shown as text pills ([KeyboardSearchKind.CLIP]/[KeyboardSearchKind.TEXT])
     * or glyphs ([KeyboardSearchKind.EMOJI]-style); [thumbs] (same index,
     * optional, shorter-or-omitted is fine) draws an image cell instead for
     * [KeyboardSearchKind.STICKERS]/[KeyboardSearchKind.GIF] — see
     * [NativeKeyboardView.setSearchResults]'s own doc, which this delegates
     * to. A no-op once the board has left query mode or moved on to a
     * different one (the board itself guards this — see that method).
     * Default-bodied no-op for the same reason [openKeyboardSearch] is.
     */
    fun setKeyboardSearchResults(labels: List<String>, thumbs: List<android.graphics.drawable.Drawable?> = emptyList()) {}

    // ── Jotpad (docs/JOTPAD.md) — all default-bodied: a host with no keyboard to capture from
    // (the Settings live preview, every test fake) answers "unavailable". ──

    /** Save the focused field's selection (else its whole text) as a note. [clearField] also empties the field —
     *  the caller passes the user's explicit option; nothing here ever clears it unasked. Refused (and nothing
     *  read) in password / incognito / never-learn fields. */
    fun jotSaveField(clearField: Boolean): JotOutcome = JotOutcome.Unavailable

    /** Close the panel and put the board into quick-jot capture: typing goes to a buffer shown in the strip
     *  band, never to the host field. False when it cannot (no board, or a private field). */
    fun jotStartQuickCapture(): Boolean = false

    /** Undo the last capture: delete that note, and give the field its text back if the capture had cleared it. */
    fun jotUndoLast(): Boolean = false

    /** The persisted "also clear the field after saving" option (default off). */
    fun jotClearFieldOption(): Boolean = false
    fun setJotClearFieldOption(on: Boolean) {}

    /** Open the Notes screen (leaves the host app for Clackpad's own). */
    fun openNotes() {}

    /**
     * Extensions: what an extension action may receive from the user's tap that just happened. In a password /
     * incognito / never-learn field this is [ExtGestureContext.BLOCKED] and NOTHING is read (the Jot/Analytics gate,
     * [JotCapture.blocked]). Otherwise the selection (else the whole field) is read only when [readText] is true,
     * i.e. when the tapped action's template uses {{typed}}, {{selection}} or {{title}}; false reads nothing at all.
     */
    fun extensionGesture(readText: Boolean): ExtGestureContext = ExtGestureContext.NONE

    /** The last non-"off" second-language code, for a toggle-back control.
     *  Mirrors `AndroidBridge.lastLang2()` (HorizKeebService.kt ~2576);
     *  `""` if never set. */
    fun lastLang2(): String

    /** Persist the spacebar-pulldown second typing language. [v] is one of
     *  `"off"|"hi"|"es"|"fr"|"de"|"it"|"pt"|"nl"|"pl"|"tr"|"id"|"ro"`; any
     *  other value is silently ignored. Mirrors
     *  `AndroidBridge.setLang2(v)` (HorizKeebService.kt ~2533). */
    fun setLang2(v: String)

    /**
     * The gating flags a tab needs to decide what to show, resolved ONCE
     * per panel geometry/theme push (same cadence as
     * [NativeToolsPanel.setTheme]/[NativeToolsPanel.setNav]) rather than
     * re-derived per tab. See [ToolsCapabilities] for field docs.
     */
    val capabilities: ToolsCapabilities

    // ── WAVE D / MACROS — the five recorded-step playback primitives ──────
    //
    // Added for [ToolsTabMacro]'s macro PLAYBACK (a saved macro is a list of
    // `{m, a}` steps — see `MacroMath.MacroStep` — and playing it back means
    // calling the ToolsHost member named by each step's `m` with its `a`
    // arguments, exactly like keyboard.html's own `playMacro()`:
    // `macroOrigFns[s.m].apply(bridge, s.a)`, HorizKeebService.kt-adjacent JS
    // ~12500). [commitText] above is the sixth such method — already on this
    // interface — so `MacroMath.HOOK_METHODS` (mirroring keyboard.html's
    // `MACRO_HOOK_METHODS`, ~12478) names all six, but only the five below
    // are NEW here.
    //
    // NAMING RULE still applies: same name, same argument shape as the
    // matching `AndroidBridge` method (line refs below) — including
    // [typeKey] taking a [String], NOT an [Int] code point, because that is
    // AndroidBridge's actual signature (a single character, or occasionally
    // a short run of them — see [typeKey]'s own doc).
    //
    // DEFAULT NO-OP BODIES: every member below has a `{}` default (or a
    // trivial return) rather than being a bare abstract declaration like
    // this interface's pre-existing members. Every OTHER wave's tab/panel
    // tests already build their own small `object : ToolsHost { ... }` fake
    // against the interface as it stood before this wave — a bare abstract
    // addition would force every one of those (files this wave may not
    // touch) to grow six new overrides just to keep compiling. A default
    // body keeps them source-compatible unchanged; the real
    // `HorizKeebToolsHost` implementation (a later wave) overrides all six
    // for real, and THIS wave's own fakes (see `ToolsTabMacroTest`/
    // `MacroStoreTest`'s `RecordingHost`/`FakeHost`) override them too,
    // since macro playback is meaningless against a no-op stub.

    /**
     * Type [ch] as a real hardware KEY event when [ch] is a single
     * recognised letter/digit (so OTP/PIN boxes that auto-advance focus on
     * `keydown` behave correctly), falling back to a plain [commitText]-
     * style insert otherwise. Mirrors `AndroidBridge.typeKey(ch)`
     * (HorizKeebService.kt ~1206) EXACTLY, including the [String] parameter
     * shape — this is not a key CODE, it is the character(s) to type, same
     * as the bridge. Counts as authored text for P8.1 recovery, same as
     * [commitText]. Default: no-op.
     */
    fun typeKey(ch: String) {}

    /**
     * Delete backwards: the current selection if there is one, else one
     * character before the cursor. Mirrors `AndroidBridge.deleteBack()`
     * (HorizKeebService.kt ~1245) — including feeding the P8.1 recovery
     * buffer from the deleted content, same as the bridge. Default: no-op.
     */
    fun deleteBack() {}

    /** Forward-delete (the character AFTER the cursor, or the selection).
     *  Mirrors `AndroidBridge.deleteForward()` (HorizKeebService.kt ~1277).
     *  Default: no-op. */
    fun deleteForward() {}

    /** Move the cursor left ([steps]<0) or right ([steps]>0) by sending
     *  DPAD key events. Mirrors `AndroidBridge.moveCursor(steps)`
     *  (HorizKeebService.kt ~1297). Default: no-op. */
    fun moveCursor(steps: Int) {}

    /** In-field "trackpad": move the cursor vertically between lines
     *  ([steps]<0 up, [steps]>0 down). Mirrors
     *  `AndroidBridge.moveCursorVert(steps)` (HorizKeebService.kt ~1314).
     *  Default: no-op. */
    fun moveCursorVert(steps: Int) {}

    /** Extend a drag-selection by [steps] characters ([steps]<0 left,
     *  [steps]>0 right) via `InputConnection.setSelection`, falling back to
     *  a Shift+DPAD chord where that's rejected. Mirrors
     *  `AndroidBridge.selectExtend(steps)` (HorizKeebService.kt ~1512).
     *  Default: no-op. */
    fun selectExtend(steps: Int) {}

    // ── WAVE D / AI TAB — two values with no AndroidBridge counterpart ────
    //
    // Both are plain `CFG.*` fields `keyboard.html` reads directly off its
    // own in-page config object with zero bridge round trip (`applyConfig`
    // pushes the whole config as one JSON blob — see KbConfig.kt ~396/450,
    // HorizKeebService.kt ~7446) — there is no `AndroidBridge.proUnlocked()`
    // or `.translateTargetLabel()` to mirror by name. A native host has no
    // equivalent "push the whole config" path into a tab today, so these are
    // exposed here instead, the same way [ToolsCapabilities.aiAvailable]
    // stands in for `CFG.aiAvailable` for the same reason.

    /**
     * Clackpad Pro (`CFG.proUnlocked`, KbConfig.kt ~396) unlocked on this
     * device. Gates the AI tab's tone/rewrite cards
     * (`renderAiTab()`'s `if(!CFG.proUnlocked){...}` branch, keyboard.html
     * ~12640) — Translate itself is NOT gated on this (it runs on ML Kit
     * Translate, not the Pro-only on-device rewrite model). Default:
     * `false` (same "default no-op bodies" reasoning as the six members
     * above — see that section's note).
     */
    val proUnlocked: Boolean get() = false

    /**
     * A human-readable label for the user's configured translate target
     * language (`TRANSLATE_LANG_LABELS[CFG.translateLang]`, keyboard.html
     * ~7431-7433 — e.g. `"Spanish"` for `"es"`), for the AI tab's Translate
     * card (`'Translate → '+label`, keyboard.html ~12625). Falls back to the
     * raw language code, same as the JS's `||CFG.translateLang` fallback,
     * when the implementation doesn't recognise it. Default: `""`.
     */
    fun translateTargetLabel(): String = ""

    /**
     * item6-b — the no-model empty state's carousel, as a JSON array of
     * chip descriptors (see `AiModelChip`/`AiModelsJson` in `ToolsTabAi.kt`
     * for the exact shape and how it's parsed). Mirrors
     * [ToolsCapabilities.aiAvailable]'s own "resolved once, cheap to read"
     * discipline for the SAME reason: a real implementation
     * (`HorizKeebService.cachedAiModels`) populates this alongside
     * [capabilities] in `refreshToolsCapabilities()` — an IPC (Nooz's
     * ContentProvider) plus an assets read plus `File.length()` stats, none
     * of which may EVER run from inside a tab's `onDraw` (the carousel
     * redraws on every drag frame). Default `""` — [AiTabView] treats a
     * blank/unparseable value as "render the literal fallback list", so
     * every OTHER wave's `ToolsHost` fake (none of which override this)
     * keeps working unchanged.
     */
    fun aiModels(): String = ""

    /**
     * item6-i/item6-x3 — a short, human-readable label for WHICH engine
     * would actually process an AI rewrite/translate request right now,
     * using the EXACT precedence `HorizKeebService.doAiRewrite` applies
     * (HorizKeebService.kt: `RemoteAi.enabled(p)` first, then
     * `localModelEnabled(p)`, else the on-device engine): `"Your endpoint"`
     * / `"Local model"` / `"Gemini Nano"`. `doTranslateText` checks
     * `RemoteAi.enabled(p)` FIRST too — the one fact that matters for
     * [AiTabView]'s off-device warning (item6-x3) — so this same method
     * doubles as that check: `aiEngineLabel() == "Your endpoint"` is exactly
     * "this request is about to leave the device," true for both the
     * rewrite and the translate path. Default `""` (attribution line
     * hidden, waiting copy defaults to "on-device" wording) so every other
     * wave's [ToolsHost] fake keeps compiling and rendering unchanged.
     */
    fun aiEngineLabel(): String = ""

    /**
     * item6-x1 — is the on-device translator's TARGET language pack already
     * downloaded? Read ONLY when [aiEngineLabel] says the translate would
     * run on-device (a BYO endpoint or a downloaded local model has no pack
     * to wait for) — [AiTabView]'s waiting copy uses this to say "Downloading
     * <Language> language pack…" instead of a "Thinking…" that would
     * silently stall for however long a ~30MB pair model takes. Default
     * `true` (assume ready) so every other wave's [ToolsHost] fake keeps
     * rendering "Translating on-device…" unchanged. A real implementation
     * resolves this from ML Kit's `RemoteModelManager` asynchronously and
     * caches the result — see `HorizKeebService.refreshTranslatePackReady`'s
     * own doc for why it can never be queried synchronously from here.
     */
    fun translateTargetPackReady(): Boolean = true
}

/**
 * Gating flags [ToolsHost] resolves once so tabs (and [NativeToolsPanel]'s
 * own nav-tab visibility) don't each re-derive them. Mirrors the exact
 * gates `keyboard.html`'s `buildClipboard()` applies (HorizKeebService.kt
 * ~11549-11553):
 *
 * - `ai` is dropped entirely (not merely disabled) while [privateMode] is on.
 * - `recover` only appears when [canRecover] — mirrors JS's
 *   `!!(bridge && bridge.recoveryHistory) && !PRIVATE_MODE`; on this native
 *   host `canRecover` should be false only when Private Mode is on (there is
 *   no "does the method exist" question for a Kotlin interface the way
 *   there was for `PreviewBridge`'s omitted method — a fixed `ToolsHost`
 *   implementation either always offers recovery or never does).
 * - `float` only appears when [canFloat] — mirrors JS's
 *   `!!(bridge && bridge.setFloatMode)`.
 */
data class ToolsCapabilities(
    /** Recovery tab may be shown (recovery history is available and Private
     *  Mode is off). */
    val canRecover: Boolean,
    /** Float tab may be shown (floating keyboard mode is supported on this
     *  host — e.g. not the Settings live-preview embedding). */
    val canFloat: Boolean,
    /** Private Mode (an incognito/password field) is currently focused —
     *  the AI tab is hidden outright, Recovery returns nothing, voice
     *  dictation and textBefore/AfterCursor go silent. */
    val privateMode: Boolean,
    /** [ToolsHost.aiSupported]'s value as of the last resolve — a cached
     *  read so a tab (or the panel's own AI-nav-tab enable state) doesn't
     *  need to call the (possibly not-instant) `aiSupported()` check
     *  itself just to decide what to draw. */
    val aiAvailable: Boolean,
    /** Whether online GIF search ([ToolsHost.gifSearchOnline]) is allowed
     *  right now — the user has both switched it on AND supplied their own
     *  Tenor key in Settings (mirrors `RemoteGif.enabled(prefs)`). When
     *  false, [ToolsHost.gifSearchOnline] still "succeeds" with an empty
     *  result, same as the bridge — this flag is for a tab to decide
     *  whether to show the online-search affordance at all. */
    val onlineGifAllowed: Boolean,
)

/**
 * THE PUSH DIRECTION — Kotlin → panel. Mirrors every `evaluateJavascript`
 * callback `HorizKeebService` fires that a tools-panel tab actually consumes
 * (grep `jsCall(` in HorizKeebService.kt and the matching `window.onXxx=`
 * in keyboard.html — see each method's doc for the exact pair). Excluded
 * deliberately: callbacks that exist but drive ambient/global keyboard chrome
 * rather than a tools-panel tab (`setScreenReader`, `setReducedMotion`,
 * `setNetworkActive`, `setGlyphBright`, `setPrivateMode`, `setFieldSensitive`,
 * `setFieldApp`, `onBattery`, `onCursorContext`) and `onAutoTranslated`
 * (drives [ToolsHost.autoTranslate]'s silent in-place field edit, not a tab —
 * see that method's own doc for why it has no panel-facing callback at all).
 *
 * WIRING: [NativeToolsPanel] itself implements this interface and forwards
 * every call to the CURRENT tab's [View][android.view.View] if (and only if)
 * that view itself implements [ToolsHostCallbacks] — a tab that doesn't care
 * about a given push (e.g. a tab with no AI feature) simply doesn't implement
 * the corresponding method's effect, or doesn't implement this interface at
 * all. A tab is NEVER called while it isn't the current tab — the panel drops
 * (does not queue) a push that arrives for a tab that has since been
 * switched away from, exactly matching `keyboard.html`'s own behaviour
 * (`onVoiceState` etc. only rebuild the panel `if(panelTab==='voice' &&
 * ...)`).
 */
interface ToolsHostCallbacks {

    /** Online GIF search results for the most recent [ToolsHost.gifSearchOnline]
     *  call. Mirrors `jsCall("onGifSearchResults", ...)` →
     *  `window.onGifSearchResults` (keyboard.html ~12212). [json] is a JSON
     *  array of `{"id":String,"thumb":String,"full":String}` (thumb/full are
     *  URLs); `"[]"` when nothing matched or search is unavailable. */
    fun onGifSearchResults(json: String) {}

    /** An online GIF search failed. Mirrors `jsCall("onGifSearchError", ...)`
     *  → `window.onGifSearchError` (keyboard.html ~12216). [message] is a
     *  human-readable string; the JS consumer ignores it and just clears the
     *  online results, which is a reasonable default for a tab that doesn't
     *  want to show it either. */
    fun onGifSearchError(message: String) {}

    /** [ToolsHost.aiSupported]'s async re-check completed. Mirrors
     *  `jsCall("onAiSupport", ok.toString())` → `window.onAiSupport`
     *  (keyboard.html ~8168). Only fired in response to
     *  `AndroidBridge.aiRequestSupport()` — a method deliberately NOT
     *  mirrored on [ToolsHost] because [ToolsCapabilities.aiAvailable]
     *  already gives a tab this value up front; kept here only because a
     *  future host implementation may still fire it. */
    fun onAiSupport(available: Boolean) {}

    /**
     * An AI rewrite OR a translation completed successfully. Mirrors
     * `jsCall("onAiRewrite", jsStr(it))` → `window.onAiRewrite`
     * (keyboard.html ~8176). SHARED CHANNEL: this fires for BOTH
     * [ToolsHost.aiRewrite] and [ToolsHost.translateText] — see
     * [ToolsHost.translateText]'s doc for why there is no separate
     * "translated" callback. [text] is the finished rewrite/translation,
     * ready to preview and let the user choose to insert (via
     * [ToolsHost.commitPastedText] — the text did not come from the user
     * typing it).
     */
    fun onAiRewrite(text: String) {}

    /** An AI rewrite OR translation failed. Mirrors
     *  `jsCall("onAiError", jsStr(it))` → `window.onAiError` (keyboard.html
     *  ~8181). Same shared-channel note as [onAiRewrite]: this is the
     *  failure half for both [ToolsHost.aiRewrite] and
     *  [ToolsHost.translateText]. [message] is human-readable (e.g.
     *  "Clackpad Pro perk", "unavailable", or an engine-specific error). */
    fun onAiError(message: String) {}

    /** Sentence-completion suggestions from [ToolsHost.aiComplete]. Mirrors
     *  `jsCall("onAiComplete", jsonStringArray(list))` →
     *  `window.onAiComplete` (keyboard.html ~8182). [json] is a JSON array
     *  of candidate strings, most-preferred first; `"[]"` means nothing was
     *  generated. */
    fun onAiComplete(json: String) {}

    /** Handwriting recognised successfully. Mirrors
     *  `jsCall("onInkResult", jsStr(text))` → `window.onInkResult`
     *  (keyboard.html ~13393, currently a no-op stub since no live tab
     *  calls [ToolsHost.recognizeInk] yet). [text] is the recognised
     *  string. */
    fun onInkResult(text: String) {}

    /** Handwriting recognition failed. Mirrors `jsCall("onInkError",
     *  jsStr(reason))` → `window.onInkError` (keyboard.html ~13393). Same
     *  `reason` vocabulary as [ToolsHost.recognizeInk]'s doc: `"parse"` |
     *  `"download"` | `"recognize"` | `"blank"`. */
    fun onInkError(reason: String) {}

    /** Voice dictation's on/off/error state changed (from [ToolsHost.startVoice]
     *  / [ToolsHost.holdVoiceStart] / [ToolsHost.holdVoiceStop] or the
     *  recognizer itself ending the session). Mirrors `jsCall("onVoiceState",
     *  "'…'")` → `window.onVoiceState` (keyboard.html ~13081). [state] is
     *  one of `"on"` | `"off"` | `"error"`. */
    fun onVoiceState(state: String) {}

    /** A live partial transcript while listening. Mirrors
     *  `jsCall("onVoicePartial", jsStr(t))` → `window.onVoicePartial`
     *  (keyboard.html ~13086). [text] replaces (not appends to) whatever
     *  partial text is currently shown. */
    fun onVoicePartial(text: String) {}

    /** A live microphone amplitude sample while listening, for a level
     *  meter / pulsing mic icon. Mirrors `jsCall("onVoiceRms",
     *  rms.toString())` → `window.onVoiceRms` (keyboard.html ~13087).
     *  [value] is unbounded but `keyboard.html`'s own consumer clamps it to
     *  0..10 before using it — a tab should do the same. */
    fun onVoiceRms(value: Float) {}
}
