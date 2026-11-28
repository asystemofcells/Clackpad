/*
 * ClackpadFieldMap — the snake_case (Android SharedPreferences) <-> camelCase
 * (keyboard.html's CFG object, as produced by HorizKeebService.buildConfigJson()
 * / KbConfig.buildPreviewJson() and consumed by keyboard.html's applyConfig())
 * translator, plus codecs for the handful of composite/non-1:1 fields.
 *
 * Plain global-namespace script (not an ES module) exposing
 * window.ClackpadFieldMap, for the same static-server-compatibility reason as
 * shared/profiles.js.
 *
 * PROVENANCE / VERIFICATION NOTE — every row below was cross-checked directly
 * against the live source, not copied on faith:
 *   - clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/HorizKeebService.kt
 *     buildConfigJson() (137 CFG keys emitted as of Phase 3's layoutGeometry
 *     addition — was 136 pre-Phase-3; 133 backed by an explicit pref read or
 *     pref-derived group here — the other 6 are the runtime-only fields
 *     intentionally excluded below).
 *   - clackpad/app/src/main/kotlin/xyz/mdhv/clackpad/KbConfig.kt (the shared
 *     accessors buildConfigJson() delegates to for clamped/derived fields:
 *     rowItems, ctrlCombosJson, ctrlShiftCombosJson, legendStyle, spaceAnim,
 *     chinMode, keyLightEffect — plus colorBlindSim, which buildPreviewJson()
 *     genuinely reads from the pref even though buildConfigJson() hardcodes
 *     "none" for the shipped IME; see that row's comment below).
 *   - clackpad/app/src/main/assets/keyboard.html (CFG defaults object, and
 *     the actual consumers of each field, to confirm shape expectations —
 *     e.g. CFG.rowItems accepts either a CSV string or an array (line ~9784:
 *     `Array.isArray(CFG.rowItems)?CFG.rowItems:String(CFG.rowItems||'').split(',')`),
 *     and CFG.chinStickers accepts either a JSON string or an array
 *     (getStickers(): `if(typeof s==='string'){ try{ s=JSON.parse(s...`).
 *
 * Every one of the 132 pre-Phase-3 rows below matched the live source exactly
 * on that pass — no pref/cfg name in the design-doc table needed correcting.
 * The ONE thing that did NOT reconcile is the doc's own stated invariant that
 * PAIRS.length (or "distinct pref-backed rows") should equal 119: the
 * doc's own literal PAIRS listing — which is what's below, verbatim — had
 * 132 rows (130 once the 3 dictPacks "special-group" rows are counted as the
 * single group they back). 136 total CFG keys minus the 6 confirmed
 * runtime-only keys (codeMode, gifOnlineEnabled, chinEdit, aiAvailable,
 * floatMode, inputMode — "preview" is a 7th JS-only default but was never
 * among the 136 emitted keys to begin with, so it doesn't enter this count)
 * is 130, not 119, and no additional legitimate exclusion gets to 119
 * without deleting real, verified, pref-backed rows. Per this task's
 * instruction to trust the live source over the doc when the two conflict,
 * this file keeps the full, verified table rather than truncating it to
 * satisfy a count that doesn't itself reconcile against the source. See
 * the Phase 1 completion report for the full reconciliation.
 *
 * PHASE 3 addition — layout_geometry/layoutGeometry (plain string, no special
 * codec) is wired through both builders in lock-step (KbConfig.layoutGeometry(p)
 * is the single clamp accessor both HorizKeebService.buildConfigJson() and
 * KbConfig.buildPreviewJson() call — see those files), so it's added here the
 * same way every other plain-string row is. This brings the live table to 133
 * rows / 131 distinct pref-backed rows (dictPacks' 3 rows still counted once)
 * against 137 total CFG keys (136 + layoutGeometry) minus the same 6
 * runtime-only keys = 131 — the invariant above still doesn't land on 119, for
 * the same pre-existing reason, and is otherwise unaffected by this addition.
 *
 * Deviation from the design doc's placeholder shape for chin_stickers: the
 * doc's §1.3 instructions correctly said not to assume the per-sticker
 * object's field names and to grep keyboard.html first. Doing so
 * (getStickers()/renderChinStickers() around keyboard.html line ~10033)
 * shows the real shape is `{e,x,y,s,r}` (emoji char, x/y position fractions
 * 0-1, s=scale, r=rotation degrees) — NOT the doc's illustrative
 * `{id,art,x,y,scale,rot}` guess. studio.html's sticker editor uses the real
 * `{e,x,y,s,r}` shape.
 *
 * PHASE 4 addition — custom_grid/customGrid (special codec: pref is a
 * JSON-string of row-strings, CFG.customGrid is the parsed array) is wired
 * through both Kotlin builders via the single KbConfig.customGridJson(p)
 * accessor, the same lock-step discipline as layout_geometry above. Brings
 * the live table to 134 rows / 132 distinct pref-backed rows (dictPacks'
 * 3 rows still counted once). Also adds this file's own validateCustomGrid()
 * — a byte-for-byte copy of keyboard.html's function of the same name (see
 * that function's comment for why both copies must exist and must agree).
 *
 * POST-MERGE GAP FIX — app_profiles (kind:'raw'): App Profiles (per-app glow
 * colour, SharedPreferences key "app_profiles", format newline-separated
 * "pkgSubstring=#RRGGBB" lines — see SettingsActivity.kt's parseAppProfiles()/
 * saveAppProfiles() and HorizKeebService.kt's appProfileColorFor()) is a real,
 * already-shipped, portable pref with NO corresponding CFG key: it only
 * affects glowColor server-side, resolved against whichever app currently has
 * focus, before HorizKeebService.buildConfigJson() ever runs — there is no
 * "focused app" concept in a browser preview, so it cannot be translated into
 * (or read back out of) the CFG object at all. This is exactly what the new
 * 'raw' kind is for (see the kind list below): a PAIRS row that IS portable
 * (must round-trip through export/import) but has NO live-preview/CFG
 * counterpart — translatePrefsToCfg()/translateCfgToPrefs() skip it outright
 * (the same bare `continue` as 'special-group', but simpler: no group
 * derivation, it just never touches `cfg`), while the export/import code in
 * index.html and studio.html DOES include it (raw pref-space string
 * passthrough, t:'s') because unlike CFG-translation, portability doesn't
 * depend on there being a live-preview effect. Brings the live table to 135
 * rows / 133 distinct pref-backed rows (dictPacks' 3 rows still counted once)
 * against the same 137 CFG keys as Phase 4 (app_profiles was never itself a
 * CFG key, so this addition doesn't change that count).
 *
 * Addition beyond the design doc's literal code block: every row also
 * carries a `def` — the correct PREF-space default (verified against the
 * same Kotlin accessors, falling back to keyboard.html's own CFG default
 * only where no pref default exists, e.g. nav_label_mode/nav_bar_layout/
 * nav_fixed_tabs, which keyboard.html reads with an inline `||` fallback
 * rather than an object-literal default). Studio needs a full default set
 * for every PAIRS field (not just the ones covered by the classic SETTINGS
 * catalog) so every value fed to translatePrefsToCfg() on first render is a
 * real, correct default instead of `undefined` — undefined ints/floats
 * silently degrade to 0 (e.g. padSens, capSize, glideLen, longpressMs would
 * all break the live preview). This is additive only: it doesn't change any
 * pref/cfg/kind value and is safe for Phase 3/4 to extend the same way when
 * adding layout_geometry / custom_grid.
 */
window.ClackpadFieldMap = (function(){
  // kind: 'bool' | 'int' | 'float' | 'string' | 'special' | 'special-group' | 'raw'
  // 'special' fields are NOT translated 1:1 — see SPECIAL_CODECS below.
  // 'special-group' fields (the three dict_* packs) share one CFG key
  // (dictPacks) that no single pref backs alone — see SPECIAL_CODECS.dictPacks.
  // 'raw' fields (currently just app_profiles) are portable (pref-space raw
  // string, exported/imported as-is) but have NO cfg key at all (cfg:null) —
  // translatePrefsToCfg()/translateCfgToPrefs() skip them entirely, same as
  // 'special-group', just without a group to derive. See the POST-MERGE GAP
  // FIX header comment above for why app_profiles has no CFG-side effect.
  const PAIRS = [
    {pref:'colorway', cfg:'colorway', kind:'string', def:'black'},
    {pref:'fret_colorway', cfg:'fretColorway', kind:'string', def:'silver'},
    {pref:'rails_on', cfg:'rails', kind:'bool', def:false},
    {pref:'rail_shape', cfg:'railShape', kind:'string', def:'round'},
    {pref:'icon_glow', cfg:'iconGlow', kind:'bool', def:true},
    {pref:'fret_h', cfg:'fretH', kind:'int', def:28},
    {pref:'key_h', cfg:'keyH', kind:'float', def:1.2},
    {pref:'chin_on', cfg:'chin', kind:'bool', def:false},
    {pref:'chin_text', cfg:'chinText', kind:'string', def:''},
    {pref:'chin_h', cfg:'chinH', kind:'int', def:64},
    {pref:'chin_mode', cfg:'chinMode', kind:'string', def:'off'},
    {pref:'chin_hints', cfg:'chinHints', kind:'bool', def:true},
    {pref:'toolbar_pad', cfg:'toolbarPad', kind:'bool', def:false},
    {pref:'autocap_on', cfg:'autocap', kind:'bool', def:true},
    {pref:'dblspace_on', cfg:'dblspace', kind:'bool', def:true},
    {pref:'autocorrect_on', cfg:'autocorrect', kind:'bool', def:true},
    {pref:'longpress_ms', cfg:'longpressMs', kind:'int', def:400},
    {pref:'dbltap_ms', cfg:'dblTapMs', kind:'int', def:300},
    {pref:'trackball_lively', cfg:'trackballLively', kind:'bool', def:false},
    {pref:'land_layout', cfg:'landLayout', kind:'string', def:'console'},
    {pref:'land_split', cfg:'landSplit', kind:'float', def:1.0},
    {pref:'layout', cfg:'layout', kind:'string', def:'qwerty'},
    {pref:'layout_geometry', cfg:'layoutGeometry', kind:'string', def:'staggered'},
    {pref:'custom_grid', cfg:'customGrid', kind:'special', def:''},
    {pref:'enter_action', cfg:'enterAction', kind:'string', def:'auto'},
    {pref:'punc_row', cfg:'puncRow', kind:'bool', def:false},
    {pref:'sym_row', cfg:'symRow', kind:'bool', def:false},
    {pref:'adaptive_row', cfg:'adaptiveRow', kind:'bool', def:false},
    {pref:'popup_on', cfg:'popup', kind:'bool', def:true},
    {pref:'vibrate_on', cfg:'vibrate', kind:'bool', def:true},
    // item10-d/item10-m(6): legacy, WebView-only — no Settings screen writes
    // these on ANY engine and no shipping engine (native or WebView-fallback
    // config JSON) branches on them for anything cursor_color/cursor_ring
    // doesn't already cover. Kept in the map only so a profile that already
    // has them round-trips without loss; Studio must not offer new controls
    // for them.
    {pref:'trackpad_mode', cfg:'trackpadMode', kind:'string', def:'optical'},
    {pref:'trackball_color', cfg:'trackballColor', kind:'string', def:'#8E7BFF'},
    {pref:'trackpad_colorway', cfg:'trackpadColorway', kind:'string', def:'dark'},
    {pref:'trackball_chrome', cfg:'trackballChrome', kind:'string', def:'silver'},
    {pref:'one_hand_mult', cfg:'oneHandMult', kind:'int', def:0},
    {pref:'one_hand_side', cfg:'oneHandSide', kind:'string', def:'right'},
    {pref:'one_hand_gesture', cfg:'oneHandGesture', kind:'bool', def:false},
    {pref:'os7_sym', cfg:'altGlyphs', kind:'bool', def:true},  // NOTE: deliberate key-name mismatch, verified against HorizKeebService.buildConfigJson()
    {pref:'sugg_size', cfg:'suggSize', kind:'float', def:1.0},
    {pref:'sugg_row', cfg:'suggRow', kind:'bool', def:true},
    // item10-m(1): sugg_mag (Settings "Suggestion magnification" slider,
    // 0-1.6, default 1.0) is a NATIVE-ENGINE-ONLY pref — it has no CFG/JS
    // twin in keyboard.html at all (it drives NativeKeyboardView's own
    // ribbon dock-magnify lens), unlike sugg_size above which both engines
    // read. cfg:null, same convention as app_profiles, so it round-trips
    // through export/import without pushing a nonexistent CFG key.
    {pref:'sugg_mag', cfg:null, kind:'float', def:1.0},
    {pref:'strip_order', cfg:'stripOrder', kind:'string', def:'shift,sym,emoji,tools,clip,punct'},  // legacy, superseded by rowItems
    {pref:'row_items', cfg:'rowItems', kind:'special', def:'shift,sym,emoji,tools,pad,clip,punct,ctrl,alt'},
    {pref:'port_cursor', cfg:'portCursor', kind:'string', def:'pad'},
    {pref:'joy_style', cfg:'joyStyle', kind:'string', def:'analog'},
    {pref:'quick_pull_fx', cfg:'quickPullFx', kind:'string', def:'smoke'},
    {pref:'pad_bloom', cfg:'padBloom', kind:'string', def:'keyboard'},
    {pref:'pad_gap_top', cfg:'padGapTop', kind:'int', def:0},
    {pref:'pad_gap_bottom', cfg:'padGapBottom', kind:'int', def:0},
    {pref:'pad_sens', cfg:'padSens', kind:'float', def:1.0},
    {pref:'pad_accel', cfg:'padAccel', kind:'float', def:0.5},
    {pref:'pad_select_gestures', cfg:'padSelectGestures', kind:'bool', def:true},
    {pref:'multi_gestures', cfg:'multiGestures', kind:'bool', def:true},
    {pref:'ambient_glyph', cfg:'ambientGlyph', kind:'bool', def:false},
    {pref:'mod_symbols', cfg:'modSymbols', kind:'bool', def:false},
    {pref:'ctrl_combos', cfg:'ctrlCombos', kind:'special', def:''},
    {pref:'ctrl_shift_combos', cfg:'ctrlShiftCombos', kind:'special', def:''},
    {pref:'key_sound', cfg:'keySound', kind:'string', def:'off'},
    {pref:'key_style', cfg:'keyStyle', kind:'string', def:'soft'},
    {pref:'holo_tpad_discreet', cfg:'holoTpadDiscreet', kind:'bool', def:false},
    {pref:'legend_style', cfg:'legendStyle', kind:'string', def:'printed'},
    {pref:'space_anim', cfg:'spaceAnim', kind:'string', def:'none'},
    {pref:'key_light_effect', cfg:'keyLightEffect', kind:'string', def:'none'},
    {pref:'key_light_color', cfg:'keyLightColor', kind:'string', def:''},
    {pref:'mod_tint', cfg:'modTint', kind:'bool', def:false},
    {pref:'reduced_motion', cfg:'reducedMotion', kind:'bool', def:false},
    {pref:'smart_paste', cfg:'smartPaste', kind:'bool', def:true},
    {pref:'inline_calc', cfg:'inlineCalc', kind:'bool', def:true},
    {pref:'auto_indent', cfg:'autoIndent', kind:'bool', def:true},
    {pref:'smart_chips', cfg:'smartChips', kind:'bool', def:true},
    {pref:'color_blind_sim', cfg:'colorBlindSim', kind:'string', def:'none'},  // preview-only; real IME hardcodes "none"
    {pref:'cap_size', cfg:'capSize', kind:'float', def:1.0},
    {pref:'row_gap', cfg:'rowGap', kind:'int', def:8},
    {pref:'gest_2up', cfg:'gest2up', kind:'string', def:'volume'},
    {pref:'gest_2down', cfg:'gest2down', kind:'string', def:'volume'},
    {pref:'gest_2left', cfg:'gest2left', kind:'string', def:'wordjump'},
    {pref:'gest_2right', cfg:'gest2right', kind:'string', def:'wordjump'},
    {pref:'gest_pinch_in', cfg:'gestPinchIn', kind:'string', def:'none'},
    {pref:'gest_pinch_out', cfg:'gestPinchOut', kind:'string', def:'none'},
    {pref:'gest_3up', cfg:'gest3up', kind:'string', def:'none'},
    {pref:'gest_3down', cfg:'gest3down', kind:'string', def:'none'},
    {pref:'glide_color', cfg:'glideColor', kind:'string', def:''},
    {pref:'glide_len', cfg:'glideLen', kind:'float', def:1.0},
    {pref:'swipe_across', cfg:'swipeAcross', kind:'string', def:'glide'},
    {pref:'auto_pair', cfg:'autoPair', kind:'bool', def:true},
    {pref:'list_continue', cfg:'listContinue', kind:'bool', def:true},
    {pref:'alt_gesture', cfg:'altGesture', kind:'string', def:'hold'},
    {pref:'primary_color', cfg:'primaryColor', kind:'string', def:'#f2f2f2'},
    {pref:'primary_effect', cfg:'primaryEffect', kind:'string', def:'none'},
    {pref:'alt_color', cfg:'altColor', kind:'string', def:''},
    {pref:'alt_effect', cfg:'altEffect', kind:'string', def:'none'},
    {pref:'glow_color', cfg:'glowColor', kind:'string', def:'#8E7BFF'},
    {pref:'glyph_bright', cfg:'glyphBright', kind:'float', def:1.0},
    {pref:'caps_on_keys', cfg:'capsOnKeys', kind:'bool', def:true},
    {pref:'caps_bar', cfg:'capsBar', kind:'bool', def:true},
    {pref:'caps_mode', cfg:'capsMode', kind:'string', def:'battery'},
    {pref:'caps_color', cfg:'capsColor', kind:'string', def:'#3DA5FF'},
    {pref:'batt_high_color', cfg:'battHighColor', kind:'string', def:'#54E0B0'},
    {pref:'batt_mid_color', cfg:'battMidColor', kind:'string', def:'#FFA43D'},
    {pref:'batt_low_color', cfg:'battLowColor', kind:'string', def:'#FF5C5C'},
    {pref:'batt_high', cfg:'battHigh', kind:'int', def:60},
    {pref:'batt_low', cfg:'battLow', kind:'int', def:25},
    {pref:'chin_bg', cfg:'chinBg', kind:'string', def:''},
    {pref:'chin_stickers', cfg:'chinStickers', kind:'special', def:'[]'},
    {pref:'pad_tint', cfg:'padTint', kind:'string', def:''},
    {pref:'cursor_color', cfg:'cursorColor', kind:'string', def:''},
    {pref:'cursor_ring', cfg:'cursorRing', kind:'string', def:''},
    {pref:'pro_unlocked', cfg:'proUnlocked', kind:'bool', def:false, nonPortable:true},
    {pref:'ai_predict', cfg:'aiPredict', kind:'bool', def:true},
    {pref:'ai_complete', cfg:'aiComplete', kind:'bool', def:false},
    {pref:'lang2', cfg:'lang2', kind:'string', def:'off'},
    {pref:'vernacular_on', cfg:'vernacular', kind:'bool', def:true},
    {pref:'vernacular_pairs_on', cfg:'vernPairs', kind:'bool', def:true},
    {pref:'state_glyphs', cfg:'stateGlyphs', kind:'bool', def:false},
    {pref:'tp_click_mode', cfg:'tpClickMode', kind:'string', def:''},
    {pref:'ac_strength', cfg:'acStrength', kind:'string', def:'balanced'},
    {pref:'dict_tech', cfg:null, kind:'special-group', group:'dictPacks', def:false},
    {pref:'dict_slang', cfg:null, kind:'special-group', group:'dictPacks', def:false},
    {pref:'dict_names', cfg:null, kind:'special-group', group:'dictPacks', def:false},
    {pref:'user_words', cfg:'userWords', kind:'string', def:''},
    {pref:'no_correct', cfg:'noCorrect', kind:'string', def:''},
    {pref:'snippets', cfg:'snippets', kind:'special', def:''},
    {pref:'clip_expiry', cfg:'clipExpiry', kind:'string', def:'24h'},
    {pref:'proofread_on', cfg:'localProofread', kind:'bool', def:true},
    {pref:'touch_cal_on', cfg:'touchCal', kind:'bool', def:true},
    {pref:'recovery_window', cfg:'recoveryWindow', kind:'string', def:'off'},
    {pref:'voice_hold_mode', cfg:'voiceHoldMode', kind:'bool', def:false},
    {pref:'nav_label_mode', cfg:'navLabelMode', kind:'string', def:'both'},
    {pref:'nav_bar_layout', cfg:'navBarLayout', kind:'string', def:'hfixed'},
    {pref:'nav_fixed_tabs', cfg:'navFixedTabs', kind:'special', def:''},
    {pref:'speech_echo', cfg:'speechEcho', kind:'string', def:'off'},
    {pref:'translate_lang', cfg:'translateLang', kind:'string', def:'es'},
    {pref:'auto_translate', cfg:'autoTranslate', kind:'string', def:'off'},
    // item10-x3: MUST be 'string', not 'int' — the device stores this as a
    // String pref ("0"/"1"/"2", see HorizKeebService.loadFloatPrefs's own
    // comment and SettingsActivity's carSelect()). Exporting it as an Int
    // (the bug this fixed) writes an Int into a fresh install's prefs on
    // import, which SettingsActivity's F4b guard cannot catch (it only
    // fires when the device already holds a value) and which then throws
    // ClassCastException on every entry into float mode.
    {pref:'float_preset', cfg:'floatPreset', kind:'string', def:'2'},
    // POST-MERGE GAP FIX — see the header comment above. No cfg key: this
    // never reaches keyboard.html/CFG, only exists so it round-trips through
    // export/import like every other portable pref.
    {pref:'app_profiles', cfg:null, kind:'raw', def:''},
    // Layers (docs/KEYMAP.md): the keymap text and its on/off switch. No CFG twin (keyboard.html cannot draw layers), so
    // translatePrefsToCfg()/translateCfgToPrefs() skip both; they only travel with export/import, like app_profiles.
    {pref:'keymap_on', cfg:null, kind:'bool', def:false},
    {pref:'keymap_v1', cfg:null, kind:'raw', def:''}
  ];

  const SPECIAL_CODECS = {
    rowItems: {
      prefToCfg: (csv)=> String(csv||'').split(',').map(s=>s.trim()).filter(Boolean),
      cfgToPref: (arr)=> (arr||[]).join(',')
    },
    ctrlCombos: {
      prefToCfg: (raw)=>{ try{ return raw ? JSON.parse(raw) : {a:'selectall',c:'copy',v:'paste',x:'cut',z:'undo',y:'redo'}; }catch(e){ return {a:'selectall',c:'copy',v:'paste',x:'cut',z:'undo',y:'redo'}; } },
      cfgToPref: (obj)=> JSON.stringify(obj||{})
    },
    ctrlShiftCombos: {
      prefToCfg: (raw)=>{ try{ return raw ? JSON.parse(raw) : {}; }catch(e){ return {}; } },
      cfgToPref: (obj)=> JSON.stringify(obj||{})
    },
    // CFG.chinStickers accepts either an array or a JSON-string of one — see
    // keyboard.html's getStickers(). Real per-sticker shape (verified via grep,
    // NOT the design doc's placeholder guess): {e,x,y,s,r} — e=emoji char,
    // x/y=position fractions (0-1) of the chin band, s=scale, r=rotation deg.
    chinStickers: {
      prefToCfg: (raw)=>{ try{ return raw ? JSON.parse(raw) : []; }catch(e){ return []; } },
      cfgToPref: (arr)=> JSON.stringify(arr||[])
    },
    navFixedTabs: {
      prefToCfg: (csv)=> csv && csv.trim() ? csv.split(',').map(s=>s.trim()).filter(Boolean) : ["clip","gif","sym","ai","xform","macro","sticker"],
      cfgToPref: (arr)=> (arr||[]).join(',')
    },
    snippets: {
      // pref is a RAW multiline "k=v" text blob (NOT JSON) — replicates HorizKeebService.snippetsJson()/KbConfig.snippetsJson()
      prefToCfg: (raw)=>{
        if(!raw || !raw.trim()) return [];
        return raw.split('\n').map(line=>{
          const i=line.indexOf('='); if(i<=0) return null;
          const k=line.slice(0,i).trim(), v=line.slice(i+1).trim();
          if(!k || !v) return null;
          return {k, v};
        }).filter(Boolean);
      },
      cfgToPref: (arr)=> (arr||[]).map(s=>`${s.k}=${s.v}`).join('\n')
    },
    dictPacks: {
      // reads/writes THREE prefs (dict_tech, dict_slang, dict_names) as one CSV-shaped concept; no CFG key of its own
      prefToCfg: (techBool, slangBool, namesBool)=> [techBool&&'tech', slangBool&&'slang', namesBool&&'names'].filter(Boolean).join(',')
    },
    // Phase 4 — the pref is a JSON-string of row-strings (see custom_grid's
    // column in KbConfig.customGridJson()); CFG.customGrid is the parsed
    // array itself. An unparsable/blank pref decodes to [] (validateCustomGrid
    // below then rejects it, same as keyboard.html's activeCustomGrid()).
    customGrid: {
      prefToCfg: (raw)=>{ try{ return raw ? (JSON.parse(raw)||[]) : []; }catch(e){ return []; } },
      cfgToPref: (arr)=> JSON.stringify(arr||[])
    }
  };

  /* Phase 4 — validates a candidate custom grid: an array of row-strings, each
   * character either an uppercase A-Z letter or a blank space (' '), with
   * every one of the 26 letters required to appear EXACTLY once across the
   * whole array. Returns {ok:true, missing:[]} or {ok:false, reason, missing}
   * with a ready-to-display reason string (Studio's Grid Editor live feedback
   * line renders it verbatim, e.g. "3 letters unplaced: J,Q,X").
   *
   * KEEP IN SYNC WITH keyboard.html's validateCustomGrid() — byte-for-byte
   * identical on purpose. Studio cannot execute keyboard.html's inline
   * <script> directly (it only talks to the live preview through
   * applyConfig()), so this is Studio's own copy of the exact same check the
   * real keyboard (and KbConfig.customGridJson() in Kotlin) runs before ever
   * accepting a grid — the three must agree on every accept/reject decision.
   */
  function validateCustomGrid(rows){
    if(!Array.isArray(rows) || rows.length===0) return {ok:false, reason:'no rows', missing:[...('ABCDEFGHIJKLMNOPQRSTUVWXYZ')]};
    const seen={};
    for(const r of rows){
      if(typeof r!=='string') return {ok:false, reason:'row not a string', missing:[]};
      for(const ch of r){
        if(ch===' ') continue;
        if(!/^[A-Z]$/.test(ch)) return {ok:false, reason:`invalid character "${ch}"`, missing:[]};
        if(seen[ch]) return {ok:false, reason:`letter ${ch} appears more than once`, missing:[]};
        seen[ch]=true;
      }
    }
    const missing=[]; for(let i=0;i<26;i++){ const L=String.fromCharCode(65+i); if(!seen[L]) missing.push(L); }
    if(missing.length) return {ok:false, reason:`${missing.length} letter${missing.length===1?'':'s'} unplaced: ${missing.join(',')}`, missing};
    return {ok:true, missing:[]};
  }

  function translatePrefsToCfg(prefs){
    const cfg = {};
    for (const p of PAIRS){
      if (p.kind==='special-group') continue; // handled separately (dictPacks)
      if (p.kind==='raw') continue; // no cfg key at all — e.g. app_profiles, see header comment
      // item10-m(1): sugg_mag is a NATIVE-ENGINE-ONLY float (no CFG twin at
      // all, unlike app_profiles' 'raw' rows above it still needs correct
      // {t:'f'} export typing, so it can't just be kind:'raw' too) — guard
      // on cfg===null generically rather than adding a second sugg_mag-only
      // special case here.
      if (p.cfg == null) continue;
      if (p.kind==='special') { cfg[p.cfg] = SPECIAL_CODECS[p.cfg].prefToCfg(prefs[p.pref]); continue; }
      let v = prefs[p.pref];
      if (p.kind==='bool') v = !!v;
      else if (p.kind==='int') v = parseInt(v,10)||0;
      else if (p.kind==='float') v = parseFloat(v)||0;
      else v = String(v==null?'':v);
      cfg[p.cfg] = v;
    }
    // dictPacks: derived from the three individual dict_* booleans, folded into
    // the single CFG.dictPacks CSV string (no cfg key of its own on the PAIRS row).
    cfg.dictPacks = SPECIAL_CODECS.dictPacks.prefToCfg(
      !!prefs.dict_tech, !!prefs.dict_slang, !!prefs.dict_names
    );
    return cfg;
  }
  function translateCfgToPrefs(cfg){
    const prefs = {};
    for (const p of PAIRS){
      if (p.kind==='special-group') continue;
      if (p.kind==='raw') continue; // no cfg key at all — e.g. app_profiles, see header comment
      if (p.cfg == null) continue; // e.g. sugg_mag — see translatePrefsToCfg's own comment
      if (p.kind==='special') { prefs[p.pref] = SPECIAL_CODECS[p.cfg].cfgToPref(cfg[p.cfg]); continue; }
      prefs[p.pref] = cfg[p.cfg];
    }
    // dictPacks -> the three individual dict_* booleans
    const packs = String((cfg.dictPacks!=null?cfg.dictPacks:'')||'').split(',').map(s=>s.trim());
    prefs.dict_tech = packs.includes('tech');
    prefs.dict_slang = packs.includes('slang');
    prefs.dict_names = packs.includes('names');
    return prefs;
  }

  /** Every PAIRS pref key mapped to its correct pref-space default — see the
   *  file-header note. Used by studio.html to backfill a profile's `values`
   *  for every field the live preview needs, including the ~46 PAIRS fields
   *  the classic SETTINGS catalog (web-config/index.html) doesn't have a row
   *  for (row_items, ctrl_combos, key_style, the gesture-direction prefs,
   *  etc.) — those still need a real default so translatePrefsToCfg() never
   *  sends undefined/NaN into the live keyboard.html preview. */
  function defaultPrefs(){
    const d = {};
    for (const p of PAIRS) d[p.pref] = p.def;
    return d;
  }

  return { PAIRS, SPECIAL_CODECS, translatePrefsToCfg, translateCfgToPrefs, defaultPrefs, validateCustomGrid };
})();
