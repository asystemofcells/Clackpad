package com.clackpad.ime

import android.content.SharedPreferences

/**
 * Builds the config JSON consumed by keyboard.html's applyConfig(). Shared by the
 * Settings live preview and the home-screen showcase preview so they always
 * render identically to the real IME (minus the runtime inputMode the service
 * sets per field). The service builds its own variant since it also carries the
 * live inputMode and AI-availability flags.
 */
object KbConfig {
    /**
     * Portrait canvas height in 1637-wide design units — identical formula to
     * HorizKeebService.portraitCanvasHeight(), so the Settings/home preview docks
     * at the exact height & shape of the real IME (WYSIWYG).
     */
    fun portraitCanvasHeight(p: SharedPreferences): Double {
        val fretH   = p.getInt("fret_h", 28)
        val keyH    = p.getFloat("key_h", 1.2f).toDouble()
        val chinOn  = p.getBoolean("chin_on", false)
        val chinH   = p.getInt("chin_h", 64)
        val puncRow = p.getBoolean("punc_row", false)
        val symRow  = p.getBoolean("sym_row", false)
        val adpRow  = p.getBoolean("adaptive_row", false)
        val pro     = p.getBoolean("pro_unlocked", false)
        val chinShown = chinOn || !pro
        val keyRows = 332.0 +
            (if (adpRow) 84.0 else 0.0) +
            (if (symRow) 88.0 else 0.0) +
            (if (puncRow) 80.0 else 0.0)
        val frets = 3 + (if (adpRow) 1 else 0) + (if (symRow) 1 else 0) + (if (puncRow) 1 else 0)
        // Top bands match HorizKeebService: SUGG_H(62*ss+44) + FUNC_H(138) + LIP(20) + BEZEL(40)
        val ss = p.getFloat("sugg_size", 1.0f).coerceIn(1.0f, 1.7f)
        val suggH = if (!p.getBoolean("sugg_row", true)) 0 else Math.round(62.0 * ss) + 44
        val padTop = p.getInt("pad_gap_top", 0).coerceIn(0, 120)
        val padBot = p.getInt("pad_gap_bottom", 0).coerceIn(0, 120)
        val topBands = suggH + 138 + 40 + padTop + padBot   // top lip removed
        return topBands + frets * fretH + keyH * keyRows + (if (chinShown) chinH else 0)
    }

    fun buildPreviewJson(p: SharedPreferences, aiAvailable: Boolean = false): String {
        val cw           = (p.getString("colorway", "black") ?: "black")
        val fretCw       = (p.getString("fret_colorway", "silver") ?: "silver")
        val rails        = p.getBoolean("rails_on", false)
        val railShape    = (p.getString("rail_shape", "round") ?: "round")
        val iconGlow     = p.getBoolean("icon_glow", true)
        val fretH        = p.getInt("fret_h", 28)
        val keyH         = p.getFloat("key_h", 1.2f)
        val chinOn       = p.getBoolean("chin_on", false)
        val chinH        = p.getInt("chin_h", 64)
        val chinText     = (p.getString("chin_text", "") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "")
        val padOn        = p.getBoolean("toolbar_pad", false)
        val autocap      = p.getBoolean("autocap_on", true)
        val dblspace     = p.getBoolean("dblspace_on", true)
        val autocorrect  = p.getBoolean("autocorrect_on", true)
        val dblTapMs     = p.getInt("dbltap_ms", 300)
        val tbLively     = p.getBoolean("trackball_lively", false)
        val landLayout   = (p.getString("land_layout", "console") ?: "console")
        val landSplit    = p.getFloat("land_split", 1.0f).coerceIn(0.7f, 1.3f)
        val layout       = (p.getString("layout", "qwerty") ?: "qwerty")
        val enterAction  = (p.getString("enter_action", "auto") ?: "auto")
        val longpress    = p.getInt("longpress_ms", 300)
        val puncRow      = p.getBoolean("punc_row", false)
        val symRow       = p.getBoolean("sym_row", false)
        val popup        = p.getBoolean("popup_on", true)
        val vibrate      = p.getBoolean("vibrate_on", true)
        val trackpadMode = (p.getString("trackpad_mode", "optical") ?: "optical")
        val tbColor      = (p.getString("trackball_color", "#8E7BFF") ?: "#8E7BFF").replace("\\", "").replace("\"", "")
        val tpadCw       = (p.getString("trackpad_colorway", "dark") ?: "dark")
        val tbChrome     = (p.getString("trackball_chrome", "silver") ?: "silver")
        val altGlyphs    = p.getBoolean("os7_sym", true)
        val suggSize     = p.getFloat("sugg_size", 1.0f)
        val suggRow      = p.getBoolean("sugg_row", true)
        val stripOrder   = (p.getString("strip_order", "shift,sym,emoji,tools,hand,punct") ?: "shift,sym,emoji,tools,hand,punct")
        val adaptiveRow  = p.getBoolean("adaptive_row", false)
        val portCursor   = (p.getString("port_cursor", "pad") ?: "pad")
        val oneHandMult  = p.getInt("one_hand_mult", 0)
        val oneHandSide  = (p.getString("one_hand_side", "right") ?: "right")
        val padBloom     = (p.getString("pad_bloom", "keyboard") ?: "keyboard")
        val padGapTop    = p.getInt("pad_gap_top", 0).coerceIn(0, 120)
        val padGapBottom = p.getInt("pad_gap_bottom", 0).coerceIn(0, 120)
        val padSens      = p.getFloat("pad_sens", 1.0f).coerceIn(0.4f, 2.2f)
        val padAccel     = p.getFloat("pad_accel", 0.5f).coerceIn(0.0f, 1.0f)
        val padSelGest   = p.getBoolean("pad_select_gestures", true)
        val multiGest    = p.getBoolean("multi_gestures", true)
        // P5.1 — small badge on the cursor pad that opens the trackpad editing-mode
        // overlay (the pad's own long-press is the other, always-on entry point).
        // On by default; see HorizKeebService.buildConfigJson()'s matching comment.
        val editIcon     = p.getBoolean("edit_icon", true)
        val acStrength   = (p.getString("ac_strength", "balanced") ?: "balanced")
        val userWords    = (p.getString("user_words", "") ?: "").replace("\\", "").replace("\\", "").replace("\"", "")
        val noCorrect    = (p.getString("no_correct", "") ?: "").replace("\\", "").replace("\\", "").replace("\"", "")
        val dictPacks    = listOfNotNull(
            if (p.getBoolean("dict_tech",  false)) "tech"  else null,
            if (p.getBoolean("dict_slang", false)) "slang" else null,
            if (p.getBoolean("dict_names", false)) "names" else null
        ).joinToString(",")
        val ambientGlyph = p.getBoolean("ambient_glyph", false)
        val modSymbols   = p.getBoolean("mod_symbols", false)
        val keySound     = (p.getString("key_sound", "off") ?: "off")
        // Candy/Jellybean/Blocky are parked; clamp any stuck value to soft so it
        // can't override the colourway on the live keys.
        val keyStyle     = (p.getString("key_style", "soft") ?: "soft")
            .let { if (it == "soft" || it == "sharp" || it == "angled") it else "soft" }
        val glideColor   = (p.getString("glide_color", "") ?: "").replace("\\", "").replace("\"", "")
        val glideLen     = p.getFloat("glide_len", 1.0f)
        val swipeAcross  = (p.getString("swipe_across", "glide") ?: "glide")
        val autoPair     = p.getBoolean("auto_pair", true)
        val listContinue = p.getBoolean("list_continue", true)
        val altGesture   = (p.getString("alt_gesture", "doubletap") ?: "doubletap")
        val primaryColor = (p.getString("primary_color", "#f2f2f2") ?: "#f2f2f2").replace("\\", "").replace("\"", "")
        val primaryEffect= (p.getString("primary_effect", "none") ?: "none")
        val altColor     = (p.getString("alt_color", "") ?: "").replace("\\", "").replace("\"", "")
        val altEffect    = (p.getString("alt_effect", "none") ?: "none")
        val glowColor    = (p.getString("glow_color", "#8E7BFF") ?: "#8E7BFF").replace("\\", "").replace("\"", "")
        val quickPullFx  = (p.getString("quick_pull_fx", "fog") ?: "fog")
            .let { if (it == "fog" || it == "glow" || it == "material") it else "fog" }
        val glyphBright  = p.getFloat("glyph_bright", 1.0f)
        val capsBar      = p.getBoolean("caps_bar", true)
        val capsMode     = (p.getString("caps_mode", "caps") ?: "caps")
        val capsColor    = (p.getString("caps_color", "#3DA5FF") ?: "#3DA5FF").replace("\\", "").replace("\"", "")
        val chinBg       = (p.getString("chin_bg", "") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
        val chinStickers = (p.getString("chin_stickers", "[]") ?: "[]").replace("\\", "\\\\").replace("\"", "\\\"")
        val padTint      = (p.getString("pad_tint", "") ?: "").replace("\\", "").replace("\"", "")
        val cursorColor  = (p.getString("cursor_color", "") ?: "").replace("\\", "").replace("\"", "")
        val cursorRing   = (p.getString("cursor_ring", "") ?: "").replace("\\", "").replace("\"", "")
        val proUnlocked  = p.getBoolean("pro_unlocked", false)
        // P4.2 — manual reduced-motion override; see HorizKeebService.buildConfigJson()'s
        // matching comment for the full contract (JS ORs this with the live OS signal).
        val reducedMotion = p.getBoolean("reduced_motion", false)
        // 6e — Your Vernacular. Note there is no longer a separate "personalize"
        // key here: P6.1's PersonalDict store was removed when the two lines of
        // work merged, because it and 6e were the same feature built twice and
        // both claimed the "learned_words" pref AND a learnedWords() bridge
        // method (a hard redeclaration, not a mergeable conflict). 6e won on
        // substance — per-language and per-app buckets, a promotion threshold,
        // dictionary-overlap skipping — and P6.1's stricter privacy predicates
        // were grafted onto it instead. See ARCHITECTURE_NOTES.md §13.
        val vernacular   = p.getBoolean("vernacular_on", true)
        // Layer 2 — learned PHRASING ("Learn my phrasing", its own sub-pref,
        // gated client-side on vernacular above by CFG.vernacular). See
        // ARCHITECTURE_NOTES.md §13 for the design and honest limits.
        val vernPairs    = p.getBoolean("vernacular_pairs_on", true)
        val stateGlyphs  = p.getBoolean("state_glyphs", false)
        val tpClickMode  = (p.getString("tp_click_mode", "") ?: "")
            .let { if (it == "mouse" || it == "shortcuts") it else "" }
        val aiPredict    = p.getBoolean("ai_predict", true)
        val aiComplete   = p.getBoolean("ai_complete", false)
        val lang2        = (p.getString("lang2", "off") ?: "off")
        // P2.2 — clip-history retention window; see HorizKeebService.buildConfigJson()'s
        // matching comment. Preview-only consumer (keyboard.html), no behavior here.
        val clipExpiry   = (p.getString("clip_expiry", "24h") ?: "24h")
        // Phase 6 — typing intelligence toggles; see HorizKeebService.buildConfigJson()'s
        // matching comment. Preview-only consumers (no live proofread/calibration data
        // in Settings preview). P6.1's "personalize_on" is deliberately absent: that
        // store was removed in favour of 6e's vernacular above — see that comment.
        val localProof   = p.getBoolean("proofread_on", true)
        val touchCal     = p.getBoolean("touch_cal_on", true)
        // P8.1 — typed-content recovery window; see HorizKeebService.buildConfigJson()'s
        // matching comment. Read from the SAME pref so the Settings live preview
        // agrees with the real keyboard about whether the feature is on — but the
        // preview's Recovery tab never appears anyway, because PreviewBridge
        // deliberately omits recoveryHistory() and keyboard.html gates the tab on
        // that method existing (same mechanism as P8's Float tab).
        val recoveryWin  = (p.getString("recovery_window", "off") ?: "off")
        return """{"colorway":"$cw","fretColorway":"$fretCw","rails":$rails,"railShape":"$railShape","iconGlow":$iconGlow,"fretH":$fretH,"keyH":$keyH,""" +
            """"chin":$chinOn,"chinText":"$chinText","chinH":$chinH,"toolbarPad":$padOn,""" +
            """"autocap":$autocap,"dblspace":$dblspace,"autocorrect":$autocorrect,"longpressMs":$longpress,"dblTapMs":$dblTapMs,"trackballLively":$tbLively,"landLayout":"$landLayout","landSplit":$landSplit,"layout":"$layout","enterAction":"$enterAction",""" +
            """"puncRow":$puncRow,"symRow":$symRow,"adaptiveRow":$adaptiveRow,"popup":$popup,"vibrate":$vibrate,""" +
            """"trackpadMode":"$trackpadMode","trackballColor":"$tbColor",""" +
            """"trackpadColorway":"$tpadCw","trackballChrome":"$tbChrome","altGlyphs":$altGlyphs,""" +
            """"suggSize":$suggSize,"suggRow":$suggRow,"stripOrder":"$stripOrder","portCursor":"$portCursor","oneHandMult":$oneHandMult,"oneHandSide":"$oneHandSide","padBloom":"$padBloom","padGapTop":$padGapTop,"padGapBottom":$padGapBottom,"padSens":$padSens,"padAccel":$padAccel,"padSelectGestures":$padSelGest,"multiGestures":$multiGest,"editIcon":$editIcon,"ambientGlyph":$ambientGlyph,"modSymbols":$modSymbols,"keySound":"$keySound","keyStyle":"$keyStyle","glideColor":"$glideColor","glideLen":$glideLen,"swipeAcross":"$swipeAcross","autoPair":$autoPair,"listContinue":$listContinue,"altGesture":"$altGesture","primaryColor":"$primaryColor","primaryEffect":"$primaryEffect","altColor":"$altColor","altEffect":"$altEffect","glowColor":"$glowColor","quickPullFx":"$quickPullFx","glyphBright":$glyphBright,"capsBar":$capsBar,"capsMode":"$capsMode","capsColor":"$capsColor","chinBg":"$chinBg","chinStickers":"$chinStickers","chinEdit":true,"padTint":"$padTint","cursorColor":"$cursorColor","cursorRing":"$cursorRing","proUnlocked":$proUnlocked,"reducedMotion":$reducedMotion,""" +
            """"aiAvailable":$aiAvailable,"aiPredict":$aiPredict,"aiComplete":$aiComplete,""" +
            """"lang2":"$lang2","vernacular":$vernacular,"vernPairs":$vernPairs,"stateGlyphs":$stateGlyphs,"tpClickMode":"$tpClickMode","acStrength":"$acStrength","dictPacks":"$dictPacks","userWords":"$userWords","noCorrect":"$noCorrect","clipExpiry":"$clipExpiry",""" +
            """"localProofread":$localProof,"touchCal":$touchCal,"recoveryWindow":"$recoveryWin",""" +
            // P8 — hard-coded false/2, like "chinEdit":true above: there is no IME
            // window to float in the Settings live preview or the home showcase, and
            // PreviewBridge deliberately omits setFloatMode/setFloatPreset (which is
            // what hides the keyboard's Float tab there). Both keys are still emitted
            // because the two-builder invariant requires the preview to carry every
            // key the service does — see HorizKeebService.buildConfigJson().
            """"floatMode":false,"floatPreset":2,""" +
            """"inputMode":"letters"}"""
    }
}
