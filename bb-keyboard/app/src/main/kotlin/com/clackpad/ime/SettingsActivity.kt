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
import android.os.Build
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
    // Same amber already used for the "Amber" colorway swatch (§carSelect) —
    // reused here for the model coverflow's "tight fit" verdict so it reads
    // as this app's one warning colour, not a second unrelated one.
    private val AMBER  = Color.parseColor("#FFA43D")

    private var preview: WebView? = null
    private var previewReady = false
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var contentHolder: LinearLayout
    private var density = 1f
    private var currentSection: String? = null
    // Model coverflow (task #18) — tracks the one in-flight DownloadManager
    // job so a tile's Cancel button can find it, and so a stale poll loop
    // (see pollModelDownload's `currentDownloadId != id` guard) recognizes
    // a cancelled/superseded download and stops itself within one tick
    // instead of polling a removed download forever.
    private var currentDownloadId: Long? = null
    private var currentDownloadCatalogueId: String? = null
    /** Which local-model runtime the in-flight download is for — needed so
     *  [cancelModelDownload] deletes the right `.part` file (`local.task.part`
     *  vs `local.gguf.part`) and [pollModelDownload] renames to the right
     *  final destination. Null exactly when [currentDownloadId] is null. */
    private var currentDownloadFormat: ModelCatalogue.Format? = null

    private fun notifyChanged() = refreshPreview()

    // ── sections ─────────────────────────────────────────────────────────────
    private data class Section(val id: String, val title: String, val icon: String)
    private val SECTIONS = listOf(
        Section("setup",      "Get Set up",   "ic_setup"),
        Section("keys",       "Keys & Layout","ic_keys"),
        Section("appearance", "Appearance",   "ic_appearance"),
        Section("trackpad",   "Trackpad",     "ic_trackpad"),
        Section("typing",     "Typing",       "ic_typing"),
        Section("feedback",   "Feedback",     "ic_feedback"),
        Section("gifs",       "My GIFs",      "ic_clip"),
        Section("ai",         "AI",           "ic_ai"),
        Section("privacy",    "Privacy",      "ic_privacy"),
        Section("advanced",   "Advanced",     "ic_advanced"),
        Section("about",      "About",        "ic_about")
    )

    /** An ImageView showing a (Streamline) vector drawable, tinted [color]. */
    private fun iconView(resName: String, sizeDp: Int, color: Int, d: Float): ImageView {
        val id = resources.getIdentifier(resName, "drawable", packageName)
        return ImageView(this).apply {
            if (id != 0) setImageResource(id)
            setColorFilter(color)
            layoutParams = LinearLayout.LayoutParams((sizeDp*d).toInt(), (sizeDp*d).toInt())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Play Billing for the one-time Pro unlock; refreshes the screen on change.
        billing = BillingManager(this) { _ ->
            runOnUiThread { notifyChanged(); if (currentSection == "advanced") showSection("advanced") }
        }.also { runCatching { it.start() } }
        // The docked preview IS the keyboard here — never raise the system IME.
        window.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        density = resources.displayMetrics.density
        val d = density

        // Transparent so the animated asterisk backdrop shows through on the home.
        contentHolder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22*d).toInt(), (20*d).toInt(), (22*d).toInt(), (18*d).toInt())
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true; addView(contentHolder)
        }
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        outer.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        outer.addView(buildPreviewDock(d))

        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(BG) }
        asteriskField = AsteriskField(this)
        root.addView(asteriskField, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(outer)
        rootFrame = root
        setContentView(root)

        // Edge-to-edge (mandatory from targetSdk 36 — see SystemBarInsets.kt).
        // Inset `outer`, NOT `root`: the black root and the animated asterisk
        // backdrop are meant to bleed under the status/nav bars, and only the
        // actual content column — the scrolling section list and the docked
        // preview keyboard — needs to sit clear of them. includeIme stays false
        // because this window suppresses the system IME outright (see the
        // SOFT_INPUT_STATE_ALWAYS_HIDDEN call above); asking for the IME inset
        // here would reserve space for a keyboard that never shows.
        outer.padForSystemBars()

        showHome()

        if (intent?.action == Intent.ACTION_VIEW) intent?.data?.let { importConfigFrom(it) }
        // First-run fly-through.
        if (!prefs.getBoolean("tutorial_seen", false)) root.post { showTutorial(false) }

        // P3.2 — platform predictive-back migration. This app stays on plain
        // android.app.Activity (not androidx ComponentActivity/AppCompatActivity —
        // switching base class is out of scope here), so the AndroidX
        // OnBackPressedDispatcher compatibility shim isn't available; the raw
        // platform android.window.OnBackInvokedCallback (API 33+) is the correct
        // idiomatic path for this class shape. Registered defensively behind an
        // SDK gate; onBackPressed() below remains the active path on API <33.
        //
        // As of the targetSdk-36 bump this callback is LIVE on API 33+: the
        // manifest now sets android:enableOnBackInvokedCallback="true" (it had
        // been left unset, defaulting to false at targetSdk 34, which is why
        // this registration used to be dormant). At targetSdk 36 predictive
        // back is on by default anyway — onBackPressed() is no longer called
        // and KEYCODE_BACK is not dispatched — so this is now the only thing
        // standing between a back gesture and the app closing out of a section.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback = android.window.OnBackInvokedCallback { performBackNavigation() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                backInvokedCallback!!
            )
        }
    }

    private var rootFrame: android.widget.FrameLayout? = null
    private var asteriskField: AsteriskField? = null
    private var billing: BillingManager? = null
    private var backInvokedCallback: android.window.OnBackInvokedCallback? = null

    override fun onResume() {
        super.onResume()
        // Setup state changes outside the app (granting permissions, switching IME),
        // so refresh ticks and re-render whatever's on screen.
        lastSetupSig = setupSig()
        when (currentSection) {
            null     -> showHome()
            "setup"  -> showSection("setup")
        }
        refreshPreview()
    }

    override fun onPause() { asteriskField?.stop(); super.onPause() }

    // The IME picker and overlay-permission prompts are dialogs that don't
    // trigger onResume, so the checklist ticks would go stale. Re-render when the
    // window regains focus, but only if a setup state actually changed (avoids
    // rebuild flicker on every focus event).
    private var lastSetupSig = ""
    private fun setupSig(): String =
        "${imeEnabled()}|${imeSelected()}|${AndroidSettings.canDrawOverlays(this)}|" +
        "${ShizukuMouseController.available() && ShizukuMouseController.hasPermission()}"
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val sig = setupSig()
        if (sig == lastSetupSig) return
        lastSetupSig = sig
        when (currentSection) {
            null    -> showHome()
            "setup" -> showSection("setup")
        }
    }

    /** Shared back-navigation logic: close the current section, or exit if
     *  already home. Invoked from both the legacy [onBackPressed] override
     *  (API <33) and the API 33+ platform callback registered in [onCreate],
     *  so the two paths can never drift apart.
     *
     *  The exit branch splits by SDK deliberately. Re-entering
     *  `super.onBackPressed()` from inside an OnBackInvokedCallback is the one
     *  thing the predictive-back migration guide tells you not to do — the
     *  legacy path is precisely what the callback replaced — so on API 33+ the
     *  finish is issued directly. `finishAfterTransition()` rather than bare
     *  `finish()` keeps the activity exit animation that
     *  `Activity.onBackPressed()` would have run. */
    @Suppress("DEPRECATION")
    private fun performBackNavigation() {
        if (currentSection != null) { showHome(); return }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) finishAfterTransition()
        else super.onBackPressed()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        performBackNavigation()
    }

    // ── navigation ───────────────────────────────────────────────────────────
    private fun showHome() {
        currentSection = null
        val d = density
        asteriskField?.apply { visibility = View.VISIBLE; start() }
        contentHolder.removeAllViews()
        contentHolder.scrollToTop()

        contentHolder.addView(logoMark(d, big = true))
        contentHolder.addView(TextView(this).apply {
            text = "Clackpad Config"; textSize = 24f; setTextColor(FG)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            letterSpacing = 0.08f; gravity = Gravity.CENTER
            setPadding(0, (10*d).toInt(), 0, (26*d).toInt())
        })
        // Until the keyboard is enabled & selected, surface the to-dos as an open
        // checklist; once done it disappears and lives only in Get Set up.
        if (!setupComplete()) contentHolder.addView(homeSetupCard(d))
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
        row.addView(iconView(s.icon, 26, FG, d).apply {
            (layoutParams as LinearLayout.LayoutParams).rightMargin = (18*d).toInt()
        })
        row.addView(TextView(this).apply {
            text = s.title; textSize = 18f; setTextColor(FG)
        })
        return row
    }

    private var keepScrollOnce = false
    /** Re-render the current section in place WITHOUT jumping back to the top
     *  (e.g. after picking a colour deep in the list). */
    private fun reRenderSection() { keepScrollOnce = true; currentSection?.let { showSection(it) } }

    private fun showSection(id: String) {
        currentSection = id
        val d = density
        asteriskField?.apply { stop(); visibility = View.GONE }
        val sv = contentHolder.parent as? ScrollView
        val savedY = if (keepScrollOnce) sv?.scrollY ?: 0 else 0
        contentHolder.removeAllViews()
        if (keepScrollOnce) sv?.post { sv.scrollTo(0, savedY) } else contentHolder.scrollToTop()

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
            "gifs"       -> buildGifs(d)
            "ai"         -> buildAi(d)
            "privacy"    -> buildPrivacy(d)
            "advanced"   -> buildAdvanced(d)
            "about"      -> buildAbout(d)
        }
        keepScrollOnce = false
        notifyChanged()
    }

    private fun add(v: View) = contentHolder.addView(v)
    private fun LinearLayout.scrollToTop() { (parent as? ScrollView)?.scrollTo(0, 0) }

    // ════════════════════════════════════════════════════════════════════════
    //  SECTION BUILDERS
    // ════════════════════════════════════════════════════════════════════════
    private fun buildSetup(d: Float) {
        add(TextView(this).apply {
            text = "The tactile split keyboard: metallic keycaps, a joystick and optical trackpad, glide typing, and on-device AI. Nothing you type ever leaves your phone."
            textSize = 14f; setTextColor(SUB); setPadding(0, (4*d).toInt(), 0, (8*d).toInt())
        })
        add(sectionHeader("Setup", d))
        setupRows(d).forEach { add(it) }
        add(statusLine(d))
        add(actionButton("↻  Replay the tour", d) { showTutorial(true) })

        add(sectionHeader("Make it yours", d))
        add(carSelect("Quick theme", "colorway", "black", listOf(
            Opt("black","Full Black", swatch = 0xFF161616.toInt()),
            Opt("silver","Silver", swatch = 0xFFC9C9C9.toInt()),
            Opt("violet","Violet", swatch = 0xFF8E7BFF.toInt()),
            Opt("forest","Forest", swatch = 0xFF3F7D56.toInt())
        ), d, "Appearance has more colours & keycap shapes; Keys & Layout adds rows and gestures; Trackpad tunes the cursor."))
    }

    // ── onboarding checklist (folded in from the old landing) ─────────────────
    private fun imeEnabled(): Boolean =
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .enabledInputMethodList.any { it.packageName == packageName }

    private fun imeSelected(): Boolean =
        (AndroidSettings.Secure.getString(contentResolver, AndroidSettings.Secure.DEFAULT_INPUT_METHOD) ?: "")
            .contains(packageName)

    /** Essentials done = keyboard enabled and selected. Overlay/pointer are optional. */
    private fun setupComplete(): Boolean = imeEnabled() && imeSelected()

    private fun setupRows(d: Float): List<View> = listOf(
        checklistRow("Enable Clackpad", imeEnabled(), d) {
            runCatching { startActivity(Intent(AndroidSettings.ACTION_INPUT_METHOD_SETTINGS)) }
        },
        checklistRow("Switch to Clackpad", imeSelected(), d) {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showInputMethodPicker()
        },
        checklistRow("Allow display over other apps (optional)", AndroidSettings.canDrawOverlays(this), d) {
            runCatching { startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        },
        checklistRow("Enable system pointer (Shizuku, optional)",
            ShizukuMouseController.available() && ShizukuMouseController.hasPermission(), d) {
            if (!ShizukuMouseController.available())
                toast("Install and start Shizuku first, then tap again. Cursor mode still works inside the text field without it.")
            else ShizukuMouseController.requestPermission()
        }
    )

    private fun statusLine(d: Float): View = TextView(this).apply {
        val ok = AndroidSettings.canDrawOverlays(this@SettingsActivity)
        val shizuku = ShizukuMouseController.available()
        val shizukuOk = shizuku && ShizukuMouseController.hasPermission()
        text = "Display-over-apps: " + (if (ok) "granted" else "not granted") +
            "    ·    Pointer: " + (if (shizukuOk) "ready" else if (shizuku) "installed" else "optional")
        textSize = 12f; setTextColor(SUB); setPadding(0, (8*d).toInt(), 0, (4*d).toInt())
    }

    /** A tappable checklist row whose tick reflects [done] (re-rendered onResume). */
    private fun checklistRow(label: String, done: Boolean, d: Float, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F0F16")); cornerRadius = 14*d
                setStroke((1*d).toInt(), Color.parseColor("#23202F"))
            }
            setPadding((16*d).toInt(), (15*d).toInt(), (16*d).toInt(), (15*d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8*d).toInt() }
            isClickable = true; setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = if (done) "☑" else "☐"; textSize = 20f
            setTextColor(if (done) ACCENT else Color.parseColor("#6E6790"))
            setPadding(0, 0, (14*d).toInt(), 0)
        })
        row.addView(TextView(this).apply {
            text = label; textSize = 15f; setTextColor(if (done) SUB else FG)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        return row
    }

    /** Open “Get set up” checklist shown on the home until the essentials are done. */
    private fun homeSetupCard(d: Float): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, (16*d).toInt())
        }
        box.addView(sectionHeader("Get set up", d))
        setupRows(d).take(3).forEach { box.addView(it) }
        return box
    }

    // ── first-run fly-through (folded in from the old landing) ────────────────
    private val tour = listOf(
        "Welcome to Clackpad" to "A split QWERTY built for thumbs. Feel every key with real, layered haptics.",
        "Glide to type" to "Swipe across letters to glide-type whole words. The on-device decoder figures out the rest.",
        "Joystick & trackpad" to "A precision joystick and an optical trackpad move the cursor, even a real pointer with Shizuku.",
        "On-device AI" to "On supported phones, rewrite and tone tools and smart complete run with Gemini Nano, fully on-device.",
        "Make it yours" to "Open any section to theme the keycaps, add rows and gestures, and feel it live in the docked preview."
    )

    private fun showTutorial(forceFromStart: Boolean) {
        val root = rootFrame ?: return
        val d = density
        val overlay = android.widget.FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#E6000000")); isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((26*d).toInt(), (26*d).toInt(), (26*d).toInt(), (26*d).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#15122A")); cornerRadius = 22*d
                setStroke((1*d).toInt(), ACCENT)
            }
        }
        val title = TextView(this).apply { textSize = 22f; setTextColor(FG); setTypeface(null, Typeface.BOLD) }
        val body = TextView(this).apply { textSize = 15f; setTextColor(SUB); setPadding(0, (12*d).toInt(), 0, (20*d).toInt()) }
        val dots = TextView(this).apply { textSize = 13f; setTextColor(ACCENT) }
        val next = Button(this).apply {
            text = "Next"; isAllCaps = false; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { setColor(Color.parseColor("#241F45")); cornerRadius = 14*d
                setStroke((1*d).toInt(), ACCENT) }
            setPadding((22*d).toInt(), (12*d).toInt(), (22*d).toInt(), (12*d).toInt())
        }
        card.addView(title); card.addView(body)
        val foot = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        foot.addView(dots, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        foot.addView(next)
        card.addView(foot)
        overlay.addView(card, android.widget.FrameLayout.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.86).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(overlay)

        var i = 0
        fun render() {
            title.text = tour[i].first; body.text = tour[i].second
            dots.text = "${i + 1} / ${tour.size}"
            next.text = if (i == tour.lastIndex) "Done" else "Next"
        }
        next.setOnClickListener {
            if (i == tour.lastIndex) { prefs.edit().putBoolean("tutorial_seen", true).apply(); root.removeView(overlay) }
            else { i++; render() }
        }
        render()
    }

    private fun buildKeys(d: Float) {
        add(floatSlider("Key Height", "key_h", 0.8f, 1.5f, 0.05f, 1.2f, d, "Makes all key rows taller"))
        add(intSlider("Fret Bar Height", "fret_h", 12, 80, 28, d, "Height of the separators between key rows"))

        // P4.2 — manual reduced-motion override. The OS-level Accessibility ▸
        // "Remove animations" setting is honoured automatically and needs no
        // toggle here (HorizKeebService watches it live); this is for people who
        // want the same effect without changing a system-wide setting.
        add(sectionHeader("Accessibility", d))
        add(boolCar("Reduce motion", "reduced_motion", false, d,
            "Stops board-lighting glow/shimmer, the trackball's colour cycle, the spacebar-adjacent CAPS/battery underglow pulse, the glide-typing trail, and the chin's rotating tips. The OS \"Remove animations\" accessibility setting does the same automatically — this is only needed if you want it without changing a system-wide setting."))
        // P7.4 — automatic trigger for the SAME reduced-motion path above, driven
        // by the OS's own Battery Saver state rather than a manual flip. On by
        // default (matches the spirit of Battery Saver itself); this toggle exists
        // purely for someone who wants full animations regardless of OS power state.
        add(boolCar("Auto-reduce motion in Battery Saver", "auto_battery_reduced_motion", true, d,
            "When Android's Battery Saver is on, automatically apply the same reduced-motion effect as above — no need to find and flip it yourself. Turn this off to keep full animations even while Battery Saver is on."))

        add(carSelect("Keyboard Layout", "layout", "qwerty", listOf(
            Opt("qwerty","QWERTY", seg = "QW"),
            Opt("qwertz","QWERTZ", seg = "QZ"),
            Opt("azerty","AZERTY", seg = "AZ"),
            Opt("dvorak","Dvorak", seg = "DV"),
            Opt("colemak","Colemak", seg = "CM")
        ), d, "The letter arrangement. QWERTZ (German/Central-Europe) swaps Y and Z; AZERTY (French) uses the A-Z-E-R-T-Y top row; Dvorak and Colemak are alternate layouts optimized for typing speed/comfort — note that on this keyboard's fixed 10/9/7 physical key grid, both are a close compaction of the real desktop layout rather than a perfect match (see docs/ARCHITECTURE_NOTES.md), so muscle memory carries over closely but not 100%."))

        add(carSelect("Action / Enter Key", "enter_action", "auto", listOf(
            Opt("auto","Auto", seg = "Auto"),
            Opt("search","Search", icon = "ic_search"),
            Opt("go","Go", seg = "Go"),
            Opt("send","Send", icon = "ic_send"),
            Opt("return","Return", seg = "⏎")
        ), d, "What the bottom-right key does and shows. Auto matches the field (a magnifier in search boxes, Send in chats, ⏎ in notes). Or force it to always Search, Go, Send, or Return."))

        add(sectionHeader("Extra Rows & Rails", d))
        add(rowsRailsCards(d))
        add(carSelect("Rail Edges", "rail_shape", "round", listOf(
            Opt("round","Rounded", icon = "ic_orb"),
            Opt("flat","Flat", icon = "ic_layout_linear")
        ), d, "When the side rails are on: keep the curved passport shoulders, or square them off for a flat-edged look."))

        add(sectionHeader("Alt Symbol Gesture", d))
        add(carSelect(null, "alt_gesture", "doubletap", listOf(
            Opt("doubletap","Double Tap", icon = "ic_tap"),
            Opt("swipe","Swipe / Flick", icon = "ic_swipe"),
            Opt("hold","Long Press", icon = "ic_hold"),
            Opt("off","Off", icon = "ic_power", danger = true)
        ), d, "Type a key's alt symbol without the alt key. Double-tap / Swipe leave long-press free for CAPS; choosing Long Press maps it to the alt symbol instead."))

        add(intSlider("Long-press hold (ms)", "longpress_ms", 150, 600, 300, d, "How long to hold a key before the long-press action fires."))
        add(intSlider("Double-tap window (ms)", "dbltap_ms", 150, 500, 300, d, "Max gap between two taps to count as a double-tap."))

        add(sectionHeader("Landscape Layout", d))
        add(carSelect(null, "land_layout", "console", listOf(
            Opt("console","Centre Console", icon = "ic_layout_console"),
            Opt("linear","Linear", icon = "ic_layout_linear")
        ), d, "“Centre Console” groups the trackpad, strip and clicks in the middle. “Linear” lays everything in one row."))
        add(floatSlider("Console width", "land_split", 0.7f, 1.3f, 0.05f, 1.0f, d,
            "Narrower console gives the two key halves more room; wider gives the trackpad more. Rotate to landscape to feel it."))

        add(sectionHeader("One-handed", d))
        add(carSelect(null, "one_hand_side", "right", listOf(
            Opt("left","Rail on Left", icon = "ic_hand_left"),
            Opt("right","Rail on Right", icon = "ic_hand_right")
        ), d, "Turn it on from the keyboard's one-handed icon; the rail shifts keys toward your thumb. Tap to cycle 2×/3×/4×, long-press to flip."))

        // P8 — floating keyboard. NOTE this needs NO permission at all (it is a
        // child view inside the IME's own window, not a system overlay), so the
        // setup checklist's "Allow display over other apps" row is deliberately
        // left alone — relabelling it here would be actively misleading.
        add(sectionHeader("Floating keyboard", d))
        add(boolCar("Floating keyboard", "float_mode", false, d,
            "Shows the vertical keyboard in a small window you can drag anywhere on the screen — in both portrait and landscape. " +
            "Drag the bar at the top of the keyboard to move it; tap the chevron on that bar to dock it again. " +
            "One-handed mode pauses while floating. Unavailable while TalkBack or the simple recovery keyboard is on. " +
            "Takes effect the next time the keyboard opens."))
        // float_preset is a STRING pref ("0"/"1"/"2") because carSelect reads and
        // writes String prefs; two prefs for one value would be worse than the
        // toIntOrNull() parse on the service side.
        add(carSelect(null, "float_preset", "2", listOf(
            Opt("0","Small", seg = "S"),
            Opt("1","Medium", seg = "M"),
            Opt("2","Large", seg = "L")
        ), d, "How wide the floating keyboard is. Large matches the normal docked key size."))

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
        add(hint("Letter keys only: the cap silhouette and bevel. Watch it live below.", d))
        add(keyShapeCards(d))

        add(carSelect("Horizontal Swipe", "swipe_across", "glide", listOf(
            Opt("glide","Glide-type", icon = "ic_swipe"),
            Opt("delete","Wipe to delete", icon = "ic_eraser"),
            Opt("off","Off", icon = "ic_power", danger = true)
        ), d, "What a sideways swipe across the keys does. Glide-type spells whole words (with the trail); Wipe-to-delete erases as you drag. They can't both be on."))

        add(sectionHeader("Glide Trail", d))
        add(carSelect(null, "glide_color", "", listOf(
            Opt("","Match glow", swatch = ACCENT),
            Opt("#FF5CA2","Pink", swatch = 0xFFFF5CA2.toInt()),
            Opt("#3DA5FF","Blue", swatch = 0xFF3DA5FF.toInt()),
            Opt("#43A047","Green", swatch = 0xFF43A047.toInt()),
            Opt("#F9A825","Gold", swatch = 0xFFF9A825.toInt())
        ), d, "Colour of the swipe/glide trail. Tap the eyedropper for any colour.", caseInsensitive = true, picker = true))
        add(floatSlider("Trail length", "glide_len", 0.4f, 2.0f, 0.1f, 1.0f, d, null,
            R.drawable.ic_comet, R.drawable.ic_ribbon))

        add(sectionHeader("Quick-pull Reveal", d))
        add(carSelect(null, "quick_pull_fx", "fog", listOf(
            Opt("fog", "Fog", swatch = 0xFFD8D4EE.toInt()),
            Opt("glow", "Glow", swatch = 0xFFFFFFFF.toInt()),
            Opt("material", "Material", swatch = 0xFF8E7BFF.toInt())
        ), d, "Hold a toolbar icon and pull down to flip through its recent items. " +
            "Fog mists the keys in the key colour, Glow is always white, and Material " +
            "grows a disc of the keycap colour from the centre of the keyboard."))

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
        ), d, "Colour of letters, numbers and symbols printed on the keycaps.", caseInsensitive = true, picker = true))
        add(floatSlider("Glyph brightness", "glyph_bright", 0.3f, 1.0f, 0.05f, 1.0f, d, "Dim or brighten the printed glyphs."))
        add(carSelect("Glyph effect", "primary_effect", "none", listOf(
            Opt("none","None", seg = "Off"),
            Opt("glow","Glow", seg = "Glow"),
            Opt("gradient","Gradient", seg = "Grad"),
            Opt("shimmer","Shimmer", seg = "Shine"),
            Opt("shift","Colour Shift", seg = "Shift")
        ), d, "A finish on the printed letters: Glow halo, two-tone Gradient, moving Shimmer, or a slow rainbow Colour-Shift (uses the glow colour)."))
        add(boolCar("Ambient-light brightness", "ambient_glyph", false, d,
            "Auto-adjusts glyph brightness from the light sensor: softer in the dark, brighter in daylight."))
        add(boolCar("Icons glow on tap", "icon_glow", true, d,
            "Function-row icons stay dull and glow white when tapped or active, instead of turning violet."))

        add(sectionHeader("Trackpad Row Order", d))
        add(hint("Tap one icon, then another, to swap their places on the row. The cursor pad stays centred; ctrl and alt keep the edge.", d))
        add(stripOrderEditor(d))

        add(sectionHeader("Alt Symbol Glyphs", d))
        add(carSelect(null, "alt_color", "", listOf(
            Opt("","Follow Glow", swatch = 0xFF8E7BFF.toInt()),
            Opt("#f2f2f2","White", swatch = 0xFFF2F2F2.toInt()),
            Opt("#FFA43D","Amber", swatch = 0xFFFFA43D.toInt()),
            Opt("#36C58F","Green", swatch = 0xFF36C58F.toInt()),
            Opt("#FF7AB6","Pink", swatch = 0xFFFF7AB6.toInt())
        ), d, "Colour of the small alternate symbols in the keycap corners.", caseInsensitive = true, picker = true))
        add(carSelect("Alt glyph effect", "alt_effect", "none", listOf(
            Opt("none","None", seg = "Off"),
            Opt("glow","Glow", seg = "Glow"),
            Opt("gradient","Gradient", seg = "Grad"),
            Opt("shimmer","Shimmer", seg = "Shine"),
            Opt("shift","Colour Shift", seg = "Shift")
        ), d, "The same finishes, applied to the alt corner symbols."))

        add(sectionHeader("Glow / Accent Colour", d))
        add(carSelect(null, "glow_color", "#8E7BFF", listOf(
            Opt("#8E7BFF","Violet", swatch = 0xFF8E7BFF.toInt()),
            Opt("#5AA0FF","Blue", swatch = 0xFF5AA0FF.toInt()),
            Opt("#36C58F","Green", swatch = 0xFF36C58F.toInt()),
            Opt("#FF7AB6","Pink", swatch = 0xFFFF7AB6.toInt()),
            Opt("#FFA43D","Amber", swatch = 0xFFFFA43D.toInt())
        ), d, "Secondary colour for suggestions, the trackball orb, highlights and glows.", caseInsensitive = true, picker = true))

        add(boolCar("Suggestion row", "sugg_row", true, d,
            "Off removes the word/emoji strip entirely; the keyboard gets shorter. Emoji and symbols stay reachable from the tools panel and the emoji key."))
        add(floatSlider("Suggestion size", "sugg_size", 0.8f, 1.6f, 0.05f, 1.0f, d, "Scales the magnified word/emoji strip."))

        add(sectionHeader("CAPS-lock Light", d))
        add(boolCar("Show CAPS indicator", "caps_bar", true, d, "A soft-plastic LED tab under the spacebar that glows when caps-lock is on."))
        add(carSelect("Light shows", "caps_mode", "caps", listOf(
            Opt("caps","Caps lock", seg = "Caps"),
            Opt("battery","Battery", seg = "Batt")
        ), d, "Battery keeps the light on as a lamp: green when healthy, amber when middling, red when low; it pulses while charging."))
        add(carSelect(null, "caps_color", "#3DA5FF", listOf(
            Opt("#3DA5FF","Blue", swatch = 0xFF3DA5FF.toInt()),
            Opt("#54E0B0","Green", swatch = 0xFF54E0B0.toInt()),
            Opt("#FF6B7A","Red", swatch = 0xFFFF6B7A.toInt()),
            Opt("#FFFFFF","White", swatch = 0xFFFFFFFF.toInt())
        ), d, "Colour the CAPS light glows.", caseInsensitive = true, picker = true))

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
        add(carSelect("Chin skin", "chin_bg", "", listOf(
            Opt("","Default",    swatch = 0xFF0D0D10.toInt()),
            Opt("leather","Leather", swatch = 0xFF2A1C14.toInt()),
            Opt("carbon","Carbon",   swatch = 0xFF1E1E22.toInt()),
            Opt("marble","Marble",   swatch = 0xFFE8E8EC.toInt()),
            Opt("wood","Wood",       swatch = 0xFFB0703A.toInt()),
            Opt("metal","Metal",     swatch = 0xFF3D4046.toInt()),
            Opt("glass","Glass",     swatch = 0xFFCFCFD4.toInt()),
            Opt("fret","Fret-match", swatch = 0xFFB0B0B0.toInt())
        ), d, "Real textures behind the engraved chin text (leather, carbon fibre, marble, wood, brushed metal, or etched glass), bottom-aligned and fit to the chin. Or match your fret colour, or tap the eyedropper for any solid colour. Watch it live below.", picker = true))
        add(actionButton("Use a custom image…", d) { pickChinImage() })
        if ((prefs.getString("chin_bg", "") ?: "").startsWith("url(")) {
            add(actionButton("Clear chin image", d) {
                prefs.edit().putString("chin_bg", "").apply(); notifyChanged(); reRenderSection()
            })
        }
        add(intSlider("Chin height", "chin_h", 36, 120, 64, d, null))

        add(sectionHeader("Chin Decoration", d))
        add(hint("Tap an emoji to drop it on the chin, then arrange it right in the preview below: drag to move, drag the violet corner handle to resize & rotate, tap × to remove.", d))
        add(stickerPalette(d))
        add(actionButton("Clear all stickers", d) {
            prefs.edit().putString("chin_stickers", "[]").apply(); notifyChanged()
        })
    }

    private val STICKER_EMOJI = listOf(
        "⭐","🔥","💜","✨","🌙","☀️","🌈","❤️","😎","👑","🎮","🎧","☕","🌸","🍀",
        "⚡","💎","🚀","🦄","🎯","🏁","🎲","🐱","🐶","🌵","🍕","🎸","📎","✅","💯")

    private fun addSticker(emoji: String) {
        val arr = runCatching { org.json.JSONArray(prefs.getString("chin_stickers", "[]")) }
            .getOrDefault(org.json.JSONArray())
        arr.put(org.json.JSONObject().put("e", emoji).put("x", 0.5).put("y", 0.5).put("s", 1.0).put("r", 0))
        prefs.edit().putString("chin_stickers", arr.toString()).apply()
        notifyChanged()
    }

    /** The learned store is scoped: {_offApps:[…], "<lang>":{word:count},
     *  "<lang>@<pkg>":{word:count}}. Word buckets are the keys that aren't
     *  metadata; language-wide buckets are the ones without an @. */
    private fun vernacularStore(): org.json.JSONObject =
        runCatching { org.json.JSONObject(prefs.getString("learned_words", "{}") ?: "{}") }
            .getOrDefault(org.json.JSONObject())

    /** Distinct learned words across all language buckets, summed counts. */
    private fun vernacularWords(store: org.json.JSONObject): Map<String, Int> {
        val out = HashMap<String, Int>()
        for (key in store.keys()) {
            if (key.startsWith("_") || key.contains("@")) continue
            val bucket = store.optJSONObject(key) ?: continue
            for (w in bucket.keys()) out[w] = (out[w] ?: 0) + bucket.optInt(w, 0)
        }
        return out
    }

    /** Layer 2's `_pairs` bucket (`{"<lang>"|"<lang>@<pkg>": {"prev word": count}}`,
     *  see keyboard.html's vernFlush/pairBucket) is a SEPARATE store from the
     *  flat word buckets `vernacularWordList`'s per-word forget purges — so
     *  forgetting "ex" out of the word buckets left "my ex" alive in `_pairs`,
     *  still leading suggestions and still protected from proofread rewrite.
     *  Removes every pair key where either half equals [w] from every
     *  language/app pair bucket. Mutates [store] in place; caller persists. */
    private fun purgeWordFromPairs(store: org.json.JSONObject, w: String) {
        val pairs = store.optJSONObject("_pairs") ?: return
        for (key in pairs.keys().asSequence().toList()) {
            val bucket = pairs.optJSONObject(key) ?: continue
            for (pairKey in bucket.keys().asSequence().toList()) {
                val sp = pairKey.indexOf(' ')
                if (sp < 1 || sp != pairKey.lastIndexOf(' ')) continue   // not a well-formed "a b" key
                val a = pairKey.substring(0, sp)
                val b = pairKey.substring(sp + 1)
                if (a == w || b == w) bucket.remove(pairKey)
            }
        }
    }

    /** Learned-vernacular chips, strongest first; tapping one forgets it from
     *  every language and app bucket (6e), AND from every layer-2 pair it
     *  appears in (purgeWordFromPairs) — otherwise the pair layer would keep
     *  suggesting/protecting a word the user just asked to forget. */
    private fun vernacularWordList(d: Float): View {
        val store = vernacularStore()
        val words = vernacularWords(store)
        if (words.isEmpty()) {
            return TextView(this).apply {
                text = "Nothing learned yet — just keep typing the way you talk."
                setTextColor(Color.parseColor("#8a84a8")); textSize = 13f
                setPadding((4*d).toInt(), (6*d).toInt(), (4*d).toInt(), (10*d).toInt())
            }
        }
        val top = words.entries.sortedByDescending { it.value }.take(60).map { it.key }
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            setPadding(0, (6*d).toInt(), 0, (10*d).toInt()) }
        top.forEach { w ->
            row.addView(TextView(this).apply {
                text = "$w  ×"; textSize = 14f; setTextColor(FG); isClickable = true
                setBackgroundColor(CARD)
                setPadding((12*d).toInt(), (8*d).toInt(), (12*d).toInt(), (8*d).toInt())
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.rightMargin = (8*d).toInt(); layoutParams = lp
                setOnClickListener {
                    for (key in store.keys().asSequence().toList()) {
                        if (key.startsWith("_")) continue
                        store.optJSONObject(key)?.remove(w)
                    }
                    purgeWordFromPairs(store, w)
                    prefs.edit().putString("learned_words", store.toString()).apply()
                    notifyChanged(); reRenderSection()
                }
            })
        }
        scroller.addView(row)
        return scroller
    }

    /** Horizontal emoji palette; tapping one drops it onto the chin (centred). */
    private fun stickerPalette(d: Float): View {
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            setPadding(0, (8*d).toInt(), 0, (4*d).toInt()) }
        STICKER_EMOJI.forEach { e ->
            row.addView(TextView(this).apply {
                text = e; textSize = 26f; gravity = Gravity.CENTER; isClickable = true
                setPadding((12*d).toInt(), (8*d).toInt(), (12*d).toInt(), (8*d).toInt())
                setOnClickListener { addSticker(e) }
            })
        }
        scroller.addView(row)
        return scroller
    }

    private fun buildTrackpad(d: Float) {
        add(sectionHeader("Cursor Control", d))
        add(carSelect(null, "port_cursor", "pad", listOf(
            Opt("pad","Optical Pad", icon = "ic_mouse"),
            Opt("orb","Trackball Orb", icon = "ic_orb"),
            Opt("joystick","Joystick", icon = "ic_joystick"),
            Opt("off","Off", icon = "ic_power", danger = true)
        ), d, "Drag to move the text cursor. Pad/Orb track your finger; Joystick is an analog stick: deflect to steer the caret, faster the further you push. “Off” hides the portrait control.",
            onPick = { reRenderSection() }))   // swap the colour picker to match the device

        add(sectionHeader("Precision Bloom", d))
        add(carSelect(null, "pad_bloom", "keyboard", listOf(
            Opt("keyboard","Whole Keyboard", icon = "ic_keys"),
            Opt("pad","Gridlined Pad", icon = "ic_trackpad")
        ), d, "When you engage the cursor: bloom a dot grid across the whole keyboard, or enlarge the pad with gridlines and keep the bloom inside it."))

        // Vertical breathing room around the trackpad/function row (pushes the keys
        // down so the pad sits in a calmer band). 0 = flush, as before.
        add(sectionHeader("Trackpad Row Spacing", d))
        add(intSlider("Space above the row", "pad_gap_top", 0, 120, 0, d,
            "Adds room between the suggestion strip and the trackpad row."))
        add(intSlider("Space below the row", "pad_gap_bottom", 0, 120, 0, d,
            "Adds room between the trackpad row and the top key row."))

        add(sectionHeader("Click Buttons", d))
        add(carSelect(null, "tp_click_mode", "", listOf(
            Opt("", "Ask when needed"),
            Opt("mouse", "Mouse clicks", icon = "ic_mouse"),
            Opt("shortcuts", "Copy / Paste", icon = "ic_keys")
        ), d, "The landscape trackpad's click buttons inject real mouse clicks only while Shizuku runs. " +
            "Without it they'd do nothing, so the keyboard offers once to turn them into Copy/Paste — " +
            "or pick a mode here."))

        add(sectionHeader("Two-finger Gestures", d))
        add(boolCar("Two-finger swipe actions", "multi_gestures", true, d,
            "Swipe with TWO fingers anywhere on the keys: up/down adjusts media volume, left/right jumps the caret a whole word."))

        val cursorKind = prefs.getString("port_cursor", "pad") ?: "pad"
        if (cursorKind != "off") {
            val isOrb = cursorKind == "orb"
            val isJoy = cursorKind == "joystick"

            // How the cursor responds to a drag.
            add(sectionHeader("Cursor Feel", d))
            add(floatSlider("Sensitivity", "pad_sens", 0.4f, 2.2f, 0.1f, 1.0f, d,
                if (isJoy) "How fast the caret travels at full stick deflection."
                else "How far the text cursor travels per drag. Higher = faster, less finger movement."))
            if (!isJoy) add(floatSlider("Acceleration", "pad_accel", 0.0f, 1.0f, 0.1f, 0.5f, d,
                "Extra speed-up for fast flicks. 0 = linear (every drag scales the same); higher ramps quick swipes further while keeping slow nudges precise."))
            if (!isJoy) add(boolCar("Select gestures", "pad_select_gestures", true, d,
                "Double-tap-then-drag selects text (like click-and-drag). Double-tap selects the word; triple-tap acts like a right-click / long-press."))

            // P5.1 — trackpad editing-mode overlay: select/delete word·line·paragraph,
            // granular cursor jumps, clipboard preview. Long-pressing the pad always
            // opens it; this toggle just controls the small discoverability badge on
            // the pad itself (on by default).
            add(boolCar("Edit-mode badge", "edit_icon", true, d,
                "Shows a small badge on the cursor pad that opens the text-editing overlay (select word/line/paragraph, delete word/line, jump by word/line/doc, clipboard preview). You can always open it by long-pressing the pad, badge on or off."))

            // The joystick is a metal stick — no colour/ring picker.
            if (isJoy) return
            if (isOrb) add(boolCar("Lively trackball colour", "trackball_lively", false, d,
                "Continuously cycles the trackball hue instead of a static colour."))
            val noun = if (isOrb) "Trackball" else "Optical Pad"
            add(sectionHeader("$noun Colour & Bezel", d))
            add(hint("Swipe LEFT/RIGHT to change the ${if (isOrb) "ball" else "pad"} colour, UP/DOWN to change the bezel. The centred one is your pick.", d))
            add(cursorPlusPicker(isOrb, d))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
                setPadding(0, (8*d).toInt(), 0, 0) }
            row.addView(actionButton("Custom colour", d) {
                val initC = runCatching { Color.parseColor(prefs.getString("cursor_color", "#8E7BFF")) }.getOrDefault(ACCENT)
                ColorPickerDialog.show(this, initC) { c ->
                    prefs.edit().putString("cursor_color", String.format("#%06X", 0xFFFFFF and c)).apply()
                    notifyChanged(); reRenderSection() }
            }.apply { (layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; rightMargin = (6*d).toInt() } })
            row.addView(actionButton("⭕ Custom bezel", d) {
                val initC = runCatching { Color.parseColor(prefs.getString("cursor_ring", "#C9C9C9")) }.getOrDefault(0xFFC9C9C9.toInt())
                ColorPickerDialog.show(this, initC) { c ->
                    prefs.edit().putString("cursor_ring", String.format("#%06X", 0xFFFFFF and c)).apply()
                    notifyChanged(); reRenderSection() }
            }.apply { (layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; leftMargin = (6*d).toInt() } })
            add(row)
        }
    }

    /**
     * The plus picker: device in the centre, colour neighbours on the horizontal
     * arm, bezel neighbours on the vertical arm. A drag locks to ONE axis — swipe
     * horizontally to step the colour, vertically to step the bezel (coverflow
     * falloff toward the arms). Updates in place; no scroll jump.
     */
    private fun cursorPlusPicker(isOrb: Boolean, d: Float): View {
        val colours = if (isOrb)
            listOf("#8E7BFF" to "Violet", "#6e6e6e" to "Graphite", "#E53935" to "Red",
                "#1E88E5" to "Blue", "#43A047" to "Green", "#F9A825" to "Gold",
                "marble:pearl" to "Pearl", "marble:onyx" to "Onyx")
        else
            listOf("#1c1c1c" to "Black", "#3a3a3a" to "Dark Grey", "#C9C9C9" to "Silver",
                "#1E88E5" to "Blue", "#43A047" to "Green", "#8E7BFF" to "Violet", "#D4AF37" to "Gold")
        val rings = listOf("#C9C9C9" to "Silver", "#D4AF37" to "Gold", "#E8B4B8" to "Rose",
            "#4A6FA5" to "Cobalt", "#43A047" to "Forest", "#8E7BFF" to "Violet")
        fun wrap(i: Int, n: Int) = ((i % n) + n) % n
        var ci = colours.indexOfFirst { it.first.equals(prefs.getString("cursor_color", "") ?: "", true) }.let { if (it < 0) 0 else it }
        var ri = rings.indexOfFirst { it.first.equals(prefs.getString("cursor_ring", "") ?: "", true) }.let { if (it < 0) 0 else it }

        val stageH = (250*d).toInt()
        val stage = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, stageH)
        }
        // persistent inner container that translates continuously with the finger
        val cross = android.widget.FrameLayout(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        stage.addView(cross)
        val label = TextView(this).apply {
            textSize = 13f; gravity = Gravity.CENTER; setTextColor(ACCENT)
        }

        val hx = 76*d; val vy = 68*d
        val baseDp = 76
        fun ringColAt(off: Int) = runCatching { Color.parseColor(rings[wrap(ri+off, rings.size)].first) }.getOrDefault(0xFFC9C9C9.toInt())
        // Every cell is built at the SAME base size; coverflow magnification is pure
        // scale by distance from centre, so it's identical on both axes and grows
        // smoothly as a pad slides toward the middle.
        data class Cell(val holder: android.widget.FrameLayout, val glow: View, val baseX: Float, val baseY: Float)
        val cells = ArrayList<Cell>()
        var curDx = 0f; var curDy = 0f   // live drag offset along the active axis
        fun cell(colourVal: String, ringCol: Int?, baseX: Float, baseY: Float) {
            val sz = (baseDp*d).toInt(); val pad = (28*d).toInt()
            val holder = android.widget.FrameLayout(this).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(sz+pad, sz+pad, Gravity.CENTER)
            }
            val glow = View(this).apply {
                val gc = runCatching { Color.parseColor(if (colourVal.startsWith("#")) colourVal else "#8E7BFF") }.getOrDefault(ACCENT)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL
                    gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = sz*0.9f
                    colors = intArrayOf((gc and 0x00FFFFFF) or 0x99000000.toInt(), Color.TRANSPARENT) }
                layoutParams = android.widget.FrameLayout.LayoutParams(sz+pad, sz+pad, Gravity.CENTER)
                alpha = 0f
            }
            holder.addView(glow)
            holder.addView(cursorDeviceMini(isOrb, colourVal, ringCol, sz, false, d).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(sz, sz, Gravity.CENTER)
            })
            cross.addView(holder)
            cells.add(Cell(holder, glow, baseX, baseY))
        }
        // Position + scale every cell from a live drag offset (dx,dy). Distance from
        // the centre drives a smooth coverflow falloff (1.0 at centre → ~0.42 at the
        // arm tips); the most-centred pad glows and sits on top.
        fun layout(dx: Float, dy: Float) {
            cells.forEach { c ->
                val sx = c.baseX + dx; val sy = c.baseY + dy
                val step = if (Math.abs(c.baseY) > Math.abs(c.baseX) || (c.baseX == 0f && c.baseY != 0f)) vy else hx
                val u = (Math.hypot(sx.toDouble(), sy.toDouble()).toFloat() / step).coerceIn(0f, 2.4f)
                val s = (1f - 0.30f*u).coerceAtLeast(0.42f)
                c.holder.translationX = sx; c.holder.translationY = sy
                c.holder.scaleX = s; c.holder.scaleY = s
                c.holder.elevation = 20f * s
                c.glow.alpha = (1f - u/0.55f).coerceIn(0f, 1f)
            }
        }
        fun rebuild() {
            cross.removeAllViews(); cells.clear()
            val curColour = colours[ci].first; val curRing = ringColAt(0)
            cell(curColour, ringColAt(-2), 0f, -2*vy); cell(curColour, ringColAt(-1), 0f, -vy)
            cell(curColour, ringColAt(2),  0f,  2*vy); cell(curColour, ringColAt(1),  0f,  vy)
            cell(colours[wrap(ci-2, colours.size)].first, curRing, -2*hx, 0f)
            cell(colours[wrap(ci-1, colours.size)].first, curRing, -hx, 0f)
            cell(colours[wrap(ci+1, colours.size)].first, curRing,  hx, 0f)
            cell(colours[wrap(ci+2, colours.size)].first, curRing,  2*hx, 0f)
            cell(curColour, curRing, 0f, 0f)   // centre last (drawn on top)
            label.text = "${colours[ci].second}  ·  ${rings[ri].second} bezel"
            layout(curDx, curDy)
        }
        fun commit() {
            prefs.edit().putString("cursor_color", colours[ci].first)
                .putString("cursor_ring", rings[ri].first).apply()
            notifyChanged()
        }
        rebuild()

        val slop = 7*d; val stepX = hx; val stepY = vy
        var downX = 0f; var downY = 0f; var axis = 0   // 0 none, 1 horiz, 2 vert
        var settle: android.animation.ValueAnimator? = null
        stage.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; axis = 0; curDx = 0f; curDy = 0f
                    settle?.cancel(); v.parent?.requestDisallowInterceptTouchEvent(true); true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (axis == 0) {
                        val adx = Math.abs(e.x - downX); val ady = Math.abs(e.y - downY)
                        if (adx > slop || ady > slop) { axis = if (adx >= ady) 1 else 2; downX = e.x; downY = e.y }
                    }
                    var changed = false
                    if (axis == 1) {
                        var dx = e.x - downX
                        while (dx >= stepX) { ci = wrap(ci-1, colours.size); downX += stepX; dx -= stepX; changed = true }
                        while (dx <= -stepX) { ci = wrap(ci+1, colours.size); downX -= stepX; dx += stepX; changed = true }
                        curDx = dx; curDy = 0f
                        if (changed) { rebuild(); commit() } else layout(curDx, curDy)
                    } else if (axis == 2) {
                        var dy = e.y - downY
                        while (dy >= stepY) { ri = wrap(ri-1, rings.size); downY += stepY; dy -= stepY; changed = true }
                        while (dy <= -stepY) { ri = wrap(ri+1, rings.size); downY -= stepY; dy += stepY; changed = true }
                        curDy = dy; curDx = 0f
                        if (changed) { rebuild(); commit() } else layout(curDx, curDy)
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    axis = 0
                    // glide the residual offset back to the nearest pad (coverflow settle)
                    val fromX = curDx; val fromY = curDy
                    settle = android.animation.ValueAnimator.ofFloat(1f, 0f).apply {
                        duration = 190; interpolator = android.view.animation.DecelerateInterpolator()
                        addUpdateListener { a -> val t = a.animatedValue as Float; curDx = fromX*t; curDy = fromY*t; layout(curDx, curDy) }
                        start()
                    }
                    commit(); true
                }
                else -> true
            }
        }

        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(stage)
        wrap.addView(label, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (4*d).toInt() })
        return wrap
    }

    /**
     * A horizontal coverflow strip of cursor previews (orb or pad). Scroll it —
     * the centred tile magnifies and becomes the pick; the last tile is an
     * eyedropper for any custom colour. Used for both the cursor colour and the
     * bezel colour (ring=true renders the device in a neutral colour with the
     * bezel) — the internal `ring` naming stays as-is (matches the `cursor_ring`
     * pref key), only the user-facing "bezel" term changed.
     */
    private fun cursorCoverflow(isOrb: Boolean, ring: Boolean, d: Float): View {
        val colours = if (isOrb)
            listOf("#8E7BFF" to "Violet", "#6e6e6e" to "Graphite", "#E53935" to "Red",
                "#1E88E5" to "Blue", "#43A047" to "Green", "#F9A825" to "Gold",
                "marble:pearl" to "Pearl", "marble:onyx" to "Onyx")
        else
            listOf("#1c1c1c" to "Black", "#3a3a3a" to "Dark Grey", "#C9C9C9" to "Silver",
                "#1E88E5" to "Blue", "#43A047" to "Green", "#8E7BFF" to "Violet", "#D4AF37" to "Gold")
        val rings = listOf("#C9C9C9" to "Silver", "#D4AF37" to "Gold", "#E8B4B8" to "Rose",
            "#4A6FA5" to "Cobalt", "#43A047" to "Forest", "#8E7BFF" to "Violet")
        val list = if (ring) rings else colours
        val key = if (ring) "cursor_ring" else "cursor_color"
        val cur = prefs.getString(key, "") ?: ""

        val items = list.map { Triple(it.first, it.second, false) } + Triple("__pick__", "Custom", true)
        var sel = list.indexOfFirst { it.first.equals(cur, true) }
        if (sel < 0) sel = if (cur.isNotEmpty()) items.size - 1 else 0   // custom value → eyedropper tile

        return coverflowStrip(items, sel,
            render = { value, sizePx, custom ->
                if (ring) cursorDeviceMini(isOrb, "#8c8c94",
                    if (custom) (runCatching { Color.parseColor(cur) }.getOrDefault(ACCENT)) else Color.parseColor(value),
                    sizePx, custom, d)
                else cursorDeviceMini(isOrb,
                    if (custom && cur.isNotEmpty()) cur else value, null, sizePx, custom, d)
            },
            onPick = { v -> prefs.edit().putString(key, v).apply(); notifyChanged() },
            onCustom = {
                val initC = runCatching { Color.parseColor(if (cur.isNotEmpty()) cur else if (ring) "#C9C9C9" else "#8E7BFF") }
                    .getOrDefault(ACCENT)
                ColorPickerDialog.show(this, initC) { c ->
                    prefs.edit().putString(key, String.format("#%06X", 0xFFFFFF and c)).apply()
                    notifyChanged(); reRenderSection()
                }
            }, d = d)
    }

    /** One cursor preview: an orb (or perspective pad) in [colourVal]; if
     *  [ringColor] is non-null it gets a soft oval ring (never a box). */
    private fun cursorDeviceMini(isOrb: Boolean, colourVal: String, ringColor: Int?, sizePx: Int,
                                 custom: Boolean, d: Float): View {
        val fr = android.widget.FrameLayout(this)
        if (isOrb) {
            // A glossy ball that (nearly) fills the tile, wrapped by a THIN chrome rim
            // hugging its edge — proportioned like the real trackball, not a big hoop
            // around a small dot. The ball always shows its own colour (even with a ring).
            val base = runCatching { Color.parseColor(if (colourVal.startsWith("#")) colourVal else "#8E7BFF") }.getOrDefault(ACCENT)
            val ringW = (sizePx * 0.055f).toInt().coerceAtLeast((1.5f*d).toInt())
            val ballInset = if (ringColor != null) (ringW * 2.1f).toInt() else 0
            fr.addView(View(this).apply {
                background = orbDrawable(if (custom && !colourVal.startsWith("#")) "__pick__" else colourVal, base, false, d)
                layoutParams = android.widget.FrameLayout.LayoutParams(sizePx - ballInset*2, sizePx - ballInset*2, Gravity.CENTER)
            })
            if (ringColor != null) fr.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT); setStroke(ringW, ringColor) }
                layoutParams = android.widget.FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER)
            })
        } else {
            // Straight-on (orthogonal) flat pad; the ring is a rounded-rect FRAME
            // drawn by the same drawable — never a circle.
            val tint = runCatching { Color.parseColor(if (colourVal.startsWith("#")) colourVal else "#C9C9C9") }.getOrDefault(0xFFC9C9C9.toInt())
            fr.addView(View(this).apply {
                background = PerspectivePad(tint, d, ringColor)
                layoutParams = android.widget.FrameLayout.LayoutParams(sizePx, (sizePx*0.86f).toInt(), Gravity.CENTER)
            })
        }
        if (custom) fr.addView(iconView("ic_dropper", 18, Color.WHITE, d).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams((18*d).toInt(), (18*d).toInt(), Gravity.CENTER)
        })
        return fr
    }

    /** Generic horizontal coverflow: centre tile magnifies; settling on a tile
     *  selects it; tapping a custom tile fires [onCustom]. */
    private fun coverflowStrip(items: List<Triple<String, String, Boolean>>, selIndex: Int,
                               render: (String, Int, Boolean) -> View,
                               onPick: (String) -> Unit, onCustom: () -> Unit, d: Float): View {
        val slot = (88*d).toInt(); val base = (58*d).toInt(); val cellH = (94*d).toInt()
        val hsv = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
        }
        val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val side = (resources.displayMetrics.widthPixels / 2 - slot / 2).coerceAtLeast(0)
        fun spacer() = View(this).apply { layoutParams = LinearLayout.LayoutParams(side, 1) }
        rowv.addView(spacer())
        val cells = ArrayList<LinearLayout>()
        items.forEachIndexed { i, (value, label, custom) ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; isClickable = true
                layoutParams = LinearLayout.LayoutParams(slot, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            cell.addView(android.widget.FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(slot, cellH)
                addView(render(value, base, custom),
                    android.widget.FrameLayout.LayoutParams(base, base, Gravity.CENTER))
            })
            cell.addView(TextView(this).apply {
                text = label; textSize = 12f; gravity = Gravity.CENTER; setTextColor(SUB)
                setPadding(0, (2*d).toInt(), 0, 0)
            })
            cell.setOnClickListener {
                centerCell(hsv, cell)
                if (custom) onCustom() else onPick(value)
            }
            cells.add(cell); rowv.addView(cell)
        }
        rowv.addView(spacer())
        hsv.addView(rowv)

        fun applyMag() {
            val center = hsv.scrollX + hsv.width / 2f
            val r = slot * 1.7f
            cells.forEach { c ->
                val cc = c.left + c.width / 2f
                val f = (1f - Math.abs(cc - center) / r).coerceIn(0f, 1f)
                val s = 0.62f + 0.55f * f * f
                c.scaleX = s; c.scaleY = s; c.alpha = 0.45f + 0.55f * f
                (c.getChildAt(1) as? TextView)?.setTextColor(if (f > 0.86f) ACCENT else SUB)
            }
        }
        val settle = Runnable {
            val center = hsv.scrollX + hsv.width / 2f
            var best = -1; var bd = Float.MAX_VALUE
            cells.forEachIndexed { i, c -> val cc = c.left + c.width / 2f
                val dd = Math.abs(cc - center); if (dd < bd) { bd = dd; best = i } }
            if (best >= 0) {
                if (bd > 3*d) centerCell(hsv, cells[best])
                val (v, _, custom) = items[best]
                if (!custom) onPick(v)
            }
        }
        hsv.setOnScrollChangeListener { _, _, _, _, _ ->
            applyMag(); hsv.removeCallbacks(settle); hsv.postDelayed(settle, 150)
        }
        hsv.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                hsv.viewTreeObserver.removeOnGlobalLayoutListener(this)
                if (selIndex in cells.indices) centerCell(hsv, cells[selIndex])
                applyMag()
            }
        })
        return hsv
    }

    private fun centerCell(hsv: HorizontalScrollView, cell: View) {
        hsv.smoothScrollTo((cell.left + cell.width / 2 - hsv.width / 2).coerceAtLeast(0), 0)
    }

    /** Second-language picker: watch-style bubble cloud. Drag the cloud; the
     *  bubble swelling under the centre lens is the selection, and its full name
     *  shows above the cloud so a thumb never covers it. */
    private fun langChips(d: Float): View {
        // pref value, symbolic code, full name
        val langs = listOf(
            Triple("off", "En", "English"), Triple("hi", "Hi", "Hindi"), Triple("es", "Es", "Spanish"),
            Triple("fr", "Fr", "French"), Triple("de", "De", "German"), Triple("it", "It", "Italian"),
            Triple("pt", "Pt", "Portuguese"), Triple("nl", "Nl", "Dutch"), Triple("pl", "Pl", "Polish"),
            Triple("tr", "Tr", "Turkish"), Triple("id", "Id", "Indonesian"), Triple("ro", "Ro", "Romanian"))
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nameAbove = TextView(this).apply {
            textSize = 15f; setTextColor(ACCENT); gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD); letterSpacing = 0.06f
            text = langs.firstOrNull { it.first == (prefs.getString("lang2","off") ?: "off") }?.third ?: "English"
            setPadding(0, (10*d).toInt(), 0, (2*d).toInt())
        }
        var lastVal = prefs.getString("lang2", "off") ?: "off"
        val cloud = BubbleLangPicker(this, langs, lastVal) { v, name ->
            nameAbove.text = name
            if (v != lastVal) {
                lastVal = v
                prefs.edit().putString("lang2", v).apply()
                notifyChanged()
            }
        }
        wrap.addView(nameAbove)
        wrap.addView(cloud, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return wrap
    }



    private fun buildTyping(d: Float) {
        add(boolCar("Auto-capitalize sentences", "autocap_on", true, d, "Capitalizes the first letter and letters after . ! ?"))
        add(boolCar("Double-space inserts period", "dblspace_on", true, d, "Tap space twice to end a sentence with “. ”."))
        add(boolCar("Auto-replace spelling mistakes", "autocorrect_on", true, d, "Corrects typos on space. Tune how boldly it acts below."))
        add(boolCar("Auto-close brackets", "auto_pair", true, d, "Typing ( [ { drops in the matching closer; typing the closer when it's next steps over it."))
        add(boolCar("Continue lists", "list_continue", true, d, "Enter inside a bullet/numbered list adds the next marker; an empty marker ends it."))
        add(hint("Tip: the spacebar is full-width. Pull it RIGHT for a comma, LEFT for a period, " +
            "DOWN to toggle the second suggestion language, UP to pause your vernacular in this app.", d))

        add(carSelect("Correction strength", "ac_strength", "balanced", listOf(
            Opt("gentle","Gentle", seg = "Soft"),
            Opt("balanced","Balanced", seg = "Std"),
            Opt("aggressive","Aggressive", seg = "Bold")
        ), d, "Gentle fixes only known typos (teh becomes the). Balanced adds confident one-letter fixes. Aggressive also corrects fat-finger and two-letter slips. Valid words are never changed."))

        add(sectionHeader("Extra Dictionaries", d))
        add(hint("Add specialist words to suggestions and spell-check. On-device only.", d))
        add(boolCar("Tech & coding terms", "dict_tech", false, d, "api, async, kotlin, webhook, endpoint…"))
        add(boolCar("Internet slang", "dict_slang", false, d, "lol, tbh, lowkey, ngl, vibe…"))
        add(boolCar("Common names", "dict_names", false, d, "Stops everyday first names being autocorrected."))

        add(sectionHeader("Your Vernacular", d))
        add(hint("Clackpad learns the words YOU actually use — vernacular, community spellings, " +
            "names, in-jokes. Type a word it doesn't know three times and it joins your suggestions, " +
            "and autocorrect stops \"fixing\" it. Your language is language, not slang to be stamped out. " +
            "Everything stays on this device. Nothing is learned in password fields, in private/incognito " +
            "browser tabs, or in any app you've marked private under Privacy.", d))
        add(hint("Being honest about what this can't do: it cannot learn your GRAMMAR — no keyboard " +
            "can model habitual \"be,\" dropped copulas, or reduplication (\"different different\") as " +
            "rules. What it CAN do is remember the exact word pairs you actually type often enough to " +
            "count as yours, lead suggestions with them, and refuse to let deterministic proofreading " +
            "or AI \"Fix grammar\" erase them — we can't stop a model from normalizing dialect, so " +
            "instead we decline to apply the normalization where it touches your own attested words " +
            "or pairs.", d))
        add(hint("The lexicon is kept per language, and each app builds its own voice: what you type " +
            "most in an app leads that app's suggestions. Quick toggles live on the spacebar — " +
            "flick UP to pause/resume your vernacular in the current app, pull DOWN to switch the " +
            "second suggestion language on and off.", d))
        add(boolCar("Learn my vernacular", "vernacular_on", true, d,
            "Off pauses learning everywhere; words already learned keep working. Tap a learned word below to forget it."))
        add(boolCar("Learn my phrasing", "vernacular_pairs_on", true, d,
            "Also learns two-word constructions you actually use — not grammar (no keyboard can model that), just the pairs you type enough that they lead your suggestions and survive proofreading, like reduplication (\"different different\") or your own turns of phrase. Needs \"Learn my vernacular\" above to be on; already-learned pairs keep working if you turn this off."))
        add(boolCar("Etched spacebar glyphs", "state_glyphs", false, d,
            "Pulling the spacebar already slides the cap aside to reveal each direction's glyph. " +
            "Turn this on to ALSO etch the language pair (EN\u00b7HI) and vernacular \u2731 " +
            "permanently into the cap; the \u2731 dims where vernacular is paused."))
        add(vernacularWordList(d))
        run {
            val n = vernacularWords(vernacularStore()).size
            if (n > 0) add(actionButton("Forget all $n learned words", d) {
                prefs.edit().putString("learned_words", "{}").apply()
                notifyChanged(); reRenderSection()
            })
        }

        add(sectionHeader("Personal Dictionary", d))
        add(hint("Your own words, one per line. They appear in suggestions and are never auto-corrected. On-device only.", d))
        add(EditText(this).apply {
            setText((prefs.getString("user_words", "") ?: "").replace(",", "\n"))
            hint = "clackpad\nmdhv\nbaliga"
            setTextColor(FG); setHintTextColor(Color.parseColor("#555566")); textSize = 15f
            setBackgroundColor(CARD)
            setPadding((12*d).toInt(), (12*d).toInt(), (12*d).toInt(), (12*d).toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            addTextChangedListener(simpleWatcher {
                val csv = it.lines().map { w -> w.trim().lowercase() }
                    .filter { w -> w.matches(Regex("[a-z']{1,32}")) }.distinct().joinToString(",")
                prefs.edit().putString("user_words", csv).apply(); notifyChanged()
            })
        })
        add(sectionHeader("Never Correct", d))
        add(hint("Words autocorrect must leave exactly as typed, one per line (they will not be suggested).", d))
        add(EditText(this).apply {
            setText((prefs.getString("no_correct", "") ?: "").replace(",", "\n"))
            hint = "ok\nteh"
            setTextColor(FG); setHintTextColor(Color.parseColor("#555566")); textSize = 15f
            setBackgroundColor(CARD)
            setPadding((12*d).toInt(), (12*d).toInt(), (12*d).toInt(), (12*d).toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
            addTextChangedListener(simpleWatcher {
                val csv = it.lines().map { w -> w.trim().lowercase() }
                    .filter { w -> w.matches(Regex("[a-z']{1,32}")) }.distinct().joinToString(",")
                prefs.edit().putString("no_correct", csv).apply(); notifyChanged()
            })
        })

        // "Learn from my typing" (personalize_on) + "Clear learned words" lived
        // here until the merge. They drove P6.1's PersonalDict, which was the same
        // feature as 6e's "Your Vernacular" — see that section above, which is
        // strictly richer (per-language and per-app lexicons, a learned-word list,
        // a forget-all button, spacebar quick toggles). Two competing learn-from-
        // typing switches in one Settings screen would be worse than either alone,
        // so these are gone rather than duplicated. See ARCHITECTURE_NOTES.md §12.
        add(sectionHeader("Typing Intelligence", d))
        add(boolCar("Local proofreading", "proofread_on", true, d, "Adds a ✓ button by the suggestion strip that fixes repeated words, doubled spaces, and stray punctuation spacing — fully on-device, no AI model needed. Hides itself once Gemini Nano's AI tools are available for this field, since \"Fix grammar\" there covers the same ground and more."))
        add(boolCar("Adaptive touch calibration", "touch_cal_on", true, d, "Learns small per-key tap-accuracy adjustments over time so borderline taps land on the key you meant. Bounded to a few pixels and never moves the visible keys. Calibration is tied to this device's exact screen, so it starts fresh if you switch phones (even after restoring a backup)."))

        add(sectionHeader("Second Language", d))
        add(hint("Suggestions interleave English with your pick, ranked by likelihood. All on-device, same Latin layout.", d))
        add(langChips(d))

        add(sectionHeader("Voice, Draw & Sign", d))
        val micOk = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        add(hint("Open the keyboard's tools panel; it has Voice, Draw (handwriting turns into text) and Sign (insert your signature) tabs alongside Clipboard, GIFs and Symbols. Voice needs microphone access, used only while you dictate.", d))
        if (!micOk) add(actionButton("Enable microphone for voice typing", d) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }) else add(hint("Microphone enabled.", d))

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
        add(hint("Code Mode auto-enables in IDE and terminal apps: a code-symbol strip plus long-press variants (hold F for false, T for true, N for null).", d))
    }

    private fun buildFeedback(d: Float) {
        add(boolCar("Key press popup", "popup_on", true, d, "Shows a floating bubble above each key when tapped."))
        add(boolCar("Vibrate on keypress", "vibrate_on", true, d, "Short haptic tap on each keypress."))
        add(intSlider("Haptics intensity", "haptics_intensity_int", 0, 10, 7, d, "0 = off · 10 = maximum. Scales all vibration."))

        add(sectionHeader("Key Click Sound", d))
        add(hint("Tap a tile to choose; tap the play button to preview. Tap Custom (paperclip) to load your own short clip (under 500 KB), copied on-device.", d))
        add(buildSoundTiles(d))
    }

    private fun gifsDir(): java.io.File =
        java.io.File(filesDir, "gifs").apply { if (!exists()) mkdirs() }

    private fun buildGifs(d: Float) {
        add(hint("Your own GIF collection, kept entirely on this device. No search, no network, no third party. Add GIFs from your gallery, then tap them on the keyboard's GIFs tab (next to Clipboard) to drop them into chats that accept rich media.", d))
        add(actionButton("➕  Add a GIF from your device", d) { pickGif() })

        val files = gifsDir().listFiles { f -> f.isFile && f.name.endsWith(".gif", true) }
            ?.sortedByDescending { it.lastModified() } ?: emptyArray<java.io.File>().toList()
        if (files.isEmpty()) {
            add(hint("No GIFs yet. Tap “Add a GIF” to import one.", d)); return
        }
        add(sectionHeader("${files.size} GIF${if (files.size == 1) "" else "s"}", d))
        val grid = android.widget.GridLayout(this).apply {
            columnCount = 3; setPadding(0, (8*d).toInt(), 0, (4*d).toInt())
        }
        files.forEach { f ->
            val cell = android.widget.FrameLayout(this).apply {
                layoutParams = android.widget.GridLayout.LayoutParams().apply {
                    width = 0; height = (104*d).toInt()
                    columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
                    setMargins((5*d).toInt(), (5*d).toInt(), (5*d).toInt(), (5*d).toInt())
                }
            }
            cell.addView(ImageView(this).apply {
                setImageBitmap(runCatching { android.graphics.BitmapFactory.decodeFile(f.absolutePath) }.getOrNull())
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply { cornerRadius = 14*d; setColor(Color.parseColor("#15151C")) }
                clipToOutline = true
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            })
            cell.addView(TextView(this).apply {
                text = "×"; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xCCE5484D.toInt()) }
                val s = (30*d).toInt()
                layoutParams = android.widget.FrameLayout.LayoutParams(s, s, Gravity.TOP or Gravity.END).apply {
                    setMargins(0, (4*d).toInt(), (4*d).toInt(), 0)
                }
                isClickable = true
                setOnClickListener { f.delete(); notifyChanged(); showSection("gifs") }
            })
            grid.addView(cell)
        }
        add(grid)
    }

    private fun pickGif() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "image/gif"
        }
        try { startActivityForResult(intent, REQ_GIF) }
        catch (e: Exception) { toast("Couldn't open the picker.") }
    }

    private fun importGif(uri: Uri) {
        try {
            val out = java.io.File(gifsDir(), "gif_${System.nanoTime()}.gif")
            contentResolver.openInputStream(uri)?.use { input ->
                out.outputStream().use { o ->
                    var total = 0L; val buf = ByteArray(8192); var n: Int
                    while (input.read(buf).also { n = it } > 0) {
                        total += n
                        if (total > 12_000_000L) { o.close(); out.delete(); toast("That GIF is too large (max ~12 MB)."); return }
                        o.write(buf, 0, n)
                    }
                }
            } ?: run { toast("Couldn't read that file."); return }
            toast("GIF added."); showSection("gifs")
        } catch (e: Exception) { toast("Couldn't import that GIF.") }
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
                    "Gemini Nano is available on this device. Rewrite and tone tools are on."
                else
                    "Gemini Nano isn't available on this chipset. Smart complete still works; predictions use the on-device dictionary."
                aiStatus.setTextColor(if (ok) ACCENT else SUB)
            }
        }
        add(boolCar("AI next-word predictions", "ai_predict", true, d, "Augments suggestions with on-device AI when supported; falls back to the dictionary otherwise."))
        add(boolCar("Smart sentence complete", "ai_complete", false, d, "Shows a “Complete” chip at the end of a sentence."))
        add(hint("Three ways to power the AI tools: Gemini Nano built into supported phones (many Pixels and flagships), your own API key for any OpenAI-compatible service, or a downloadable open-source model that runs fully on-device.", d))
        add(hint("On-device AI runs entirely on your device; no text leaves it. The optional setting below is the only thing that can use the network.", d))

        add(sectionHeader("One-Click Models", d))
        add(hint("A bundled, offline snapshot of Nooz's open-source model catalogue (github.com/mbaliga/nooz, ai-catalogue/models.json) — nothing here is fetched over the network; the list only updates when a Clackpad update ships a newer snapshot. Tap any tile for details.", d))
        add(buildModelCoverflow(d))

        add(sectionHeader("Bring Your Own AI", d))
        add(hint("Off by default. Switch it on and enter your own OpenAI-compatible endpoint + key to power Rewrite & Complete on ANY device (even without on-device AI). Text is sent ONLY to the endpoint you set, ONLY when you tap an AI action. Your key is stored on this device only and never shared with us.", d))
        add(boolCar("Use my own AI endpoint", "byo_enabled", false, d, "Routes AI Rewrite & Complete to your endpoint instead of on-device."))
        add(byoField("Endpoint URL", "byo_endpoint", "https://api.openai.com/v1/chat/completions", false, d))
        add(byoField("API key", "byo_key", "sk-…", true, d))
        add(byoField("Model", "byo_model", "gpt-4o-mini", false, d))

        add(sectionHeader("Downloadable On-device Model", d))
        val haveTask = LocalModelAi.isDownloaded(this)
        val haveGguf = LocalGgufAi.isDownloaded(this)
        val have = haveTask || haveGguf
        val activeFile = if (haveTask) LocalModelAi.modelFile(this) else if (haveGguf) LocalGgufAi.modelFile(this) else null
        val sizeMb = activeFile?.length()?.div(1024 * 1024) ?: 0
        val runtimeLabel = if (haveGguf) "llama.cpp" else "MediaPipe"
        add(hint(if (have)
            "Model ready (${sizeMb} MB, $runtimeLabel runtime). Runs fully on-device, with no network at all once downloaded. Turn it on to power Rewrite & Complete locally."
        else
            "Download a local LLM to run AI entirely on-device — either a MediaPipe .task bundle or a llama.cpp .gguf file (see One-Click Models above for a curated, verified list). Works on far more phones than the flagship-only on-device AI, and never uses the network once downloaded. Models are large (often 0.3–2 GB).", d))
        add(byoField("Model URL (.task)", "localmodel_url", "https://…/model.task", false, d))
        val statusTv = TextView(this).apply {
            text = if (have) "Status: ready" else "Status: not downloaded"
            textSize = 13f; setTextColor(if (have) ACCENT else SUB); setPadding(0, (4*d).toInt(), 0, (8*d).toInt())
        }
        add(statusTv)
        add(actionButton(if (have) "Re-download model" else "Download model", d) {
            downloadModel(prefs.getString("localmodel_url", "")?.trim() ?: "", ModelCatalogue.Format.TASK, statusTv)
        })
        add(actionButton("Import a .task file…", d) { pickModelFile() })
        if (have) {
            add(boolCar("Use my downloaded model", "localmodel_enabled", false, d,
                "Routes AI Rewrite & Complete to the on-device model. (A configured BYO endpoint takes priority.)"))
            add(actionButton("Delete model", d) { deleteActiveModel() })
        }
    }

    private fun pickModelFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
        }
        try { startActivityForResult(intent, REQ_MODEL) }
        catch (e: Exception) { toast("Couldn't open the picker.") }
    }

    private fun importModelFile(uri: Uri) {
        Thread {
            val ok = runCatching {
                val dest = LocalModelAi.modelFile(this)
                dest.parentFile?.mkdirs()
                contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { o -> input.copyTo(o, 1 shl 16) }
                }
                dest.exists() && dest.length() > 1_000_000L
            }.getOrDefault(false)
            runOnUiThread {
                if (ok) { LocalModelAi.reset(); toast("Model imported."); showSection("ai") }
                else toast("Couldn't import that file.")
            }
        }.start()
    }

    /** The destination file for a given local-model [format] — the single
     *  fixed location each of [LocalModelAi]/[LocalGgufAi] itself defines. */
    private fun localModelFile(format: ModelCatalogue.Format): java.io.File =
        if (format == ModelCatalogue.Format.GGUF) LocalGgufAi.modelFile(this) else LocalModelAi.modelFile(this)

    private fun localModelPartName(format: ModelCatalogue.Format): String =
        if (format == ModelCatalogue.Format.GGUF) "models/local.gguf.part" else "models/local.task.part"

    /**
     * Download a model via DownloadManager into app-specific external
     * storage. [format] picks the destination ([localModelFile]) — "Clackpad
     * keeps one local model at a time" (the coverflow's own confirm-dialog
     * copy) holds across BOTH runtimes: starting a download of one format
     * deletes any already-downloaded file of the OTHER format first, so
     * [LocalModelAi.isDownloaded]/[LocalGgufAi.isDownloaded] are never both
     * true at once. [onSuccess], when given, runs once the file lands and
     * BEFORE the shared "Model downloaded." toast/`showSection("ai")`
     * refresh — the model-coverflow tiles (task #18) pass one that persists
     * which catalogue entry was chosen and flips `localmodel_enabled` on, so
     * the routing in `HorizKeebService.aiRewrite`/`aiComplete` can use it
     * right away. The existing manual "Model URL (.task)" + "Download model"
     * button (unchanged, always passes [ModelCatalogue.Format.TASK]) omits
     * it, so its own behaviour — leave `localmodel_enabled` for the user to
     * flip themselves — is untouched.
     */
    private fun downloadModel(
        url: String, format: ModelCatalogue.Format, statusTv: TextView, onSuccess: (() -> Unit)? = null
    ) {
        if (url.isBlank() || !(url.startsWith("http://") || url.startsWith("https://"))) {
            toast("Enter a valid model URL first."); return
        }
        // P2.5 — runtime audit witness, debug builds only. Logged BEFORE
        // DownloadManager.enqueue() fires the request; host only, never the
        // full user-supplied URL (path/query could be arbitrary user input).
        NetworkAudit.record(this, "SettingsActivity.downloadModel",
            runCatching { Uri.parse(url).host ?: "(no host)" }.getOrDefault("(unparsable)"))
        // Mutual exclusivity: clear the OTHER format's resident file before
        // starting this download, so a switch from a .task model to a .gguf
        // one (or back) never leaves two local models on disk at once.
        val otherFormat = if (format == ModelCatalogue.Format.GGUF) ModelCatalogue.Format.TASK else ModelCatalogue.Format.GGUF
        runCatching {
            if (otherFormat == ModelCatalogue.Format.GGUF) LocalGgufAi.reset(this) else LocalModelAi.reset()
            localModelFile(otherFormat).delete()
        }
        val dm = getSystemService(DOWNLOAD_SERVICE) as android.app.DownloadManager
        val partName = localModelPartName(format)
        java.io.File(getExternalFilesDir(null), partName).also { it.parentFile?.mkdirs(); if (it.exists()) it.delete() }
        val req = android.app.DownloadManager.Request(Uri.parse(url)).apply {
            setTitle("Clackpad on-device model")
            setDescription("Downloading AI model…")
            setDestinationInExternalFilesDir(this@SettingsActivity, null, partName)
            setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setAllowedOverMetered(true); setAllowedOverRoaming(true)
        }
        val id = runCatching { dm.enqueue(req) }.getOrElse { toast("Couldn't start download."); return }
        currentDownloadId = id
        currentDownloadFormat = format
        statusTv.setTextColor(ACCENT)
        // P2.5b — light the on-keyboard network indicator for the span of this
        // download. DownloadManager runs it out-of-process, so there's no
        // single try/finally to wrap it in — instead onDone below is guaranteed
        // to fire exactly once (success, failure, or giving up because the
        // user navigated away) via the indicatorStopped guard, so a second
        // call from a later poll can never double-decrement NetworkIndicator's
        // counter and prematurely turn off an unrelated concurrent operation.
        NetworkIndicator.start()
        var indicatorStopped = false
        val stopIndicatorOnce: () -> Unit = {
            if (!indicatorStopped) { indicatorStopped = true; NetworkIndicator.stop() }
        }
        pollModelDownload(dm, id, format, statusTv, stopIndicatorOnce, onSuccess)
    }

    private fun pollModelDownload(
        dm: android.app.DownloadManager, id: Long, format: ModelCatalogue.Format, statusTv: TextView,
        onDone: () -> Unit, onSuccess: (() -> Unit)? = null
    ) {
        if (currentSection != "ai" || !statusTv.isAttachedToWindow || currentDownloadId != id) {
            // Gave up tracking this download — either the user navigated away
            // (can no longer observe whether DownloadManager itself is still
            // going), or `currentDownloadId` no longer matches `id` because a
            // model-coverflow tile's Cancel button cleared it (task #18) or a
            // newer download superseded this one. Either way stop the
            // indicator rather than risk it getting stuck lit forever, and
            // stop rescheduling rather than poll a cancelled/superseded
            // download forever.
            onDone(); return
        }
        val q = android.app.DownloadManager.Query().setFilterById(id)
        val c = dm.query(q)
        var reschedule = true
        if (c != null && c.moveToFirst()) {
            val status = c.getInt(c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_STATUS))
            val sofar = c.getLong(c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            when (status) {
                android.app.DownloadManager.STATUS_SUCCESSFUL -> {
                    reschedule = false
                    onDone()
                    currentDownloadId = null; currentDownloadCatalogueId = null; currentDownloadFormat = null
                    val part = java.io.File(getExternalFilesDir(null), localModelPartName(format))
                    val dest = localModelFile(format)
                    runCatching {
                        if (dest.exists()) dest.delete()
                        part.renameTo(dest)
                        if (format == ModelCatalogue.Format.GGUF) LocalGgufAi.reset(this) else LocalModelAi.reset()
                    }
                    statusTv.text = "Status: ready"
                    if (onSuccess != null) onSuccess() else toast("Model downloaded.")
                    showSection("ai")
                }
                android.app.DownloadManager.STATUS_FAILED -> {
                    reschedule = false; onDone()
                    currentDownloadId = null; currentDownloadCatalogueId = null; currentDownloadFormat = null
                    statusTv.text = "Status: download failed"; statusTv.setTextColor(RED)
                }
                else -> {
                    val pct = if (total > 0) (sofar * 100 / total).toInt() else 0
                    statusTv.text = if (total > 0) "Downloading… $pct%  (${sofar / (1024*1024)} / ${total / (1024*1024)} MB)"
                        else "Downloading… ${sofar / (1024*1024)} MB"
                }
            }
        }
        c?.close()
        if (reschedule) statusTv.postDelayed({ pollModelDownload(dm, id, format, statusTv, onDone, onSuccess) }, 800)
    }

    // ── Model coverflow (task #18): Nooz catalogue → one-click tiles ──────────
    // Native views only (HorizontalScrollView + a scroll listener that scales
    // the centred tile up and dims the sides — no external library, per house
    // style). Every tile is directly tappable regardless of scroll position
    // (no gesture-only interaction) and is a single focusable node with a
    // full contentDescription. Feeds the EXACT SAME `downloadModel`/
    // `pollModelDownload` above that the pre-existing manual "Model URL
    // (.task)" flow uses — no new download subsystem. See
    // docs/ARCHITECTURE_NOTES.md's "Model catalogue" section for the full
    // design writeup (provenance, thresholds, what "usable" means today).

    private fun deviceTotalRamBytes(): Long {
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo()
        runCatching { am.getMemoryInfo(info) }
        return info.totalMem
    }

    private fun deviceAvailableStorageBytes(): Long = runCatching {
        val dir = getExternalFilesDir(null) ?: filesDir
        android.os.StatFs(dir.path).availableBytes
    }.getOrDefault(0L)

    /** Is [entryId]'s download currently in flight (tracked via the shared
     *  [currentDownloadId]/[currentDownloadCatalogueId] fields)? Guarded on
     *  `currentDownloadId != null` so a stale `currentDownloadCatalogueId`
     *  left over from a failed `enqueue()` never reads as "downloading". */
    private fun isDownloadingEntry(entryId: String): Boolean =
        currentDownloadId != null && currentDownloadCatalogueId == entryId

    /** Is [entryId] the catalogue entry currently set as Clackpad's local
     *  model (persisted on a successful coverflow download — see
     *  [downloadModel]'s `onSuccess` doc)? Checks whichever runtime's file is
     *  actually present rather than trusting [entry]'s own format — mutual
     *  exclusivity is enforced at download time (see [downloadModel]), so at
     *  most one of the two is ever true anyway; this just avoids a stale
     *  positive if that invariant is ever violated by a future bug. */
    private fun isActiveEntry(entryId: String): Boolean =
        (LocalModelAi.isDownloaded(this) || LocalGgufAi.isDownloaded(this)) &&
            prefs.getString("localmodel_catalogue_id", "") == entryId

    private fun buildModelCoverflow(d: Float): View {
        val entries = ModelCatalogue.loadTiles(this)
        if (entries.isEmpty()) {
            return hint("No catalogue entries are bundled in this build.", d)
        }
        val totalRam = deviceTotalRamBytes()
        val availableStorage = deviceAvailableStorageBytes()

        val tileW = (172 * d).toInt()
        val tileH = (256 * d).toInt()
        val gap = (12 * d).toInt()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tiles = ArrayList<View>()
        entries.forEachIndexed { i, entry ->
            val verdict = ModelFitVerdict.verdict(entry.sizeBytes, totalRam, availableStorage)
            val tile = buildModelTile(entry, verdict, d)
            row.addView(tile, LinearLayout.LayoutParams(tileW, tileH).apply {
                if (i > 0) marginStart = gap
            })
            tiles.add(tile)
        }
        val scrollV = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(row)
            contentDescription = "Model catalogue, ${entries.size} models. Swipe or tap a model to see details."
        }
        // Centre the first/last tile once we know the scroll view's own
        // width, then scale/dim by distance-from-centre on every scroll tick
        // (dragging OR a snap animation both fire onScrollChange). A plain
        // tap works at ANY scroll position — see buildModelTile — so none of
        // this is required to use the picker, only to give it the coverflow
        // look the task asked for.
        val minScale = 0.82f
        val minAlpha = 0.55f
        fun updateScale() {
            val center = scrollV.scrollX + scrollV.width / 2
            tiles.forEach { t ->
                val tileCenter = t.left + t.width / 2
                val dist = Math.abs(tileCenter - center).toFloat()
                val range = (tileW / 2 + gap).toFloat().coerceAtLeast(1f)
                val f = (1f - (dist / range)).coerceIn(0f, 1f)
                val scale = minScale + (1f - minScale) * f
                t.scaleX = scale; t.scaleY = scale
                t.alpha = minAlpha + (1f - minAlpha) * f
            }
        }
        val snapRunnable = Runnable {
            var best: View? = null; var bestDist = Int.MAX_VALUE
            val center = scrollV.scrollX + scrollV.width / 2
            tiles.forEach { t ->
                val dist = Math.abs((t.left + t.width / 2) - center)
                if (dist < bestDist) { bestDist = dist; best = t }
            }
            best?.let { t ->
                val target = (t.left + t.width / 2) - scrollV.width / 2
                scrollV.smoothScrollTo(target.coerceAtLeast(0), 0)
            }
        }
        scrollV.setOnScrollChangeListener { _, _, _, _, _ ->
            updateScale()
            scrollV.removeCallbacks(snapRunnable)
            scrollV.postDelayed(snapRunnable, 140)
        }
        scrollV.post {
            val pad = ((scrollV.width - tileW) / 2).coerceAtLeast(0)
            scrollV.setPadding(pad, 0, pad, 0)
            updateScale()
        }
        return scrollV
    }

    private fun rowLabelValue(label: String, value: String, d: Float): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(TextView(this@SettingsActivity).apply {
                text = label; textSize = 11.5f; setTextColor(SUB)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(this@SettingsActivity).apply {
                text = value; textSize = 11.5f; setTextColor(FG)
            })
            setPadding(0, (2 * d).toInt(), 0, 0)
        }

    private fun tileButton(label: String, bg: Int, d: Float, onTap: () -> Unit): View =
        TextView(this).apply {
            text = label; textSize = 12.5f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply { cornerRadius = 10 * d; setColor(bg) }
            setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt())
            isClickable = true; isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * d).toInt() }
            setOnClickListener { onTap() }
        }

    /** Can [entry] actually be loaded on THIS device? [Entry.runtimeSupported]
     *  is a pure format check (does Clackpad have ANY runtime for this file
     *  extension); this adds the one Android-dependent condition on top —
     *  a GGUF entry additionally needs [LocalGgufAi.deviceAbiSupported] (the
     *  `:llama-native` port is arm64-v8a only). */
    private fun entryUsableHere(entry: ModelCatalogue.Entry): Boolean =
        entry.runtimeSupported && (entry.format != ModelCatalogue.Format.GGUF || LocalGgufAi.deviceAbiSupported())

    /** Small, muted format pill — "discreet" per task #24: informational,
     *  not a call to action, so it never competes with the verdict text
     *  (the tile's actual headline) for attention. Same rounded-pill shape
     *  as [tileButton] at a fraction of the visual weight (no fill, thin
     *  border, small caps text) — the closest existing pattern in this
     *  file to a plain metadata tag. */
    private fun formatBadge(format: ModelCatalogue.Format, d: Float): View =
        TextView(this).apply {
            text = when (format) {
                ModelCatalogue.Format.GGUF -> "GGUF · llama.cpp"
                ModelCatalogue.Format.TASK -> "TASK · MediaPipe"
                ModelCatalogue.Format.UNKNOWN -> "Unknown format"
            }
            textSize = 9.5f; letterSpacing = 0.04f; setTypeface(null, Typeface.BOLD)
            setTextColor(SUB)
            background = GradientDrawable().apply {
                cornerRadius = 8 * d
                setStroke(Math.max(1, (1 * d).toInt()), Color.parseColor("#332F4A"))
            }
            setPadding((6 * d).toInt(), (2 * d).toInt(), (6 * d).toInt(), (2 * d).toInt())
        }

    /** contentDescription requirement (task #18 §5): name, size, verdict —
     *  always in that order so TalkBack reads a consistent shape tile to
     *  tile, plus enough state that a screen-reader user never needs to see
     *  the tile's own colour-coded badge to know what's going on. Format and
     *  license are appended after the verdict (task #24) since they're
     *  secondary/informational, not the primary state a user is scanning
     *  tile-to-tile for. */
    private fun tileContentDescription(
        entry: ModelCatalogue.Entry, verdict: ModelFitVerdict.Verdict, compatible: Boolean,
        active: Boolean, downloading: Boolean, blockedByOtherDownload: Boolean
    ): String {
        val sizeStr = ModelFitVerdict.humanBytes(entry.sizeBytes)
        val stateStr = when {
            downloading -> "Downloading now"
            active -> "Downloaded, set as your local model"
            !compatible && entry.format == ModelCatalogue.Format.GGUF -> "Not usable on this device — needs a 64-bit ARM chip"
            !compatible -> "Not usable by Clackpad yet, needs a different file format"
            blockedByOtherDownload -> "Waiting — another model is downloading"
            else -> ModelFitVerdict.label(verdict)
        }
        val formatStr = when (entry.format) {
            ModelCatalogue.Format.GGUF -> "GGUF format, llama.cpp runtime"
            ModelCatalogue.Format.TASK -> "TASK format, MediaPipe runtime"
            ModelCatalogue.Format.UNKNOWN -> "unrecognized format"
        }
        val licenseStr = entry.license?.let { ", license: $it" } ?: ""
        return "${entry.name}, ${sizeStr}, ${stateStr}, ${formatStr}${licenseStr}. Double-tap for details."
    }

    private fun buildModelTile(
        entry: ModelCatalogue.Entry, verdict: ModelFitVerdict.Verdict, d: Float
    ): View {
        val compatible = entryUsableHere(entry)
        val downloading = isDownloadingEntry(entry.id)
        val active = isActiveEntry(entry.id)
        // Guard against two tiles' downloads racing for the same destination
        // path (one fixed location per format — see [localModelFile]).
        // Another entry's download in flight blocks THIS tile's Download
        // action, rather than silently letting a second DownloadManager job
        // start against the same file.
        val blockedByOtherDownload = !downloading && currentDownloadId != null
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt(), (12 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 16 * d
                setColor(Color.parseColor("#15151C"))
                if (active) setStroke((1.5f * d).toInt().coerceAtLeast(1), ACCENT)
            }
            isClickable = true; isFocusable = true
        }
        card.addView(TextView(this).apply {
            text = entry.name; textSize = 14.5f; setTypeface(null, Typeface.BOLD)
            setTextColor(FG); maxLines = 3
        })
        card.addView(formatBadge(entry.format, d), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (4 * d).toInt() })
        val metaBits = listOfNotNull(entry.params, entry.quant).joinToString(" · ")
        if (metaBits.isNotBlank()) card.addView(TextView(this).apply {
            text = metaBits; textSize = 11.5f; setTextColor(SUB)
            setPadding(0, (4 * d).toInt(), 0, (6 * d).toInt())
        })
        card.addView(rowLabelValue("Size", ModelFitVerdict.humanBytes(entry.sizeBytes), d))
        card.addView(rowLabelValue("Min RAM (est.)", ModelFitVerdict.humanBytes(ModelFitVerdict.estimateMinRamBytes(entry.sizeBytes)), d))
        // License shown on the card itself (not only in the detail dialog)
        // for any entry under a non-permissive license — approval condition
        // for shipping the Gemma-licensed .task entry was that its license
        // is never buried. A permissive license (Apache 2.0/MIT) is omitted
        // here to keep the discreet-badge spirit; anything else earns a line.
        entry.license?.takeIf { !it.startsWith("Apache") && !it.startsWith("MIT") }?.let { lic ->
            card.addView(rowLabelValue("License", lic, d))
        }

        val verdictColor = when {
            !compatible -> SUB
            verdict == ModelFitVerdict.Verdict.FITS_COMFORTABLY -> ACCENT
            verdict == ModelFitVerdict.Verdict.TIGHT -> AMBER
            else -> RED
        }
        card.addView(TextView(this).apply {
            text = if (compatible) ModelFitVerdict.label(verdict) else "Not usable by Clackpad yet"
            textSize = 12.5f; setTypeface(null, Typeface.BOLD); setTextColor(verdictColor)
            setPadding(0, (8 * d).toInt(), 0, 0)
        })
        val statusTv = TextView(this).apply {
            text = when {
                downloading -> "Downloading…"
                active -> "Downloaded — active"
                !compatible && entry.format == ModelCatalogue.Format.GGUF -> "Needs a 64-bit ARM device"
                !compatible -> "Unrecognized file format"
                blockedByOtherDownload -> "Another model is downloading…"
                else -> "Not downloaded"
            }
            textSize = 11f; setTextColor(SUB)
            setPadding(0, (4 * d).toInt(), 0, 0)
        }
        card.addView(statusTv)
        card.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 0, 1f)
        })

        when {
            downloading -> card.addView(tileButton("Cancel", Color.parseColor("#3A3550"), d) {
                cancelModelDownload(entry.id, statusTv)
            })
            active -> card.addView(tileButton("Delete model", RED, d) { deleteActiveModel() })
            !compatible -> card.addView(tileButton("Why not?", Color.parseColor("#241F3E"), d) {
                showIncompatibleInfoDialog(entry)
            })
            blockedByOtherDownload -> card.addView(tileButton("Please wait…", Color.parseColor("#241F3E"), d) {
                toast("Another model is downloading — wait for it to finish, or cancel it, first.")
            })
            else -> card.addView(tileButton("Download", Color.parseColor("#241F3E"), d) {
                confirmAndDownload(entry, statusTv)
            })
        }

        card.contentDescription = tileContentDescription(entry, verdict, compatible, active, downloading, blockedByOtherDownload)
        card.setOnClickListener {
            when {
                downloading -> cancelModelDownload(entry.id, statusTv)
                active -> deleteActiveModel()
                !compatible -> showIncompatibleInfoDialog(entry)
                blockedByOtherDownload ->
                    toast("Another model is downloading — wait for it to finish, or cancel it, first.")
                else -> confirmAndDownload(entry, statusTv)
            }
        }
        return card
    }

    private fun confirmAndDownload(entry: ModelCatalogue.Entry, statusTv: TextView) {
        // License disclosure requirement: a non-permissive license (Gemma
        // Terms of Use, Llama 3 Community License, …) must be shown before
        // the user commits to a download, not just discreetly on the card —
        // this is the moment that actually matters. Permissive licenses
        // (Apache 2.0/MIT) are omitted here for the same reason the card
        // omits them: not surprising, not worth a paragraph.
        val licenseNote = entry.license?.takeIf { !it.startsWith("Apache") && !it.startsWith("MIT") }
            ?.let { "\n\nLicense: $it" } ?: ""
        val runtimeNote = when (entry.format) {
            ModelCatalogue.Format.GGUF -> "\n\nRuns via Clackpad's llama.cpp engine."
            ModelCatalogue.Format.TASK -> "\n\nRuns via Clackpad's MediaPipe engine."
            ModelCatalogue.Format.UNKNOWN -> ""
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Download ${entry.name}?")
            .setMessage(
                "Size: ${ModelFitVerdict.humanBytes(entry.sizeBytes)}. This downloads over Wi-Fi or " +
                "mobile data/roaming (whichever you're on) — connect to Wi-Fi first if you'd rather not " +
                "use mobile data for a file this size. The model runs fully on-device once downloaded; " +
                "nothing in it is ever sent anywhere. Clackpad keeps one local model at a time, so this " +
                "replaces any local model you already have." + runtimeNote + licenseNote
            )
            .setPositiveButton("Download") { _, _ ->
                currentDownloadCatalogueId = entry.id
                if (entry.format == ModelCatalogue.Format.TASK) {
                    prefs.edit().putString("localmodel_url", entry.downloadUrl).apply()
                }
                downloadModel(entry.downloadUrl, entry.format, statusTv) {
                    prefs.edit()
                        .putBoolean("localmodel_enabled", true)
                        .putString("localmodel_catalogue_id", entry.id)
                        .apply()
                    toast("${entry.name} downloaded and set as your local model.")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun cancelModelDownload(entryId: String, statusTv: TextView) {
        if (!isDownloadingEntry(entryId)) return
        val id = currentDownloadId ?: return
        val format = currentDownloadFormat ?: ModelCatalogue.Format.TASK
        val dm = getSystemService(DOWNLOAD_SERVICE) as android.app.DownloadManager
        runCatching { dm.remove(id) }
        runCatching { java.io.File(getExternalFilesDir(null), localModelPartName(format)).delete() }
        // Clearing this is the actual cancel signal: the next poll tick (at
        // most 800ms away — see pollModelDownload) sees `currentDownloadId
        // != id`, stops the network indicator, and stops rescheduling itself.
        currentDownloadId = null
        currentDownloadCatalogueId = null
        currentDownloadFormat = null
        statusTv.text = "Status: cancelled"; statusTv.setTextColor(SUB)
        toast("Download cancelled.")
        reRenderSection()
    }

    private fun deleteActiveModel() {
        LocalModelAi.reset(); LocalModelAi.modelFile(this).delete()
        LocalGgufAi.reset(this); LocalGgufAi.modelFile(this).delete()
        prefs.edit().putBoolean("localmodel_enabled", false).remove("localmodel_catalogue_id").apply()
        notifyChanged(); toast("Model deleted."); showSection("ai")
    }

    private fun showIncompatibleInfoDialog(entry: ModelCatalogue.Entry) {
        val body = when {
            entry.format == ModelCatalogue.Format.GGUF && !LocalGgufAi.deviceAbiSupported() ->
                "Not usable on this device.\n\n" +
                "This is a .gguf file, which Clackpad runs via a native llama.cpp engine built only " +
                "for 64-bit ARM (arm64-v8a) devices — the same restriction the model this engine was " +
                "ported from ships with. This device doesn't report that ABI, so Clackpad won't offer " +
                "a download that would sit on disk unable to run."
            entry.format == ModelCatalogue.Format.UNKNOWN ->
                "Not usable by Clackpad yet.\n\n" +
                "This file's format isn't recognized as either a MediaPipe .task bundle or a llama.cpp " +
                ".gguf file, so Clackpad won't offer a download that would not work."
            else ->
                "Not usable by Clackpad yet."
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(entry.name)
            .setMessage(
                body + "\n\n" +
                (entry.license?.let { "License: $it\n\n" } ?: "") +
                (entry.hfRepo?.let { "Source: $it\n\n" } ?: "") +
                (entry.note.takeIf { it.isNotBlank() }?.let { "Note: $it" } ?: "")
            )
            .setPositiveButton("OK", null)
            .show()
    }

    /** A labelled text field for the bring-your-own-AI config (key field is masked). */
    private fun byoField(label: String, key: String, hintText: String, secret: Boolean, d: Float): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, (8*d).toInt(), 0, (4*d).toInt())
        }
        wrap.addView(TextView(this).apply {
            text = label.uppercase(); textSize = 12f; setTextColor(SUB)
            letterSpacing = 0.06f; setTypeface(null, Typeface.BOLD)
        })
        wrap.addView(EditText(this).apply {
            setText(prefs.getString(key, "") ?: "")
            hint = hintText
            setTextColor(FG); setHintTextColor(Color.parseColor("#555566")); textSize = 15f
            setBackgroundColor(CARD)
            setPadding((12*d).toInt(), (12*d).toInt(), (12*d).toInt(), (12*d).toInt())
            inputType = if (secret)
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            addTextChangedListener(simpleWatcher { prefs.edit().putString(key, it.trim()).apply(); notifyChanged() })
        })
        return wrap
    }

    // ── Privacy: per-app rules (P2.4) ──────────────────────────────────────────
    // Rules are stored/queried via AppPrivacyRules (AppPrivacyRules.kt) — a
    // teammate's P2.1 privateMode computation calls
    // AppPrivacyRules.isNeverLearnApp(ctx, pkg) / isForceIncognitoApp(ctx, pkg)
    // directly from HorizKeebService. This screen is just CRUD over that store.
    private fun buildPrivacy(d: Float) {
        add(hint("Set rules for specific apps: never learn from what you type there, or force full incognito (no clipboard capture, no AI context, no voice dictation) the moment that app is focused. Nothing here is on by default, and nothing is added without you tapping something.", d))

        // P2.2 — clip-history retention. Enforcement lives in HorizKeebService's
        // purgeExpiredClips() (SharedPreferences "clip_expiry", read by both
        // buildConfigJson() and KbConfig.buildPreviewJson() for consistency with
        // every other [CFG] key, though JS itself doesn't act on it).
        add(carSelect("Clipboard", "clip_expiry", "24h", listOf(
            Opt("off", "Off", seg = "Off"),
            Opt("1h", "1 Hour", seg = "1h"),
            Opt("24h", "24 Hours", seg = "24h"),
            Opt("7d", "7 Days", seg = "7d")
        ), d, "Clackpad's on-device clipboard history automatically forgets items older than this. \"Off\" keeps them until you delete them yourself or hit Clear all. Card numbers, one-time codes and long token-looking pastes are also masked (••••) in the Clipboard tab until you tap to reveal them — and nothing is captured at all while a password or incognito field is focused."))

        // P8.1 — typed-content recovery. DEFAULT OFF, and that is load-bearing:
        // this screen's own hint above promises "Nothing here is on by default",
        // docs/data-safety.md says "Data collected: None", and re-entry item 5
        // (real-device verification of the gating) cannot be met in the build
        // environment — so nothing retains anything until a human deliberately
        // turns it on. carSelect rather than boolCar because the window length and
        // the on/off are the same decision, and carSelect makes "Off" a
        // first-class, visually destructive-red segment. Enforcement lives in
        // HorizKeebService's recoveryArmed()/purgeExpiredRecoveryLocked();
        // buildConfigJson() and KbConfig.buildPreviewJson() both carry the key.
        add(carSelect("Text recovery", "recovery_window", "off", listOf(
            Opt("off", "Off", seg = "Off", danger = true),
            Opt("60s", "1 Minute", seg = "1 min"),
            Opt("5m", "5 Minutes", seg = "5 min")
        ), d, "Keeps a short, in-memory copy of text YOU typed on this keyboard and then deleted, " +
            "so you can put it back from the Recovery tab. Only ever holds what this keyboard typed — " +
            "never pasted, autofilled or pre-existing text, and nothing at all from password or " +
            "incognito fields. Recovered text stays inside the app you typed it in. " +
            "At most 5 entries, always shown as •••• until you tap to reveal, " +
            "never written to storage, never in a settings backup, and cleared whenever the keyboard " +
            "restarts. Note: switching away from a field also saves the draft you typed there, even " +
            "if the app kept it. Off by default."))

        add(sectionHeader("Curated presets", d))
        add(hint("A short, illustrative list of well-known authenticator and password-manager apps — not exhaustive, and deliberately NOT including banking apps (too many, too regional, impossible to keep current). Checks only what's actually installed on this device; adds nothing until you confirm.", d))
        add(actionButton("Check for known sensitive apps", d) { checkCuratedPresets() })

        add(sectionHeader("Per-app rules", d))
        add(actionButton("+ Add app rule", d) { showAppPickerDialog { pkg, label ->
            AppPrivacyRules.addOrUpdateRule(this, AppPrivacyRule(pkg, neverLearn = true, forceIncognito = true))
            toast("Added a rule for $label."); showSection("privacy")
        } })
        val rules = AppPrivacyRules.loadRules(this).sortedBy { it.packageName }
        if (rules.isEmpty()) {
            add(hint("No per-app rules yet.", d))
        } else {
            add(sectionHeader("${rules.size} rule${if (rules.size == 1) "" else "s"}", d))
            rules.forEach { add(privacyRuleRow(it, d)) }
        }

        buildNetworkActivity(d)
    }

    /**
     * P2.5b — "Privacy activity" view onto the P2.5a network-egress audit log
     * (`NetworkAudit.kt`). Kept inside the existing Privacy section rather
     * than a separate screen, per this phase's own house style (P2.1–P2.4
     * are all here too) — a second privacy-adjacent entry point would just
     * be more places to look for the same thing.
     *
     * This is a LOCAL, on-device log only — nothing rendered here is itself
     * transmitted anywhere; it exists purely so the user can see, in their
     * own words, exactly when Clackpad made one of its few opt-in network
     * calls and to which host. "Clear log" (below) wipes it — matching every
     * other destructive action in this screen, it acts immediately, no
     * confirmation dialog, same as e.g. "Remove" on a per-app rule above.
     */
    private fun buildNetworkActivity(d: Float) {
        add(sectionHeader("Network activity", d))
        add(hint("Clackpad makes a network call only for things you explicitly turn on: your own AI endpoint (\"Bring your own AI\"), a model URL you paste in AI settings, or a one-time on-device model download (handwriting recognition, or Gemini Nano / AICore rewriting) the first time you use that feature. Nothing here is transmitted anywhere — this is a log of what already happened, kept only on this device, so you can check it yourself.", d))

        if (!BuildConfig.CLACKPAD_DEBUG_METRICS) {
            add(hint("Logging below is compiled into debug builds only, so this list isn't one more thing a release build persists about you. This build will always show empty here below, whether or not a call above has ever actually fired.", d))
        }

        val events = NetworkAudit.readPersisted(this).sortedByDescending { it.atMs }
        val byoEvents = events.filter { it.site == "RemoteAi.chat" }
        val modelSites = setOf("SettingsActivity.downloadModel", "AiEngine.downloadFeature", "InkRecognizer.modelDownload")
        val modelEvents = events.filter { it.site in modelSites }

        add(sectionHeader("Bring-your-own AI", d))
        val lastByo = byoEvents.firstOrNull()
        if (lastByo == null) {
            add(hint("No BYO-AI requests logged.", d))
        } else {
            add(networkEventRow(lastByo, d))
            if (byoEvents.size > 1) add(hint("+ ${byoEvents.size - 1} earlier request${if (byoEvents.size - 1 == 1) "" else "s"} in the log.", d))
        }

        add(sectionHeader("Model downloads", d))
        if (modelEvents.isEmpty()) {
            add(hint("No model downloads logged.", d))
        } else {
            modelEvents.take(20).forEach { add(networkEventRow(it, d)) }
        }

        add(sectionHeader("GIFs", d))
        add(hint("Clackpad's GIF picker (My GIFs) only ever shows GIFs you've imported into local storage — there is no GIF search and no network call of any kind behind it, so there is nothing to log here, ever.", d))

        add(actionButton("Clear log", d) {
            NetworkAudit.clear(this)
            toast("Network activity log cleared.")
            showSection("privacy")
        })
    }

    /** Friendly label for a NetworkAudit.NetworkEvent's raw `site` id — the
     *  same four strings NetworkAudit.kt's kdoc documents as the definitive
     *  call-site list. Falls back to the raw id for forward-compat with any
     *  future site this UI hasn't been updated to name yet. */
    private fun networkAuditSiteLabel(site: String): String = when (site) {
        "RemoteAi.chat" -> "Bring-your-own AI request"
        "SettingsActivity.downloadModel" -> "On-device model download (pasted URL)"
        "AiEngine.downloadFeature" -> "On-device AI feature download (Gemini Nano / AICore)"
        "InkRecognizer.modelDownload" -> "Handwriting recognition model download"
        else -> site
    }

    /** One logged network-egress event: a compact read-only card with a
     *  friendly label, timestamp, and destination host (never the full
     *  endpoint URL/path/query — NetworkAudit.record only ever stores a bare
     *  host, see its kdoc). There is no per-row delete; "Clear log" in
     *  [buildNetworkActivity] wipes the whole log at once. */
    private fun networkEventRow(ev: NetworkAudit.NetworkEvent, d: Float): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#101018")); cornerRadius = 12*d
                setStroke((1*d).toInt(), Color.parseColor("#23202F"))
            }
            setPadding((14*d).toInt(), (10*d).toInt(), (14*d).toInt(), (10*d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8*d).toInt() }
        }
        card.addView(TextView(this).apply {
            text = networkAuditSiteLabel(ev.site); textSize = 14f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = "${formatAuditTime(ev.atMs)}  ·  ${ev.host}"; textSize = 12f; setTextColor(SUB)
        })
        return card
    }

    /** "MMM d, yyyy HH:mm" in the device's local time/format conventions. */
    private fun formatAuditTime(atMs: Long): String =
        if (atMs <= 0L) "unknown time"
        else android.text.format.DateFormat.format("MMM d, yyyy HH:mm", atMs).toString()

    /** One app's rule: label/package header + Remove, then two independent toggles. */
    private fun privacyRuleRow(rule: AppPrivacyRule, d: Float): View {
        val label = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(rule.packageName, 0)).toString()
        }.getOrDefault(rule.packageName)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#101018")); cornerRadius = 14*d
                setStroke((1*d).toInt(), Color.parseColor("#23202F"))
            }
            setPadding((14*d).toInt(), (12*d).toInt(), (14*d).toInt(), (10*d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10*d).toInt() }
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@SettingsActivity).apply {
                text = label; textSize = 15f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(this@SettingsActivity).apply {
                text = rule.packageName; textSize = 11.5f; setTextColor(SUB)
            })
        })
        head.addView(TextView(this).apply {
            text = "Remove"; textSize = 13f; setTextColor(RED)
            setPadding((10*d).toInt(), (6*d).toInt(), (10*d).toInt(), (6*d).toInt())
            isClickable = true
            setOnClickListener {
                AppPrivacyRules.removeRule(this@SettingsActivity, rule.packageName)
                showSection("privacy")
            }
        })
        card.addView(head)
        card.addView(privacyToggleRow("Never learn from this app", rule.neverLearn, d) { on ->
            updatePrivacyRule(rule.packageName) { it.copy(neverLearn = on) }
        })
        card.addView(privacyToggleRow("Force incognito in this app", rule.forceIncognito, d) { on ->
            updatePrivacyRule(rule.packageName) { it.copy(forceIncognito = on) }
        })
        return card
    }

    private fun updatePrivacyRule(pkg: String, transform: (AppPrivacyRule) -> AppPrivacyRule) {
        val updated = AppPrivacyRules.loadRules(this).map { if (it.packageName == pkg) transform(it) else it }
        AppPrivacyRules.saveRules(this, updated)
    }

    /** Compact inline On/Off pair — same idiom as [boolCar] but bound to a plain
     *  callback instead of a SharedPreferences key (rule fields live inside the
     *  "app_privacy_rules" JSON blob, not as their own pref keys). */
    private fun privacyToggleRow(label: String, current: Boolean, d: Float, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8*d).toInt(), 0, 0)
        }
        row.addView(TextView(this).apply {
            text = label; textSize = 13.5f; setTextColor(SUB)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = 10*d; setColor(SEG) }
            setPadding((3*d).toInt(), (3*d).toInt(), (3*d).toInt(), (3*d).toInt())
        }
        lateinit var offTv: TextView; lateinit var onTv: TextView
        fun cell(text: String) = TextView(this).apply {
            this.text = text; textSize = 12f; gravity = Gravity.CENTER
            setPadding((12*d).toInt(), (5*d).toInt(), (12*d).toInt(), (5*d).toInt())
            isClickable = true
        }
        offTv = cell("Off"); onTv = cell("On")
        fun restyle(on: Boolean) {
            onTv.background = GradientDrawable().apply { cornerRadius = 8*d; setColor(if (on) ACCENT else Color.TRANSPARENT) }
            offTv.background = GradientDrawable().apply { cornerRadius = 8*d; setColor(if (!on) Color.parseColor("#3A3550") else Color.TRANSPARENT) }
            onTv.setTextColor(if (on) Color.WHITE else SUB)
            offTv.setTextColor(if (!on) FG else SUB)
        }
        onTv.setOnClickListener { onChange(true); restyle(true) }
        offTv.setOnClickListener { onChange(false); restyle(false) }
        restyle(current)
        seg.addView(offTv); seg.addView(onTv)
        row.addView(seg)
        return row
    }

    /** Checks which CURATED_PRESET packages are actually installed and, only on
     *  explicit confirmation, bulk-adds neverLearn+forceIncognito rules for just
     *  those. Never touches a package that isn't installed; never adds silently. */
    private fun checkCuratedPresets() {
        val pm = packageManager
        val installed = AppPrivacyRules.CURATED_PRESET.filter { pkg ->
            runCatching { pm.getApplicationInfo(pkg, 0); true }.getOrDefault(false)
        }
        if (installed.isEmpty()) { toast("None of the curated preset apps are installed on this device."); return }
        val existing = AppPrivacyRules.loadRules(this).map { it.packageName }.toSet()
        val addable = installed.filterNot { it in existing }
        if (addable.isEmpty()) { toast("All installed preset apps already have a rule."); return }
        val labels = addable.map { pkg ->
            runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Add ${addable.size} rule${if (addable.size == 1) "" else "s"}?")
            .setMessage("Found installed: ${labels.joinToString(", ")}\n\nEach gets \"Never learn\" and \"Force incognito\" turned on. You can adjust or remove any of them afterward.")
            .setPositiveButton("Add") { _, _ ->
                addable.forEach { pkg -> AppPrivacyRules.addOrUpdateRule(this, AppPrivacyRule(pkg, neverLearn = true, forceIncognito = true)) }
                toast("Added ${addable.size} rule${if (addable.size == 1) "" else "s"}.")
                showSection("privacy")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Apps with a launcher icon (the standard "installed, user-facing apps"
     *  set), sorted by label. Resolved fresh on each picker open — the device's
     *  installed-app list rarely changes mid-session and this keeps things simple. */
    private fun launchableApps(): List<Triple<String, String, android.graphics.drawable.Drawable?>> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
        return runCatching {
            pm.queryIntentActivities(intent, 0).mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
                val icon = runCatching { ri.loadIcon(pm) }.getOrNull()
                Triple(pkg, label, icon)
            }.distinctBy { it.first }.sortedBy { it.second.lowercase() }
        }.getOrDefault(emptyList())
    }

    /** A simple search-filterable app picker dialog: icon + name + package per
     *  row. No app-picker pattern existed elsewhere in the codebase to reuse
     *  (checked: no AlertDialog/ListView/Filterable usage anywhere prior to this
     *  file), so this is a small purpose-built one, matching the app's existing
     *  flat-list-in-a-dialog idioms (plain LinearLayout rows, no RecyclerView). */
    private fun showAppPickerDialog(onPick: (pkg: String, label: String) -> Unit) {
        val d = density
        val apps = launchableApps()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((4*d).toInt(), (4*d).toInt(), (4*d).toInt(), 0)
        }
        val filterEt = EditText(this).apply {
            hint = "Search apps…"; setHintTextColor(SUB); setTextColor(FG); textSize = 15f
            background = GradientDrawable().apply { cornerRadius = 10*d; setColor(SEG) }
            setPadding((14*d).toInt(), (10*d).toInt(), (14*d).toInt(), (10*d).toInt())
            setSingleLine(true)
        }
        container.addView(filterEt)
        val listHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroller = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (380*d).toInt()
            ).apply { topMargin = (8*d).toInt() }
            addView(listHolder)
        }
        container.addView(scroller)

        lateinit var dialog: android.app.AlertDialog
        fun rowFor(pkg: String, label: String, icon: android.graphics.drawable.Drawable?): View {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setPadding((6*d).toInt(), (10*d).toInt(), (6*d).toInt(), (10*d).toInt())
                setOnClickListener { dialog.dismiss(); onPick(pkg, label) }
            }
            row.addView(ImageView(this).apply {
                icon?.let { setImageDrawable(it) }
                layoutParams = LinearLayout.LayoutParams((34*d).toInt(), (34*d).toInt())
                    .apply { rightMargin = (12*d).toInt() }
            })
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@SettingsActivity).apply { text = label; textSize = 15f; setTextColor(FG) })
                addView(TextView(this@SettingsActivity).apply { text = pkg; textSize = 11f; setTextColor(SUB) })
            })
            return row
        }
        val rows = apps.map { (pkg, label, icon) -> Triple(pkg, label, rowFor(pkg, label, icon)) }
        rows.forEach { (_, _, v) -> listHolder.addView(v) }
        if (rows.isEmpty()) listHolder.addView(hint("No launchable apps found.", d))

        filterEt.addTextChangedListener(simpleWatcher { q ->
            val ql = q.trim().lowercase()
            rows.forEach { (pkg, label, v) ->
                v.visibility = if (ql.isEmpty() || label.lowercase().contains(ql) || pkg.lowercase().contains(ql))
                    View.VISIBLE else View.GONE
            }
        })

        dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Add app rule")
            .setView(container)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.show()
    }

    private fun buildAdvanced(d: Float) {
        add(sectionHeader("Backup & Restore", d))
        add(actionButton("Save configuration to file", d) { exportConfig() })
        add(actionButton("Load configuration from file", d) { importConfigPick() })
        add(hint("Saves all settings as a .json, or loads one to restore them. You can also open a saved Clackpad config from Files.", d))

        add(sectionHeader("Play", d))
        add(actionButton("Clackpad Culture typing game", d) {
            startActivity(Intent(this, GameActivity::class.java))
        })
        add(hint("A microscope typing-survival game where the keyboard is the controller.", d))
        add(actionButton("Plain typing speed test", d) {
            startActivity(Intent(this, TypingGameActivity::class.java))
        })

        add(sectionHeader("Troubleshooting", d))
        add(boolCar("Use simple keyboard", "force_fallback_keyboard", false, d,
            "Skip the full keyboard and always use the plain recovery keyboard. For troubleshooting."))

        buildProSection(d)
    }

    /** Clackpad Pro — one-time unlock. Lists perks; shows Unlock (with live price)
     *  or an "unlocked" state, plus Restore. The whole keyboard stays free. */
    private fun buildProSection(d: Float) {
        add(sectionHeader("Clackpad Pro", d))
        val pro = prefs.getBoolean("pro_unlocked", false)
        add(hint("Clackpad is free forever: every key, gesture, the trackpad and glide typing. Pro is a one-time unlock that makes it yours and supports development.", d))

        // `soon = true` marks a perk that is announced but NOT yet shippable, so
        // the purchase page never implies it is buyable today. The Audio Effects
        // and Haptics Workbench is WIP (owner-confirmed): it is listed because it
        // is part of what the one-time unlock will include, and flagged because
        // charging for it while it does not exist would be a false claim about a
        // paid product. Delete the flag — not the line — when it ships.
        val perks = listOf(
            "Hide the chin watermark, or engrave your own name" to false,
            "Custom chin skins & your own background image" to false,
            "Custom colours everywhere (keys, glow, trackball, caps LED)" to false,
            "Custom key-press sounds" to false,
            "Design and use your own key sound effects and haptics with the Audio Effects and Haptics Workbench" to true,
            "Marble & glowing trackball finishes" to false,
            "On-device AI tools where supported" to false
        )
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 16*d
                colors = intArrayOf(0xFF241F45.toInt(), 0xFF15131F.toInt())
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                setStroke((1*d).toInt(), ACCENT)
            }
            setPadding((18*d).toInt(), (16*d).toInt(), (18*d).toInt(), (16*d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6*d).toInt() }
        }
        card.addView(TextView(this).apply {
            text = if (pro) "Clackpad Pro unlocked" else "Clackpad Pro"
            textSize = 19f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
        })
        perks.forEach { (p, soon) ->
            card.addView(TextView(this).apply {
                // A "coming soon" perk stays SUB-coloured even once Pro is
                // unlocked — the other bullets brighten to FG to read as "yours
                // now", and this one is honestly not yours yet.
                text = if (soon) "•  $p  — coming soon" else "•  $p"
                textSize = 14f
                setTextColor(if (pro && !soon) FG else SUB)
                setPadding(0, (7*d).toInt(), 0, 0)
            })
        }
        add(card)

        if (pro) {
            add(hint("Thank you for supporting Clackpad ♥", d))
            return
        }

        // store flavors (docs/ARCHITECTURE_NOTES.md "Flavor design"): the `foss`
        // build's BillingManager stub has STORE_BILLING_SUPPORTED=false and no
        // billing flow at all, so this branch never touches billing?.priceText
        // (no price fetch) and shows a disabled, honestly-labelled placeholder
        // instead of a button that would promise a purchase this store can't
        // make. `pro_unlocked` itself is unaffected — the `if (pro)` branch
        // above already handles a truthy flag from e.g. a restored backup on
        // either flavor, without ever reaching here.
        if (!BillingManager.STORE_BILLING_SUPPORTED) {
            add(actionButton("Pro unlock — coming soon on this store", d) {}.apply {
                isEnabled = false
                alpha = 0.5f
            })
            add(hint("This build doesn't include Play Billing, so Clackpad Pro isn't purchasable from here yet. The whole keyboard stays free either way.", d))
            return
        }

        val price = billing?.priceText ?: "$4.99"
        add(actionButton("Unlock Clackpad Pro ($price, one-time)", d) {
            val ok = billing?.launchPurchase(this) ?: false
            if (!ok) toast("Pro will be purchasable once the app is live on Play. Hang tight!")
        })
        add(stepLink("Restore purchase", "", d).apply {
            text = "Restore purchase"
            setOnClickListener { billing?.queryOwned(); toast("Checking your purchases…") }
        })
    }

    private fun buildAbout(d: Float) {
        // Immersive hero: the keycap mark front and centre, name, version pill.
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (26*d).toInt(), 0, (14*d).toInt())
        }
        val logoId = resources.getIdentifier("ic_launcher", "mipmap", packageName)
        if (logoId != 0) hero.addView(ImageView(this).apply {
            setImageResource(logoId)
            layoutParams = LinearLayout.LayoutParams((118*d).toInt(), (118*d).toInt())
                .apply { bottomMargin = (14*d).toInt() }
        })
        hero.addView(TextView(this).apply {
            text = "Clackpad"; textSize = 30f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
            letterSpacing = 0.04f
        })
        hero.addView(TextView(this).apply {
            text = "The tactile split keyboard"; textSize = 14f; setTextColor(SUB)
            gravity = Gravity.CENTER; setPadding(0, (4*d).toInt(), 0, (10*d).toInt())
        })
        hero.addView(TextView(this).apply {
            text = "Version ${appVersion()}"; textSize = 12.5f; setTextColor(ACCENT)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = 20*d; setColor(0x1F8E7BFF)
                setStroke((1*d).toInt(), 0x668E7BFF.toInt())
            }
            setPadding((16*d).toInt(), (6*d).toInt(), (16*d).toInt(), (6*d).toInt())
        })
        add(hero)
        add(hint("Metallic keycaps, a joystick & optical trackpad, glide typing and on-device AI. No keystrokes leave your device; nothing is collected, stored, or shared.", d))

        add(sectionHeader("Interface Language", d))
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            add(carSelect(null, "app_lang", "", listOf(
                Opt("", "System", seg = "Auto"),
                Opt("en", "English", seg = "En"),
                Opt("hi", "Hindi", seg = "Hi"),
                Opt("es", "Spanish", seg = "Es"),
                Opt("de", "German", seg = "De")
            ), d, "Language of this app's screens. Translations are rolling out; untranslated text stays in English.", onPick = { v ->
                runCatching {
                    val lm = getSystemService(android.app.LocaleManager::class.java)
                    lm.applicationLocales = if (v.isBlank()) android.os.LocaleList.getEmptyLocaleList()
                        else android.os.LocaleList.forLanguageTags(v)
                }
            }))
        } else {
            add(hint("On this Android version the app follows the system language (change it in Android Settings).", d))
        }

        add(sectionHeader("Contact", d))
        add(stepLink("Email: hello@mdhv.xyz", "mailto:hello@mdhv.xyz", d))

        add(sectionHeader("More from mdhv", d))
        add(appCard("ic_animalcules", "Animalcules", "A living world of microbes in your pocket.",
            "https://mdhv.xyz/animalcules", d))
        add(appCard("ic_ide", "mdhv IDE", "A real code editor & LLM playground for mobile.",
            "https://mdhv.xyz", d))

        add(sectionHeader("Links", d))
        add(stepLink("Website: mdhv.xyz", "https://mdhv.xyz", d))
        add(stepLink("Privacy policy", "https://mdhv.xyz/clackpad/privacy", d))
        add(hint("Icons: Streamline “Sharp” & Lucide sets (CC BY 4.0).", d))
    }

    private fun appVersion(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName ?: "" }.getOrDefault("")

    /** A tappable card promoting one of the developer's other apps. */
    private fun appCard(iconRes: String, name: String, tagline: String, url: String, d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#101018")); cornerRadius = 16*d
                setStroke((1*d).toInt(), Color.parseColor("#23202F"))
            }
            setPadding((16*d).toInt(), (14*d).toInt(), (16*d).toInt(), (14*d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8*d).toInt() }
            isClickable = true
            setOnClickListener {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
        // icon in a rounded tile
        val tile = android.widget.FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = 13*d
                colors = intArrayOf(0xFF2A2740.toInt(), 0xFF15131F.toInt())
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                setStroke((1*d).toInt(), 0x33FFFFFF)
            }
            layoutParams = LinearLayout.LayoutParams((48*d).toInt(), (48*d).toInt())
                .apply { rightMargin = (14*d).toInt() }
        }
        tile.addView(iconView(iconRes, 26, FG, d).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                (26*d).toInt(), (26*d).toInt(), Gravity.CENTER)
        })
        row.addView(tile)
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@SettingsActivity).apply {
                text = name; textSize = 16f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(this@SettingsActivity).apply {
                text = tagline; textSize = 12.5f; setTextColor(SUB)
            })
        })
        row.addView(TextView(this).apply {
            text = "↗"; textSize = 18f; setTextColor(ACCENT)
            setPadding((10*d).toInt(), 0, 0, 0)
        })
        return row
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
        // Use the monochrome vector (white asterisk on transparent) so the logo
        // looks crisp at any size and matches the adaptive icon's intent — not the
        // legacy keycap PNG which shows a white keycap with a black asterisk.
        val monoId = resources.getIdentifier("ic_launcher_monochrome", "drawable", packageName)
        val logoId = if (monoId != 0) monoId else resources.getIdentifier("ic_keys", "drawable", packageName)
        if (logoId != 0) {
            box.addView(ImageView(this).apply {
                setImageResource(logoId)
                setColorFilter(FG)
                layoutParams = LinearLayout.LayoutParams((sz*d).toInt(), (sz*d).toInt())
            })
        }
        return box
    }

    private data class Opt(
        val value: String, val label: String,
        val icon: String? = null, val swatch: Int? = null, val seg: String? = null,
        val danger: Boolean = false
    )

    /**
     * Car-button exclusive select (per the mockups): a flat dark bar of physical
     * segments split by tall metallic dividers. The chosen segment's glyph lights
     * up bright white — or red for a destructive “Off” — and its name shows
     * beneath. No highlight box. Writes [key] as a String pref unless [onPick] is
     * supplied (then the caller persists the derived value).
     */
    private fun carSelect(
        sectionTitle: String?, key: String, def: String, options: List<Opt>,
        d: Float, hintText: String?, caseInsensitive: Boolean = false,
        picker: Boolean = false, luminous: Boolean = false, onPick: ((String) -> Unit)? = null
    ): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (sectionTitle != null) wrap.addView(sectionHeader(sectionTitle, d))
        if (hintText != null) wrap.addView(hint(hintText, d))

        val labelBelow = TextView(this).apply {
            textSize = 14f; setTextColor(FG); gravity = Gravity.CENTER
            setPadding(0, (12*d).toInt(), 0, 0)
        }
        // The whole set is ONE physical bar. Buttons are divided by thin black
        // lines; a metallic fret-coloured pill sits on top of each line and is
        // ringed by a black outline the same thickness as the line, so it reads
        // as seated in the seam.
        val lineT = (2.5f*d).toInt().coerceAtLeast(2)
        val pillW = (8f*d).toInt().coerceAtLeast(7)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#212124"), Color.parseColor("#161618"))).apply { cornerRadius = 16*d }
            clipToOutline = true
        }
        val pillColors = fretPillColors(prefs.getString("fret_colorway", "silver") ?: "silver")
        // Colour choices don't belong in the metallic car bar (it read as a mess of
        // pills and bleeding panels). They render as discrete Hyle-style swatches:
        // rounded squares with the selected one ringed in accent, offset (kit .sw).
        val isColourRow = options.any { it.swatch != null }
        if (isColourRow) {
            wrap.addView(colourSwatchRow(key, def, options, d, caseInsensitive, picker, luminous, labelBelow, onPick),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (8*d).toInt() })
            wrap.addView(labelBelow)
            wrap.addView(spacer(d, 10))
            return wrap
        }
        // The SAME seated metallic pill as every other car-button. On colour rows
        // the area flanking the pill is filled with the neighbouring colours (not
        // dark) so the colour butts straight up to the pill — no grey/dark strip.
        fun divider(leftCol: Int?, rightCol: Int?): View {
            val fr = android.widget.FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(pillW, LinearLayout.LayoutParams.MATCH_PARENT)
            }
            if (isColourRow && leftCol != null && rightCol != null) {
                fr.addView(View(this).apply {   // left segment's colour
                    setBackgroundColor(darken(leftCol, 0.20f))
                    layoutParams = android.widget.FrameLayout.LayoutParams(
                        pillW/2, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START)
                })
                fr.addView(View(this).apply {   // right segment's colour
                    setBackgroundColor(darken(rightCol, 0.20f))
                    layoutParams = android.widget.FrameLayout.LayoutParams(
                        pillW - pillW/2, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END)
                })
            } else {
                fr.addView(View(this).apply {   // full-height black dividing line
                    setBackgroundColor(Color.BLACK)
                    layoutParams = android.widget.FrameLayout.LayoutParams(
                        lineT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL)
                })
            }
            fr.addView(View(this).apply {   // metallic seated pill on top, black-outlined
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, pillColors).apply {
                    cornerRadius = pillW/2f; setStroke(lineT, Color.BLACK)
                }
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    pillW, (54*d).toInt(), Gravity.CENTER)
            })
            return fr
        }
        val segViews = ArrayList<Triple<String, LinearLayout, Boolean>>()
        options.forEachIndexed { i, opt ->
            if (i > 0) container.addView(divider(options[i-1].swatch, opt.swatch))
            val seg = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                minimumHeight = (80*d).toInt(); isClickable = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setPadding((4*d).toInt(), (12*d).toInt(), (4*d).toInt(), (12*d).toInt())
            }
            when {
                opt.icon != null -> seg.addView(iconView(opt.icon, 38, SUB, d))
                opt.swatch != null -> { /* whole segment is filled with the colour in restyle() */ }
                // Only used where an icon truly can't convey it (ctrl/alt, languages):
                // render in refined SMALL CAPS, true to the car-button style.
                else -> seg.addView(TextView(this).apply {
                    text = (opt.seg ?: opt.label).uppercase(); textSize = 13f
                    letterSpacing = 0.10f; setTypeface(typeface, Typeface.BOLD)
                    setTextColor(SUB); gravity = Gravity.CENTER
                })
            }
            container.addView(seg)
            segViews.add(Triple(opt.value, seg, opt.danger))
        }
        val presetValues = options.map { it.value }
        // Optional "custom colour" segment that opens the HSV picker.
        if (picker) {
            container.addView(divider(options.lastOrNull()?.swatch, options.lastOrNull()?.swatch))
            val seg = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                minimumHeight = (80*d).toInt(); isClickable = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setPadding((4*d).toInt(), (12*d).toInt(), (4*d).toInt(), (12*d).toInt())
            }
            seg.addView(iconView("ic_dropper", 32, SUB, d))
            container.addView(seg)
            seg.setOnClickListener {
                val curC = runCatching { Color.parseColor(prefs.getString(key, def) ?: def) }.getOrDefault(ACCENT)
                ColorPickerDialog.show(this, curC) { c ->
                    prefs.edit().putString(key, String.format("#%06X", 0xFFFFFF and c)).apply()
                    onPick?.invoke(prefs.getString(key, def) ?: def)
                    reRenderSection()   // re-render to reflect the pick (keeps scroll)
                }
            }
            segViews.add(Triple("__custom__", seg, false))
        }

        fun isCustom(cur: String) = picker && presetValues.none {
            if (caseInsensitive) it.equals(cur, true) else it == cur
        }
        fun restyle() {
            val cur = prefs.getString(key, def) ?: def
            val custom = isCustom(cur)
            segViews.forEachIndexed { idx, (value, seg, danger) ->
                val sel = if (value == "__custom__") custom
                          else if (caseInsensitive) value.equals(cur, true) else value == cur
                val opt = if (value == "__custom__") null else options.getOrNull(idx)
                if (opt?.swatch != null) {
                    // whole segment filled edge-to-edge with the colour (selected gets
                    // a glossy sheen, others dimmed). Colour rows use full-height pill
                    // dividers so no grey strip flanks the colour.
                    seg.background = colourSegBg(opt.swatch, sel, d, luminous)
                } else {
                    // the eyedropper shows the chosen colour when a custom value is active
                    val tint = if (value == "__custom__" && sel)
                            runCatching { Color.parseColor(cur) }.getOrDefault(FG)
                        else if (sel) (if (danger) RED else FG) else SUB
                    when (val child = seg.getChildAt(0)) {
                        is ImageView -> child.setColorFilter(tint)
                        is TextView -> child.setTextColor(tint)
                        else -> {}
                    }
                }
            }
            labelBelow.text = if (custom) "Custom  $cur"
                else options.firstOrNull {
                    if (caseInsensitive) it.value.equals(cur, true) else it.value == cur
                }?.label ?: ""
        }

        segViews.forEach { (value, seg, _) ->
            if (value == "__custom__") return@forEach   // its own handler opens the picker
            seg.setOnClickListener {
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
        wrap.addView(spacer(d, 10))
        return wrap
    }

    /** Function-strip order editor: six chips; tap one then another to swap. */
    private fun stripOrderEditor(d: Float): View {
        val names = mapOf(
            "shift" to "Shift", "sym" to "?123", "emoji" to "Emoji",
            "tools" to "Tools", "hand" to "1-hand", "punct" to ".,?")
        val defOrder = listOf("shift","sym","emoji","tools","hand","punct")
        fun readOrder(): MutableList<String> {
            val cur = (prefs.getString("strip_order", null) ?: "").split(",").map { it.trim() }
            return if (cur.size == 6 && cur.toSet() == defOrder.toSet()) cur.toMutableList()
                   else defOrder.toMutableList()
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (8*d).toInt(), 0, (4*d).toInt())
        }
        var picked = -1
        lateinit var restyle: () -> Unit
        val chips = ArrayList<TextView>()
        val order = readOrder()
        fun chipBg(state: Int) = GradientDrawable().apply {   // 0 idle, 1 picked
            cornerRadius = 14*d
            setColor(if (state == 1) SEGSEL else SEG)
            setStroke(((if (state == 1) 1.8f else 1f)*d).toInt(),
                if (state == 1) ACCENT else Color.parseColor("#2A2738"))
        }
        restyle = {
            chips.forEachIndexed { i, c ->
                c.text = names[order[i]] ?: order[i]
                c.background = chipBg(if (i == picked) 1 else 0)
                c.setTextColor(if (i == picked) FG else Color.parseColor("#B7B3CC"))
            }
        }
        for (i in 0 until 6) {
            val c = TextView(this).apply {
                textSize = 13f; gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, (12*d).toInt(), 0, (12*d).toInt())
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins((3*d).toInt(), 0, (3*d).toInt(), 0) }
                setOnClickListener {
                    if (picked < 0) { picked = i }
                    else if (picked == i) { picked = -1 }
                    else {
                        val tmp = order[picked]; order[picked] = order[i]; order[i] = tmp
                        picked = -1
                        prefs.edit().putString("strip_order", order.joinToString(",")).apply()
                        notifyChanged()
                    }
                    restyle()
                }
            }
            chips.add(c); row.addView(c)
        }
        restyle()
        return row
    }

    /**
     * Hyle tactile-kit swatch row (.sw idiom): 40dp rounded-square colour chips,
     * the selected one ringed by a 2dp accent outline held off the chip by a
     * 3dp gap. Ends with an eyedropper chip when [picker] is set, which shows
     * the active custom colour. Scrolls horizontally if the row overflows.
     */
    private fun colourSwatchRow(
        key: String, def: String, options: List<Opt>, d: Float,
        caseInsensitive: Boolean, picker: Boolean, luminous: Boolean,
        labelBelow: TextView, onPick: ((String) -> Unit)?
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((2*d).toInt(), (2*d).toInt(), (2*d).toInt(), (2*d).toInt())
        }
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            addView(row)
        }
        val OUT = (50*d).toInt(); val CHIP = (40*d).toInt()
        data class Sw(val value: String, val host: android.widget.FrameLayout, val chip: View, val isCustom: Boolean)
        val sws = ArrayList<Sw>()
        val presetValues = options.map { it.value }
        fun isCustomActive(cur: String) = picker && presetValues.none {
            if (caseInsensitive) it.equals(cur, true) else it == cur
        }
        fun chipBg(color: Int, lum: Boolean): GradientDrawable =
            if (lum) GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(lighten(color, 0.55f), color, darken(color, 0.35f))).apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                setGradientCenter(0.38f, 0.32f); gradientRadius = 26 * d
                cornerRadius = 8*d; setStroke((1*d).toInt().coerceAtLeast(1), 0x2EFFFFFF)
            }
            else GradientDrawable().apply {
                setColor(color); cornerRadius = 8*d
                setStroke((1*d).toInt().coerceAtLeast(1), 0x2EFFFFFF)
            }
        fun ringBg(on: Boolean): GradientDrawable? = if (!on) null else GradientDrawable().apply {
            setColor(Color.TRANSPARENT); cornerRadius = 12*d
            setStroke((2*d).toInt().coerceAtLeast(2), ACCENT)
        }
        fun addChip(value: String, chip: View, isCustom: Boolean) {
            val host = android.widget.FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(OUT, OUT).apply { rightMargin = (9*d).toInt() }
                isClickable = true
            }
            host.addView(chip, android.widget.FrameLayout.LayoutParams(CHIP, CHIP, Gravity.CENTER))
            row.addView(host)
            sws.add(Sw(value, host, chip, isCustom))
        }
        options.forEach { opt -> addChip(opt.value, View(this), false) }
        if (picker) addChip("__custom__", android.widget.FrameLayout(this), true)

        fun restyle() {
            val cur = prefs.getString(key, def) ?: def
            val custom = isCustomActive(cur)
            sws.forEachIndexed { i, sw ->
                val sel = if (sw.isCustom) custom
                    else if (caseInsensitive) sw.value.equals(cur, true) else sw.value == cur
                sw.host.background = ringBg(sel)
                if (sw.isCustom) {
                    val fr = sw.chip as android.widget.FrameLayout
                    fr.removeAllViews()
                    val base = if (custom) runCatching { Color.parseColor(cur) }.getOrDefault(ACCENT)
                               else Color.parseColor("#1E1E26")
                    fr.background = chipBg(base, false)
                    fr.addView(iconView("ic_dropper", 22, if (custom) Color.WHITE else SUB, d),
                        android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                } else {
                    val col = options[i].swatch ?: SUB
                    sw.chip.background = chipBg(col, luminous)
                    sw.chip.alpha = if (sel) 1f else 0.82f
                }
            }
            labelBelow.text = if (custom) "Custom  $cur"
                else options.firstOrNull {
                    if (caseInsensitive) it.value.equals(cur, true) else it.value == cur
                }?.label ?: ""
        }
        sws.forEach { sw ->
            sw.host.setOnClickListener {
                if (sw.isCustom) {
                    val curC = runCatching { Color.parseColor(prefs.getString(key, def) ?: def) }.getOrDefault(ACCENT)
                    ColorPickerDialog.show(this, curC) { c ->
                        prefs.edit().putString(key, String.format("#%06X", 0xFFFFFF and c)).apply()
                        onPick?.invoke(prefs.getString(key, def) ?: def)
                        restyle(); notifyChanged()
                    }
                } else {
                    prefs.edit().putString(key, sw.value).apply()
                    onPick?.invoke(sw.value)
                    restyle(); notifyChanged()
                }
            }
        }
        restyle()
        return scroller
    }

    /** Vertical metallic gradient for the car-button divider pills, matching the
     *  keyboard's fret colourways (silver / black / violet / forest / gold). */
    private fun fretPillColors(fretCw: String): IntArray = when (fretCw) {
        "black"  -> intArrayOf(0xFF3a3a3a.toInt(), 0xFF2a2a2a.toInt(), 0xFF151515.toInt())
        "violet" -> intArrayOf(0xFF8e80f0.toInt(), 0xFF6a5bd0.toInt(), 0xFF3a2d80.toInt())
        "forest" -> intArrayOf(0xFF6cba6e.toInt(), 0xFF4a8a4c.toInt(), 0xFF244a26.toInt())
        "gold"   -> intArrayOf(0xFFfbe89a.toInt(), 0xFFd4ad48.toInt(), 0xFF8a6b22.toInt())
        else     -> intArrayOf(0xFFe2e2e2.toInt(), 0xFFb0b0b0.toInt(), 0xFF6e6e6e.toInt()) // silver
    }

    private fun swatchBg(color: Int, selected: Boolean, d: Float) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(color)
        setStroke(((if (selected) 2.5f else 1f)*d).toInt(), if (selected) Color.WHITE else 0x44FFFFFF)
    }

    /**
     * Whole-button colour fill for colour car-selects; selected gets a white ring.
     * [luminous] gives a glossy radial "orb" finish so the trackball-colour buttons
     * read like the actual trackball (material honesty).
     */
    private fun colourSegBg(color: Int, selected: Boolean, d: Float, luminous: Boolean = false): GradientDrawable {
        // Selection is shown by GLOW, not a box: the chosen colour gets a bright
        // glossy sheen; the others are dimmed. No outline (the white ring was the
        // "boxed" look). Flush, edge-to-edge fill (rounded corners come from the
        // container's clipToOutline).
        val g = if (luminous) GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(lighten(color, if (selected) 0.72f else 0.45f), color,
                        darken(color, if (selected) 0.30f else 0.45f))).apply {
                    gradientType = GradientDrawable.RADIAL_GRADIENT
                    setGradientCenter(0.40f, 0.33f)
                    gradientRadius = 72 * d
                }
                // Flat, elegant solid panels (like the dark car-buttons), not glossy
                // plastic strips: a whisper of top sheen on the selected colour, the
                // rest a calm, slightly-dimmed solid. Selection reads from the sheen.
                else GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    if (selected) intArrayOf(lighten(color, 0.14f), color, darken(color, 0.06f))
                    else intArrayOf(darken(color, 0.20f), darken(color, 0.26f)))
        g.cornerRadius = 0f
        return g
    }
    private fun lighten(c: Int, f: Float): Int = Color.rgb(
        (Color.red(c)   + (255 - Color.red(c))   * f).toInt().coerceIn(0,255),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt().coerceIn(0,255),
        (Color.blue(c)  + (255 - Color.blue(c))  * f).toInt().coerceIn(0,255))
    private fun darken(c: Int, f: Float): Int = Color.rgb(
        (Color.red(c)   * (1 - f)).toInt().coerceIn(0,255),
        (Color.green(c) * (1 - f)).toInt().coerceIn(0,255),
        (Color.blue(c)  * (1 - f)).toInt().coerceIn(0,255))

    /**
     * Trackball-colour selector presented like a material library in a 3D tool:
     * each option is a lit preview sphere sitting on a small studio "stage" tile
     * (soft floor + contact shadow), in a grid. Glossy colour materials cast a
     * coloured glow; matte marble materials cast a dark ground shadow. The last
     * tile is an eyedropper for any custom colour. (Material honesty throughout.)
     */
    private fun orbPicker(key: String, def: String, d: Float): View {
        val presets = listOf(
            "#8E7BFF" to "Violet", "#6e6e6e" to "Graphite", "#E53935" to "Red",
            "#1E88E5" to "Blue", "#43A047" to "Green", "#F9A825" to "Gold",
            "marble:pearl" to "Pearl", "marble:onyx" to "Onyx")
        val items = presets + listOf("__pick__" to "Custom")
        val cur = prefs.getString(key, def) ?: def
        fun choose(v: String) { prefs.edit().putString(key, v).apply(); notifyChanged(); reRenderSection() }

        // Bare orbs (no cards) on a fixed-width slot each, so the selected one can
        // grow and glow without shifting its neighbours.
        val slot = (96*d).toInt()
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            setPadding(0, (12*d).toInt(), 0, (4*d).toInt()) }
        items.forEach { (v, label) ->
            val isCustom = v == "__pick__"
            val sel = if (isCustom) presets.none { it.first.equals(cur, true) } else v.equals(cur, true)
            val orbVal = if (isCustom && !sel) "__pick__" else if (isCustom) cur else v
            val baseColor = runCatching { Color.parseColor(if (v.startsWith("#")) v else cur) }.getOrDefault(ACCENT)
            rowv.addView(orbSlot(orbVal, label, sel, isCustom, baseColor, slot, d) {
                if (isCustom) {
                    val init = runCatching { Color.parseColor(cur) }.getOrDefault(ACCENT)
                    ColorPickerDialog.show(this, init) { c -> choose(String.format("#%06X", 0xFFFFFF and c)) }
                } else choose(v)
            })
        }
        scroller.addView(rowv)
        return scroller
    }

    /** One orb in a fixed-width slot: selected → bigger + a coloured glow halo. */
    private fun orbSlot(value: String, label: String, sel: Boolean, custom: Boolean,
                        baseColor: Int, slot: Int, d: Float, onTap: () -> Unit): View {
        val orbSz = ((if (sel) 70 else 48) * d).toInt()
        val box = (84*d).toInt()
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; isClickable = true
            layoutParams = LinearLayout.LayoutParams(slot, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { onTap() }
        }
        val frame = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(slot, box)
        }
        if (sel) {
            // coloured glow halo behind the chosen orb
            val glowC = if (custom) ACCENT else baseColor
            frame.addView(View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; gradientType = GradientDrawable.RADIAL_GRADIENT
                    gradientRadius = 44 * d
                    colors = intArrayOf((glowC and 0x00FFFFFF) or 0x99000000.toInt(), Color.TRANSPARENT)
                }
                layoutParams = android.widget.FrameLayout.LayoutParams((84*d).toInt(), (84*d).toInt(), Gravity.CENTER)
            })
        }
        frame.addView(View(this).apply {
            background = orbDrawable(value, baseColor, sel, d)
            layoutParams = android.widget.FrameLayout.LayoutParams(orbSz, orbSz, Gravity.CENTER)
        })
        if (custom) frame.addView(iconView("ic_dropper", 20, Color.WHITE, d).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams((20*d).toInt(), (20*d).toInt(), Gravity.CENTER)
        })
        outer.addView(frame)
        outer.addView(TextView(this).apply {
            text = label; textSize = 12.5f; gravity = Gravity.CENTER
            setTextColor(if (sel) ACCENT else SUB); setPadding(0, (6*d).toInt(), 0, 0)
        })
        return outer
    }

    /**
     * Keycap-shape picker as a horizontal strip of live mini-keycap previews
     * (matches the rows & rails tiles). Each tile draws a representative cap with
     * the shape's silhouette + gloss and an "A"; tap to select.
     */
    private fun keyShapeCards(d: Float): View {
        // Candy / Jellybean / Blocky are parked for now (revisiting later).
        val shapes = listOf(
            "soft" to "Soft", "sharp" to "Sharp", "angled" to "Angled")
        var cur = prefs.getString("key_style", "soft") ?: "soft"
        // Reset any parked shape so it can't override the colourway on the live keys.
        if (shapes.none { it.first == cur }) { cur = "soft"; prefs.edit().putString("key_style", "soft").apply() }
        val tile = (104*d).toInt()
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            setPadding(0, (10*d).toInt(), 0, (4*d).toInt()) }
        // Restyle the tiles in place on tap (no section re-render) so the strip's
        // horizontal scroll position never jumps back to the start.
        val tiles = ArrayList<Triple<String, android.widget.FrameLayout, TextView>>()
        fun restyleTiles() {
            tiles.forEach { (key, frame, lbl) ->
                val s = key.equals(cur, true)
                // Selection ring is drawn as a FOREGROUND overlay so the full-bleed
                // snapshot can't hide it (a background stroke would sit underneath).
                frame.foreground = GradientDrawable().apply {
                    cornerRadius = 16*d
                    setStroke(((if (s) 2.5f else 1f)*d).toInt(),
                        if (s) ACCENT else Color.parseColor("#2A2738"))
                }
                lbl.setTextColor(if (s) ACCENT else SUB)
            }
        }
        shapes.forEach { (key, label) ->
            val sel = key.equals(cur, true)
            val outer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (12*d).toInt() }
            }
            val frame = android.widget.FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 16*d
                    colors = intArrayOf(0xFF2B2B33.toInt(), 0xFF141418.toInt())
                    orientation = GradientDrawable.Orientation.TOP_BOTTOM
                    setStroke(((if (sel) 2.5f else 1f)*d).toInt(),
                        if (sel) ACCENT else Color.parseColor("#2A2738"))
                }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(tile, tile)
            }
            // A real 2×2 keycap snapshot (rendered from the live keyboard CSS by
            // tools/keycap-snapshot) so the preview is true-to-life.
            val snapId = resources.getIdentifier("keycap_$key", "drawable", packageName)
            if (snapId != 0) frame.addView(android.widget.ImageView(this).apply {
                setImageResource(snapId)
                // the snapshot already carries the keyboard's dark deck, so fill the
                // whole tile with it (CENTER_CROP) — reads as a real keyboard crop.
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
            }) else frame.addView(keyCluster(key, sel, d).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            })
            outer.addView(frame)
            val lbl = TextView(this).apply {
                text = label; textSize = 13f; gravity = Gravity.CENTER
                setTextColor(if (sel) ACCENT else SUB); setPadding(0, (9*d).toInt(), 0, 0)
            }
            outer.addView(lbl)
            tiles.add(Triple(key, frame, lbl))
            outer.setOnClickListener {
                cur = key
                prefs.edit().putString("key_style", key).apply()
                restyleTiles(); notifyChanged()   // live preview updates; no scroll jump
            }
            rowv.addView(outer)
        }
        restyleTiles()   // set the initial selection ring (foreground overlay)
        scroller.addView(rowv)
        return scroller
    }

    /** A clustered 2×2 of mini keycaps (Q W / A S) rendered in [shape]. */
    private fun keyCluster(shape: String, sel: Boolean, d: Float): View {
        val keyW = (30*d).toInt(); val keyH = (28*d).toInt(); val gap = (4*d).toInt()
        val letters = listOf(listOf("Q", "W"), listOf("A", "S"))
        fun key(ch: String): View {
            val fr = android.widget.FrameLayout(this).apply {
                background = keycapPreview(shape, keyH, d)
                layoutParams = LinearLayout.LayoutParams(keyW, keyH).apply { rightMargin = gap }
            }
            fr.addView(TextView(this).apply {
                text = ch; textSize = 12f
                setTextColor(if (sel) FG else Color.parseColor("#D8D8E0"))
                setTypeface(null, Typeface.BOLD)
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            })
            return fr
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            letters.forEach { rowChars ->
                addView(LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    rowChars.forEach { addView(key(it)) }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap })
            }
        }
    }

    /** A mini metallic keycap drawable shaped per [shape] (base + top gloss). */
    private fun keycapPreview(shape: String, hPx: Int, d: Float): android.graphics.drawable.Drawable {
        // Distinct radii so the shapes don't collide at small sizes.
        val r = when (shape) {
            "candy"     -> hPx / 2f           // full pill (very round)
            "jellybean" -> hPx * 0.40f        // domed rounded-rect
            "soft"      -> hPx * 0.26f
            "angled"    -> hPx * 0.16f
            "blocky"    -> hPx * 0.09f        // near-square
            "sharp"     -> hPx * 0.06f        // crisp corners
            else        -> hPx * 0.26f
        }
        // Blocky is matte/flat; candy is glossiest; others mid.
        val body = when (shape) {
            "blocky" -> intArrayOf(0xFF3A3A40.toInt(), 0xFF2A2A30.toInt(), 0xFF1D1D22.toInt())
            else     -> intArrayOf(0xFF52525C.toInt(), 0xFF34343C.toInt(), 0xFF1C1C22.toInt())
        }
        val base = GradientDrawable(GradientDrawable.Orientation.TL_BR, body).apply {
            cornerRadius = r; setStroke((1*d).toInt(), 0x2EFFFFFF)
        }
        // top specular gloss — bigger/wetter for candy, faint for blocky
        val glossTop = when (shape) { "candy" -> 0xCCFFFFFF.toInt(); "jellybean" -> 0x99FFFFFF.toInt(); "blocky" -> 0x22FFFFFF.toInt(); else -> 0x60FFFFFF.toInt() }
        val gloss = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(glossTop, 0x00FFFFFF)).apply { cornerRadius = r }
        val layers = android.graphics.drawable.LayerDrawable(arrayOf(base, gloss))
        // inset the gloss so it reads as a highlight sitting on the cap's upper half
        val ins = (3*d).toInt()
        layers.setLayerInset(1, ins, ins, ins, (hPx * 0.5f).toInt())
        return layers
    }

    /** One material-preview tile: studio backdrop + lit sphere + contact shadow. */
    private fun materialTile(value: String, selected: Boolean, custom: Boolean, d: Float,
                             onTap: () -> Unit): View {
        val orbSz = (46*d).toInt()
        val fr = android.widget.FrameLayout(this).apply { isClickable = true; setOnClickListener { onTap() } }
        val marble = value.startsWith("marble")
        val baseColor = runCatching { Color.parseColor(if (value == "__pick__") "#2A2A33" else value) }
            .getOrDefault(0xFF2A2A33.toInt())
        // studio backdrop (soft top light → darker floor)
        fr.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF2B2B33.toInt(), 0xFF17171C.toInt(), 0xFF0E0E12.toInt())).apply {
                cornerRadius = 14*d
                setStroke(((if (selected) 2.5f else 1f)*d).toInt(),
                    if (selected) ACCENT else Color.parseColor("#2A2738"))
            }
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        })
        // glossy → coloured glow; marble/custom → dark contact shadow on the floor
        fr.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; gradientType = GradientDrawable.RADIAL_GRADIENT
                colors = if (!marble && !custom)
                    intArrayOf((baseColor and 0x00FFFFFF) or 0x88000000.toInt(), Color.TRANSPARENT)
                else intArrayOf(0x88000000.toInt(), Color.TRANSPARENT)
                gradientRadius = 26*d
            }
            layoutParams = android.widget.FrameLayout.LayoutParams((52*d).toInt(), (20*d).toInt(),
                Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { bottomMargin = (12*d).toInt() }
        })
        // the lit material sphere, resting just above the shadow
        fr.addView(View(this).apply {
            background = orbDrawable(value, baseColor, false, d)
            layoutParams = android.widget.FrameLayout.LayoutParams(orbSz, orbSz, Gravity.CENTER).apply {
                topMargin = -(6*d).toInt()
            }
        })
        if (custom) fr.addView(iconView("ic_dropper", 22, Color.WHITE, d).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                (22*d).toInt(), (22*d).toInt(), Gravity.CENTER).apply { topMargin = -(6*d).toInt() }
        })
        return fr
    }

    private fun orbDrawable(value: String, baseColor: Int, selected: Boolean, d: Float) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        gradientType = GradientDrawable.RADIAL_GRADIENT
        gradientRadius = 46 * d              // wide enough that the colour fills the sphere
        when (value) {
            "marble:pearl" -> { setGradientCenter(0.40f, 0.34f)
                colors = intArrayOf(0xFFFAFAFE.toInt(), 0xFFD2D2DC.toInt(), 0xFF9C9CA8.toInt()) }
            "marble:onyx"  -> { setGradientCenter(0.40f, 0.34f)
                colors = intArrayOf(0xFF5A5A66.toInt(), 0xFF2A2A32.toInt(), 0xFF101014.toInt()) }
            "__pick__"     -> { setColor(Color.parseColor("#1A1A22")); gradientType = GradientDrawable.LINEAR_GRADIENT }
            else           -> { setGradientCenter(0.42f, 0.36f)
                colors = intArrayOf(lighten(baseColor, 0.55f), baseColor, darken(baseColor, 0.30f)) }
        }
        // No ring/border at all — the bare sphere reads cleaner.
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

    /**
     * Multiselect preview cards for the independent layout flags. Each card is a
     * SQUARE real snapshot of that detail on the actual keyboard (pre-rendered
     * from keyboard.html); tap to toggle, the selected card lights its border.
     */
    private fun rowsRailsCards(d: Float): View {
        data class Card(val key: String, val label: String, val img: String, val def: Boolean = false)
        val cards = listOf(
            Card("rails_on",   "Side rails",  "card_rails"),
            Card("sym_row",    "Numbers",     "card_numbers"),
            Card("punc_row",   "Punctuation", "card_punctuation"),
            Card("adaptive_row","Adaptive",   "card_adaptive"),
            Card("os7_sym",    "Alt glyphs",  "card_altglyph", def = true)
        )
        val side = (132*d).toInt()
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            setPadding(0, (10*d).toInt(), 0, (4*d).toInt()) }
        cards.forEach { card ->
            val outer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (12*d).toInt() }
            }
            val frame = android.widget.FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(side, side)
            }
            val imgId = resources.getIdentifier(card.img, "drawable", packageName)
            val img = ImageView(this).apply {
                if (imgId != 0) setImageResource(imgId)
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                background = GradientDrawable().apply { cornerRadius = 16*d; setColor(Color.parseColor("#0A0A0F")) }
            }
            val border = View(this)
            frame.addView(img, android.widget.FrameLayout.LayoutParams(side, side))
            frame.addView(border, android.widget.FrameLayout.LayoutParams(side, side))
            outer.addView(frame)
            val cap = TextView(this).apply {
                text = card.label; textSize = 13f; setTextColor(SUB)
                gravity = Gravity.CENTER; setPadding(0, (9*d).toInt(), 0, 0)
            }
            outer.addView(cap)
            fun restyle() {
                val on = prefs.getBoolean(card.key, card.def)
                border.background = GradientDrawable().apply {
                    cornerRadius = 16*d; setColor(Color.TRANSPARENT)
                    setStroke(((if (on) 2.5f else 1f)*d).toInt(), if (on) ACCENT else Color.parseColor("#2A2738"))
                }
                img.alpha = if (on) 1f else 0.5f
                cap.setTextColor(if (on) ACCENT else SUB)
            }
            outer.setOnClickListener {
                prefs.edit().putBoolean(card.key, !prefs.getBoolean(card.key, card.def)).apply()
                restyle(); notifyChanged()
            }
            restyle()
            rowv.addView(outer)
        }
        scroller.addView(rowv)
        return scroller
    }

    private fun spacer(d: Float, dp: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (dp*d).toInt())
    }

    /** Float slider bound to a Float pref. */
    private fun floatSlider(
        label: String, key: String, min: Float, max: Float, step: Float, def: Float,
        d: Float, hintText: String?, startIcon: Int? = null, endIcon: Int? = null
    ): View {
        val steps = Math.round((max - min) / step)
        val cur = Math.round((prefs.getFloat(key, def) - min) / step).coerceIn(0, steps)
        val defP = Math.round((def - min) / step).coerceIn(0, steps)
        return sliderRow(label, hintText, steps, cur, defP, d, startIcon, endIcon) { p ->
            prefs.edit().putFloat(key, min + p * step).apply(); notifyChanged()
        }
    }

    /** Int slider bound to an Int pref. */
    private fun intSlider(
        label: String, key: String, min: Int, max: Int, def: Int, d: Float, hintText: String?
    ): View {
        val cur = (prefs.getInt(key, def) - min).coerceIn(0, max - min)
        return sliderRow(label, hintText, max - min, cur, (def - min).coerceIn(0, max - min), d) { p ->
            prefs.edit().putInt(key, min + p).apply(); notifyChanged()
        }
    }

    /**
     * A slider matching the mockup: thin track, a violet vertical-pill thumb, and
     * a small tick marking the default value. [onSet] receives the 0..[max] step.
     */
    private fun sliderRow(
        label: String, hintText: String?, max: Int, cur: Int, defProg: Int,
        d: Float, startIcon: Int? = null, endIcon: Int? = null, onSet: (Int) -> Unit
    ): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            setPadding(0, (12*d).toInt(), 0, (6*d).toInt()) }
        wrap.addView(TextView(this).apply {
            text = label.uppercase(); textSize = 13f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.08f
        })
        // Icons flanking the track REPLACE the text hint (e.g. comet ↔ swirly ribbon
        // for the glide-trail length), giving the ends a visual meaning at a glance.
        if (hintText != null && startIcon == null && endIcon == null) wrap.addView(hint(hintText, d))

        val pill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE; cornerRadius = 6*d; setColor(ACCENT)
            setSize((11*d).toInt(), (26*d).toInt())
        }
        val frame = android.widget.FrameLayout(this).apply {
            setPadding(0, (12*d).toInt(), 0, (8*d).toInt())
        }
        // default-value tick (sits behind the seekbar so the thumb covers it on default)
        val tick = View(this).apply {
            setBackgroundColor(Color.parseColor("#B9B2D8"))
            layoutParams = android.widget.FrameLayout.LayoutParams(
                (2*d).toInt().coerceAtLeast(2), (15*d).toInt(), Gravity.CENTER_VERTICAL or Gravity.START)
        }
        val seek = SeekBar(this).apply {
            this.max = max; progress = cur
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#3A3550"))
            thumb = pill; thumbOffset = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) onSet(p) }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) = onSet(sb.progress)
            })
        }
        frame.addView(tick)
        frame.addView(seek, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        // position the default tick along the track once the seekbar is measured
        seek.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val avail = seek.width - seek.paddingLeft - seek.paddingRight
            if (avail > 0) {
                val frac = if (max == 0) 0f else defProg.toFloat() / max
                tick.translationX = seek.paddingLeft + frac * avail - (1*d)
            }
        }
        if (startIcon != null || endIcon != null) {
            // Lay the track between two end icons (comet on the short end, a swirly
            // ribbon on the long end) so the slider reads as "short ↔ long" visually.
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun endIconView(res: Int?) = android.widget.ImageView(this).apply {
                if (res != null) setImageResource(res)
                imageTintList = android.content.res.ColorStateList.valueOf(HINT)
                layoutParams = LinearLayout.LayoutParams((26*d).toInt(), (26*d).toInt())
                    .apply { val m = (6*d).toInt(); setMargins(m, 0, m, 0) }
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            }
            row.addView(endIconView(startIcon))
            row.addView(frame, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(endIconView(endIcon))
            wrap.addView(row)
        } else {
            wrap.addView(frame)
        }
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
    private val REQ_CHINIMG = 4804
    private val REQ_GIF = 4805
    private val REQ_MODEL = 4806
    private val REQ_MIC = 4807
    private val MAX_KEYSOUND_BYTES = 512 * 1024

    private fun pickChinImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "image/*"
        }
        try { startActivityForResult(intent, REQ_CHINIMG) }
        catch (e: Exception) { toast("Couldn't open the image picker.") }
    }

    /** Downscale the chosen image to chin proportions and store it as a data-URI
     *  in chin_bg so the keyboard can paint it directly (stays on-device). */
    private fun importChinImage(uri: Uri) {
        try {
            val src = contentResolver.openInputStream(uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it)
            } ?: run { toast("Couldn't read that image."); return }
            // Target ~ keyboard-chin aspect; keep it light (max width 900px).
            val maxW = 900
            val scale = if (src.width > maxW) maxW.toFloat() / src.width else 1f
            val bmp = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(
                src, (src.width * scale).toInt(), (src.height * scale).toInt(), true) else src
            val baos = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, baos)
            val b64 = android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
            prefs.edit().putString("chin_bg", "url(data:image/jpeg;base64,$b64)").apply()
            notifyChanged(); toast("Chin image set."); showSection("appearance")
        } catch (e: Exception) { toast("Couldn't use that image.") }
    }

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

    /**
     * Preference keys that must NEVER travel through export/import.
     *
     * `pro_unlocked` is an ENTITLEMENT, not a setting. It is written in exactly
     * one place — [BillingManager]'s handler for a Play-verified purchase or
     * restore. Before this guard, [configJson] dumped `prefs.all` unscoped and
     * [importConfigFrom] wrote every key straight back, so hand-editing one
     * boolean in an exported config file granted Clackpad Pro for free, with no
     * purchase and no Play involvement. `docs/ARCHITECTURE_NOTES.md` §7.4 logged
     * that as a latent gap while Pro was unpurchasable; shipping the one-time
     * IAP turns it into direct revenue loss, so it is closed here.
     *
     * Filtered on BOTH sides deliberately. Import is the real security boundary
     * — that is where a forged value would take effect. Export is defence in
     * depth and also avoids handing a user a backup file that *looks* like it
     * should carry their purchase, then silently doesn't: the supported way to
     * move Pro to a new device is the existing "Restore purchase" button, which
     * re-queries Play for the real entitlement.
     *
     * Anything added here must be a value the app can re-derive or re-verify on
     * its own; a genuine user *setting* does not belong in this set.
     */
    private val NON_PORTABLE_PREFS = setOf("pro_unlocked")

    private fun configJson(): String {
        val prefsObj = org.json.JSONObject()
        for ((k, v) in prefs.all) {
            if (k in NON_PORTABLE_PREFS) continue   // entitlement, not a setting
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
            REQ_CHINIMG -> importChinImage(uri)
            REQ_GIF -> importGif(uri)
            REQ_MODEL -> importModelFile(uri)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) toast("Microphone enabled.")
            if (currentSection == "typing") showSection("typing")
        }
    }

    private fun importConfigFrom(uri: Uri) {
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return
            val root = org.json.JSONObject(text)
            val o = root.optJSONObject("prefs") ?: run { toast("Not a Clackpad config."); return }
            val e = prefs.edit()
            for (k in o.keys()) {
                // The actual security boundary — see NON_PORTABLE_PREFS. A config
                // file is untrusted input: it can be hand-edited, or shared by
                // someone else. Never let one write an entitlement.
                if (k in NON_PORTABLE_PREFS) continue
                val it = o.getJSONObject(k)
                when (it.getString("t")) {
                    "b" -> e.putBoolean(k, it.getBoolean("v"))
                    "i" -> e.putInt(k, it.getInt("v"))
                    "f" -> e.putFloat(k, it.getDouble("v").toFloat())
                    "l" -> e.putLong(k, it.getLong("v"))
                    // Imported strings are untrusted: they end up interpolated into
                    // the config JSON pushed at the WebView, so strip control chars
                    // and cap length. JSON-shaped stores keep their newlines out
                    // anyway; everything else never legitimately needs them.
                    "s" -> {
                        val raw = it.getString("v")
                        // "learned_words" cap kept in sync with HorizKeebService.saveLearnedWords's
                        // 131072 (raised for layer 2's "_pairs" key — see that kdoc) — an import
                        // capped lower than what a device can actually save would truncate a
                        // valid exported blob into invalid JSON, silently dropping ALL learned
                        // vernacular (words AND phrasing) on re-import, not just the overflow.
                        val cap = if (k == "learned_words") 131072 else if (k == "chin_stickers" || k == "snippets") 65536 else 4096
                        e.putString(k, raw.replace(Regex("[\\u0000-\\u0008\\u000B-\\u001F]"), "").take(cap))
                    }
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
            hint = "Type here to feel it: colours, rows, auto-cap, double-space"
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
            addJavascriptInterface(PreviewBridge(this@SettingsActivity, testField) { steps ->
                // Scroll the settings list from the docked trackpad/trackball.
                (contentHolder.parent as? ScrollView)?.smoothScrollBy(0, (steps * 22 * density).toInt())
            }, "AndroidBridge")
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
    private val soundTiles = HashMap<String, android.widget.FrameLayout>()
    private val soundCaps = HashMap<String, TextView>()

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
            previewIds["click"] = sp.load(this, R.raw.snd_click, 1)
            previewIds["type"]  = sp.load(this, R.raw.snd_type, 1)
            previewIds["soft"]  = sp.load(this, R.raw.snd_soft, 1)
            prefs.getString("key_sound_custom", null)?.let { cp ->
                if (java.io.File(cp).exists()) previewIds["custom"] = sp.load(cp, 1)
            }
        }
        soundTiles.clear(); soundCaps.clear()
        val tiles = listOf(
            "off" to "Silent", "thock" to "Thock", "click" to "Clicky",
            "type" to "Typewriter", "soft" to "Soft", "clack" to "Clack",
            "tick" to "Tick", "system" to "System", "custom" to "Custom"
        )
        // Edge-to-edge: bleed past the content column's 22dp side padding so the
        // strip runs the full screen width; the row keeps its own inner padding so
        // the first/last tiles still align with the other controls at rest.
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (-22*d).toInt(); marginEnd = (-22*d).toInt() }
        }
        val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            setPadding((22*d).toInt(), (10*d).toInt(), (22*d).toInt(), (4*d).toInt()) }
        tiles.forEach { (value, label) -> rowv.addView(soundTile(value, label, d)) }
        scroller.addView(rowv)
        return scroller
    }

    private fun customUploaded(): Boolean =
        prefs.getString("key_sound_custom", null)?.let { java.io.File(it).exists() } == true

    private fun soundGradientColors(value: String): IntArray = when (value) {
        "off"    -> intArrayOf(0xFF3A3A44.toInt(), 0xFF1B1B22.toInt())
        "thock"  -> intArrayOf(0xFF2EC2B0.toInt(), 0xFF0E4D47.toInt())
        "click"  -> intArrayOf(0xFF5AA0FF.toInt(), 0xFF1E3A66.toInt())
        "type"   -> intArrayOf(0xFFE0A23C.toInt(), 0xFF6A4A12.toInt())
        "soft"   -> intArrayOf(0xFF8FB3A0.toInt(), 0xFF31403A.toInt())
        "tick"   -> intArrayOf(0xFFA7ADC2.toInt(), 0xFF3A3E4D.toInt())
        "clack"  -> intArrayOf(0xFFB07CFF.toInt(), 0xFF4A2E7A.toInt())
        "system" -> intArrayOf(0xFF778292.toInt(), 0xFF2A2E38.toInt())
        "custom" -> intArrayOf(0xFFFF7AB6.toInt(), 0xFF8E7BFF.toInt(), 0xFF5AA0FF.toInt())
        else     -> intArrayOf(0xFF6E7787.toInt(), 0xFF2A2E38.toInt())
    }
    private fun wavePattern(value: String): IntArray = when (value) {
        "off"    -> intArrayOf(16, 16, 16, 16, 16, 16, 16)
        "thock"  -> intArrayOf(28, 56, 95, 70, 44, 30, 22)
        "click"  -> intArrayOf(20, 96, 30, 24, 20, 18, 16)
        "type"   -> intArrayOf(30, 88, 50, 70, 40, 60, 34)
        "soft"   -> intArrayOf(22, 40, 30, 24, 20, 18, 16)
        "tick"   -> intArrayOf(24, 58, 34, 26, 22, 20, 18)
        "clack"  -> intArrayOf(34, 92, 44, 86, 38, 30, 24)
        "system" -> intArrayOf(30, 62, 46, 40, 34, 30, 26)
        "custom" -> intArrayOf(40, 72, 50, 86, 56, 78, 46)
        else     -> intArrayOf(30, 62, 46, 40, 34, 30, 26)
    }

    /**
     * A sound tile in the same idiom as the rows & rails preview cards: a square
     * tile (gradient + waveform, or a paperclip for Custom) with the label below,
     * a selected accent border, and dimming when unselected. The ▶ preview shows
     * only when there's something to play (and for Custom, only after an upload).
     */
    private fun soundTile(value: String, label: String, d: Float): View {
        val side = (128*d).toInt()
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = (12*d).toInt() }
        }
        val frame = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(side, side)
        }
        // base fill: colourful gradient for built-ins, dark for Custom
        frame.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                if (value == "custom") intArrayOf(0xFF1A1A22.toInt(), 0xFF101016.toInt())
                else soundGradientColors(value)).apply { cornerRadius = 16*d }
            layoutParams = android.widget.FrameLayout.LayoutParams(side, side)
        })
        // content: paperclip for Custom; waveform otherwise
        if (value == "custom") {
            frame.addView(iconView("ic_clip", 44, Color.parseColor("#CFCFE0"), d).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    (44*d).toInt(), (44*d).toInt(), Gravity.CENTER)
            })
        } else {
            frame.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
                val maxH = 46f * d
                wavePattern(value).forEach { h ->
                    addView(View(this@SettingsActivity).apply {
                        background = GradientDrawable().apply { cornerRadius = 3*d
                            setColor(if (value == "off") 0x33FFFFFF else 0xC8FFFFFF.toInt()) }
                        layoutParams = LinearLayout.LayoutParams((5*d).toInt(), (maxH*h/100f).toInt())
                            .apply { rightMargin = (4*d).toInt() }
                    })
                }
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, (46*d).toInt(), Gravity.CENTER)
            })
        }
        // ▶ preview — hidden for Silent, and for Custom until a clip is loaded
        val canPlay = value != "off" && (value != "custom" || customUploaded())
        if (canPlay) {
            frame.addView(TextView(this).apply {
                text = "▶"; textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x55000000) }
                val s = (30*d).toInt()
                layoutParams = android.widget.FrameLayout.LayoutParams(s, s,
                    Gravity.BOTTOM or Gravity.END).apply { setMargins(0,0,(8*d).toInt(),(8*d).toInt()) }
                isClickable = true; setOnClickListener { previewSound(value) }
            })
        }
        // selected-border overlay (styled in styleSoundTile)
        frame.addView(View(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(side, side)
        })
        outer.addView(frame)
        val cap = TextView(this).apply {
            text = label; textSize = 13f; gravity = Gravity.CENTER
            setPadding(0, (8*d).toInt(), 0, 0)
        }
        outer.addView(cap)
        outer.setOnClickListener {
            if (value == "custom" && !customUploaded()) { pickKeySound(); return@setOnClickListener }
            prefs.edit().putString("key_sound", value).apply()
            notifyChanged(); refreshSoundTiles()
            if (value != "off") previewSound(value)
        }
        soundTiles[value] = frame; soundCaps[value] = cap
        styleSoundTile(value, (prefs.getString("key_sound","off") ?: "off") == value, d)
        return outer
    }

    private fun styleSoundTile(value: String, selected: Boolean, d: Float) {
        val frame = soundTiles[value] ?: return
        val border = frame.getChildAt(frame.childCount - 1)
        border.background = GradientDrawable().apply {
            cornerRadius = 16*d; setColor(Color.TRANSPARENT)
            setStroke(((if (selected) 3f else 1f)*d).toInt(),
                if (selected) ACCENT else Color.parseColor("#2A2738"))
        }
        frame.alpha = if (selected) 1f else 0.55f
        soundCaps[value]?.setTextColor(if (selected) ACCENT else SUB)
    }

    private fun refreshSoundTiles() {
        val cur = prefs.getString("key_sound", "off") ?: "off"
        val d = resources.displayMetrics.density
        soundTiles.keys.forEach { value -> styleSoundTile(value, value == cur, d) }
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
        runCatching { billing?.end() }; billing = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback?.let {
                runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            }
            backInvokedCallback = null
        }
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
