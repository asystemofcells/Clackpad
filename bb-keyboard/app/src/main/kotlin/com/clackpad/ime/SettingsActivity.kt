package com.clackpad.ime

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/**
 * Settings screen for Horizkeeb.
 * Fully programmatic UI — no XML layouts.
 * Stores prefs in SharedPreferences("clackpad_prefs").
 *
 * Settings are segregated into collapsible groups (Keys & Layout, Appearance,
 * Trackpad & Cursor, Typing & Text, Feedback, On-Device AI, Advanced) so the
 * screen reads as a tidy menu rather than one long scroll.
 *
 * A live keyboard preview sits at the bottom: it renders the real keyboard.html
 * with the current settings and types into a test field, so every option
 * (colours, rows, auto-cap, double-space, popup, …) can be felt before use.
 */
class SettingsActivity : Activity() {

    private val PREFS  = "clackpad_prefs"
    private val BG     = Color.parseColor("#0C0B14")
    private val FG     = Color.parseColor("#E9E9EC")
    private val ACCENT = Color.parseColor("#8E7BFF")

    private var preview: WebView? = null
    private var previewReady = false
    private lateinit var prefs: android.content.SharedPreferences

    /** Notify the live preview that some setting changed. */
    private fun notifyChanged() = refreshPreview()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // The docked live preview IS the keyboard here — never raise the system IME
        // on top of it (the test field types via PreviewBridge, not the soft keyboard).
        window.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        val d = resources.displayMetrics.density
        val pad  = (20 * d).toInt()
        val gap  = (14 * d).toInt()
        val gap8 = (8  * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(pad, pad, pad, pad)
        }

        // ── title row ──────────────────────────────────────────────────────────
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, gap)
        }
        val backBtn = Button(this).apply {
            text = "←"; textSize = 18f; setTextColor(ACCENT)
            setBackgroundColor(Color.TRANSPARENT); minWidth = 0; minimumWidth = 0
            setPadding(0, 0, gap8, 0); setOnClickListener { finish() }
        }
        val titleView = TextView(this).apply {
            text = "Clackpad Settings"; textSize = 20f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD)
        }
        titleRow.addView(backBtn); titleRow.addView(titleView)
        root.addView(titleRow)
        // Hero banner — reserved space for the app logo (drop-in once provided).
        root.addView(heroBanner(d))
        root.addView(hintText("Pick a section. Every change updates the live keyboard docked at the bottom — what you see is what you type.", d))

        // Tab bar (horizontally scrollable icon chips) + the active pane holder.
        tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabBar)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (4*d).toInt(); bottomMargin = (10*d).toInt() }
        })
        contentHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(contentHolder)

        // ════════════════════════════════════════════════════════════════════════
        //  GROUP 1 — Keys & Layout
        // ════════════════════════════════════════════════════════════════════════
        val gKeys = group("Keys & Layout", "⌨", d)

        // ── Key Height ─────────────────────────────────────────────────────────
        gKeys.addView(sectionLabel("Key Height", d))
        val keyHeightRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, gap8, 0, gap8)
        }
        val savedKeyH = prefs.getFloat("key_h", 1.0f)
        val initKeyHProgress = ((savedKeyH - 0.8f) / 0.05f).toInt().coerceIn(0, 14)
        val keyHLabel = TextView(this).apply {
            text = "%.1f×".format(savedKeyH); textSize = 15f; setTextColor(ACCENT)
            minWidth = (48 * d).toInt(); gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val keyHSeek = SeekBar(this).apply {
            max = 14; progress = initKeyHProgress
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList    = android.content.res.ColorStateList.valueOf(ACCENT)
        }
        keyHSeek.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        keyHSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                val v = 0.8f + p * 0.05f; keyHLabel.text = "%.1f×".format(v)
                if (fromUser) { prefs.edit().putFloat("key_h", v).apply(); notifyChanged() }
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {
                prefs.edit().putFloat("key_h", 0.8f + sb.progress * 0.05f).apply(); notifyChanged()
            }
        })
        keyHeightRow.addView(keyHSeek)
        keyHeightRow.addView(TextView(this).apply { text = " "; minWidth = (8*d).toInt() })
        keyHeightRow.addView(keyHLabel)
        gKeys.addView(keyHeightRow)
        gKeys.addView(hintText("Range 0.8× – 1.5×  ·  Default 1.0×  ·  Makes all key rows taller.", d))

        // ── Fret Height ────────────────────────────────────────────────────────
        gKeys.addView(sectionLabel("Fret Bars", d))
        gKeys.addView(intSeekRow("Fret height", "fret_h", 12, 80, 28, prefs, d,
            hint = "Height of the metallic prediction bars between rows (default 28)."))

        // ── Layout extras ──────────────────────────────────────────────────────
        gKeys.addView(sectionLabel("Extra Rows & Rails", d))
        gKeys.addView(switchRow("Side rails", "rails_on", false, prefs, d))
        gKeys.addView(hintText("When off, keys stretch edge-to-edge.", d))
        gKeys.addView(switchRow("Symbol / number row", "sym_row", false, prefs, d))
        gKeys.addView(hintText("Adds 1 2 3 4 5 6 7 8 9 0 above QWERTY. Long-press for ! @ # $ % …", d))
        gKeys.addView(switchRow("Punctuation row", "punc_row", false, prefs, d))
        gKeys.addView(hintText("Optional row of 10 punctuation keys below the Z row (with its own fret).", d))
        gKeys.addView(switchRow("Adaptive row", "adaptive_row", false, prefs, d))
        gKeys.addView(hintText("A single context row above QWERTY that switches between numbers, code symbols and punctuation depending on the field (each row gets its own fret).", d))
        gKeys.addView(switchRow("Keycap alt symbols", "os7_sym", false, prefs, d))
        gKeys.addView(hintText("Prints each key's alt symbol in the corner. Hold the \"alt\" key to swap the faces and type the symbols in place.", d))

        // ── Alt-symbol gesture ──────────────────────────────────────────────────
        gKeys.addView(sectionLabel("Alt Symbol Gesture", d))
        gKeys.addView(radioPicker("alt_gesture", "doubletap", listOf(
            "doubletap" to "Double-tap a key",
            "swipe"     to "Swipe/flick on a key",
            "hold"      to "Long-press a key",
            "off"       to "Off (use the alt key only)"
        ), prefs, d))
        gKeys.addView(hintText("How to type a key's alt symbol (its corner glyph) without the alt key. Double-tap and swipe leave long-press free for CAPS; choosing Long-press maps it to the alt symbol instead.", d))
        gKeys.addView(intSeekRow("Long-press hold (ms)", "longpress_ms", 150, 600, 300, prefs, d,
            hint = "How long to hold a key before the long-press action fires."))
        gKeys.addView(intSeekRow("Double-tap window (ms)", "dbltap_ms", 150, 500, 300, prefs, d,
            hint = "Max gap between two taps to count as a double-tap (alt gesture & shift caps-lock)."))

        // ── Landscape layout ─────────────────────────────────────────────────────
        gKeys.addView(sectionLabel("Landscape Layout", d))
        gKeys.addView(radioPicker("land_layout", "console", listOf(
            "console" to "Centre console (default)",
            "linear"  to "Linear — trackball · keys · suggestions · keys · extras"
        ), prefs, d))
        gKeys.addView(hintText("“Centre console” keeps the trackpad/strip/clicks grouped in the middle. “Linear” lays everything out in one row: trackball, left keys, suggestions/emoji, right keys, then a far-right column with the switcher, ctrl/alt and click buttons.", d))

        gKeys.addView(sectionLabel("One-handed", d))
        gKeys.addView(radioPicker("one_hand_side", "right", listOf(
            "right" to "Rail on the right",
            "left"  to "Rail on the left"
        ), prefs, d))
        gKeys.addView(hintText("Turn it on from the keyboard's One-handed icon. A wide rail on the chosen side shifts the keys toward your thumb — tap the rail to cycle 2×/3×/4× width, long-press it to flip sides.", d))

        gKeys.addView(sectionLabel("Modifier labels", d))
        gKeys.addView(switchRow("Mac-style ⌃ / ⌥ symbols", "mod_symbols", false, prefs, d))
        gKeys.addView(hintText("Off (default) shows plain “ctrl” / “alt” text, like BlackBerry's labelled keys. On shows the Mac control (⌃) and option (⌥) glyphs.", d))

        // ════════════════════════════════════════════════════════════════════════
        //  GROUP 2 — Appearance
        // ════════════════════════════════════════════════════════════════════════
        val gLook = group("Appearance", "🎨", d)

        // ── Keys & Case Colour ───────────────────────────────────────────────────
        gLook.addView(sectionLabel("Keys & Case Colour", d))
        val caseOptions = listOf(
            "black"  to "Full Black — Default",
            "silver" to "Silver",
            "violet" to "Violet",
            "forest" to "Forest"
        )
        gLook.addView(radioPicker("colorway", "black", caseOptions, prefs, d))
        gLook.addView(hintText("Themes the keys, lip, bezel, rails, toolbar and chin.", d))

        gLook.addView(sectionLabel("Keycap Shape", d))
        gLook.addView(radioPicker("key_style", "soft", listOf(
            "soft"   to "Soft — rounded, domed (default)",
            "sharp"  to "Sharp — chiselled, faceted",
            "angled" to "Angled — sculpted right facet"
        ), prefs, d))
        gLook.addView(hintText("Applies to the letter keys only. “Sharp” gives crisp corners and an angular bevel; “Angled” cuts a dark facet into the right side of each glossy keycap for a chiselled, sculpted look.", d))

        // ── Fret Colour (independent) ────────────────────────────────────────────
        gLook.addView(sectionLabel("Fret Colour", d))
        val fretOptions = listOf(
            "silver" to "Silver — Default",
            "black"  to "Black",
            "violet" to "Violet",
            "forest" to "Forest",
            "gold"   to "Gold"
        )
        gLook.addView(radioPicker("fret_colorway", "silver", fretOptions, prefs, d))
        gLook.addView(hintText("The fret bars keep their own colour — set independently of the keys.", d))

        // ── Glyph & Glow Colour ───────────────────────────────────────────────────
        gLook.addView(sectionLabel("Glyph Colour", d))
        gLook.addView(radioPicker("primary_color", "#f2f2f2", listOf(
            "#f2f2f2" to "White (Default)",
            "#E9E4FF" to "Soft Lilac",
            "#CFE8FF" to "Ice Blue",
            "#FFE6B0" to "Warm Amber",
            "#BFF3C8" to "Mint"
        ), prefs, d, caseInsensitive = true))
        gLook.addView(hintText("The global colour of letters, numbers and symbols printed on the keycaps.", d))
        gLook.addView(floatSeekRow("Glyph brightness", "glyph_bright", 0.3f, 1.0f, 0.05f, 1.0f, prefs, d,
            "Dim or brighten the letters/numbers printed on the keys."))
        gLook.addView(switchRow("Ambient-light brightness", "ambient_glyph", false, prefs, d))
        gLook.addView(hintText("Uses the device light sensor to auto-adjust glyph brightness — softer in a dark room, brighter in daylight. Overrides the slider live while typing.", d))

        gLook.addView(sectionLabel("Glow / Accent Colour", d))
        gLook.addView(radioPicker("glow_color", "#8E7BFF", listOf(
            "#8E7BFF" to "Violet (Default)",
            "#5AA0FF" to "Blue",
            "#36C58F" to "Green",
            "#FF7AB6" to "Pink",
            "#FFA43D" to "Amber"
        ), prefs, d, caseInsensitive = true))
        gLook.addView(hintText("Secondary colour for suggestions, the trackball orb, highlights and glows.", d))

        // ── Suggestions ──────────────────────────────────────────────────────────
        gLook.addView(sectionLabel("Suggestions", d))
        gLook.addView(floatSeekRow("Suggestion size", "sugg_size", 0.8f, 1.6f, 0.05f, 1.0f, prefs, d,
            hint = "Scales the magnified word/emoji strip. The strip always scrolls — bigger is easier to tap."))

        // ── Bottom chin ────────────────────────────────────────────────────────
        gLook.addView(sectionLabel("Bottom Chin", d))
        gLook.addView(switchRow("Show bottom chin", "chin_on", false, prefs, d))
        val chinEdit = EditText(this).apply {
            setText(prefs.getString("chin_text", "") ?: "")
            hint = "Engraved chin text (e.g. your name)"; setTextColor(FG)
            setHintTextColor(Color.parseColor("#666677")); textSize = 15f
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    prefs.edit().putString("chin_text", s?.toString() ?: "").apply(); notifyChanged()
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        gLook.addView(chinEdit)
        gLook.addView(hintText("Shown all-caps with a subtle engraved look, centred on the chin.", d))
        gLook.addView(intSeekRow("Chin height", "chin_h", 36, 120, 64, prefs, d, hint = null))

        // ════════════════════════════════════════════════════════════════════════
        //  GROUP 3 — Trackpad & Cursor
        // ════════════════════════════════════════════════════════════════════════
        // One control drives the cursor in BOTH orientations: the centred control
        // in the portrait function strip AND the landscape console trackpad.
        val gTrack = group("Trackpad", "🖱", d)

        gTrack.addView(sectionLabel("Cursor Control", d))
        gTrack.addView(radioPicker("port_cursor", "pad", listOf(
            "pad" to "Optical pad (flat, default)",
            "orb" to "Trackball orb (round sphere)",
            "off" to "Off (portrait only — hide it)"
        ), prefs, d))
        gTrack.addView(hintText("Drag to move the text cursor. In portrait it sits centred in the function strip and grows when you touch it; in landscape it's the square pad/ball in the centre console. “Off” hides the portrait control.", d))

        gTrack.addView(sectionLabel("Precision Bloom", d))
        gTrack.addView(radioPicker("pad_bloom", "keyboard", listOf(
            "keyboard" to "Whole-keyboard dot grid (default)",
            "pad"      to "Gridlined trackpad (bloom inside the pad)"
        ), prefs, d))
        gTrack.addView(hintText("When you engage the cursor: “Whole-keyboard” blooms a dot grid across the entire keyboard; “Gridlined trackpad” enlarges the pad and shows gridlines with the bloom contained inside it.", d))

        // Trackball color picker (preset swatches)
        gTrack.addView(sectionLabel("Trackball Colour", d))
        gTrack.addView(switchRow("Lively colour (shifting)", "trackball_lively", false, prefs, d))
        gTrack.addView(hintText("Continuously cycles the trackball/orb colour instead of a static hue.", d))
        gTrack.addView(radioPicker("trackball_color", "#8E7BFF", listOf(
            "#8E7BFF" to "Violet (Default)",
            "#6e6e6e" to "Classic Grey",
            "#E53935" to "Red",
            "#1E88E5" to "Blue",
            "#43A047" to "Green",
            "#F9A825" to "Gold"
        ), prefs, d, caseInsensitive = true))

        // Trackball chrome ring
        gTrack.addView(sectionLabel("Trackball Chrome Ring", d))
        gTrack.addView(radioPicker("trackball_chrome", "silver", listOf(
            "silver" to "Silver (Default)",
            "gold"   to "Gold",
            "rose"   to "Rose Gold",
            "blue"   to "Cobalt Blue"
        ), prefs, d))
        gTrack.addView(hintText("Colour of the chrome ring surrounding the trackball.", d))

        // Trackpad surface colorway
        gTrack.addView(sectionLabel("Trackpad Surface", d))
        gTrack.addView(radioPicker("trackpad_colorway", "dark", listOf(
            "dark"   to "Dark (Default)",
            "steel"  to "Steel",
            "violet" to "Violet"
        ), prefs, d))
        gTrack.addView(hintText("Surface finish of the optical trackpad.", d))

        // ════════════════════════════════════════════════════════════════════════
        //  GROUP 4 — Typing & Text
        // ════════════════════════════════════════════════════════════════════════
        val gType = group("Typing", "✏", d)

        gType.addView(sectionLabel("Typing", d))
        gType.addView(switchRow("Auto-capitalize sentences", "autocap_on", true, prefs, d))
        gType.addView(hintText("Try it in the preview: the first letter and letters after . ! ? capitalize.", d))
        gType.addView(switchRow("Double-space inserts period", "dblspace_on", true, prefs, d))
        gType.addView(hintText("Tap space twice in the preview to end a sentence with “. ”.", d))
        gType.addView(switchRow("Auto-replace spelling mistakes", "autocorrect_on", true, prefs, d))
        gType.addView(hintText("Fixes obvious typos on space (e.g. “teh” → “the”). On by default.", d))
        gType.addView(hintText("Tip: the spacebar is full-width — pull it RIGHT for a comma, LEFT for a period.", d))
        gType.addView(switchRow("Auto-close brackets", "auto_pair", true, prefs, d))
        gType.addView(hintText("Typing ( [ { drops in the matching ) ] } and puts the cursor between them; typing the closer when it's already next just steps over it.", d))
        gType.addView(switchRow("Continue lists", "list_continue", true, prefs, d))
        gType.addView(hintText("Press Enter inside a bullet (-, *, •) or numbered (1.) list and the next marker is added automatically; an empty marker ends the list.", d))

        // ── Languages & Input (Phase 6) ──────────────────────────────────────────
        gType.addView(sectionLabel("Second Language", d))
        gType.addView(radioPicker("lang2", "off", listOf(
            "off" to "English only",
            "hi"  to "English + Hindi (romanized)",
            "es"  to "English + Spanish"
        ), prefs, d))
        gType.addView(hintText("Suggestions interleave both languages, ranked by likelihood. On-device dictionaries only.", d))

        gType.addView(sectionLabel("Code Mode", d))
        gType.addView(hintText("Auto-enables in IDE/terminal apps: a quick code-symbol strip plus long-press variants (F→false, T→true, N→null…). Toggle manually anytime from the keyboard's ⊞ menu → Code.", d))

        gType.addView(sectionLabel("Snippets", d))
        val snipEdit = EditText(this).apply {
            setText(prefs.getString("snippets", "") ?: "")
            hint = "/addr=221B Baker Street, London\n/sig=Sent from Clackpad"
            setTextColor(FG); setHintTextColor(Color.parseColor("#555566")); textSize = 15f
            setBackgroundColor(Color.parseColor("#16141F"))
            setPadding((12*d).toInt(), (12*d).toInt(), (12*d).toInt(), (12*d).toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    prefs.edit().putString("snippets", s?.toString() ?: "").apply(); notifyChanged()
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        gType.addView(snipEdit)
        gType.addView(hintText("One per line as shortcut=expansion. Type the shortcut then space to expand. Stored on-device only.", d))

        // ════════════════════════════════════════════════════════════════════════
        //  GROUP 5 — Feedback
        // ════════════════════════════════════════════════════════════════════════
        val gFeed = group("Feedback", "📳", d)

        gFeed.addView(switchRow("Key press popup", "popup_on", true, prefs, d))
        gFeed.addView(hintText("Shows a floating bubble above each key when tapped.", d))
        gFeed.addView(switchRow("Vibrate on keypress", "vibrate_on", true, prefs, d))
        gFeed.addView(hintText("Short haptic tap feedback on each keypress.", d))

        gFeed.addView(sectionLabel("Haptics Intensity", d))
        gFeed.addView(intSeekRow("Intensity", "haptics_intensity_int", 0, 10, 7, prefs, d,
            hint = "0 = off · 10 = maximum. Scales all vibration primitives."))

        gFeed.addView(sectionLabel("Key Click Sound", d))
        gFeed.addView(hintText("Tap a tile to choose; tap ▶ to preview. Mechanical-switch sounds are synthesized on-device — nothing downloaded or bundled.", d))
        gFeed.addView(buildSoundTiles(d))
        gFeed.addView(actionButton("Choose custom sound file", d) { pickKeySound() })
        gFeed.addView(hintText("For the “Custom” tile: pick a short clip (≈ under 500 KB / a second or two). It's copied on-device.", d))

        // ════════════════════════════════════════════════════════════════════════
        //  GROUP 6 — On-Device AI
        // ════════════════════════════════════════════════════════════════════════
        val gAi = group("AI", "✨", d)

        val aiStatus = TextView(this).apply {
            text = "Checking device support…"; textSize = 13f
            setTextColor(Color.parseColor("#9A93C0")); setPadding(0, 0, 0, (8*d).toInt())
        }
        gAi.addView(aiStatus)
        AiEngine.get(this).checkSupport { ok ->
            runOnUiThread {
                aiStatus.text = if (ok)
                    "Gemini Nano is available on this device — rewrite & tone tools are on."
                else
                    "Gemini Nano isn't available on this chipset. Smart complete still works; " +
                        "rewrite/tone tools stay hidden. Predictions use the on-device dictionary."
                aiStatus.setTextColor(if (ok) ACCENT else Color.parseColor("#9A93C0"))
                notifyChanged()
            }
        }
        gAi.addView(switchRow("AI next-word predictions", "ai_predict", true, prefs, d))
        gAi.addView(hintText("Augments suggestions with on-device AI when supported; falls back to the dictionary otherwise.", d))
        gAi.addView(switchRow("Smart sentence complete", "ai_complete", false, prefs, d))
        gAi.addView(hintText("Shows a “Complete →” chip at the end of a sentence. Off by default.", d))
        gAi.addView(hintText("All AI runs entirely on your device. No text is ever sent off-device, logged, or shared.", d))

        // ════════════════════════════════════════════════════════════════════════
        //  GROUP 7 — Advanced
        // ════════════════════════════════════════════════════════════════════════
        val gAdv = group("Advanced", "⚙", d)

        // ── Backup & Restore ────────────────────────────────────────────────────
        gAdv.addView(sectionLabel("Backup & Restore", d))
        gAdv.addView(actionButton("Save configuration to file", d) { exportConfig() })
        gAdv.addView(actionButton("Load configuration from file", d) { importConfigPick() })
        gAdv.addView(hintText("Saves a local copy of all your settings as a .json file, or loads one to restore them. You can also open a saved Clackpad config from your Files app to apply it.", d))

        // ── Pro ─────────────────────────────────────────────────────────────────
        gAdv.addView(sectionLabel("Clackpad Pro", d))
        gAdv.addView(hintText("Clackpad is free forever. A small engraved “BALIGA” mark sits on the keyboard chin; making it customisable is coming with Pro.", d))

        // ── About ─────────────────────────────────────────────────────────────────
        gAdv.addView(sectionLabel("About", d))
        gAdv.addView(hintText("Clackpad · on-device keyboard. Privacy: no keystrokes leave your device; nothing is collected, stored, or shared. AI features run entirely on-device.", d))
        gAdv.addView(stepLink("Privacy policy", "https://mdhv.xyz/clackpad/privacy", d))
        gAdv.addView(stepLink("Developer — mdhv.xyz", "https://mdhv.xyz", d))
        gAdv.addView(hintText("Icons: Streamline “Sharp” set by Streamline (CC BY 4.0).", d))

        // ── Games ──────────────────────────────────────────────────────────────
        gAdv.addView(sectionLabel("Play", d))
        gAdv.addView(actionButton("Clackpad Culture — typing game", d) {
            startActivity(Intent(this, GameActivity::class.java))
        })
        gAdv.addView(hintText("A microscope typing-survival game where the keyboard is the controller: type microbe names to lyse them, aim with the trackpad, hold space for an antibiotic pulse.", d))
        gAdv.addView(actionButton("Plain typing speed test", d) {
            startActivity(Intent(this, TypingGameActivity::class.java))
        })
        gAdv.addView(hintText("A no-frills benchmark for your words-per-minute and accuracy with Clackpad.", d))

        // ── Scrollable options (above) + docked WYSIWYG preview (below) ───────────
        val scroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(root)
        }

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        outer.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        outer.addView(buildPreviewDock(d))
        setContentView(outer)

        // If launched by opening a Clackpad config file, import it.
        if (intent?.action == Intent.ACTION_VIEW) intent?.data?.let { importConfigFrom(it) }
    }

    /**
     * Hero banner reserving a prominent space for the app logo. If a logo drawable
     * named "hero_logo" exists it's shown; otherwise a styled placeholder wordmark.
     */
    private fun heroBanner(d: Float): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding((16*d).toInt(), (22*d).toInt(), (16*d).toInt(), (22*d).toInt())
            val bg = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 18 * d
                colors = intArrayOf(Color.parseColor("#241F3E"), Color.parseColor("#15121F"))
                orientation = android.graphics.drawable.GradientDrawable.Orientation.TL_BR
            }
            background = bg
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (140 * d).toInt()
            ).apply { topMargin = (6*d).toInt(); bottomMargin = (6*d).toInt() }
        }
        val logoId = resources.getIdentifier("hero_logo", "drawable", packageName)
        if (logoId != 0) {
            box.addView(android.widget.ImageView(this).apply {
                setImageResource(logoId)
                adjustViewBounds = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, (96 * d).toInt())
            })
        } else {
            box.addView(TextView(this).apply {
                text = "Clackpad"; textSize = 30f; setTextColor(FG)
                setTypeface(null, Typeface.BOLD); letterSpacing = 0.02f
            })
            box.addView(TextView(this).apply {
                text = "the tactile split keyboard"; textSize = 13f
                setTextColor(Color.parseColor("#9A93C0")); setPadding(0,(4*d).toInt(),0,0)
            })
        }
        return box
    }

    // ── Tabbed sections ──────────────────────────────────────────────────────
    private lateinit var tabBar: LinearLayout
    private lateinit var contentHolder: LinearLayout
    private val panes = mutableListOf<LinearLayout>()
    private val chips = mutableListOf<TextView>()
    private var density = 1f

    private fun styleChip(c: TextView, active: Boolean) {
        val d = density
        c.setTextColor(if (active) Color.WHITE else Color.parseColor("#B9B2D8"))
        c.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 20 * d
            setColor(if (active) ACCENT else Color.parseColor("#1B1830"))
            if (!active) setStroke((1 * d).toInt(), Color.parseColor("#2A2640"))
        }
    }

    private fun selectTab(i: Int) {
        panes.forEachIndexed { idx, p -> p.visibility = if (idx == i) View.VISIBLE else View.GONE }
        chips.forEachIndexed { idx, c -> styleChip(c, idx == i) }
    }

    /**
     * A settings section presented as an icon tab. Adds a chip to the tab bar and
     * returns an (initially hidden) pane the caller fills; the first one shows.
     */
    private fun group(title: String, icon: String, d: Float): LinearLayout {
        density = d
        val idx = panes.size
        val chip = TextView(this).apply {
            text = "$icon  $title"; textSize = 14f; isAllCaps = false
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            isClickable = true; setOnClickListener { selectTab(idx) }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = (8 * d).toInt() }
        }
        styleChip(chip, idx == 0)
        tabBar.addView(chip); chips.add(chip)
        val pane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (idx == 0) View.VISIBLE else View.GONE
        }
        contentHolder.addView(pane); panes.add(pane)
        return pane
    }

    // ── Backup & restore (save/load all settings as a portable .json) ────────────
    private val REQ_EXPORT = 4801
    private val REQ_IMPORT = 4802
    private val REQ_KEYSOUND = 4803
    private val MAX_KEYSOUND_BYTES = 512 * 1024  // ~half a MB cap (bounds duration)

    private fun pickKeySound() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*"
        }
        try { startActivityForResult(intent, REQ_KEYSOUND) }
        catch (e: Exception) { toast("Couldn't open the file picker.") }
    }

    private fun importKeySound(uri: Uri) {
        try {
            val size = contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            if (size in 1..MAX_KEYSOUND_BYTES || size == -1L) {
                val out = java.io.File(filesDir, "keysound.snd")
                contentResolver.openInputStream(uri)?.use { input ->
                    out.outputStream().use { o ->
                        var total = 0L; val buf = ByteArray(8192); var n: Int
                        while (input.read(buf).also { n = it } > 0) {
                            total += n
                            if (total > MAX_KEYSOUND_BYTES) { o.close(); out.delete(); toast("That clip is too large (max ~500 KB)."); return }
                            o.write(buf, 0, n)
                        }
                    }
                }
                prefs.edit().putString("key_sound_custom", out.absolutePath).putString("key_sound", "custom").apply()
                toast("Custom key sound set.")
                recreate()
            } else toast("That clip is too large (max ~500 KB).")
        } catch (e: Exception) { toast("Couldn't read that audio file.") }
    }

    /** A simple full-width action button used in the settings list. */
    private fun actionButton(label: String, d: Float, onTap: () -> Unit): View =
        Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2A2350"))
            textSize = 16f
            val m = (10 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = m }
            setOnClickListener { onTap() }
        }

    /** Serialize every saved preference (with its type) to a portable JSON string. */
    private fun configJson(): String {
        val prefsObj = org.json.JSONObject()
        for ((k, v) in prefs.all) {
            val item = org.json.JSONObject()
            when (v) {
                is Boolean -> { item.put("t", "b"); item.put("v", v) }
                is Int     -> { item.put("t", "i"); item.put("v", v) }
                is Float   -> { item.put("t", "f"); item.put("v", v.toDouble()) }
                is Long    -> { item.put("t", "l"); item.put("v", v) }
                is String  -> { item.put("t", "s"); item.put("v", v) }
                else -> continue
            }
            prefsObj.put(k, item)
        }
        return org.json.JSONObject()
            .put("clackpad_config", 1)
            .put("prefs", prefsObj)
            .toString(2)
    }

    private fun exportConfig() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "clackpad-config.json")
        }
        try { startActivityForResult(intent, REQ_EXPORT) }
        catch (e: Exception) { toast("Couldn't open the file picker.") }
    }

    private fun importConfigPick() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try { startActivityForResult(intent, REQ_IMPORT) }
        catch (e: Exception) { toast("Couldn't open the file picker.") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_EXPORT -> try {
                contentResolver.openOutputStream(uri)?.use { it.write(configJson().toByteArray()) }
                toast("Settings saved.")
            } catch (e: Exception) { toast("Save failed.") }
            REQ_IMPORT -> importConfigFrom(uri)
            REQ_KEYSOUND -> importKeySound(uri)
        }
    }

    private fun importConfigFrom(uri: Uri) {
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return
            val root = org.json.JSONObject(text)
            val o = root.optJSONObject("prefs") ?: run { toast("Not a Clackpad config."); return }
            val e = prefs.edit()
            for (k in o.keys()) {
                val it = o.getJSONObject(k)
                when (it.getString("t")) {
                    "b" -> e.putBoolean(k, it.getBoolean("v"))
                    "i" -> e.putInt(k, it.getInt("v"))
                    "f" -> e.putFloat(k, it.getDouble("v").toFloat())
                    "l" -> e.putLong(k, it.getLong("v"))
                    "s" -> e.putString(k, it.getString("v"))
                }
            }
            e.apply()
            toast("Settings restored.")
            recreate()
        } catch (e: Exception) { toast("Couldn't read that config file.") }
    }

    private fun toast(msg: String) =
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()

    /** The always-visible WYSIWYG keyboard preview docked at the bottom of Settings. */
    private fun buildPreviewDock(d: Float): View {
        val gap8 = (8 * d).toInt()
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0912"))
            setPadding((14*d).toInt(), gap8, (14*d).toInt(), gap8)
            // subtle top hairline
            val border = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#0A0912"))
                setStroke((1*d).toInt(), Color.parseColor("#262238"))
            }
            background = border
        }
        dock.addView(TextView(this).apply {
            text = "LIVE PREVIEW"; textSize = 10f; setTextColor(Color.parseColor("#7A6FB0"))
            letterSpacing = 0.18f; setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, gap8 / 2)
        })
        val testField = EditText(this).apply {
            hint = "Type here to feel it — colours, rows, auto-cap, double-space…"
            setTextColor(FG); setHintTextColor(Color.parseColor("#666677")); textSize = 15f
            setBackgroundColor(Color.parseColor("#16141F"))
            setPadding((12*d).toInt(), (10*d).toInt(), (12*d).toInt(), (10*d).toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                        InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isFocusable = true; isFocusableInTouchMode = true
            showSoftInputOnFocus = false
            maxLines = 2
        }
        dock.addView(testField, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).also { it.bottomMargin = gap8 })

        val pv = WebView(this).apply {
            settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true
                setSupportZoom(false); builtInZoomControls = false; displayZoomControls = false
                loadWithOverviewMode = true; useWideViewPort = true
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            setBackgroundColor(0xFF07060D.toInt())
            addJavascriptInterface(PreviewBridge(this@SettingsActivity, testField), "AndroidBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    previewReady = true
                    refreshPreview()
                }
            }
            loadUrl("file:///android_asset/keyboard.html?mode=port")
        }
        preview = pv
        // WYSIWYG: size the preview to the EXACT shape of the docked IME — the
        // keyboard is a 1637-wide canvas scaled to the view width, so the height
        // follows width * portraitCanvasHeight()/1637 (same as the service).
        dock.addView(pv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, previewHeightPx()))
        return dock
    }

    /** Current docked-preview height in px, matching the real IME proportions. */
    private fun previewHeightPx(): Int {
        val sidePad = (14 * resources.displayMetrics.density).toInt() * 2  // dock h-padding
        val w = resources.displayMetrics.widthPixels - sidePad
        return (w * KbConfig.portraitCanvasHeight(prefs) / 1637.0).toInt().coerceAtLeast(120)
    }

    /** Re-size the docked preview when a setting changes its canvas height. */
    private fun resizePreview() {
        val pv = preview ?: return
        val lp = pv.layoutParams ?: return
        val h = previewHeightPx()
        if (lp.height != h) { lp.height = h; pv.layoutParams = lp }
    }

    // ── Key-sound preview tiles (Pentastic-style) ────────────────────────────
    private var previewPool: SoundPool? = null
    private val previewIds = HashMap<String, Int>()
    private val soundTiles = HashMap<String, View>()

    /** Tap-to-select sound tiles with a ▶ preview, laid out two per row. */
    private fun buildSoundTiles(d: Float): View {
        previewPool = SoundPool.Builder().setMaxStreams(2)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .build()
        previewPool?.let { sp ->
            previewIds["clack"] = sp.load(this, R.raw.snd_clack, 1)
            previewIds["thock"] = sp.load(this, R.raw.snd_thock, 1)
            previewIds["tick"]  = sp.load(this, R.raw.snd_tick, 1)
            prefs.getString("key_sound_custom", null)?.let { cp ->
                if (java.io.File(cp).exists()) previewIds["custom"] = sp.load(cp, 1)
            }
        }
        // value → label ; null preview = no ▶ (Off)
        val tiles = listOf(
            "off" to "Silent", "thock" to "Thock", "clack" to "Clack",
            "tick" to "Tick", "system" to "System", "custom" to "Custom…"
        )
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var row: LinearLayout? = null
        tiles.forEachIndexed { i, (value, label) ->
            if (i % 2 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(row, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8*d).toInt() })
            }
            row!!.addView(soundTile(value, label, d), LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { if (i % 2 == 0) rightMargin = (8*d).toInt() })
        }
        return grid
    }

    // Per-sound visual identity: a two/three-stop gradient + a little waveform
    // shape, so each tile reads at a glance (Pentastic-style rich cards).
    private fun soundGradientColors(value: String): IntArray = when (value) {
        "off"    -> intArrayOf(0xFF3A3A44.toInt(), 0xFF1B1B22.toInt())
        "blue"   -> intArrayOf(0xFF5B9BFF.toInt(), 0xFF1E3A8A.toInt())
        "brown"  -> intArrayOf(0xFFC68A5B.toInt(), 0xFF5C3A21.toInt())
        "red"    -> intArrayOf(0xFFFF6B6B.toInt(), 0xFF7A1E1E.toInt())
        "black"  -> intArrayOf(0xFF52525C.toInt(), 0xFF131318.toInt())
        "thock"  -> intArrayOf(0xFF2EC2B0.toInt(), 0xFF0E4D47.toInt())
        "tick"   -> intArrayOf(0xFFA7ADC2.toInt(), 0xFF3A3E4D.toInt())
        "clack"  -> intArrayOf(0xFFB07CFF.toInt(), 0xFF4A2E7A.toInt())
        "system" -> intArrayOf(0xFF778292.toInt(), 0xFF2A2E38.toInt())
        "custom" -> intArrayOf(0xFFFF7AB6.toInt(), 0xFF8E7BFF.toInt(), 0xFF5AA0FF.toInt())
        else     -> intArrayOf(0xFF6E7787.toInt(), 0xFF2A2E38.toInt())
    }
    // Waveform bar heights (% of max) — clicky switches spike, linear ones decay.
    private fun wavePattern(value: String): IntArray = when (value) {
        "off"    -> intArrayOf(16, 16, 16, 16, 16, 16, 16)
        "blue"   -> intArrayOf(28, 95, 40, 90, 34, 78, 26)
        "brown"  -> intArrayOf(34, 70, 92, 62, 48, 36, 26)
        "red"    -> intArrayOf(42, 80, 56, 44, 34, 26, 20)
        "black"  -> intArrayOf(54, 90, 72, 56, 44, 34, 26)
        "thock"  -> intArrayOf(28, 56, 95, 70, 44, 30, 22)
        "tick"   -> intArrayOf(24, 58, 34, 26, 22, 20, 18)
        "clack"  -> intArrayOf(34, 92, 44, 86, 38, 30, 24)
        "system" -> intArrayOf(30, 62, 46, 40, 34, 30, 26)
        "custom" -> intArrayOf(40, 72, 50, 86, 56, 78, 46)
        else     -> intArrayOf(30, 62, 46, 40, 34, 30, 26)
    }

    private fun soundTile(value: String, label: String, d: Float): View {
        val selected = (prefs.getString("key_sound", "off") ?: "off") == value
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14*d).toInt(), (14*d).toInt(), (14*d).toInt(), (12*d).toInt())
            isClickable = true
            minimumHeight = (104*d).toInt()
            setOnClickListener {
                prefs.edit().putString("key_sound", value).apply()
                notifyChanged(); refreshSoundTiles()
                if (value != "off") previewSound(value)
            }
        }
        // waveform graphic (white translucent bars, bottom-aligned)
        val wave = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, (44*d).toInt())
        }
        val maxH = 44f * d
        wavePattern(value).forEach { h ->
            wave.addView(View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 3 * d
                    setColor(if (value == "off") 0x33FFFFFF else 0xC8FFFFFF.toInt())
                }
                layoutParams = LinearLayout.LayoutParams((5*d).toInt(), (maxH * h / 100f).toInt())
                    .apply { rightMargin = (4*d).toInt() }
            })
        }
        card.addView(wave)
        // label + play affordance
        val foot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10*d).toInt(), 0, 0)
        }
        foot.addView(TextView(this).apply {
            text = label; textSize = 14f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (value != "off") {
            foot.addView(TextView(this).apply {
                text = "▶"; textSize = 16f; setTextColor(Color.WHITE)
                setPadding((10*d).toInt(), (4*d).toInt(), (10*d).toInt(), (4*d).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(0x33FFFFFF)
                }
                isClickable = true
                setOnClickListener { previewSound(value) }
            })
        }
        card.addView(foot)
        soundTiles[value] = card
        styleSoundTile(card, selected, d)
        return card
    }

    private fun styleSoundTile(card: View, selected: Boolean, d: Float) {
        val value = soundTiles.entries.firstOrNull { it.value === card }?.key ?: "off"
        card.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR, soundGradientColors(value)
        ).apply {
            cornerRadius = 18 * d
            if (selected) setStroke((3*d).toInt(), Color.WHITE)
            else setStroke((1*d).toInt(), 0x33FFFFFF)
        }
        card.alpha = if (selected) 1f else 0.82f
    }

    private fun refreshSoundTiles() {
        val cur = prefs.getString("key_sound", "off") ?: "off"
        val d = resources.displayMetrics.density
        soundTiles.forEach { (value, card) -> styleSoundTile(card, value == cur, d) }
    }

    private fun previewSound(value: String) {
        when (value) {
            "off" -> {}
            "system" -> (getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
                ?.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, 0.6f)
            "custom" -> {
                val cp = prefs.getString("key_sound_custom", null)
                if (cp == null || !java.io.File(cp).exists()) { toast("No custom sound chosen yet."); return }
                if (previewIds["custom"] == null) previewIds["custom"] = previewPool?.load(cp, 1) ?: 0
                previewIds["custom"]?.let { if (it != 0) previewPool?.play(it, .9f, .9f, 1, 0, 1f) }
            }
            else -> previewIds[value]?.let { if (it != 0) previewPool?.play(it, .9f, .9f, 1, 0, 1f) }
        }
    }

    override fun onDestroy() {
        preview?.let { runCatching { it.destroy() } }
        preview = null
        runCatching { previewPool?.release() }; previewPool = null
        super.onDestroy()
    }

    // ── live preview plumbing ────────────────────────────────────────────────────

    /** Build the same config JSON the IME service sends to keyboard.html. */
    private fun buildConfigJson(): String =
        KbConfig.buildPreviewJson(prefs, AiEngine.isSupported(this))

    private fun refreshPreview() {
        val pv = preview ?: return
        if (!previewReady) return
        resizePreview()
        pv.evaluateJavascript(
            "typeof applyConfig==='function' && applyConfig(${buildConfigJson()})", null
        )
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private fun stepLink(label: String, url: String, d: Float): TextView = TextView(this).apply {
        text = "$label  ↗"; textSize = 15f; setTextColor(ACCENT)
        setPadding(0, (4*d).toInt(), 0, (10*d).toInt())
        setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    private fun sectionLabel(title: String, d: Float): TextView {
        val gap = (10 * d).toInt()
        return TextView(this).apply {
            text = title; textSize = 13f; setTextColor(ACCENT)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, gap, 0, gap); isAllCaps = true; letterSpacing = 0.12f
        }
    }

    private fun hintText(msg: String, d: Float): TextView =
        TextView(this).apply {
            text = msg; textSize = 12f
            setTextColor(Color.parseColor("#888899"))
            setPadding(0, 0, 0, (6 * d).toInt())
        }

    private fun switchRow(
        label: String, key: String, def: Boolean,
        prefs: android.content.SharedPreferences, d: Float
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
        }
        val tv = TextView(this).apply {
            text = label; textSize = 15f; setTextColor(FG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sw = Switch(this).apply {
            isChecked = prefs.getBoolean(key, def)
            thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean(key, v).apply(); notifyChanged() }
        }
        row.addView(tv); row.addView(sw)
        return row
    }

    /** A vertical radio picker writing a String pref; refreshes the preview on change. */
    private fun radioPicker(
        key: String, def: String, options: List<Pair<String, String>>,
        prefs: android.content.SharedPreferences, d: Float, caseInsensitive: Boolean = false
    ): View {
        val saved = prefs.getString(key, def) ?: def
        val group = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL; setPadding(0, (8 * d).toInt(), 0, (14 * d).toInt())
        }
        options.forEach { (value, label) ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId(); text = label; tag = value; textSize = 15f
                setTextColor(FG); buttonTintList = android.content.res.ColorStateList.valueOf(ACCENT)
                isChecked = if (caseInsensitive) value.equals(saved, true) else value == saved
            }
            group.addView(rb)
        }
        group.setOnCheckedChangeListener { g, checkedId ->
            val rb = g.findViewById<RadioButton>(checkedId)
            val value = rb?.tag as? String ?: return@setOnCheckedChangeListener
            prefs.edit().putString(key, value).apply(); notifyChanged()
        }
        return group
    }

    private fun intSeekRow(
        label: String, key: String, min: Int, max: Int, def: Int,
        prefs: android.content.SharedPreferences, d: Float, hint: String?
    ): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val cur = prefs.getInt(key, def)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        val tv = TextView(this).apply {
            text = label; textSize = 15f; setTextColor(FG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val valTv = TextView(this).apply { text = cur.toString(); textSize = 15f; setTextColor(ACCENT) }
        head.addView(tv); head.addView(valTv)
        val seek = SeekBar(this).apply {
            this.max = max - min; progress = (cur - min).coerceIn(0, max - min)
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList    = android.content.res.ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    val v = min + p; valTv.text = v.toString()
                    if (fromUser) { prefs.edit().putInt(key, v).apply(); notifyChanged() }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    prefs.edit().putInt(key, min + sb.progress).apply(); notifyChanged()
                }
            })
        }
        wrap.addView(head); wrap.addView(seek)
        if (hint != null) wrap.addView(hintText(hint, d))
        return wrap
    }

    /** SeekBar bound to a Float pref over [min,max] in [step] increments. */
    private fun floatSeekRow(
        label: String, key: String, min: Float, max: Float, step: Float, def: Float,
        prefs: android.content.SharedPreferences, d: Float, hint: String?
    ): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val steps = Math.round((max - min) / step)
        val cur = prefs.getFloat(key, def)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        val tv = TextView(this).apply {
            text = label; textSize = 15f; setTextColor(FG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val valTv = TextView(this).apply { text = "%.2f×".format(cur); textSize = 15f; setTextColor(ACCENT) }
        head.addView(tv); head.addView(valTv)
        val seek = SeekBar(this).apply {
            this.max = steps
            progress = Math.round((cur - min) / step).coerceIn(0, steps)
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList    = android.content.res.ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    val v = min + p * step; valTv.text = "%.2f×".format(v)
                    if (fromUser) { prefs.edit().putFloat(key, v).apply(); notifyChanged() }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    prefs.edit().putFloat(key, min + sb.progress * step).apply(); notifyChanged()
                }
            })
        }
        wrap.addView(head); wrap.addView(seek)
        if (hint != null) wrap.addView(hintText(hint, d))
        return wrap
    }

    private fun divider(d: Float): android.view.View =
        android.view.View(this).apply {
            setBackgroundColor(Color.parseColor("#2A2840"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * d).toInt().coerceAtLeast(1)
            ).also { it.setMargins(0, (6 * d).toInt(), 0, (6 * d).toInt()) }
        }
}
