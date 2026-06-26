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
import android.provider.Settings as AndroidSettings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/**
 * Clackpad Config.
 *
 * Master/detail settings, fully programmatic (no XML). A pure-black home screen
 * (logo + section list) drills into per-section detail screens. Every control
 * uses one of three idioms from the design mockups:
 *   • sliders            — numeric ranges (key height, fret height, intensity…)
 *   • preview cards      — independent layout flags shown as mini keyboards
 *   • car-button selects — exclusive choices as a row of physical segments
 *
 * A live WYSIWYG keyboard preview stays docked at the bottom of every screen, so
 * any change can be felt immediately. Prefs live in SharedPreferences("clackpad_prefs").
 */
class SettingsActivity : Activity() {

    private val PREFS  = "clackpad_prefs"
    private val BG     = Color.parseColor("#000000")
    private val CARD   = Color.parseColor("#101018")
    private val SEG    = Color.parseColor("#15131D")
    private val SEGSEL = Color.parseColor("#241F37")
    private val FG     = Color.parseColor("#F2F2F2")
    private val SUB    = Color.parseColor("#8b8ba0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val HINT   = Color.parseColor("#8E7BFF")
    private val RED    = Color.parseColor("#E5484D")

    private var preview: WebView? = null
    private var previewReady = false
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var contentHolder: LinearLayout
    private var density = 1f
    private var currentSection: String? = null

    private fun notifyChanged() = refreshPreview()

    // ── sections ─────────────────────────────────────────────────────────────
    private data class Section(val id: String, val title: String, val icon: String)
    private val SECTIONS = listOf(
        Section("setup",      "Get Set up",   "setup"),
        Section("keys",       "Keys & Layout","keys"),
        Section("appearance", "Appearance",   "appearance"),
        Section("trackpad",   "Trackpad",     "trackpad"),
        Section("typing",     "Typing",       "typing"),
        Section("feedback",   "Feedback",     "feedback"),
        Section("ai",         "AI",           "ai"),
        Section("advanced",   "Advanced",     "advanced"),
        Section("about",      "About",        "about")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // The docked preview IS the keyboard here — never raise the system IME.
        window.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        density = resources.displayMetrics.density
        val d = density

        contentHolder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding((22*d).toInt(), (20*d).toInt(), (22*d).toInt(), (18*d).toInt())
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(BG); isFillViewport = true
            addView(contentHolder)
        }
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
        }
        outer.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        outer.addView(buildPreviewDock(d))
        setContentView(outer)

        showHome()

        if (intent?.action == Intent.ACTION_VIEW) intent?.data?.let { importConfigFrom(it) }
    }

    override fun onBackPressed() {
        if (currentSection != null) showHome() else super.onBackPressed()
    }

    // ── navigation ───────────────────────────────────────────────────────────
    private fun showHome() {
        currentSection = null
        val d = density
        contentHolder.removeAllViews()
        contentHolder.scrollToTop()

        contentHolder.addView(logoMark(d, big = true))
        contentHolder.addView(TextView(this).apply {
            text = "Clackpad Config"; textSize = 24f; setTextColor(FG)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            letterSpacing = 0.08f; gravity = Gravity.CENTER
            setPadding(0, (10*d).toInt(), 0, (26*d).toInt())
        })
        SECTIONS.forEach { s ->
            contentHolder.addView(homeRow(s, d))
        }
    }

    private fun homeRow(s: Section, d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((10*d).toInt(), (15*d).toInt(), (10*d).toInt(), (15*d).toInt())
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = 14*d; setColor(Color.TRANSPARENT)
            }
            setOnClickListener { showSection(s.id) }
        }
        row.addView(LineIcon(this, key = s.icon).apply {
            strokeColor = FG
            layoutParams = LinearLayout.LayoutParams((26*d).toInt(), (26*d).toInt())
                .apply { rightMargin = (18*d).toInt() }
        })
        row.addView(TextView(this).apply {
            text = s.title; textSize = 18f; setTextColor(FG)
        })
        return row
    }

    private fun showSection(id: String) {
        currentSection = id
        val d = density
        contentHolder.removeAllViews()
        contentHolder.scrollToTop()

        contentHolder.addView(logoMark(d, big = false))
        // back + title
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6*d).toInt(), 0, (18*d).toInt())
        }
        bar.addView(TextView(this).apply {
            text = "‹"; textSize = 30f; setTextColor(FG)
            setPadding(0, 0, (18*d).toInt(), 0); isClickable = true
            setOnClickListener { showHome() }
        })
        bar.addView(TextView(this).apply {
            text = SECTIONS.first { it.id == id }.title; textSize = 21f; setTextColor(FG)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL); letterSpacing = 0.04f
        })
        contentHolder.addView(bar)

        when (id) {
            "setup"      -> buildSetup(d)
            "keys"       -> buildKeys(d)
            "appearance" -> buildAppearance(d)
            "trackpad"   -> buildTrackpad(d)
            "typing"     -> buildTyping(d)
            "feedback"   -> buildFeedback(d)
            "ai"         -> buildAi(d)
            "advanced"   -> buildAdvanced(d)
            "about"      -> buildAbout(d)
        }
        notifyChanged()
    }

    private fun add(v: View) = contentHolder.addView(v)
    private fun LinearLayout.scrollToTop() { (parent as? ScrollView)?.scrollTo(0, 0) }

    // ════════════════════════════════════════════════════════════════════════
    //  SECTION BUILDERS
    // ════════════════════════════════════════════════════════════════════════
    private fun buildSetup(d: Float) {
        add(hint("Three quick steps and you're clacking. Try anything on the live keyboard docked below.", d))
        add(sectionHeader("1 · Enable Clackpad", d))
        add(actionButton("Open keyboard settings", d) {
            runCatching { startActivity(Intent(AndroidSettings.ACTION_INPUT_METHOD_SETTINGS)) }
        })
        add(hint("Turn on “Clackpad” in your phone's on-screen keyboard list.", d))
        add(sectionHeader("2 · Switch to Clackpad", d))
        add(actionButton("Choose Clackpad now", d) {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showInputMethodPicker()
        })
        add(hint("Pick Clackpad from the input-method switcher.", d))
        add(sectionHeader("3 · Make it yours", d))
        add(hint("Head into Appearance for colours and keycap shapes, Keys & Layout for extra rows and gestures, then Trackpad to tune the cursor.", d))
        add(carSelect("Quick theme", "colorway", "black", listOf(
            Opt("black","Full Black", swatch = 0xFF161616.toInt()),
            Opt("silver","Silver", swatch = 0xFFC9C9C9.toInt()),
            Opt("violet","Violet", swatch = 0xFF8E7BFF.toInt()),
            Opt("forest","Forest", swatch = 0xFF3F7D56.toInt())
        ), d, "Themes the keys, bezel, rails, toolbar and chin."))
    }

    private fun buildKeys(d: Float) {
        add(floatSlider("Key Height", "key_h", 0.8f, 1.5f, 0.05f, 1.0f, d, "Makes all key rows taller"))
        add(intSlider("Fret Bar Height", "fret_h", 12, 80, 28, d, "Height of the separators between key rows"))

        add(sectionHeader("Extra Rows & Rails", d))
        add(rowsRailsCards(d))

        add(sectionHeader("Alt Symbol Gesture", d))
        add(carSelect(null, "alt_gesture", "doubletap", listOf(
            Opt("doubletap","Double Tap", icon = "gesture_doubletap"),
            Opt("swipe","Swipe / Flick", icon = "gesture_swipe"),
            Opt("hold","Long Press", icon = "gesture_hold"),
            Opt("off","Off", icon = "power")
        ), d, "Type a key's alt symbol without the alt key. Double-tap / Swipe leave long-press free for CAPS; choosing Long Press maps it to the alt symbol instead."))

        add(intSlider("Long-press hold (ms)", "longpress_ms", 150, 600, 300, d, "How long to hold a key before the long-press action fires."))
        add(intSlider("Double-tap window (ms)", "dbltap_ms", 150, 500, 300, d, "Max gap between two taps to count as a double-tap."))

        add(sectionHeader("Landscape Layout", d))
        add(carSelect(null, "land_layout", "console", listOf(
            Opt("console","Centre Console", seg = "Console"),
            Opt("linear","Linear", seg = "Linear")
        ), d, "“Centre Console” groups the trackpad, strip and clicks in the middle. “Linear” lays everything in one row."))

        add(sectionHeader("One-handed", d))
        add(carSelect(null, "one_hand_side", "right", listOf(
            Opt("left","Rail on Left", icon = "hand_left"),
            Opt("right","Rail on Right", icon = "hand_right")
        ), d, "Turn it on from the keyboard's one-handed icon; the rail shifts keys toward your thumb. Tap to cycle 2×/3×/4×, long-press to flip."))

        add(sectionHeader("Modifier Labels", d))
        add(carSelect(null, "mod_symbols_s", modSymToString(), listOf(
            Opt("text","ctrl / alt", seg = "ctrl alt"),
            Opt("mac","⌃ / ⌥", seg = "⌃ ⌥")
        ), d, "Plain text labels (BlackBerry-style) or the Mac control/option glyphs.") { v ->
            prefs.edit().putBoolean("mod_symbols", v == "mac").apply()
        })
    }

    private fun modSymToString() = if (prefs.getBoolean("mod_symbols", false)) "mac" else "text"

    private fun buildAppearance(d: Float) {
        add(sectionHeader("Keys & Case Colour", d))
        add(carSelect(null, "colorway", "black", listOf(
            Opt("black","Full Black", swatch = 0xFF161616.toInt()),
            Opt("silver","Silver", swatch = 0xFFC9C9C9.toInt()),
            Opt("violet","Violet", swatch = 0xFF8E7BFF.toInt()),
            Opt("forest","Forest", swatch = 0xFF3F7D56.toInt())
        ), d, "Themes the keys, lip, bezel, rails, toolbar and chin."))

        add(sectionHeader("Keycap Shape", d))
        add(carSelect(null, "key_style", "soft", listOf(
            Opt("soft","Soft", icon = "shape_soft"),
            Opt("sharp","Sharp", icon = "shape_sharp"),
            Opt("angled","Angled", icon = "shape_angled")
        ), d, "Letter keys only. Sharp gives crisp faceted corners; Angled cuts a mirrored sculpted facet into each glossy keycap."))

        add(sectionHeader("Fret Colour", d))
        add(carSelect(null, "fret_colorway", "silver", listOf(
            Opt("silver","Silver", swatch = 0xFFC9C9C9.toInt()),
            Opt("black","Black", swatch = 0xFF1d1d1d.toInt()),
            Opt("violet","Violet", swatch = 0xFF8E7BFF.toInt()),
            Opt("forest","Forest", swatch = 0xFF3F7D56.toInt()),
            Opt("gold","Gold", swatch = 0xFFD4AF37.toInt())
        ), d, "The fret bars keep their own colour, independent of the keys."))

        add(sectionHeader("Glyph Colour", d))
        add(carSelect(null, "primary_color", "#f2f2f2", listOf(
            Opt("#f2f2f2","White", swatch = 0xFFF2F2F2.toInt()),
            Opt("#E9E4FF","Soft Lilac", swatch = 0xFFE9E4FF.toInt()),
            Opt("#CFE8FF","Ice Blue", swatch = 0xFFCFE8FF.toInt()),
            Opt("#FFE6B0","Warm Amber", swatch = 0xFFFFE6B0.toInt()),
            Opt("#BFF3C8","Mint", swatch = 0xFFBFF3C8.toInt())
        ), d, "Colour of letters, numbers and symbols printed on the keycaps.", caseInsensitive = true))
        add(floatSlider("Glyph brightness", "glyph_bright", 0.3f, 1.0f, 0.05f, 1.0f, d, "Dim or brighten the printed glyphs."))
        add(boolCar("Ambient-light brightness", "ambient_glyph", false, d,
            "Auto-adjusts glyph brightness from the light sensor — softer in the dark, brighter in daylight."))

        add(sectionHeader("Glow / Accent Colour", d))
        add(carSelect(null, "glow_color", "#8E7BFF", listOf(
            Opt("#8E7BFF","Violet", swatch = 0xFF8E7BFF.toInt()),
            Opt("#5AA0FF","Blue", swatch = 0xFF5AA0FF.toInt()),
            Opt("#36C58F","Green", swatch = 0xFF36C58F.toInt()),
            Opt("#FF7AB6","Pink", swatch = 0xFFFF7AB6.toInt()),
            Opt("#FFA43D","Amber", swatch = 0xFFFFA43D.toInt())
        ), d, "Secondary colour for suggestions, the trackball orb, highlights and glows.", caseInsensitive = true))

        add(floatSlider("Suggestion size", "sugg_size", 0.8f, 1.6f, 0.05f, 1.0f, d, "Scales the magnified word/emoji strip."))

        add(sectionHeader("Bottom Chin", d))
        add(boolCar("Show bottom chin", "chin_on", false, d, null))
        add(EditText(this).apply {
            setText(prefs.getString("chin_text", "") ?: "")
            hint = "Engraved chin text (e.g. your name)"; setTextColor(FG)
            setHintTextColor(Color.parseColor("#666677")); textSize = 15f
            setBackgroundColor(CARD)
            setPadding((12*d).toInt(), (12*d).toInt(), (12*d).toInt(), (12*d).toInt())
            addTextChangedListener(simpleWatcher { prefs.edit().putString("chin_text", it).apply(); notifyChanged() })
        })
        add(intSlider("Chin height", "chin_h", 36, 120, 64, d, null))
    }

    private fun buildTrackpad(d: Float) {
        add(sectionHeader("Cursor Control", d))
        add(carSelect(null, "port_cursor", "pad", listOf(
            Opt("pad","Optical Pad", icon = "cursor_pad"),
            Opt("orb","Trackball Orb", icon = "cursor_orb"),
            Opt("off","Off", icon = "power")
        ), d, "Drag to move the text cursor. In portrait it sits centred in the function strip; in landscape it's the console pad. “Off” hides the portrait control."))

        add(sectionHeader("Precision Bloom", d))
        add(carSelect(null, "pad_bloom", "keyboard", listOf(
            Opt("keyboard","Whole Keyboard", icon = "bloom_kb"),
            Opt("pad","Gridlined Pad", icon = "bloom_pad")
        ), d, "When you engage the cursor: bloom a dot grid across the whole keyboard, or enlarge the pad with gridlines and keep the bloom inside it."))

        add(boolCar("Lively trackball colour", "trackball_lively", false, d, "Continuously cycles the trackball hue instead of a static colour."))

        add(sectionHeader("Trackball Colour", d))
        add(carSelect(null, "trackball_color", "#8E7BFF", listOf(
            Opt("#8E7BFF","Violet", swatch = 0xFF8E7BFF.toInt()),
            Opt("#6e6e6e","Grey", swatch = 0xFF6E6E6E.toInt()),
            Opt("#E53935","Red", swatch = 0xFFE53935.toInt()),
            Opt("#1E88E5","Blue", swatch = 0xFF1E88E5.toInt()),
            Opt("#43A047","Green", swatch = 0xFF43A047.toInt()),
            Opt("#F9A825","Gold", swatch = 0xFFF9A825.toInt())
        ), d, null, caseInsensitive = true))

        add(sectionHeader("Trackball Chrome Ring", d))
        add(carSelect(null, "trackball_chrome", "silver", listOf(
            Opt("silver","Silver", swatch = 0xFFC9C9C9.toInt()),
            Opt("gold","Gold", swatch = 0xFFD4AF37.toInt()),
            Opt("rose","Rose Gold", swatch = 0xFFE8B4B8.toInt()),
            Opt("blue","Cobalt", swatch = 0xFF4A6FA5.toInt())
        ), d, "Colour of the chrome ring around the trackball."))

        add(sectionHeader("Trackpad Surface", d))
        add(carSelect(null, "trackpad_colorway", "dark", listOf(
            Opt("dark","Dark", swatch = 0xFF15131F.toInt()),
            Opt("steel","Steel", swatch = 0xFF6B7280.toInt()),
            Opt("violet","Violet", swatch = 0xFF8E7BFF.toInt())
        ), d, "Surface finish of the optical trackpad."))
    }

    private fun buildTyping(d: Float) {
        add(boolCar("Auto-capitalize sentences", "autocap_on", true, d, "Capitalizes the first letter and letters after . ! ?"))
        add(boolCar("Double-space inserts period", "dblspace_on", true, d, "Tap space twice to end a sentence with “. ”."))
        add(boolCar("Auto-replace spelling mistakes", "autocorrect_on", true, d, "Fixes obvious typos on space (e.g. “teh” → “the”)."))
        add(boolCar("Auto-close brackets", "auto_pair", true, d, "Typing ( [ { drops in the matching closer; typing the closer when it's next steps over it."))
        add(boolCar("Continue lists", "list_continue", true, d, "Enter inside a bullet/numbered list adds the next marker; an empty marker ends it."))
        add(hint("Tip: the spacebar is full-width — pull it RIGHT for a comma, LEFT for a period.", d))

        add(sectionHeader("Second Language", d))
        add(carSelect(null, "lang2", "off", listOf(
            Opt("off","English", seg = "EN"),
            Opt("hi","+ Hindi", seg = "हि"),
            Opt("es","+ Spanish", seg = "ES")
        ), d, "Suggestions interleave both languages, ranked by likelihood. On-device dictionaries only."))

        add(sectionHeader("Snippets", d))
        add(EditText(this).apply {
            setText(prefs.getString("snippets", "") ?: "")
            hint = "/addr=221B Baker Street, London\n/sig=Sent from Clackpad"
            setTextColor(FG); setHintTextColor(Color.parseColor("#555566")); textSize = 15f
            setBackgroundColor(CARD)
            setPadding((12*d).toInt(), (12*d).toInt(), (12*d).toInt(), (12*d).toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            addTextChangedListener(simpleWatcher { prefs.edit().putString("snippets", it).apply(); notifyChanged() })
        })
        add(hint("One per line as shortcut=expansion. Type the shortcut then space to expand. Stored on-device only.", d))
        add(hint("Code Mode auto-enables in IDE/terminal apps: a code-symbol strip plus long-press variants (F→false, T→true, N→null…).", d))
    }

    private fun buildFeedback(d: Float) {
        add(boolCar("Key press popup", "popup_on", true, d, "Shows a floating bubble above each key when tapped."))
        add(boolCar("Vibrate on keypress", "vibrate_on", true, d, "Short haptic tap on each keypress."))
        add(intSlider("Haptics intensity", "haptics_intensity_int", 0, 10, 7, d, "0 = off · 10 = maximum. Scales all vibration."))

        add(sectionHeader("Key Click Sound", d))
        add(hint("Tap a tile to choose; tap ▶ to preview. Nothing is downloaded or bundled beyond the built-in clips.", d))
        add(buildSoundTiles(d))
        add(actionButton("Choose custom sound file", d) { pickKeySound() })
        add(hint("Custom tile: pick a short clip (≈ under 500 KB). It's copied on-device.", d))
    }

    private fun buildAi(d: Float) {
        val aiStatus = TextView(this).apply {
            text = "Checking device support…"; textSize = 13f
            setTextColor(SUB); setPadding(0, (4*d).toInt(), 0, (10*d).toInt())
        }
        add(aiStatus)
        AiEngine.get(this).checkSupport { ok ->
            runOnUiThread {
                aiStatus.text = if (ok)
                    "Gemini Nano is available on this device — rewrite & tone tools are on."
                else
                    "Gemini Nano isn't available on this chipset. Smart complete still works; predictions use the on-device dictionary."
                aiStatus.setTextColor(if (ok) ACCENT else SUB)
            }
        }
        add(boolCar("AI next-word predictions", "ai_predict", true, d, "Augments suggestions with on-device AI when supported; falls back to the dictionary otherwise."))
        add(boolCar("Smart sentence complete", "ai_complete", false, d, "Shows a “Complete →” chip at the end of a sentence."))
        add(hint("All AI runs entirely on your device. No text is ever sent off-device, logged, or shared.", d))
    }

    private fun buildAdvanced(d: Float) {
        add(sectionHeader("Backup & Restore", d))
        add(actionButton("Save configuration to file", d) { exportConfig() })
        add(actionButton("Load configuration from file", d) { importConfigPick() })
        add(hint("Saves all settings as a .json, or loads one to restore them. You can also open a saved Clackpad config from Files.", d))

        add(sectionHeader("Play", d))
        add(actionButton("Clackpad Culture — typing game", d) {
            startActivity(Intent(this, GameActivity::class.java))
        })
        add(hint("A microscope typing-survival game where the keyboard is the controller.", d))
        add(actionButton("Plain typing speed test", d) {
            startActivity(Intent(this, TypingGameActivity::class.java))
        })

        add(sectionHeader("Clackpad Pro", d))
        add(hint("Clackpad is free forever. A small engraved “BALIGA” mark sits on the chin; customising it is coming with Pro.", d))
    }

    private fun buildAbout(d: Float) {
        add(hint("Clackpad · on-device keyboard. No keystrokes leave your device; nothing is collected, stored, or shared. AI features run entirely on-device.", d))
        add(stepLink("Privacy policy", "https://mdhv.xyz/clackpad/privacy", d))
        add(stepLink("Developer — mdhv.xyz", "https://mdhv.xyz", d))
        add(hint("Icons: Streamline “Sharp” set (CC BY 4.0).", d))
    }

    // ════════════════════════════════════════════════════════════════════════
    //  CONTROL IDIOMS
    // ════════════════════════════════════════════════════════════════════════

    /** Logo keycap mark, centred. */
    private fun logoMark(d: Float, big: Boolean): View {
        val sz = if (big) 64 else 40
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (if (big) 16 else 6).times(d).toInt(), 0, 0)
        }
        val logoId = resources.getIdentifier("ic_launcher", "mipmap", packageName)
        if (logoId != 0) {
            box.addView(ImageView(this).apply {
                setImageResource(logoId)
                layoutParams = LinearLayout.LayoutParams((sz*d).toInt(), (sz*d).toInt())
            })
        } else {
            box.addView(LineIcon(this, key = "keys").apply {
                strokeColor = FG
                layoutParams = LinearLayout.LayoutParams((sz*d).toInt(), (sz*d).toInt())
            })
        }
        return box
    }

    private data class Opt(
        val value: String, val label: String,
        val icon: String? = null, val swatch: Int? = null, val seg: String? = null
    )

    /**
     * Car-button exclusive select: a row of physical-looking segments. The chosen
     * segment is tinted red and its full label shown beneath. Writes [key] as a
     * String pref unless [onPick] is supplied (then the caller persists).
     */
    private fun carSelect(
        sectionTitle: String?, key: String, def: String, options: List<Opt>,
        d: Float, hintText: String?, caseInsensitive: Boolean = false,
        onPick: ((String) -> Unit)? = null
    ): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (sectionTitle != null) wrap.addView(sectionHeader(sectionTitle, d))
        if (hintText != null) wrap.addView(hint(hintText, d))

        val saved = prefs.getString(key, def) ?: def
        fun matches(v: String) = if (caseInsensitive) v.equals(saved, true) else v == saved

        val labelBelow = TextView(this).apply {
            textSize = 14f; setTextColor(SUB); gravity = Gravity.CENTER
            setPadding(0, (10*d).toInt(), 0, 0)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = 16*d; setColor(SEG) }
            setPadding((6*d).toInt(), (6*d).toInt(), (6*d).toInt(), (6*d).toInt())
        }
        val segViews = ArrayList<Pair<String, LinearLayout>>()
        options.forEachIndexed { i, opt ->
            if (i > 0) container.addView(View(this).apply {
                setBackgroundColor(Color.parseColor("#26232F"))
                layoutParams = LinearLayout.LayoutParams((1*d).toInt().coerceAtLeast(1),
                    (40*d).toInt()).apply { gravity = Gravity.CENTER_VERTICAL }
            })
            val seg = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                minimumHeight = (62*d).toInt(); isClickable = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding((4*d).toInt(), (10*d).toInt(), (4*d).toInt(), (10*d).toInt())
            }
            // content: icon, swatch, or short text
            when {
                opt.icon != null -> seg.addView(LineIcon(this, key = opt.icon).apply {
                    layoutParams = LinearLayout.LayoutParams((30*d).toInt(), (30*d).toInt())
                })
                opt.swatch != null -> seg.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL; setColor(opt.swatch)
                        setStroke((1*d).toInt(), 0x44FFFFFF)
                    }
                    layoutParams = LinearLayout.LayoutParams((26*d).toInt(), (26*d).toInt())
                })
                else -> seg.addView(TextView(this).apply {
                    text = opt.seg ?: opt.label; textSize = 15f; setTextColor(FG)
                    gravity = Gravity.CENTER
                })
            }
            container.addView(seg)
            segViews.add(opt.value to seg)
        }

        fun restyle() {
            val cur = prefs.getString(key, def) ?: def
            segViews.forEach { (value, seg) ->
                val sel = if (caseInsensitive) value.equals(cur, true) else value == cur
                seg.background = GradientDrawable().apply {
                    cornerRadius = 12*d; setColor(if (sel) SEGSEL else Color.TRANSPARENT)
                }
                val tint = if (sel) RED else SUB
                val child = seg.getChildAt(0)
                when (child) {
                    is LineIcon -> child.strokeColor = tint
                    is TextView -> child.setTextColor(if (sel) FG else SUB)
                    else -> if (sel) child.alpha = 1f else child.alpha = 0.7f  // swatch
                }
            }
            labelBelow.text = options.firstOrNull {
                if (caseInsensitive) it.value.equals(cur, true) else it.value == cur
            }?.label ?: ""
        }

        segViews.forEach { (value, seg) ->
            seg.setOnClickListener {
                // Always persist the string so restyle() reflects the pick; onPick
                // mirrors it into a derived pref (e.g. a boolean) when supplied.
                prefs.edit().putString(key, value).apply()
                onPick?.invoke(value)
                restyle(); notifyChanged()
            }
        }
        restyle()
        wrap.addView(container, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (8*d).toInt() })
        wrap.addView(labelBelow)
        wrap.addView(spacer(d, 8))
        return wrap
    }

    /** Inline boolean rendered as a compact On/Off car button. */
    private fun boolCar(label: String, key: String, def: Boolean, d: Float, hintText: String?): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            setPadding(0, (10*d).toInt(), 0, 0) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = label; textSize = 16f; setTextColor(FG)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = 12*d; setColor(SEG) }
            setPadding((4*d).toInt(), (4*d).toInt(), (4*d).toInt(), (4*d).toInt())
        }
        lateinit var offTv: TextView; lateinit var onTv: TextView
        fun cell(text: String) = TextView(this).apply {
            this.text = text; textSize = 14f; gravity = Gravity.CENTER
            setPadding((18*d).toInt(), (7*d).toInt(), (18*d).toInt(), (7*d).toInt())
            isClickable = true
        }
        offTv = cell("Off"); onTv = cell("On")
        fun restyle() {
            val on = prefs.getBoolean(key, def)
            onTv.background = GradientDrawable().apply { cornerRadius = 9*d; setColor(if (on) ACCENT else Color.TRANSPARENT) }
            offTv.background = GradientDrawable().apply { cornerRadius = 9*d; setColor(if (!on) Color.parseColor("#3A3550") else Color.TRANSPARENT) }
            onTv.setTextColor(if (on) Color.WHITE else SUB)
            offTv.setTextColor(if (!on) FG else SUB)
        }
        onTv.setOnClickListener { prefs.edit().putBoolean(key, true).apply(); restyle(); notifyChanged() }
        offTv.setOnClickListener { prefs.edit().putBoolean(key, false).apply(); restyle(); notifyChanged() }
        restyle()
        seg.addView(offTv); seg.addView(onTv)
        row.addView(seg)
        wrap.addView(row)
        if (hintText != null) wrap.addView(hint(hintText, d))
        return wrap
    }

    /** Multiselect preview cards for the independent layout flags. */
    private fun rowsRailsCards(d: Float): View {
        data class Card(val key: String, val label: String, val glyphs: List<String>)
        val cards = listOf(
            Card("rails_on", "SIDE RAILS", listOf("▕","O","P")),
            Card("sym_row",  "NUMBERS",    listOf("1","2","3")),
            Card("punc_row", "PUNCTUATION",listOf(",",".","?")),
            Card("adaptive_row","ADAPTIVE", listOf("1","#",",")),
            Card("os7_sym",  "ALT GLYPHS", listOf("Q","W","E"))
        )
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            setPadding(0, (8*d).toInt(), 0, (4*d).toInt()) }
        cards.forEach { card ->
            val outer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (12*d).toInt() }
            }
            val preview = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                setPadding((12*d).toInt(), (16*d).toInt(), (12*d).toInt(), (16*d).toInt())
            }
            card.glyphs.forEach { g ->
                preview.addView(miniKeycap(g, d), LinearLayout.LayoutParams(
                    (34*d).toInt(), (40*d).toInt()).apply { rightMargin = (5*d).toInt() })
            }
            outer.addView(preview)
            outer.addView(TextView(this).apply {
                text = card.label; textSize = 11f; setTextColor(SUB)
                letterSpacing = 0.06f; gravity = Gravity.CENTER
                setPadding(0, (8*d).toInt(), 0, 0)
            })
            fun restyle() {
                val on = prefs.getBoolean(card.key, false)
                preview.background = GradientDrawable().apply {
                    cornerRadius = 14*d; setColor(CARD)
                    setStroke(((if (on) 2 else 1)*d).toInt(), if (on) ACCENT else Color.parseColor("#2A2738"))
                }
                preview.alpha = if (on) 1f else 0.55f
            }
            outer.setOnClickListener {
                prefs.edit().putBoolean(card.key, !prefs.getBoolean(card.key, false)).apply()
                restyle(); notifyChanged()
            }
            restyle()
            rowv.addView(outer)
        }
        scroller.addView(rowv)
        return scroller
    }

    /** A small metallic keycap used inside the preview cards. */
    private fun miniKeycap(glyph: String, d: Float): View = TextView(this).apply {
        text = glyph; textSize = 15f; setTextColor(Color.parseColor("#EDEDED")); gravity = Gravity.CENTER
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF4A4A52.toInt(), 0xFF2C2C33.toInt(), 0xFF161619.toInt())).apply {
            cornerRadius = 6*d; setStroke((1*d).toInt(), 0x33FFFFFF)
        }
    }

    private fun spacer(d: Float, dp: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (dp*d).toInt())
    }

    /** Float slider (thin track, accent thumb) bound to a Float pref. */
    private fun floatSlider(
        label: String, key: String, min: Float, max: Float, step: Float, def: Float,
        d: Float, hintText: String?
    ): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            setPadding(0, (12*d).toInt(), 0, (6*d).toInt()) }
        wrap.addView(TextView(this).apply {
            text = label.uppercase(); textSize = 13f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.08f
        })
        if (hintText != null) wrap.addView(hint(hintText, d))
        val steps = Math.round((max - min) / step)
        val cur = prefs.getFloat(key, def)
        val seek = SeekBar(this).apply {
            this.max = steps; progress = Math.round((cur - min) / step).coerceIn(0, steps)
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList    = android.content.res.ColorStateList.valueOf(ACCENT)
            setPadding(0, (10*d).toInt(), 0, (4*d).toInt())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) { prefs.edit().putFloat(key, min + p * step).apply(); notifyChanged() }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    prefs.edit().putFloat(key, min + sb.progress * step).apply(); notifyChanged()
                }
            })
        }
        wrap.addView(seek)
        return wrap
    }

    /** Int slider bound to an Int pref. */
    private fun intSlider(
        label: String, key: String, min: Int, max: Int, def: Int, d: Float, hintText: String?
    ): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            setPadding(0, (12*d).toInt(), 0, (6*d).toInt()) }
        wrap.addView(TextView(this).apply {
            text = label.uppercase(); textSize = 13f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.08f
        })
        if (hintText != null) wrap.addView(hint(hintText, d))
        val cur = prefs.getInt(key, def)
        val seek = SeekBar(this).apply {
            this.max = max - min; progress = (cur - min).coerceIn(0, max - min)
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList    = android.content.res.ColorStateList.valueOf(ACCENT)
            setPadding(0, (10*d).toInt(), 0, (4*d).toInt())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) { prefs.edit().putInt(key, min + p).apply(); notifyChanged() }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    prefs.edit().putInt(key, min + sb.progress).apply(); notifyChanged()
                }
            })
        }
        wrap.addView(seek)
        return wrap
    }

    private fun sectionHeader(title: String, d: Float): TextView =
        TextView(this).apply {
            text = title.uppercase(); textSize = 13f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.10f
            setPadding(0, (18*d).toInt(), 0, (2*d).toInt())
        }

    private fun hint(msg: String, d: Float): TextView =
        TextView(this).apply {
            text = msg; textSize = 12.5f; setTextColor(HINT)
            setPadding(0, (3*d).toInt(), 0, (4*d).toInt())
        }

    private fun simpleWatcher(onChange: (String) -> Unit) = object : TextWatcher {
        override fun afterTextChanged(s: Editable?) = onChange(s?.toString() ?: "")
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    }

    private fun stepLink(label: String, url: String, d: Float): TextView = TextView(this).apply {
        text = "$label  ↗"; textSize = 15f; setTextColor(ACCENT)
        setPadding(0, (8*d).toInt(), 0, (10*d).toInt())
        setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    private fun actionButton(label: String, d: Float, onTap: () -> Unit): View =
        Button(this).apply {
            text = label; isAllCaps = false; setTextColor(Color.WHITE); textSize = 16f
            background = GradientDrawable().apply { cornerRadius = 12*d; setColor(Color.parseColor("#241F3E")) }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10*d).toInt() }
            setOnClickListener { onTap() }
        }

    // ════════════════════════════════════════════════════════════════════════
    //  Backup / restore + custom key sound (unchanged behaviour)
    // ════════════════════════════════════════════════════════════════════════
    private val REQ_EXPORT = 4801
    private val REQ_IMPORT = 4802
    private val REQ_KEYSOUND = 4803
    private val MAX_KEYSOUND_BYTES = 512 * 1024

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
                showSection("feedback")
            } else toast("That clip is too large (max ~500 KB).")
        } catch (e: Exception) { toast("Couldn't read that audio file.") }
    }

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
        return org.json.JSONObject().put("clackpad_config", 1).put("prefs", prefsObj).toString(2)
    }

    private fun exportConfig() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "clackpad-config.json")
        }
        try { startActivityForResult(intent, REQ_EXPORT) }
        catch (e: Exception) { toast("Couldn't open the file picker.") }
    }

    private fun importConfigPick() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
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

    // ════════════════════════════════════════════════════════════════════════
    //  Docked WYSIWYG preview (unchanged)
    // ════════════════════════════════════════════════════════════════════════
    private fun buildPreviewDock(d: Float): View {
        val gap8 = (8 * d).toInt()
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#08070D"))
            setPadding((14*d).toInt(), gap8, (14*d).toInt(), gap8)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#08070D")); setStroke((1*d).toInt(), Color.parseColor("#1C1A28"))
            }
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
            showSoftInputOnFocus = false; maxLines = 2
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
                    previewReady = true; refreshPreview()
                }
            }
            loadUrl("file:///android_asset/keyboard.html?mode=port")
        }
        preview = pv
        dock.addView(pv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, previewHeightPx()))
        return dock
    }

    private fun previewHeightPx(): Int {
        val sidePad = (14 * resources.displayMetrics.density).toInt() * 2
        val w = resources.displayMetrics.widthPixels - sidePad
        return (w * KbConfig.portraitCanvasHeight(prefs) / 1637.0).toInt().coerceAtLeast(120)
    }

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

    private fun soundGradientColors(value: String): IntArray = when (value) {
        "off"    -> intArrayOf(0xFF3A3A44.toInt(), 0xFF1B1B22.toInt())
        "thock"  -> intArrayOf(0xFF2EC2B0.toInt(), 0xFF0E4D47.toInt())
        "tick"   -> intArrayOf(0xFFA7ADC2.toInt(), 0xFF3A3E4D.toInt())
        "clack"  -> intArrayOf(0xFFB07CFF.toInt(), 0xFF4A2E7A.toInt())
        "system" -> intArrayOf(0xFF778292.toInt(), 0xFF2A2E38.toInt())
        "custom" -> intArrayOf(0xFFFF7AB6.toInt(), 0xFF8E7BFF.toInt(), 0xFF5AA0FF.toInt())
        else     -> intArrayOf(0xFF6E7787.toInt(), 0xFF2A2E38.toInt())
    }
    private fun wavePattern(value: String): IntArray = when (value) {
        "off"    -> intArrayOf(16, 16, 16, 16, 16, 16, 16)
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
            isClickable = true; minimumHeight = (104*d).toInt()
            setOnClickListener {
                prefs.edit().putString("key_sound", value).apply()
                notifyChanged(); refreshSoundTiles()
                if (value != "off") previewSound(value)
            }
        }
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
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) }
                isClickable = true; setOnClickListener { previewSound(value) }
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
            if (selected) setStroke((3*d).toInt(), Color.WHITE) else setStroke((1*d).toInt(), 0x33FFFFFF)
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

    // ── live preview plumbing ────────────────────────────────────────────────
    private fun refreshPreview() {
        val pv = preview ?: return
        if (!previewReady) return
        resizePreview()
        pv.evaluateJavascript(
            "typeof applyConfig==='function' && applyConfig(${KbConfig.buildPreviewJson(prefs, AiEngine.isSupported(this))})", null
        )
    }
}
