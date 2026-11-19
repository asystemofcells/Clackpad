package xyz.mdhv.clackpad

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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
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
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import dev.aarso.crashrecovery.CrashRecovery

/**
 * Clackpad Config.
 *
 * Master/detail settings, fully programmatic (no XML). A pure-black home screen
 * (logo + section list) drills into per-section detail screens. Every control
 * uses one of three idioms from the design mockups:
 *   • sliders            - numeric ranges (key height, fret height, intensity…)
 *   • preview cards      - independent layout flags shown as mini keyboards
 *   • car-button selects - exclusive choices as a row of physical segments
 *
 * A live WYSIWYG keyboard preview stays docked at the bottom of every screen, so
 * any change can be felt immediately. Prefs live in SharedPreferences("clackpad_prefs").
 */
class SettingsActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))


    private val PREFS  = "clackpad_prefs"
    // The one support address the app ever offers: the address the asystemofcells /contact
    // page gives (HouseBrand.SUPPORT_EMAIL), the one printed on the About screen. Named here
    // so the crash-recovery screen and the health card's "Share report" hand out the SAME one.
    // Nothing is ever sent to it without an explicit tap — the share paths are all Intent
    // hand-offs to the user's own mail/share app.
    private val SUPPORT_EMAIL = HouseBrand.SUPPORT_EMAIL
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
    // Set instead of [preview] when "native_keyboard" is on at dock build time —
    // see buildPreviewDock. Mutually exclusive with [preview]: exactly one of the
    // two is non-null whenever the dock has a live keyboard mounted at all.
    private var nativePreview: NativeKeyboardView? = null
    private val PREVIEW_FRET_WORDS = listOf("the", "and", "you", "that", "have")
    // The definition/thesaurus sheet laid over [nativePreview] inside the dock — the
    // same [NativeDefineSheet] the keyboard opens from its strip's Define/Similar
    // actions, so the Live Preview behaves like the real board instead of ignoring them.
    private var previewDefineSheet: NativeDefineSheet? = null
    // The live-preview dock's own body (test field + rendered keyboard) and its
    // quick-collapse chevron, kept as refs so both the dock's own header AND the
    // Advanced-section toggle can collapse/expand it without rebuilding the dock
    // (it's built once in onCreate and lives outside the section content).
    private var previewBody: View? = null
    private var previewChevron: TextView? = null
    private val autoHideHandler = android.os.Handler(android.os.Looper.getMainLooper())
    // The settings list's ScrollView only supports ONE real OnScrollChangeListener
    // — setting a second one silently replaces the first. Preview auto-hide and
    // the Advanced spinning card's scroll-nudge both need to react to scrolling,
    // so both subscribe here instead of calling setOnScrollChangeListener
    // themselves; onCreate installs the one real listener that fans out to all
    // of them.
    private val scrollListeners = mutableListOf<(scrollY: Int, oldScrollY: Int) -> Unit>()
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

    // Live-preview refresh is expensive (a full WebView keyboard rebuild at native
    // resolution). Coalesce bursts of config changes (slider drags, coverflow
    // scrolls, per-character text edits) into ONE rebuild, and skip the rebuild
    // entirely when the resulting config is byte-for-byte unchanged. This is the
    // main fix for the config-screen jank (esp. on high-res 120Hz panels).
    private val previewHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val refreshRunnable = Runnable { refreshPreview() }
    private var lastPreviewJson: String? = null

    private fun notifyChanged() {
        previewHandler.removeCallbacks(refreshRunnable)
        previewHandler.postDelayed(refreshRunnable, 60)
    }

    /** Immediate, un-debounced preview refresh that also defeats the unchanged-
     *  JSON short-circuit. Used by bulk writes (quick themes) where a missed or
     *  coalesced update leaves the preview visibly stale. */
    private fun forcePreviewRefresh() {
        previewHandler.removeCallbacks(refreshRunnable)
        lastPreviewJson = null
        refreshPreview()
    }

    // ── sections ─────────────────────────────────────────────────────────────
    private data class Section(val id: String, @androidx.annotation.StringRes val titleRes: Int, val icon: String, val enTitle: String)
    private val Section.title: String get() = getString(titleRes)
    private val SECTIONS = listOf(
        Section("setup",      R.string.sec_setup,      "ic_setup",      "Get Set up"),
        Section("keys",       R.string.sec_keys,       "ic_keys",       "Keys & Layout"),
        Section("appearance", R.string.sec_appearance, "ic_appearance", "Appearance"),
        Section("trackpad",   R.string.sec_trackpad,   "ic_trackpad",   "Trackpad"),
        Section("gestures",   R.string.sec_gestures,   "ic_swipe",      "Gestures"),
        Section("typing",     R.string.sec_typing,     "ic_typing",     "Typing"),
        Section("feedback",   R.string.sec_feedback,   "ic_feedback",   "Feedback"),
        Section("gifs",       R.string.sec_gifs,       "ic_clip",       "GIFs and Stickers"),
        Section("ai",         R.string.sec_ai,         "ic_ai",         "AI"),
        Section("privacy",    R.string.sec_privacy,    "ic_privacy",    "Privacy"),
        Section("advanced",   R.string.sec_advanced,   "ic_advanced",   "Advanced"),
        Section("about",      R.string.sec_about,      "ic_about",      "About")
    )

    /**
     * Decode a bitmap resource at no more than the size it will actually be drawn.
     *
     * DEBLOAT D3. The keycap snapshots are 1283x1235 px and live in
     * `res/drawable-nodpi/`; `nodpi` means Resources performs NO density
     * downsampling, so a plain `setImageResource` decodes ~6.3 MB of
     * ARGB_8888 per tile. keyShapeCards() builds seven of them into one scroll
     * view — ~44 MB of bitmap, in the same process the IME itself runs in, and
     * that process's renderer is already a memory-pressure kill target (see
     * FIX-CRASHES F5/F6). `inSampleSize` is a power-of-two decode-time
     * downsample: the loop below stops while the result is still at least
     * [reqPx] on both axes, so the bitmap always has more pixels than the view
     * draws and there is no visible change — only resolution is affected, not
     * colour.
     *
     * Deliberately does NOT set `inPreferredConfig = RGB_565`. That would halve
     * it again, but these are dark gradients where banding shows, and there is
     * no device in this loop to look at the result.
     *
     * Returns null on any failure; every caller falls back to
     * `setImageResource` so a decode problem can never blank a tile.
     */
    private fun decodeBounded(resId: Int, reqPx: Int): android.graphics.Bitmap? {
        if (resId == 0 || reqPx <= 0) return null
        return runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeResource(resources, resId, bounds)
            val w = bounds.outWidth; val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null
            var sample = 1
            while (w / (sample * 2) >= reqPx && h / (sample * 2) >= reqPx) sample *= 2
            android.graphics.BitmapFactory.decodeResource(resources, resId,
                android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
        }.onFailure {
            android.util.Log.w("Clackpad", "bounded decode failed for res $resId; using full-size decode", it)
        }.getOrNull()
    }

    /** An ImageView showing a (Streamline) vector drawable, tinted [color]. */
    private fun iconView(resName: String, sizeDp: Int, color: Int, d: Float): ImageView {
        val id = resources.getIdentifier(resName, "drawable", packageName)
        return ImageView(this).apply {
            if (id != 0) setImageResource(id)
            setColorFilter(color)
            layoutParams = LinearLayout.LayoutParams((sizeDp*d).toInt(), (sizeDp*d).toInt())
        }
    }

    /** Wraps an option icon with a tiny accent pill badge (e.g. "2x") pinned to its
     *  top-right corner, so a double-tap gesture reads as double-tap, not single. */
    private fun badgedIcon(icon: ImageView, badge: String, d: Float): android.widget.FrameLayout {
        // The badge used to be pushed outside the frame with NEGATIVE margins, so it
        // overflowed this view's bounds and the enclosing segment (which clips its
        // children) sliced the pill off — the "2x" on Alt Symbol Gesture came out
        // cropped. Instead the frame carries symmetric padding the size of the
        // overhang: the badge sits INSIDE its own bounds at the top-right, the icon
        // stays optically centred, and no ancestor can clip it.
        val pad = (7*d).toInt()
        val iconSize = (icon.layoutParams?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT)
        val iconH = (icon.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT)
        return android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(pad, pad, pad, pad)
            clipChildren = false; clipToPadding = false
            addView(icon, android.widget.FrameLayout.LayoutParams(iconSize, iconH, Gravity.CENTER))
            addView(TextView(this@SettingsActivity).apply {
                text = badge
                setTextColor(Color.WHITE)
                textSize = 8.5f
                setTypeface(typeface, Typeface.BOLD)
                includeFontPadding = false
                val ph = (4*d).toInt()
                setPadding(ph, (1*d).toInt(), ph, (1*d).toInt())
                background = GradientDrawable().apply { cornerRadius = 100f; setColor(ACCENT) }
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { gravity = Gravity.TOP or Gravity.END }
            })
        }
    }

    /** Set by the language picker just before [recreate] so [onSaveInstanceState] carries the open section across. */
    private var keepSectionOnRecreate = false

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (keepSectionOnRecreate) currentSection?.let { outState.putString(STATE_SECTION, it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // HEALTH-RECOVERY H3 — before maybeSnapshotHistory(), before billing,
        // before any UI. If the last run of this process died — a throwable caught
        // by ClackpadApp's handler, or a native crash / ANR the OS recorded in
        // ApplicationExitInfo — show the recovery screen and build nothing else.
        // The owner opened Clackpad after their keyboard died and was offered
        // nothing; this line is why there was nothing to offer. It returns false
        // (and costs one file existence check) on every ordinary launch.
        //
        // Guarded because a recovery screen that itself throws would turn a
        // recoverable death into an unrecoverable launch loop — the exact failure
        // the module exists to prevent. On failure we simply carry on into normal
        // Settings, which is strictly better than not starting at all.
        //
        // `prefs` is assigned FIRST rather than after this check, deliberately: it
        // is a plain lateinit field and maybeShowRecovery() finishes this activity,
        // so an early return leaving it unassigned would arm an
        // UninitializedPropertyAccessException in every other callback — turning a
        // recoverable crash into an unrecoverable one. getSharedPreferences is a
        // cheap, side-effect-free call that cannot itself be the thing that died.
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // ROUND 30: after a crash LOOP, SafeMode has already switched off extensions, the theme and analytics (from
        // ClackpadApp.onCreate); say so once, in front of the ordinary recovery screen.
        val safeNotice = runCatching { SafeMode.noticeDue(this) }.getOrDefault(false)
        // Marked seen BEFORE it is shown: a notice that itself failed to start must not come back on every launch.
        if (safeNotice) runCatching { SafeMode.markNoticeSeen(this) }
        if (safeNotice && runCatching { startActivity(Intent(this, SafeModeActivity::class.java)) }.isSuccess) {
            recoveringFromCrash = true
            finish()
            return
        }
        val recovering = runCatching {
            CrashRecovery.maybeShowRecovery(this, appLabel = "Clackpad", contactEmail = SUPPORT_EMAIL)
        }.onFailure {
            android.util.Log.e("Clackpad", "crash-recovery screen failed; continuing to Settings", it)
        }.getOrDefault(false)
        // Remembered, not just returned on: maybeShowRecovery() calls finish(),
        // and while the platform normally skips onStart/onResume for an Activity
        // finished inside onCreate, every one of this class's lifecycle callbacks
        // touches fields this early return leaves unbuilt (contentHolder is
        // lateinit). One boolean makes "we bailed out" observable from those
        // callbacks instead of relying on that platform detail — and it is what
        // keeps the farewell screen (FAREWELL-FLOW) from ever being stacked on
        // top of a crash-recovery screen, which always wins.
        recoveringFromCrash = recovering
        if (recovering) return
        // Settings can be opened before the keyboard has ever run, so the default GIFs
        // (DefaultGifs) are seeded from here too: started now, on its own thread, so they are
        // normally already on disk by the time GIFs and Stickers is opened; that section
        // calls seedIfNeeded() itself, which waits on the same lock if the copy is still going.
        runCatching { DefaultGifs.seedInBackground(this, prefs, gifsDir()) }
            .onFailure { android.util.Log.e("Clackpad", "DefaultGifs.seedInBackground failed", it) }
        // Checkpoint settings as they stood BEFORE this session touches anything,
        // so "restore a version" can undo everything done since the last time
        // Config was opened. Must run before any UI is built / any pref write.
        maybeSnapshotHistory()
        // Play Billing for the one-time Pro unlock; refreshes the screen on change.
        billing = BillingManager(this) { _ ->
            runOnUiThread { notifyChanged(); if (currentSection == "advanced") showSection("advanced") }
        }.also { runCatching { it.start() } }
        // The docked preview IS the keyboard here - never raise the system IME.
        window.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        density = resources.displayMetrics.density
        val d = density

        contentHolder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22*d).toInt(), (20*d).toInt(), (22*d).toInt(), (18*d).toInt())
            // Edge-to-edge rows (e.g. the Key Click Sound tiles) bleed past the
            // 22dp column padding with negative margins; without these flags the
            // holder clips that bleed at the padding line and the strip never
            // actually reaches the screen edge.
            clipToPadding = false
            clipChildren = false
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true; addView(contentHolder)
        }
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        outer.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // The ONE real scroll listener on this view — everything that wants to
        // react to scrolling (preview auto-hide, the Advanced spinning card)
        // subscribes via scrollListeners instead of calling
        // setOnScrollChangeListener itself, since a second direct call would
        // silently replace whichever was set first.
        scroll.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            scrollListeners.toList().forEach { it(scrollY, oldScrollY) }
        }
        // "Show live preview" (Advanced) is an all-or-nothing switch — off means
        // no dock, no WebView, no PreviewBridge at all, not just collapsed. It's
        // read once at creation, so toggling it recreates the activity (the same
        // pattern already used after restoring a config).
        if (prefs.getBoolean("preview_enabled", true)) {
            // FIX-CRASHES F7 — buildPreviewDock() constructs a WebView, and
            // WebView(this) itself can throw (MissingWebViewPackageException,
            // or any other failure while the system WebView provider is mid-
            // update or disabled) before onPageFinished / onRenderProcessGone
            // ever get a chance to run. That construction happened directly in
            // onCreate()'s view tree, so an uncaught throw here didn't just lose
            // the preview — it crashed the whole Activity, which is why opening
            // Clackpad from the launcher could fail outright with nothing to
            // recover from. Guarding it the same way HorizKeebService guards
            // its own WebView build means the settings screen — everything
            // that ISN'T the live preview — always opens.
            outer.addView(runCatching { buildPreviewDock(d) }.getOrElse { e ->
                android.util.Log.e("Clackpad",
                    "Live preview WebView failed to initialize; showing a placeholder instead", e)
                buildPreviewUnavailableDock(d)
            })
            // Auto-hide: the preview tucks itself away the moment you start
            // scrolling the settings list, and comes back a beat after you stop —
            // so it never has to be manually re-expanded for it to be "in the
            // way" only while you're actively scrolling past it. A manual
            // collapse (the toggle above, or the dock's own chevron) always wins:
            // this never re-shows something you deliberately hid.
            scrollListeners.add { _, _ ->
                if (!prefs.getBoolean("preview_autohide", false)) return@add
                if (prefs.getBoolean("preview_collapsed", false)) return@add
                previewBody?.visibility = View.GONE
                autoHideHandler.removeCallbacksAndMessages(null)
                autoHideHandler.postDelayed({
                    if (!prefs.getBoolean("preview_collapsed", false)) previewBody?.visibility = View.VISIBLE
                }, 500)
            }
        }

        // Flat colour landing screen (no asterisk backdrop).
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(BG) }
        root.addView(outer)
        rootFrame = root
        setContentView(root)
        // targetSdk 35 draws the window edge-to-edge by default, so without this
        // the bottom of the screen (the live-preview dock, same layout the real
        // keyboard uses) renders straight under the system nav bar — its bottom
        // row becomes indistinguishable from the home/back/recents buttons. Pad
        // the whole layout by the actual nav-bar (and any gesture-inset) height so
        // there's always real clearance above the system bar, on 3-button nav,
        // gesture nav, and everything OEMs do in between.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, 0, 0, bars.bottom)
            insets
        }

        // Edge-to-edge (mandatory from targetSdk 36 — see SystemBarInsets.kt).
        // Inset `outer`, NOT `root`: the black root and the animated asterisk
        // backdrop are meant to bleed under the status/nav bars, and only the
        // actual content column — the scrolling section list and the docked
        // preview keyboard — needs to sit clear of them. includeIme stays false
        // because this window suppresses the system IME outright (see the
        // SOFT_INPUT_STATE_ALWAYS_HIDDEN call above); asking for the IME inset
        // here would reserve space for a keyboard that never shows.
        outer.padForSystemBars()

        // After the language picker recreates us, land back on the section the user was in (About), not Home.
        val keepSection = savedInstanceState?.getString(STATE_SECTION)?.takeIf { s -> SECTIONS.any { it.id == s } }
        if (keepSection != null) showSection(keepSection) else showHome()
        // Only on a fresh launch: a recreate (rotation, importConfigFrom's
        // own recreate()) passes saved state and must not act again.
        if (savedInstanceState == null) {
            handleDeepLink(intent)
            if (intent?.action == Intent.ACTION_VIEW) intent?.data?.let { uri ->
                consumeLaunchIntent()
                importConfigFrom(uri)
            }
        }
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

    /** The keyboard's deep links reuse a live instance on top of its task
     *  (SINGLE_TOP, see HorizKeebService.doOpenSettingsSection), so they
     *  arrive here, not in [onCreate]. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!recoveringFromCrash) handleDeepLink(intent)
    }

    /** Deep-link straight to a section (e.g. the keyboard's AI panel sends
     *  "ai" so "Get models for your phone" lands on the AI setup), and
     *  optionally to a group header in it. A Pro-locked control tapped in
     *  the keyboard sends "Clackpad Pro" plus the perk's name: the same
     *  guided upsell as proGate (the name capped, as this is exported). */
    private fun handleDeepLink(intent: Intent?) {
        // "analytics" names a whole separate Activity (like the search entry above), not a Section.
        if (intent?.getStringExtra("section") == "analytics") {
            consumeLaunchIntent()
            rootFrame?.post { startActivity(Intent(this, AnalyticsActivity::class.java)) }
            return
        }
        val (id, anchor) = deepLinkTarget(intent) ?: return
        intent?.getStringExtra("pro_feature")?.takeIf { it.isNotBlank() && !isPro() }
            ?.let { proToast(it.take(40)) }
        val pickGif = id == "gifs" && intent?.getBooleanExtra("pick_gif", false) == true
        consumeLaunchIntent()
        rootFrame?.post { showSection(id, anchor); if (pickGif) pickGif() }
    }

    /** Strip what [onCreate]/[onNewIntent] act on once — the file-manager
     *  VIEW import and the deep-link extras — so a recreate (rotation, the
     *  live-preview toggle, [importConfigFrom]'s own recreate()) doesn't act
     *  on it again: the import would recreate forever, and the deep link
     *  would re-toast and jump back to its section. */
    private fun consumeLaunchIntent() {
        val i = intent ?: return
        setIntent(Intent(i).apply {
            if (action == Intent.ACTION_VIEW) { action = null; data = null }
            removeExtra("section"); removeExtra("anchor"); removeExtra("pro_feature"); removeExtra("pick_gif")
        })
    }

    private var rootFrame: android.widget.FrameLayout? = null
    private var billing: BillingManager? = null
    private var backInvokedCallback: android.window.OnBackInvokedCallback? = null

    /** Set in [onCreate] when the crash-recovery screen took over; see there. */
    private var recoveringFromCrash = false

    override fun onResume() {
        super.onResume()
        // This Activity is finishing and never built its views — do nothing.
        if (recoveringFromCrash) return
        // FAREWELL-FLOW — polled here, and only here. Ordered after onCreate's
        // crash-recovery check (a crash screen always outranks a goodbye, which
        // is what recoveringFromCrash above guarantees), and before the section
        // render below so the launch is not stacked behind a rebuild.
        updateImeLifecycleState()
        // Setup state changes outside the app (granting permissions, switching IME),
        // so refresh ticks and re-render whatever's on screen.
        lastSetupSig = setupSig()
        when (currentSection) {
            null     -> showHome()
            "setup"  -> showSection("setup")
        }
        refreshPreview()
    }

    override fun onPause() { super.onPause() }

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
        // Same reason as onResume: when the crash-recovery screen took over,
        // this Activity is finishing and never built contentHolder (lateinit),
        // which showHome()/showSection() below both touch. The platform does not
        // normally give focus to an Activity finished inside onCreate, but this
        // class must not depend on that detail in one callback and not the other.
        if (recoveringFromCrash) return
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

    // Pre-13 path only: on 13+ the OnBackInvokedCallback registered in onCreate handles back (plain Activity, no AndroidX shim).
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        performBackNavigation()
    }

    // ── The app's six sections (Customization | Dictionary & Thesaurus | Analytics & Trends | Notes | Extensions | Numpad) ──
    /**
     * The landing band at the top of Config's home: the six sections as one row of TABS, separated by a slanted "/". The
     * selected tab (Customization, which IS this screen) shows its icon and its name; the other five are icon only, and each
     * carries its full name for TalkBack and as a long-press tooltip. The Settings home IS the navigation between sections
     * (each section's back arrow returns here); the sections carry no tab pill of their own. The others open their own
     * Activities with the same plain Intents the list rows below use. It deliberately is NOT a new launcher Activity: the
     * launcher, the deep links (`section`/`anchor` extras), the keyboard's Settings buttons, the shortcuts and the file-manager
     * import all still land on [SettingsActivity] exactly as before. Every tab is 48 dp tall; each icon tab is 44 dp wide and
     * OWNS the slash drawn before it (so the slashes cost no extra width and the target stays 44 dp), and the strip bleeds 18 dp into
     * the column padding so all six fit on a 360 dp phone with the selected name whole (it shrinks a little on narrower screens).
     */
    private fun homeSectionTiles(d: Float): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (14*d).toInt(); marginStart = -(18*d).toInt(); marginEnd = -(18*d).toInt() }
        }
        fun tab(tagName: String, title: String, icon: String, selected: Boolean, desc: String, onClick: () -> Unit): View =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                minimumHeight = (48*d).toInt(); minimumWidth = (44*d).toInt()
                if (selected) {
                    setPadding((8*d).toInt(), 0, (8*d).toInt(), 0)
                    background = GradientDrawable().apply { cornerRadius = 24*d; setColor(SEGSEL); setStroke((1*d).toInt().coerceAtLeast(1), ACCENT) }
                }
                isClickable = true; isFocusable = true
                contentDescription = desc + if (selected) getString(R.string.tile_selected_suffix) else ""
                androidx.core.view.ViewCompat.setTooltipText(this, title)
                tag = "section-tile:" + tagName
                val glyph = iconView(icon, if (selected) 22 else 24, if (selected) ACCENT else FG, d).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    alpha = if (selected) 1f else 0.78f
                }
                if (selected) addView(glyph) else {
                    // The slash before this tab is part of the tab, so the tab is a full 44 dp wide and the slash costs nothing extra.
                    addView(SlantDividerView(this@SettingsActivity, SUB))
                    addView(android.widget.FrameLayout(this@SettingsActivity).apply {
                        addView(glyph, android.widget.FrameLayout.LayoutParams(glyph.layoutParams.width, glyph.layoutParams.height, Gravity.CENTER))
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
                }
                if (selected) addView(TextView(this@SettingsActivity).apply {
                    text = title; setTextColor(FG); setTypeface(null, Typeface.BOLD); maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END; includeFontPadding = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    // "Customization" is long: let it shrink (13sp down to 9sp) before it would be cut.
                    androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 9, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                    setPadding((5*d).toInt(), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                setOnClickListener { onClick() }
                // The selected tab takes the width that is left; the icon tabs stay icon-sized.
                layoutParams = if (selected) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    else LinearLayout.LayoutParams((44*d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        val tabs = listOf(
            tab("Customization", getString(R.string.tile_customization), "ic_appearance", true, getString(R.string.tile_customization_desc)) {},
            tab("Dictionary & Thesaurus", getString(R.string.tile_dictionary), "ic_language", false, getString(R.string.tile_dictionary_desc)) {
                startActivity(Intent(this, DictionaryActivity::class.java))
            },
            tab("Analytics & Trends", getString(R.string.tile_analytics), "ic_trends", false, getString(R.string.tile_analytics_desc)) {
                startActivity(Intent(this, AnalyticsActivity::class.java))
            },
            tab("Notes", getString(R.string.notes_title), "ic_notes", false, getString(R.string.tile_notes_desc)) {
                startActivity(Intent(this, NotesActivity::class.java))
            },
            tab("Extensions", getString(R.string.tile_extensions), "ic_extensions", false, getString(R.string.tile_extensions_desc)) {
                startActivity(Intent(this, ExtensionsActivity::class.java))
            },
            tab("Numpad", getString(R.string.tile_numpad), "ic_numpad", false, getString(R.string.tile_numpad_desc)) {
                startActivity(NumpadActivity.intent(this))
            },
        )
        tabs.forEach { bar.addView(it) }
        return bar
    }

    // ── navigation ───────────────────────────────────────────────────────────
    private fun showHome() {
        currentSection = null
        val d = density
        contentHolder.removeAllViews()
        contentHolder.scrollToTop()

        contentHolder.addView(logoMark(d, big = true))
        contentHolder.addView(TextView(this).apply {
            text = getString(R.string.home_title); textSize = 24f; setTextColor(FG)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            letterSpacing = 0.08f; gravity = Gravity.CENTER
            setPadding(0, (10*d).toInt(), 0, (18*d).toInt())
        })
        contentHolder.addView(homeSectionTiles(d))
        // HEALTH-RECOVERY H4b — first thing under the title, and ONLY when the
        // keyboard actually degraded in the last 48 hours. Null on every ordinary
        // launch, so a happy user's home screen is byte-for-byte what it was.
        healthCard(d)?.let { contentHolder.addView(it) }
        // Mac-style settings search: matches names, hints AND similar meanings
        // ("vibration" finds Haptics, "theme" finds colours). Results replace the
        // section list as you type and jump straight to the matching group.
        val listHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun renderList(q: String) {
            listHolder.removeAllViews()
            val query = q.trim()
            if (query.length < 2) {
                // Setup takes priority when it isn't done yet — the checklist card
                // occupies the same "first thing you see" spot the Dictionary card
                // would otherwise take, so only one leads at a time.
                if (!setupComplete()) listHolder.addView(homeSetupCard(d))
                else listHolder.addView(homeDictionaryCard(d))
                SECTIONS.forEach { s -> listHolder.addView(homeRow(s, d)) }
                // Always present regardless of setup state (unlike the card above),
                // so Dictionary stays reachable as an ordinary row even mid-setup.
                listHolder.addView(dictionaryHomeRow(d))
                listHolder.addView(notesHomeRow(d))
                listHolder.addView(analyticsHomeRow(d))
                return
            }
            val hits = searchSettings(query)
            if (hits.isEmpty()) {
                listHolder.addView(noSearchResults(query, d))
                return
            }
            hits.forEach { h -> listHolder.addView(searchResultRow(h, d)) }
        }
        contentHolder.addView(searchField(d) { q -> renderList(q) })
        contentHolder.addView(listHolder)
        renderList("")
    }

    /** Minimal search field on the config home: an icon, plain text (no fill/box),
     *  and a hairline underline — not a recessed input box. */
    private fun searchField(d: Float, onChange: (String) -> Unit): View {
        val icon = iconView("ic_search", 18, SUB, d).apply {
            layoutParams = LinearLayout.LayoutParams((18*d).toInt(), (18*d).toInt()).apply {
                rightMargin = (10*d).toInt()
            }
        }
        val box = EditText(this).apply {
            hint = getString(R.string.search_hint); setHintTextColor(SUB); setTextColor(FG); textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            maxLines = 1
            background = null
            setPadding(0, (10*d).toInt(), 0, (10*d).toInt())
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { onChange(s?.toString() ?: "") }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(icon)
            addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val underline = View(this).apply {
            setBackgroundColor(Color.parseColor("#2A2738"))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, (14*d).toInt())
            addView(row)
            addView(underline, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (1*d).toInt().coerceAtLeast(1)
            ).apply { topMargin = (2*d).toInt() })
        }
    }

    /** Empty-state for a settings search with zero hits: the cat-behind-the-curtain
     *  illustration, nothing found underneath. */
    private fun noSearchResults(query: String, d: Float): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (20*d).toInt(), 0, (10*d).toInt())
        }
        val imgId = resources.getIdentifier("empty_search_cat", "drawable", packageName)
        if (imgId != 0) wrap.addView(ImageView(this).apply {
            setImageResource(imgId)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams((190*d).toInt(), (190*d).toInt())
                .apply { bottomMargin = (14*d).toInt() }
        })
        wrap.addView(TextView(this).apply {
            text = getString(R.string.search_none, query)
            textSize = 14f; setTextColor(SUB); gravity = Gravity.CENTER
        })
        return wrap
    }

    private fun searchResultRow(h: SearchEntry, d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14*d).toInt(), (12*d).toInt(), (14*d).toInt(), (12*d).toInt())
            isClickable = true
            background = GradientDrawable().apply {
                setColor(CARD); cornerRadius = 14*d
                setStroke((1*d).toInt(), Color.parseColor("#23202F"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8*d).toInt() }
            setOnClickListener {
                // "dictionary" names a whole separate Activity, not a Section.
                if (h.section == "dictionary") startActivity(Intent(this@SettingsActivity, DictionaryActivity::class.java))
                else if (h.section == "notes") startActivity(Intent(this@SettingsActivity, NotesActivity::class.java))
                else if (h.section == "extensions") startActivity(Intent(this@SettingsActivity, ExtensionsActivity::class.java))
                else if (h.section == "analytics") startActivity(Intent(this@SettingsActivity, AnalyticsActivity::class.java))
                else showSection(h.section, h.anchor)
            }
        }
        row.addView(TextView(this).apply {
            text = h.title; textSize = 15.5f; setTextColor(FG); setTypeface(typeface, Typeface.BOLD)
        })
        row.addView(TextView(this).apply {
            val sec = if (h.section == "dictionary") getString(R.string.tile_dictionary_short)
                      else if (h.section == "notes") getString(R.string.notes_title)
                      else if (h.section == "extensions") getString(R.string.tile_extensions)
                      else if (h.section == "analytics") getString(R.string.tile_analytics)
                      else SECTIONS.firstOrNull { it.id == h.section }?.title ?: h.section
            text = getString(R.string.search_in_section, sec); textSize = 12f; setTextColor(SUB)
        })
        return row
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

    /**
     * The settings search index. Each entry names a control group, its home
     * section, the section-header anchor to scroll to, and a bag of SYNONYMS so
     * "vibration" finds haptics and "theme" finds colours (Mac-settings style).
     */
    private data class SearchEntry(val section: String, val title: String, val anchor: String?, val keys: String)
    private val SEARCH_INDEX = listOf(
        SearchEntry("setup", "Enable the keyboard", "Setup", "activate turn on select input method ime install start"),
        SearchEntry("setup", "Quick theme", "Make it yours", "theme colour color style look skin preset"),
        SearchEntry("keys", "Keyboard layout", "Keyboard Layout", "qwerty qwertz azerty dvorak colemak german french letters arrangement"),
        SearchEntry("keys", "Grid geometry and custom grid", "Custom Grid", "staggered ortholinear planck custom grid rows columns key positions move swap space enter backspace shift"),
        SearchEntry("keys", "Floating keyboard", "Floating keyboard", "draggable window detach undock move float small"),
        SearchEntry("keys", "Extra rows and rails", "Extra Rows & Rails", "number row punctuation adaptive side rails layout keys extra"),
        SearchEntry("keys", "Alt symbol gesture", "Alt Symbol Gesture", "double tap long press symbols corner alternate"),
        SearchEntry("keys", "Landscape layout", "Landscape Layout", "horizontal rotate orientation console linear split width"),
        SearchEntry("keys", "One-handed mode", "One-handed", "single hand thumb reachability small rail"),
        SearchEntry("keys", "Modifier labels", "Modifier Labels", "ctrl alt mac glyphs control option labels"),
        SearchEntry("keys", "Ctrl key combos", "Ctrl Key Combos", "shortcuts copy paste cut select all undo redo control commands custom keyboard shortcuts"),
        SearchEntry("appearance", "Theme", "Theme", "theme pack import cptheme hyle radiant reflective skin look custom install delete"),
        SearchEntry("appearance", "Keys and case colour", "Keys & Case Colour", "theme colour color colourway colorway black silver violet forest skin"),
        SearchEntry("appearance", "Keycap shape", "Keycap Shape", "keys form soft sharp angled candy jelly holo stone granite silhouette bevel style"),
        SearchEntry("appearance", "Keycap legend", "Keycap Legend", "blank braille stealth glyph letters printed hidden low contrast dots"),
        SearchEntry("appearance", "Space bar animation", "Space Bar Animation", "artisan spacebar glow pulse fire flame burst scene animated cap"),
        SearchEntry("appearance", "Glide trail", "Glide Trail", "swipe trace comet colour color length ribbon gesture typing"),
        SearchEntry("appearance", "Fret colour", "Fret Colour", "bars metallic silver gold strips dividers colour color"),
        SearchEntry("appearance", "Glyph colour", "Glyph Colour", "letters font text print colour color brightness glow gradient shimmer shift effect"),
        SearchEntry("appearance", "Board lighting", "Board Lighting", "qmk planck rgb key light breathing splash gradient swirl rainbow mod tint underglow reactive"),
        SearchEntry("appearance", "Reduce motion", "Reduce Motion", "accessibility animation off calm still vestibular motion sensitive battery saver power saving"),
        SearchEntry("appearance", "Alt symbol glyphs", "Alt Symbol Glyphs", "corner symbols small characters colour color effect"),
        SearchEntry("appearance", "Glow and accent colour", "Glow / Accent Colour", "highlight suggestions accent violet tint colour color"),
        SearchEntry("appearance", "App Profiles", "App Profiles", "per app accent colour package name termux slack discord auto switch context aware profile"),
        SearchEntry("appearance", "Colour-Blind Preview", "Colour-Blind Preview", "colorblind color blind deuteranopia protanopia tritanopia contrast wcag accessibility simulate theme checker"),
        SearchEntry("appearance", "CAPS-lock light", "CAPS-lock Light", "indicator lamp led battery underglow shift caps"),
        SearchEntry("appearance", "Bottom chin", "Bottom Chin", "bar bottom area height zoom watermark"),
        SearchEntry("appearance", "Chin decoration", "Chin Decoration", "stickers background image leather carbon marble customise"),
        SearchEntry("appearance", "Chin display", "Chin Display", "dot matrix led marquee ticker clock word meter eq equalizer airport stock display"),
        SearchEntry("appearance", "Trackpad row layout", "Trackpad Row", "function row icons rearrange order drag customise toolbar"),
        SearchEntry("trackpad", "Cursor control", "Cursor Control", "trackpad trackball joystick pointer mouse pad cursor off"),
        SearchEntry("trackpad", "Precision bloom", "Precision Bloom", "dot grid magnifier overlay zoom fine control"),
        SearchEntry("trackpad", "Trackpad spacing", "Trackpad Row Spacing", "gap padding breathing room row height"),
        SearchEntry("gestures", "Two-finger swipes", "Two-finger Swipes", "volume word jump multitouch swipe up down left right"),
        SearchEntry("gestures", "Pinch gestures", "Pinch", "pinch in out zoom two finger spread"),
        SearchEntry("gestures", "Three-finger swipes", "Three-finger Swipes", "three finger swipe up down hide keyboard"),
        SearchEntry("gestures", "Gesture actions", null, "undo redo copy paste select all hide keyboard emoji tools one handed volume word jump"),
        SearchEntry("gestures", "Ctrl+Shift shortcuts", "Ctrl+Shift Shortcuts", "custom shortcut mapper modifier combo any key assign command"),
        SearchEntry("trackpad", "Cursor feel", "Cursor Feel", "sensitivity speed acceleration fast slow"),
        SearchEntry("trackpad", "Joystick style", "Joystick Style", "nub analog reactor halo chrome skin"),
        SearchEntry("trackpad", "Trackball colour and ring", null, "orb colour color luminous glow ring marble"),
        SearchEntry("typing", "Autocorrect", null, "spelling correction typos fix words strength aggressive gentle"),
        SearchEntry("typing", "Smart paste cleanup", "Smart Paste Cleanup", "clean paste trim quotes dashes url tracking params utm strip"),
        SearchEntry("typing", "Inline calculator", "Inline Calculator", "math equation compute solve unit convert km mi kg lb celsius fahrenheit offline"),
        SearchEntry("typing", "Auto-indent", "Auto-indent", "code editor indentation bracket brace enter newline whitespace developer"),
        SearchEntry("typing", "Spoken Feedback", "Spoken Feedback", "text to speech tts speak echo accessibility screen reader read aloud character word"),
        SearchEntry("typing", "Smart action chips", "Spoken Feedback", "phone email date address call maps calendar copy detect suggestion chip contextual"),
        SearchEntry("typing", "Screen reader support", "Spoken Feedback", "talkback accessibility a11y accessible label aria screen reader blind"),
        SearchEntry("typing", "Extra dictionaries", "Extra Dictionaries", "tech slang names words packs vocabulary"),
        SearchEntry("typing", "Personal dictionary", "Personal Dictionary", "my words custom add learn vocabulary"),
        SearchEntry("typing", "Never correct", "Never Correct", "exceptions dont change ignore words blacklist"),
        SearchEntry("typing", "Second language", "Second Language", "bilingual spanish french german hindi tagalog tamil malayalam japanese korean chinese language multilingual hinglish spanglish taglish tanglish manglish japanglish konglish chinglish code-switching code-mixing mixed"),
        SearchEntry("typing", "Voice, stickers and sign", "Voice, Stickers & Sign", "dictation speech speak microphone sign signature stickers"),
        SearchEntry("typing", "Transform tab", "Voice, Stickers & Sign", "uppercase lowercase title camel snake kebab pascal constant case url base64 json encode decode sort dedupe lines"),
        SearchEntry("typing", "Dev tab", "Voice, Stickers & Sign", "code symbols punctuation ligatures arrow fat arrow triple equals not equals brackets braces dev symbol row programming"),
        SearchEntry("typing", "Macros tab", "Voice, Stickers & Sign", "macro recorder record replay playback automate repeat keystrokes shortcut"),
        SearchEntry("typing", "Snippets", "Snippets", "text expansion shortcuts abbreviation macros templates"),
        SearchEntry("feedback", "Vibration on keypress", null, "haptics buzz vibrate feedback touch"),
        SearchEntry("feedback", "Haptics intensity", null, "vibration strength power buzz level"),
        SearchEntry("feedback", "Haptic effect", null, "vibration style feel click tick double heavy soft buzz type"),
        SearchEntry("feedback", "Per-action haptics", "Per-Action Haptics", "vibration delete enter trackpad different individual custom buzz per key"),
        SearchEntry("feedback", "Custom haptic import", "Custom Haptic (Workbench)", "workbench import json waveform designer vibration pattern audio"),
        SearchEntry("feedback", "Key click sound", "Key Click Sound", "audio click typewriter sound effects volume custom wav"),
        SearchEntry("feedback", "Key press popup", null, "bubble preview letter popup show"),
        SearchEntry("gifs", "My GIFs", null, "animations import clips media"),
        SearchEntry("gifs", "My Stickers", "My Stickers", "stickers images import custom stamps"),
        SearchEntry("gifs", "Search GIFs Online", "Search GIFs Online", "tenor internet web online search gif api key"),
        SearchEntry("ai", "Predictions and smart complete", null, "suggestions next word ai autocomplete sentence"),
        SearchEntry("ai", "Nooz Models", "Nooz Models", "nooz download model catalogue free on device llm gguf qwen gemma phi llama"),
        SearchEntry("ai", "Inline Translation", "Inline Translation", "translate translation language spanish french german on device"),
        SearchEntry("ai", "Translate As You Type", "Translate As You Type", "auto translate automatic sentence paragraph live as you type"),
        SearchEntry("ai", "Bring your own AI", "Bring Your Own AI", "llm api remote model gpt claude custom rewrite"),
        SearchEntry("ai", "On-device model", "Downloadable On-device Model", "local llm download gemma offline private"),
        SearchEntry("advanced", "Keep keyboard open", "Keep Keyboard Open", "perpetual always show stay dismiss collapse hide never auto-hide"),
        SearchEntry("advanced", "Native keyboard", "Keyboard Engine", "no webview native kotlin canvas crash stability engine default reliable"),
        SearchEntry("advanced", "Wordbook Review", "Wordbook Review", "review flashcards spaced repetition srs fsrs wordbook vocabulary daily limit new cards leitner study"),
        SearchEntry("advanced", "View crash history", "Troubleshooting", "crash report history crash log bug error diagnostics email send mail"),
        SearchEntry("advanced", "Backup and restore", "Backup & Restore", "export import settings save transfer config json"),
        SearchEntry("advanced", "Clackpad Pro", "Clackpad Pro", "purchase unlock premium buy upgrade billing"),
        SearchEntry("privacy", "Clipboard history", "Clipboard history", "clipboard retention expiry delete paste history keep clear"),
        SearchEntry("privacy", "Text recovery", "Text recovery", "restore deleted typed lost text undo history memory"),
        SearchEntry("privacy", "Per-app privacy rules", "Per-app rules", "incognito never learn private apps password manager block clipboard"),
        SearchEntry("about", "About Clackpad", null, "version links privacy policy website contact asystemofcells house suite apps"),
        SearchEntry("about", "The house", "The house", "asystemofcells apps suite family nooz odyssey crocodyl animalcules hyle cells"),
        SearchEntry("about", "Licences & attribution", "Licences & attribution", "licences licenses attribution wordnet princeton credits open source dictionary thesaurus fsrs spaced repetition mit open spaced repetition noto inter fonts kanjivg jmdict llama ml kit"),
        // "dictionary" isn't one of SECTIONS — it's a whole separate Activity — so
        // searchResultRow special-cases this id to launch DictionaryActivity instead
        // of calling showSection.
        SearchEntry("dictionary", "Dictionary & Thesaurus", null, "dictionary thesaurus lookup word define definition meaning synonym antonym wordnet wordbook"),
        // "notes" is a separate Activity too (NotesActivity), special-cased in searchResultRow like "dictionary".
        SearchEntry("notes", "Notes", null, "notes jot jotpad note idea ideas save as note markdown text file open txt md graph links tags notepad"),
        // "extensions" is a separate Activity too (ExtensionsActivity), special-cased in searchResultRow.
        SearchEntry("extensions", "Extensions", null, "extensions extension plugins plug-ins add-ons addons modules puzzle"),
        // "analytics" is a separate Activity too (AnalyticsActivity), special-cased in searchResultRow.
        SearchEntry("analytics", "Analytics & Trends", null, "analytics trends statistics stats typing speed wpm words per minute most used words word graph spelling mistakes typos lookups searching apps languages vernacular insights export data insights streak"),
        SearchEntry("privacy", "Analytics switch and data", "Analytics & Trends", "analytics trends count typing remember words delete analytics data frequent words suggestions ai rewrites export collection master switch")
    )

    /** All query words must match (prefix) somewhere in title+synonyms+section. */
    private fun searchSettings(q: String): List<SearchEntry> {
        val words = q.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        fun hay(e: SearchEntry): String {
            val sec = SECTIONS.firstOrNull { it.id == e.section }?.enTitle ?: ""
            return (e.title + " " + e.keys + " " + sec + " " + (e.anchor ?: "")).lowercase()
        }
        return SEARCH_INDEX.mapNotNull { e ->
            val h = hay(e); val toks = h.split(Regex("[^a-z0-9]+"))
            if (!words.all { w -> toks.any { it.startsWith(w) } }) return@mapNotNull null
            // rank: title-word prefix beats synonym-only matches
            val titleToks = e.title.lowercase().split(Regex("[^a-z0-9]+"))
            val score = words.count { w -> titleToks.any { it.startsWith(w) } }
            e to score
        }.sortedByDescending { it.second }.map { it.first }
    }

    private fun showSection(id: String) = showSection(id, null)

    // ── Clackpad Pro gating ─────────────────────────────────────────────
    // ONE choke point for every promised perk (the exact list on the Pro card:
    // chin identity, custom colours, custom sounds, marble/lively finishes, AI
    // tools). Free presets always stay free — only the "make it yours" layer
    // locks. When locked, the tap is a guided upsell: short toast + jump to the
    // Pro card, so the price and the perk list are one tap from the lock.
    private fun isPro() = prefs.getBoolean("pro_unlocked", false)
    private fun proToast(feature: String) = toast("$feature is part of Clackpad Pro")
    private fun proGate(feature: String): Boolean {
        if (isPro()) return true
        proToast(feature)
        showSection("advanced", "Clackpad Pro")
        return false
    }

    /** The section id (and group-header anchor, if any) an incoming
     *  [Intent]'s "section"/"anchor" extras deep-link to; null for an
     *  unknown or missing section. */
    private fun deepLinkTarget(intent: Intent?): Pair<String, String?>? {
        val id = intent?.getStringExtra("section")?.takeIf { s -> SECTIONS.any { it.id == s } } ?: return null
        return id to intent.getStringExtra("anchor")?.takeIf { it.isNotBlank() }
    }

    /** A dimmed stand-in row for a Pro-locked control (label + PRO pill).
     *  Tapping it runs the same guided upsell as proGate. Used where the live
     *  control writes its pref on touch, so showing the real widget to a free
     *  user would mean letting it half-work and then snatching it back. */
    private fun proLockedRow(label: String, feature: String, d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10*d).toInt(), 0, (10*d).toInt()); tag = OPTION_TAG
            isClickable = true
            setOnClickListener { proGate(feature) }
        }
        row.addView(TextView(this).apply {
            text = label; textSize = 16f; setTextColor(SUB)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = "PRO"; textSize = 11f; setTextColor(ACCENT)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.08f
            background = GradientDrawable().apply {
                cornerRadius = 20*d; setColor(Color.TRANSPARENT)
                setStroke((1*d).toInt(), ACCENT)
            }
            setPadding((10*d).toInt(), (3*d).toInt(), (10*d).toInt(), (3*d).toInt())
        })
        return row
    }

    /** Show a section; when [anchor] names a group header, scroll to it and flash it. */
    private fun showSection(id: String, anchor: String?) {
        currentSection = id
        val d = density
        val sv = contentHolder.parent as? ScrollView
        val savedY = if (keepScrollOnce) sv?.scrollY ?: 0 else 0
        contentHolder.removeAllViews()
        if (keepScrollOnce) sv?.post { sv.scrollTo(0, savedY) } else contentHolder.scrollToTop()

        // About has its own big hero logo right below; the small mark would be redundant.
        if (id != "about") contentHolder.addView(logoMark(d, big = false))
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
        // HEALTH-RECOVERY H4b — also at the top of Advanced, because that is where
        // "Use simple keyboard" and the other recovery controls live, so it is
        // where someone hunting for an explanation ends up. Same null-unless-real
        // rule; it never appears in any other section.
        if (id == "advanced") healthCard(d)?.let { contentHolder.addView(it) }

        when (id) {
            "setup"      -> buildSetup(d)
            "keys"       -> buildKeys(d)
            "appearance" -> buildAppearance(d)
            "trackpad"   -> buildTrackpad(d)
            "gestures"   -> buildGestures(d)
            "typing"     -> buildTyping(d)
            "feedback"   -> buildFeedback(d)
            "gifs"       -> buildGifsAndStickers(d)
            "ai"         -> buildAi(d)
            "privacy"    -> buildPrivacy(d)
            "advanced"   -> buildAdvanced(d)
            "about"      -> buildAbout(d)
        }
        keepScrollOnce = false
        notifyChanged()

        // Search navigation: scroll to the matching group header and flash it.
        if (anchor != null) contentHolder.post {
            val want = localizedHeader(anchor).uppercase()
            // A header can sit at any depth (bare, or inside a title row with its (i), or inside a picker's wrapper).
            fun find(v: View): TextView? {
                if (v is TextView && v.text?.toString() == want) return v
                if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
                return null
            }
            val target: TextView? = (0 until contentHolder.childCount).firstNotNullOfOrNull { find(contentHolder.getChildAt(it)) }
            target?.let { tv ->
                var y = 0; var v: View = tv
                while (v !== contentHolder) { y += v.top; v = v.parent as? View ?: break }
                (contentHolder.parent as? ScrollView)?.smoothScrollTo(0, (y - (12 * d)).toInt())
                val orig = tv.currentTextColor
                tv.setTextColor(ACCENT)
                tv.postDelayed({ tv.setTextColor(orig) }, 1600)
            }
        }
    }

    /** The search index and deep links name group headers by their English text; find the same header in the current language. */
    private fun localizedHeader(english: String): String = runCatching {
        val en = createConfigurationContext(android.content.res.Configuration(resources.configuration)
            .apply { setLocale(java.util.Locale.ENGLISH) }).resources
        R.string::class.java.fields.firstNotNullOfOrNull { f ->
            val id = f.getInt(null)
            if (en.getString(id) == english) getString(id) else null
        } ?: english
    }.getOrDefault(english)

    companion object {
        /** View tag on every option row (toggle, picker, slider, editor); the help guard counts these. */
        const val OPTION_TAG = "option"
        private const val STATE_SECTION = "section_after_language"
        /** View tag on a help (i); see [infoIcon]. */
        const val INFO_TAG = "info"
        /** View tag on a licence-notice (i) in About; not help, see [infoIcon]. */
        const val INFO_LEGAL_TAG = "info-legal"
    }

    private fun add(v: View) = contentHolder.addView(v)
    /** [add] for a row that edits ONE setting (counted by the help guard, see [OPTION_TAG]). */
    private fun addOpt(v: View) { v.tag = OPTION_TAG; contentHolder.addView(v) }
    private fun LinearLayout.scrollToTop() { (parent as? ScrollView)?.scrollTo(0, 0) }

    // ════════════════════════════════════════════════════════════════════════
    //  SECTION BUILDERS
    // ════════════════════════════════════════════════════════════════════════
    private fun buildSetup(d: Float) {
        add(checklistHeader(getString(R.string.s_setup), d))
        setupRows(d).forEach { add(it) }
        add(statusLine(d))
        add(actionButton(getString(R.string.s_replay_the_tour), d) { showTutorial(true) })

        add(sectionHeader(getString(R.string.s_make_it_yours), d))
        add(sectionHeader(getString(R.string.s_quick_theme), d))
        addOpt(quickThemeTiles(d))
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

    // ════════════════════════════════════════════════════════════════════════
    //  FAREWELL-FLOW — noticing that somebody turned the keyboard off
    //
    //  Polling imeEnabled() on resume is not a shortcut, it is the only
    //  mechanism available. Disabling an IME kills its process, so the app's one
    //  long-lived component — HorizKeebService — is the thing being destroyed:
    //  its onDestroy() has no ordering guarantee during a disable, a
    //  ContentObserver it registered dies with it, and from Android 10 it could
    //  not start an Activity from the background even if it survived. A
    //  ContentObserver registered by THIS Activity would only ever fire while
    //  this Activity is alive, which is exactly the window the resume poll
    //  already covers, so it would add a moving part and no coverage.
    //
    //  The consequence, accepted rather than fought: the farewell appears the
    //  next time Clackpad is opened, not at the instant of disabling. Deliberate
    //  non-goal: a notification on disable. We cannot detect the disable without
    //  a live process, and a notification fired later would read as nagging from
    //  an app the user just switched off.
    // ════════════════════════════════════════════════════════════════════════

    /** One farewell per Activity instance, whatever onResume does. Belt to
     *  FarewellPolicy's braces: the pref edge below already prevents a second
     *  launch, but this makes it true even if a pref write silently fails. */
    private var farewellLaunchedThisSession = false

    /**
     * Track enabled -> disabled transitions of our own IME, and offer the
     * farewell on the edge.
     *
     * Whole body guarded: this runs on the resume path of the app's launcher
     * Activity, and a settings screen that will not open is a far worse bug than
     * a goodbye screen that never shows.
     */
    private fun updateImeLifecycleState() {
        runCatching {
            val step = FarewellPolicy.next(FarewellPolicy.Observation(
                enabled = imeEnabled(),
                everEnabled = prefs.getBoolean("ime_ever_enabled", false),
                lastSeenEnabled = prefs.getBoolean("ime_enabled_last_seen", false),
                farewellPending = prefs.getBoolean("farewell_pending", false),
                firstEnabledMs = prefs.getLong("ime_enabled_first_ms", 0L),
                lastShownMs = prefs.getLong("farewell_shown_ms", 0L),
                optedOut = prefs.getBoolean("farewell_opt_out", false),
                nowMs = System.currentTimeMillis(),
                // A second, independent reading of the same fact, from a
                // different system store: being absent from the enabled list
                // while still being the default IME means the system is
                // mid-change (an app update, a profile switch) rather than that
                // anybody turned us off. FarewellPolicy treats that as
                // inconclusive and does nothing at all — see the clause there.
                stillDefaultIme = imeSelected(),
            ))

            // Applied as ONE edit, and applied before the launch below: the
            // pending flag has to be durable before FarewellActivity can clear
            // it, or a crash in between would lose the only record that a
            // goodbye was owed. A steady state writes nothing at all, so the
            // common case (keyboard enabled, nothing changed) costs no I/O.
            if (!step.writesNothing) {
                val e = prefs.edit()
                step.everEnabled?.let { e.putBoolean("ime_ever_enabled", it) }
                step.firstEnabledMs?.let { e.putLong("ime_enabled_first_ms", it) }
                step.lastSeenEnabled?.let { e.putBoolean("ime_enabled_last_seen", it) }
                step.farewellPending?.let { e.putBoolean("farewell_pending", it) }
                e.apply()
            }

            if (!step.showFarewell || farewellLaunchedThisSession) return@runCatching
            farewellLaunchedThisSession = true
            startActivity(Intent(this, FarewellActivity::class.java))
        }.onFailure {
            // Never silent, never fatal. Settings continues to open normally; the
            // only thing lost is one optional screen.
            android.util.Log.e("Clackpad", "IME lifecycle check failed; skipping the farewell", it)
        }
    }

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
        },
        // round7/item6 — Microslop's own opt-out during onboarding, NEW (no
        // keyboard.html equivalent): defaults ON, writes the SAME "microslop"
        // pref the Typing section's toggle controls (also settable there
        // later). Unlike the rows above, "done" here reflects the PREF
        // itself rather than an external system permission, and the tap
        // toggles it directly rather than opening another screen.
        checklistRow("Microslop mode (Microsoft → Microslop)", prefs.getBoolean("microslop", true), d) {
            prefs.edit().putBoolean("microslop", !prefs.getBoolean("microslop", true)).apply()
            notifyChanged(); reRenderSection()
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

    /** The title above the setup checklist: the usual section title with real air under it, so it does not sit on the first row. */
    private fun checklistHeader(title: String, d: Float): View =
        sectionHeaderText(title, d).apply { setPadding(0, (18*d).toInt(), 0, (12*d).toInt()) }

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
        // A small box with a large tick (see [ChecklistTickView]); the row itself says "checked" to a screen reader.
        row.addView(ChecklistTickView(this, done, ACCENT, Color.parseColor("#6E6790")).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { rightMargin = (12*d).toInt() }
        })
        row.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.CheckBox"; info.isCheckable = true; info.isChecked = done
            }
        }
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
        box.addView(checklistHeader(getString(R.string.s_get_set_up), d))
        setupRows(d).take(3).forEach { box.addView(it) }
        return box
    }

    /** Prominent Dictionary & Thesaurus card — only shown once setup is complete
     *  (see homeSetupCard's spot above it), so a brand-new install leads with
     *  finishing setup rather than a feature it can't fully use as a keyboard yet;
     *  the standalone screen itself works either way, this is purely about which
     *  card gets the "first thing you see" spot on Config's home. */
    private fun homeDictionaryCard(d: Float): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = GradientDrawable().apply {
                setColor(CARD); cornerRadius = 14*d
                setStroke((1*d).toInt(), Color.parseColor("#23202F"))
            }
            setPadding((16*d).toInt(), (14*d).toInt(), (16*d).toInt(), (14*d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16*d).toInt() }
            setOnClickListener { startActivity(Intent(this@SettingsActivity, DictionaryActivity::class.java)) }
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.tile_dictionary); textSize = 17f; setTextColor(FG)
                setTypeface(null, Typeface.BOLD)
            })
        }

    /** The same destination as homeDictionaryCard, as a plain section-list row —
     *  always present (setup complete or not) so it's never more than one tap
     *  away, the way every SECTIONS entry already is. */
    private fun dictionaryHomeRow(d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((10*d).toInt(), (15*d).toInt(), (10*d).toInt(), (15*d).toInt())
            isClickable = true
            background = GradientDrawable().apply { cornerRadius = 14*d; setColor(Color.TRANSPARENT) }
            setOnClickListener { startActivity(Intent(this@SettingsActivity, DictionaryActivity::class.java)) }
        }
        row.addView(iconView("ic_language", 26, FG, d).apply {
            (layoutParams as LinearLayout.LayoutParams).rightMargin = (18*d).toInt()
        })
        row.addView(TextView(this).apply {
            text = getString(R.string.tile_dictionary); textSize = 18f; setTextColor(FG)
        })
        return row
    }

    /** Jotpad: the Notes screen (list + graph), a plain row beside Dictionary. */
    private fun notesHomeRow(d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((10*d).toInt(), (15*d).toInt(), (10*d).toInt(), (15*d).toInt())
            isClickable = true
            background = GradientDrawable().apply { cornerRadius = 14*d; setColor(Color.TRANSPARENT) }
            contentDescription = getString(R.string.notes_title)
            setOnClickListener { startActivity(Intent(this@SettingsActivity, NotesActivity::class.java)) }
        }
        row.addView(iconView("ic_fn_jot", 26, FG, d).apply {
            (layoutParams as LinearLayout.LayoutParams).rightMargin = (18*d).toInt()
        })
        row.addView(TextView(this).apply {
            text = getString(R.string.notes_title); textSize = 18f; setTextColor(FG)
        })
        return row
    }

    /** Analytics & Trends: the third section, a plain row beside Dictionary and Notes. Off until the user turns it on there. */
    private fun analyticsHomeRow(d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((10*d).toInt(), (15*d).toInt(), (10*d).toInt(), (15*d).toInt())
            isClickable = true
            background = GradientDrawable().apply { cornerRadius = 14*d; setColor(Color.TRANSPARENT) }
            contentDescription = getString(R.string.analytics_row_desc)
            setOnClickListener { startActivity(Intent(this@SettingsActivity, AnalyticsActivity::class.java)) }
        }
        row.addView(iconView("ic_trends", 26, FG, d).apply {
            (layoutParams as LinearLayout.LayoutParams).rightMargin = (18*d).toInt()
        })
        row.addView(TextView(this).apply {
            text = getString(R.string.tile_analytics); textSize = 18f; setTextColor(FG)
        })
        row.addView(TextView(this).apply {
            text = if (AnalyticsSettings.isOn(this@SettingsActivity)) getString(R.string.state_on_lower) else getString(R.string.state_off_lower); textSize = 12.5f; setTextColor(SUB)
        })
        return row
    }

    // ── first-run fly-through (folded in from the old landing) ────────────────
    // A step whose body is this sentinel renders the interactive size chooser
    // instead of plain copy (see showTutorial).
    private val TOUR_SIZE_STEP = " size"
    // A step whose body is THIS sentinel renders the AI setup picker instead of
    // plain copy — same pattern as TOUR_SIZE_STEP.
    private val TOUR_AI_STEP = " ai"
    // Keyboard size presets written to key_h (the Key Height pref, range 0.8–1.5).
    // Compact suits smaller/"dainty" thumbs; Large is easiest to hit.
    private val SIZE_OPTIONS = listOf(
        Triple("Compact", 0.9f, "for dainty fingers"),
        Triple("Medium", 1.15f, "balanced"),
        Triple("Large", 1.4f, "easy to hit")
    )
    private val tour = listOf(
        "Welcome to Clackpad" to "A split QWERTY built for thumbs. Feel every key with real, layered haptics.",
        "Pick your size" to TOUR_SIZE_STEP,
        "Glide to type" to "Swipe across letters to glide-type whole words. The on-device decoder figures out the rest.",
        "Joystick & trackpad" to "A precision joystick and an optical trackpad move the cursor, even a real pointer with Shizuku.",
        "Set up AI" to TOUR_AI_STEP,
        "Two-finger swipes" to "Rest two fingers on the keyboard and swipe: up or down changes the volume, left or right jumps the cursor a whole word at a time.",
        "Make it yours" to "Open any section to theme the keycaps, add rows and gestures, and feel it live in the docked preview."
    )

    /** The three tappable size tiles for the onboarding "Pick your size" step.
     *  Each writes key_h and lights the selected tile; the live preview behind the
     *  overlay updates immediately via notifyChanged. */
    private fun sizeChooser(d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(0, (14*d).toInt(), 0, (18*d).toInt())
        }
        val tiles = ArrayList<Triple<Float, android.widget.FrameLayout, TextView>>()
        fun restyle() {
            val cur = prefs.getFloat("key_h", 1.2f)
            // Nearest preset to the stored height is the selected one.
            val sel = SIZE_OPTIONS.minByOrNull { Math.abs(it.second - cur) }?.second
            tiles.forEach { (v, frame, lbl) ->
                val on = v == sel
                frame.foreground = GradientDrawable().apply {
                    cornerRadius = 14*d; setColor(Color.TRANSPARENT)
                    setStroke(((if (on) 2.5f else 1f)*d).toInt(), if (on) ACCENT else Color.parseColor("#2A2738"))
                }
                lbl.setTextColor(if (on) ACCENT else FG)
            }
        }
        SIZE_OPTIONS.forEach { (label, value, sub) ->
            val outer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { val m = (5*d).toInt(); setMargins(m, 0, m, 0) }
            }
            // A keycap whose height scales with the option, so the choice is visual.
            val capH = (26 + (value - 0.9f) / 0.5f * 22).coerceIn(24f, 52f)
            val frame = android.widget.FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 14*d
                    colors = intArrayOf(0xFF2B2B33.toInt(), 0xFF141418.toInt())
                    orientation = GradientDrawable.Orientation.TOP_BOTTOM
                }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (74*d).toInt())
            }
            frame.addView(View(this).apply {
                background = keycapPreview("soft", (capH*d).toInt(), d)
                layoutParams = android.widget.FrameLayout.LayoutParams((34*d).toInt(), (capH*d).toInt(), Gravity.CENTER)
            })
            outer.addView(frame)
            val lbl = TextView(this).apply {
                text = label; textSize = 14f; setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
                setPadding(0, (8*d).toInt(), 0, 0)
            }
            outer.addView(lbl)
            outer.addView(TextView(this).apply {
                text = sub; textSize = 11f; setTextColor(SUB); gravity = Gravity.CENTER
                setPadding(0, (2*d).toInt(), 0, 0)
            })
            tiles.add(Triple(value, frame, lbl))
            outer.setOnClickListener {
                prefs.edit().putFloat("key_h", value).apply(); notifyChanged(); restyle()
            }
            row.addView(outer)
        }
        restyle()
        return row
    }

    /** Three ready paths to on-device AI, each a tap away from the exact Settings
     *  spot to finish setup — not a fake one-tap model download. There's no
     *  reusable, verified downloadable-model catalogue to ship (checked; nothing
     *  usable exists to lift), so the honest "one click" here is landing in the
     *  right place with context, not a button that pretends to fetch a model
     *  from a URL nobody's confirmed is live. [onPick] closes the tour and jumps
     *  to Settings → AI. */
    private fun aiSetupChooser(d: Float, onPick: () -> Unit): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (10*d).toInt(), 0, (14*d).toInt())
        }
        data class Path(val title: String, val sub: String)
        val paths = listOf(
            Path("On-device (automatic)", "Gemini Nano runs itself on supported chipsets — nothing to set up."),
            Path("Download a local model", "Point Clackpad at a .task model file; inference then runs fully offline."),
            Path("Bring your own API", "Use your own OpenAI-compatible endpoint and key.")
        )
        paths.forEach { p ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; isClickable = true
                background = GradientDrawable().apply {
                    cornerRadius = 14*d; setColor(CARD)
                    setStroke((1*d).toInt(), Color.parseColor("#2A2738"))
                }
                setPadding((16*d).toInt(), (12*d).toInt(), (16*d).toInt(), (12*d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8*d).toInt() }
            }
            row.addView(TextView(this).apply {
                text = p.title; textSize = 14f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            })
            row.addView(TextView(this).apply {
                text = p.sub; textSize = 12f; setTextColor(SUB); setPadding(0, (4*d).toInt(), 0, 0)
            })
            row.setOnClickListener { onPick() }
            col.addView(row)
        }
        return col
    }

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
        // The interactive size chooser, shown only on the "Pick your size" step.
        val sizeView = sizeChooser(d).apply { visibility = View.GONE }
        // The AI setup picker, shown only on the "Set up AI" step; tapping a path
        // ends the tour right there and drops the user straight into Settings → AI.
        val aiView = aiSetupChooser(d) {
            prefs.edit().putBoolean("tutorial_seen", true).apply()
            root.removeView(overlay)
            showSection("ai")
        }.apply { visibility = View.GONE }
        val dots = TextView(this).apply { textSize = 13f; setTextColor(ACCENT) }
        val next = Button(this).apply {
            text = "Next"; isAllCaps = false; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { setColor(Color.parseColor("#241F45")); cornerRadius = 14*d
                setStroke((1*d).toInt(), ACCENT) }
            setPadding((22*d).toInt(), (12*d).toInt(), (22*d).toInt(), (12*d).toInt())
        }
        card.addView(title); card.addView(body); card.addView(sizeView); card.addView(aiView)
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
            title.text = tour[i].first
            val isSize = tour[i].second == TOUR_SIZE_STEP
            val isAi = tour[i].second == TOUR_AI_STEP
            sizeView.visibility = if (isSize) View.VISIBLE else View.GONE
            aiView.visibility = if (isAi) View.VISIBLE else View.GONE
            body.visibility = if (isSize || isAi) View.GONE else View.VISIBLE
            if (!isSize && !isAi) body.text = tour[i].second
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
        add(floatSlider("Key Height", "key_h", 0.8f, 1.5f, 0.05f, 1.2f, d))
        // The sculpted styles (candy/jelly/holo) have no fret bars — for them the
        // meaningful control is the SPACE between the key rows instead.
        if (KbConfig.keyStyle(prefs) in KbConfig.NO_FRET_STYLES)
            add(intSlider("Row Spacing", "row_gap", 0, 60, 8, d))
        else
            add(intSlider("Fret Bar Height", "fret_h", 12, 80, 28, d))

        // P4.2 — manual reduced-motion override. The OS-level Accessibility ▸
        // "Remove animations" setting is honoured automatically and needs no
        // toggle here (HorizKeebService watches it live); this is for people who
        // want the same effect without changing a system-wide setting.
        add(sectionHeader(getString(R.string.s_accessibility), d))
        add(boolCar(getString(R.string.s_reduce_motion), "reduced_motion", false, d))
        // P7.4 — automatic trigger for the SAME reduced-motion path above, driven
        // by the OS's own Battery Saver state rather than a manual flip. On by
        // default (matches the spirit of Battery Saver itself); this toggle exists
        // purely for someone who wants full animations regardless of OS power state.
        add(boolCar(getString(R.string.s_auto_reduce_motion_in_battery_save), "auto_battery_reduced_motion", true, d, info = "Applies Reduce motion whenever Android's Battery Saver is on. Turn this off to keep full animations regardless."))

        add(carSelect(getString(R.string.s_keyboard_layout), "layout", "qwerty", listOf(
            Opt("qwerty",getString(R.string.s_qwerty), seg = getString(R.string.s_qw)),
            Opt("qwertz",getString(R.string.s_qwertz), seg = getString(R.string.s_qz)),
            Opt("azerty",getString(R.string.s_azerty), seg = getString(R.string.s_az)),
            Opt("dvorak",getString(R.string.s_dvorak), seg = getString(R.string.s_dv)),
            Opt("colemak",getString(R.string.s_colemak), seg = getString(R.string.s_cm))
        ), d))

        // Round 22: tapping Custom remembers the geometry it was chosen from (layout_geometry_before_custom), so
        // someone who was on Ortholinear starts the grid editor — and the board, until a grid is saved — from the
        // ortho arrangement instead of the staggered one. Choosing Staggered/Ortho forgets it.
        var geometryNow = KbConfig.layoutGeometry(prefs)
        add(carSelect(getString(R.string.s_grid_geometry), "layout_geometry", "staggered", listOf(
            Opt("staggered",getString(R.string.s_staggered), seg = getString(R.string.s_stag)),
            Opt("ortho",getString(R.string.s_ortholinear), seg = getString(R.string.s_ortho)),
            Opt("custom",getString(R.string.s_custom_grid), seg = getString(R.string.s_custom))
        ), d) { picked ->
            if (picked == "custom" && geometryNow != "custom") prefs.edit().putString("layout_geometry_before_custom", geometryNow).apply()
            else if (picked != "custom") prefs.edit().remove("layout_geometry_before_custom").apply()
            geometryNow = picked
            customGridStarterRefresh?.invoke()
        })

        add(sectionHeader(getString(R.string.s_custom_grid), d, "Every letter must be placed exactly once, or the board falls back to Staggered. Space, Enter, Backspace and Shift are movable too; any you leave out go to their default spot."))
        addOpt(customGridEditor(d))

        // Layers (docs/KEYMAP.md): the keymap itself is authored in the web Studio and arrives with a settings import or as a
        // standalone keymap file through the same Import picker; this switch turns it on and off.
        add(boolCar(getString(R.string.s_layers_keymap), "keymap_on", false, d))

        add(boolCar(getString(R.string.s_uppercase_keycaps), "caps_on_keys", true, d))

        add(carSelect(getString(R.string.s_action_enter_key), "enter_action", "auto", listOf(
            Opt("auto",getString(R.string.s_auto), seg = getString(R.string.s_auto)),
            Opt("search",getString(R.string.s_search), icon = "ic_search"),
            Opt("go",getString(R.string.s_go), seg = getString(R.string.s_go)),
            Opt("send",getString(R.string.s_send), icon = "ic_send"),
            Opt("return",getString(R.string.s_return), seg = "⏎")
        ), d))

        add(sectionHeader(getString(R.string.s_extra_rows_rails), d))
        add(rowsRailsCards(d))
        add(carSelect(getString(R.string.s_rail_edges), "rail_shape", "round", listOf(
            Opt("round",getString(R.string.s_rounded), icon = "ic_orb"),
            Opt("flat",getString(R.string.s_flat), icon = "ic_layout_linear")
        ), d))

        add(sectionHeader(getString(R.string.s_alt_symbol_gesture), d))
        add(carSelect(null, "alt_gesture", "hold", listOf(
            Opt("doubletap",getString(R.string.s_double_tap), icon = "ic_tap", badge = "2x"),
            Opt("swipe",getString(R.string.s_swipe_flick), icon = "ic_swipe"),
            Opt("hold",getString(R.string.s_long_press), icon = "ic_hold"),
            Opt("off",getString(R.string.s_off), icon = "ic_power", danger = true)
        ), d))

        add(intSlider("Long-press hold (ms)", "longpress_ms", 150, 600, 400, d, unit = "ms"))
        add(holdCalibrator("longpress_ms", 150, 600, 400, d))
        // Turtle (right, longer window = slower taps still count) ↔ rabbit (left,
        // shorter window = you must tap fast), so the direction reads at a glance.
        add(intSlider("Double-tap window (ms)", "dbltap_ms", 150, 500, 300, d,
            startIcon = R.drawable.ic_rabbit, endIcon = R.drawable.ic_turtle, unit = "ms"))
        add(dblTapCalibrator("dbltap_ms", 150, 500, 300, d))

        add(sectionHeader(getString(R.string.s_landscape_layout), d))
        add(carSelect(null, "land_layout", "console", listOf(
            Opt("console",getString(R.string.s_centre_console), icon = "ic_layout_console"),
            Opt("linear",getString(R.string.s_linear), icon = "ic_layout_linear")
        ), d))
        add(floatSlider("Console width", "land_split", 0.7f, 1.3f, 0.05f, 1.0f, d))

        add(sectionHeader(getString(R.string.s_one_handed), d))
        add(carSelect(null, "one_hand_side", "right", listOf(
            Opt("left",getString(R.string.s_rail_on_left), icon = "ic_hand_left"),
            Opt("right",getString(R.string.s_rail_on_right), icon = "ic_hand_right")
        ), d))

        // P8 — floating keyboard. NOTE this needs NO permission at all (it is a
        // child view inside the IME's own window, not a system overlay), so the
        // setup checklist's "Allow display over other apps" row is deliberately
        // left alone — relabelling it here would be actively misleading.
        add(sectionHeader(getString(R.string.s_floating_keyboard), d))
        add(boolCar(getString(R.string.s_floating_keyboard), "float_mode", false, d))
        // float_preset is a STRING pref ("0"/"1"/"2") because carSelect reads and
        // writes String prefs; two prefs for one value would be worse than the
        // toIntOrNull() parse on the service side.
        add(carSelect(null, "float_preset", "2", listOf(
            Opt("0",getString(R.string.s_small), seg = getString(R.string.s_s)),
            Opt("1",getString(R.string.s_medium), seg = getString(R.string.s_m)),
            Opt("2",getString(R.string.s_large), seg = getString(R.string.s_l))
        ), d))

        add(sectionHeader(getString(R.string.s_modifier_labels), d))
        add(carSelect(null, "mod_symbols_s", modSymToString(), listOf(
            Opt("text",getString(R.string.s_ctrl_alt), seg = getString(R.string.s_ctrl_alt2)),
            Opt("mac","⌃ / ⌥", seg = "⌃ ⌥")
        ), d) { v ->
            prefs.edit().putBoolean("mod_symbols", v == "mac").apply()
        })

        add(sectionHeader(getString(R.string.s_ctrl_key_combos), d))
        add(ctrlComboEditor(d))

        add(sectionHeader(getString(R.string.s_ctrl_shift_shortcuts), d))
        add(ctrlShiftComboEditor(d))
    }

    /**
     * WYSIWYG editor for the "custom_grid" pref (Grid Geometry → Custom Grid): a real, tappable
     * keyboard of KEYCAPS, not just letters. EVERY key the board lays out is a cell you can see,
     * move and delete: the 26 letters AND Space, Enter, Backspace and Shift, drawn with their real
     * glyphs (⌫ ⏎ ⇧, a spacebar as wide as its cells). A "Special keys" palette under the grid lists
     * those four as chips with their state — placed, or UNPLACED (and what the board does then) —
     * and the letters not in the grid are listed as unplaced too.
     *
     * HOW YOU MOVE THINGS (no drag needed): tap a key to select it, then tap any other cell — the two
     * swap, a spacebar moves as one key. Tap an empty cell, then a key in the palette, to put that
     * key there; or tap a palette key, then a cell. A selected key gets [Clear]/[Copy]/[Done] and,
     * for the spacebar, [Narrower]/[Wider] (a spacebar is a run of side-by-side Space cells —
     * [CustomGridModel]). "Pick key…" opens the old A-Z + specials dialog for a selected cell.
     *
     * The grid state, the validity line and the Advanced raw-JSON field stay in sync in BOTH
     * directions (see [CustomGridModel] for the saved format, which is unchanged: a grid with no
     * special key is still the plain strings it always was). A parse failure while typing JSON leaves
     * the last-good grid alone. The STARTER (nothing saved yet) is the real default board, special
     * keys in their real places ([KbConfig.defaultCustomGrid]) — shown, never written, until the
     * first edit: opening this editor never rewrites a saved pref (legacy grids included; their
     * three fixed keys show up as "unplaced — default spot" and the board keeps adding them).
     *
     * The punctuation row is NOT a grid cell — it is a whole optional row under the grid with its own
     * pref — so the editor shows it as the fixed row it is, with its switch.
     */

    /** One chip of the "Special keys" palette: its grid token, its name and the board's own icon. */
    private data class GridSpecialKey(val token: String, val name: String, val iconRes: Int, val isSpace: Boolean = false)

    private val CUSTOM_GRID_SPECIALS: List<GridSpecialKey> = listOf(
        GridSpecialKey("space", "Space", 0, isSpace = true),
        GridSpecialKey("enter", "Enter", R.drawable.ic_key_enter),
        GridSpecialKey("bksp", "Backspace", R.drawable.ic_key_bksp),
        GridSpecialKey("shift", "Shift", R.drawable.ic_fn_shift),
    )

    /** What TalkBack and the editor's own sentences call each punctuation key
     *  ([KbConfig.CUSTOM_GRID_PUNC_TOKENS], in the board's punctuation-row order). */
    private val CUSTOM_GRID_PUNC_NAMES: Map<String, String> = linkedMapOf(
        "comma" to "Comma", "period" to "Full stop", "question" to "Question mark", "exclaim" to "Exclamation mark",
        "apostrophe" to "Apostrophe", "colon" to "Colon", "semicolon" to "Semicolon", "hyphen" to "Hyphen",
        "at" to "At sign", "hash" to "Hash",
    )

    /** Set by [customGridEditor]: re-reads the starter grid (the real default board for the geometry the user
     *  is on / came from) while nothing has been saved yet, so tapping Ortholinear or Custom above updates it. */
    private var customGridStarterRefresh: (() -> Unit)? = null

    private fun customGridEditor(d: Float): View {
        fun parseRows(text: String): List<String>? = runCatching {
            val arr = org.json.JSONArray(text)
            (0 until arr.length()).map { arr.optString(it, "") }
        }.getOrNull()

        val savedRaw = prefs.getString("custom_grid", "") ?: ""
        val savedRows = (if (savedRaw.isBlank()) null else parseRows(savedRaw))?.takeIf { it.isNotEmpty() }
        // Nothing saved yet: show the real default board (never written until the first edit).
        var usingDefault = savedRows == null
        var model = CustomGridModel.parse(savedRows ?: KbConfig.defaultCustomGrid(prefs))

        // At most one of these is set: a selected CELL, or an ARMED key waiting for a cell.
        var selCell: Pair<Int, Int>? = null
        var armedKey: String? = null
        var armedFresh = false

        fun specialOf(token: String) = CUSTOM_GRID_SPECIALS.firstOrNull { it.token == token }
        fun keyName(cell: String): String = when {
            CustomGridModel.isLetter(cell) -> "letter $cell"
            CustomGridModel.isPunc(cell) -> CUSTOM_GRID_PUNC_NAMES[cell]?.lowercase() ?: cell
            else -> specialOf(cell)?.name ?: cell
        }

        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // The grid: rows of keycaps (gridBox) inside a sideways scroller inside the dark rounded box
        // (gridFrame). A cell is never narrower than 44dp (CustomGridScrollMath.MIN_CELL_DP): ten
        // columns do not share a phone's width at that size, so the area scrolls, with a fade and a
        // chevron on each side that has more, and the overview strip below shows where the window is.
        val gridPadPx = 4 * d
        val gridBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(gridPadPx.toInt(), (6*d).toInt(), gridPadPx.toInt(), (6*d).toInt())
        }
        val gridScroll = CustomGridScrollView(this).apply {
            cols = model.cols; minCellPx = CustomGridScrollMath.MIN_CELL_DP * d; padPx = gridPadPx
            edgeColor = Color.parseColor("#0C0B12")
            addView(gridBox, android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        // The box draws its own fill and outline (CustomGridFrame): the outline stays above the scroller's edge fades.
        val gridFrame = CustomGridFrame(this).apply {
            fillColor = Color.parseColor("#0C0B12"); strokeColor = Color.parseColor("#242231")
            radiusPx = 14*d; strokePx = (1*d).coerceAtLeast(1f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8*d).toInt() }
            contentDescription = "Custom key grid"
            addView(gridScroll, android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val overview = CustomGridOverviewView(this).apply {
            accent = ACCENT
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (44*d).toInt())
                .apply { topMargin = (6*d).toInt() }
            visibility = View.GONE
        }
        val dimsLabel = TextView(this).apply {
            textSize = 12f; setTextColor(SUB)
            setPadding(0, (10*d).toInt(), 0, 0)
        }
        val statusText = TextView(this).apply {
            textSize = 12.5f
            setPadding(0, (8*d).toInt(), 0, 0)
        }
        val statusNote = TextView(this).apply {
            textSize = 12f; setTextColor(SUB)
            setPadding(0, (2*d).toInt(), 0, (2*d).toInt())
        }
        val barBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12*d).toInt(), (10*d).toInt(), (12*d).toInt(), (10*d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10*d).toInt() }
        }
        val paletteBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var jsonField: EditText
        var syncingJson = false   // guards the grid<->JSON TextWatcher feedback loop

        fun updateStatus() {
            val (ok, msg) = KbConfig.validateCustomGrid(model.serialize())
            statusText.text = if (ok) "✓ valid — $msg" else "⚠ $msg"
            statusText.setTextColor(if (ok) Color.parseColor("#54E0B0") else Color.parseColor("#FF6B6B"))
            val lost = KbConfig.CUSTOM_GRID_FIXED_TOKENS.filter { model.count(it) == 0 }.mapNotNull { specialOf(it)?.name }
            // A fixed key the grid doesn't place is drawn at its default spot, which can sit ON letters.
            val covers = model.coveredByDefaultSpots().filter { it.value.isNotEmpty() }
                .map { (token, letters) -> "the default ${specialOf(token)?.name ?: token} covers ${letters.joinToString(", ")}" }
            statusNote.text = when {
                lost.isEmpty() -> ""
                covers.isNotEmpty() -> "${lost.joinToString(", ")} ${if (lost.size == 1) "isn't" else "aren't"} in the grid, so the board puts ${if (lost.size == 1) "it" else "them"} at the default spot — " +
                    covers.joinToString("; ") + "."
                else -> "${lost.joinToString(", ")} ${if (lost.size == 1) "isn't" else "aren't"} in the grid — the board puts ${if (lost.size == 1) "it" else "them"} at the default spot${if (lost.size == 1) "" else "s"}."
            }
            statusNote.visibility = if (lost.isEmpty()) View.GONE else View.VISIBLE
            statusNote.setTextColor(if (covers.isNotEmpty()) AMBER else SUB)
            dimsLabel.text = "${model.rowCount} row${if (model.rowCount == 1) "" else "s"} × ${model.cols} column${if (model.cols == 1) "" else "s"}" +
                if (usingDefault) " · your current layout" else ""
        }
        fun pushJsonFromGrid() {
            syncingJson = true
            jsonField.setText(org.json.JSONArray(model.serialize() as List<Any>).toString())
            syncingJson = false
        }
        lateinit var refreshUi: () -> Unit
        fun save() {
            usingDefault = false
            prefs.edit().putString("custom_grid", org.json.JSONArray(model.serialize() as List<Any>).toString()).apply()
            notifyChanged()
            pushJsonFromGrid()
        }
        fun commit() { save(); refreshUi() }

        // ── the key picker dialog ("Pick key…" on a selected cell) ───────────────────────────────
        fun openPicker(r: Int, c: Int) {
            val cur = model.cell(r, c)
            lateinit var dlg: android.app.AlertDialog
            val dv = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((16*d).toInt(), (8*d).toInt(), (16*d).toInt(), (4*d).toInt())
            }
            val letters = android.widget.GridLayout(this).apply { columnCount = 6 }
            for (letter in 'A'..'Z') {
                val usedAt = model.firstOf(letter.toString())
                val isHere = usedAt == r to c
                letters.addView(TextView(this).apply {
                    text = letter.toString(); gravity = Gravity.CENTER; textSize = 17f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(when { isHere -> Color.parseColor("#0A0910"); usedAt != null -> SUB; else -> FG })
                    background = GradientDrawable().apply {
                        cornerRadius = 10*d
                        when {
                            isHere -> setColor(ACCENT)
                            usedAt != null -> { setColor(Color.parseColor("#17161D")); setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#332F44")) }
                            else -> { setColor(CARD); setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#2A2738")) }
                        }
                    }
                    layoutParams = android.widget.GridLayout.LayoutParams().apply {
                        width = (44*d).toInt(); height = (44*d).toInt()
                        setMargins((3*d).toInt(), (3*d).toInt(), (3*d).toInt(), (3*d).toInt())
                    }
                    isClickable = true
                    setOnClickListener {
                        if (!isHere) { model.put(letter.toString(), r, c); selCell = null; commit() }
                        dlg.dismiss()
                    }
                })
            }
            dv.addView(letters)
            // The special keys: a second block of chips. Picking one here puts a (further) copy in THIS
            // cell — only a letter must appear exactly once.
            val tokenGrid = android.widget.GridLayout(this).apply {
                columnCount = 2; setPadding(0, (10*d).toInt(), 0, 0)
            }
            CUSTOM_GRID_SPECIALS.forEach { sp ->
                val isHere = cur == sp.token
                tokenGrid.addView(TextView(this).apply {
                    text = (when (sp.token) { "bksp" -> "⌫  "; "enter" -> "⏎  "; "shift" -> "⇧  "; else -> "␣  " }) + sp.name
                    gravity = Gravity.CENTER; textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (isHere) Color.parseColor("#0A0910") else FG)
                    background = GradientDrawable().apply {
                        cornerRadius = 10*d
                        if (isHere) setColor(ACCENT)
                        else { setColor(CARD); setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#2A2738")) }
                    }
                    layoutParams = android.widget.GridLayout.LayoutParams(
                        android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED), android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
                    ).apply {
                        width = 0; height = (44*d).toInt()
                        setMargins((3*d).toInt(), (3*d).toInt(), (3*d).toInt(), (3*d).toInt())
                    }
                    isClickable = true
                    setOnClickListener {
                        if (!isHere) { model.put(sp.token, r, c, fresh = true); selCell = null; commit() }
                        dlg.dismiss()
                    }
                })
            }
            dv.addView(tokenGrid)
            // The punctuation keys: five to a line, each a further copy in THIS cell.
            val puncGrid = android.widget.GridLayout(this).apply {
                columnCount = 5; setPadding(0, (4*d).toInt(), 0, 0)
            }
            KbConfig.CUSTOM_GRID_PUNC_TOKENS.forEach { (token, ch) ->
                val isHere = cur == token
                puncGrid.addView(TextView(this).apply {
                    text = ch; gravity = Gravity.CENTER; textSize = 17f
                    setTypeface(null, Typeface.BOLD)
                    contentDescription = CUSTOM_GRID_PUNC_NAMES[token] ?: ch
                    setTextColor(if (isHere) Color.parseColor("#0A0910") else FG)
                    background = GradientDrawable().apply {
                        cornerRadius = 10*d
                        if (isHere) setColor(ACCENT)
                        else { setColor(CARD); setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#2A2738")) }
                    }
                    layoutParams = android.widget.GridLayout.LayoutParams().apply {
                        width = (44*d).toInt(); height = (44*d).toInt()
                        setMargins((3*d).toInt(), (3*d).toInt(), (3*d).toInt(), (3*d).toInt())
                    }
                    isClickable = true
                    setOnClickListener {
                        if (!isHere) { model.put(token, r, c, fresh = true); selCell = null; commit() }
                        dlg.dismiss()
                    }
                })
            }
            dv.addView(puncGrid)
            dv.addView(TextView(this).apply {
                text = "Clear this key"; gravity = Gravity.CENTER; textSize = 14f
                setTextColor(if (cur.isEmpty()) Color.parseColor("#4A4658") else Color.parseColor("#FF6B6B"))
                setTypeface(null, Typeface.BOLD)
                minimumHeight = (44*d).toInt()
                setPadding(0, (10*d).toInt(), 0, (6*d).toInt())
                isClickable = cur.isNotEmpty()
                if (cur.isNotEmpty()) setOnClickListener { model.clear(r, c); selCell = null; commit(); dlg.dismiss() }
            })
            // The picker is 520dp tall in all (letters, specials, punctuation, Clear): on a short window or a landscape
            // phone the dialog is shorter than that, so the content scrolls instead of being cut off.
            val dvScroll = android.widget.ScrollView(this).apply {
                isFillViewport = false
                addView(dv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            dlg = android.app.AlertDialog.Builder(this)
                .setTitle("Row ${r + 1}, Column ${c + 1}")
                .setView(dvScroll)
                .setNegativeButton("Cancel", null)
                .create()
            dlg.show()
        }

        // ── taps ─────────────────────────────────────────────────────────────────────────────────
        /** Scrolls the grid so the key at ([r],[c]) — a spacebar's whole run — is on screen once the rows
         *  have been rebuilt and laid out (a no-op while the whole grid fits). */
        fun revealKey(r: Int, c: Int) {
            val run = if (model.cell(r, c) == "space") model.spaceRun(r, c) else null
            gridScroll.revealColumns(run?.first ?: c, run?.last ?: c)
        }

        fun onCellTap(r: Int, c: Int) {
            val armed = armedKey
            if (armed != null) {
                model.put(armed, r, c, fresh = armedFresh)
                armedKey = null; selCell = null
                revealKey(r, c)
                commit(); return
            }
            val sc = selCell
            when {
                sc == null -> selCell = r to c
                sc == r to c -> selCell = null
                model.cell(sc.first, sc.second).isEmpty() -> selCell = r to c
                else -> {
                    // Select-then-tap: the two swap (a spacebar moves as one key).
                    if (model.moveKey(sc.first, sc.second, r, c)) { selCell = null; revealKey(r, c); commit(); return }
                    selCell = r to c      // refused (a spacebar onto another spacebar): just move the selection
                }
            }
            selCell?.let { (sr, scl) -> revealKey(sr, scl) }
            refreshUi()
        }

        /** A palette key (a special key, a punctuation key, or an unplaced letter) was tapped. */
        fun onChipTap(key: String) {
            if (armedKey == key) { armedKey = null; refreshUi(); return }
            val sc = selCell
            if (sc != null) {
                // "A cell, then the key": it goes into that cell (a placed key swaps places with it).
                model.put(key, sc.first, sc.second)
                selCell = null; revealKey(sc.first, sc.second); commit(); return
            }
            val at = model.firstOf(key)
            if (at != null) { selCell = at; armedKey = null; revealKey(at.first, at.second) }   // already placed: select it to move it
            else { armedKey = key; armedFresh = true }              // unplaced: tap a cell to place it
            refreshUi()
        }

        // ── the grid, drawn as keycaps ───────────────────────────────────────────────────────────
        val rowH = (48*d).toInt()
        fun rebuildGrid() {
            gridBox.removeAllViews()
            gridScroll.cols = model.cols
            for (r in 0 until model.rowCount) {
                val rowView = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowH)
                }
                var c = 0
                while (c < model.cols) {
                    val cell = model.cell(r, c)
                    val start = c
                    val span = if (cell == "space") (model.spaceRun(r, c)?.let { it.last - c + 1 } ?: 1) else 1
                    val special = specialOf(cell)
                    val isSel = selCell?.let { (sr, sc) -> sr == r && sc in start until start + span } == true
                    rowView.addView(CustomGridKeyCapView(this, d).apply {
                        accent = ACCENT; inset = 2*d
                        keySelected = isSel
                        targetHint = armedKey != null
                        spanCells = span
                        when {
                            cell.isEmpty() -> look = CustomGridKeyCapView.Look.BLANK
                            CustomGridModel.isLetter(cell) -> { look = CustomGridKeyCapView.Look.LETTER; label = cell }
                            CustomGridModel.isPunc(cell) -> { look = CustomGridKeyCapView.Look.LETTER; label = KbConfig.CUSTOM_GRID_PUNC_TOKENS.getValue(cell) }
                            special != null -> {
                                look = CustomGridKeyCapView.Look.SPECIAL
                                spaceBar = special.isSpace
                                iconRes = special.iconRes
                            }
                            else -> { look = CustomGridKeyCapView.Look.INVALID; label = cell }   // an unknown cell typed into the JSON
                        }
                        isClickable = true; isFocusable = true
                        contentDescription = "Row ${r + 1}, column ${start + 1}: " +
                            (if (cell.isEmpty()) "empty" else keyName(cell) + (if (span > 1) ", $span cells wide" else "")) +
                            (if (isSel) ", selected" else "")
                        setOnClickListener { onCellTap(r, start) }
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, span.toFloat())
                    })
                    c += span
                }
                gridBox.addView(rowView)
            }
        }

        // ── the selection / armed-key action bar ─────────────────────────────────────────────────
        // A bar button is ONE line, never wrapped mid-word: the text shrinks (down to 10sp) before it
        // would break, and a line holds at most three buttons so each gets >= ~90dp even on a 360dp phone.
        fun barButton(label: String, color: Int, onTap: () -> Unit): View = TextView(this).apply {
            text = label; gravity = Gravity.CENTER; textSize = 13.5f
            setTypeface(null, Typeface.BOLD); setTextColor(color)
            maxLines = 1; ellipsize = null
            setPadding((6*d).toInt(), 0, (6*d).toInt(), 0)
            setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            minimumHeight = (44*d).toInt()
            background = GradientDrawable().apply {
                cornerRadius = 10*d; setColor(Color.parseColor("#17141F"))
                setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#332F44"))
            }
            isClickable = true
            setOnClickListener { onTap() }
            layoutParams = LinearLayout.LayoutParams(0, (44*d).toInt(), 1f)
        }
        /** One line of the action bar: [buttons] share the width equally. */
        fun barLine(vararg buttons: View): View = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (8*d).toInt(), 0, 0)
            buttons.forEachIndexed { i, b ->
                (b.layoutParams as LinearLayout.LayoutParams).marginStart = if (i == 0) 0 else (6*d).toInt()
                addView(b)
            }
        }
        fun rebuildBar() {
            barBox.removeAllViews()
            val sc = selCell
            val armed = armedKey
            val cellKey = sc?.let { model.cell(it.first, it.second) }
            val active = armed != null || sc != null
            barBox.background = GradientDrawable().apply {
                cornerRadius = 12*d
                setColor(if (active) Color.parseColor("#1A1630") else Color.TRANSPARENT)
                setStroke((1*d).toInt().coerceAtLeast(1), if (active) Color.parseColor("#4D8E7BFF") else Color.TRANSPARENT)
            }
            // Inactive: nothing at all (no instruction line, no gap); active: a padded card.
            barBox.visibility = if (active) View.VISIBLE else View.GONE
            val padH = if (active) (12*d).toInt() else 0
            barBox.setPadding(padH, if (active) (10*d).toInt() else 0, padH, if (active) (10*d).toInt() else (2*d).toInt())
            if (!active) return
            barBox.addView(TextView(this).apply {
                textSize = 13f
                setTextColor(FG)
                text = when {
                    armed != null -> "Placing ${keyName(armed)}"
                    sc != null && cellKey.isNullOrEmpty() -> "Empty cell selected"
                    sc != null && cellKey == "space" -> {
                        val n = model.spaceRun(sc.first, sc.second)?.let { it.last - it.first + 1 } ?: 1
                        "Space selected ($n cell${if (n == 1) "" else "s"} wide)"
                    }
                    else -> "${keyName(cellKey!!).replaceFirstChar { it.uppercase() }} selected"
                }
            })
            if (armed != null) {
                barBox.addView(barLine(barButton("Cancel", SUB) { armedKey = null; refreshUi() }))
            } else if (sc != null) {
                val (sr, scol) = sc
                if (cellKey == "space") {
                    // The width controls get a line of their own; the other actions follow below.
                    barBox.addView(barLine(
                        barButton("Narrower", FG) {
                            if (model.narrowSpace(sr, scol)) commit() else toast("A spacebar is at least one cell wide")
                        },
                        barButton("Wider", FG) {
                            if (model.widenSpace(sr, scol)) {
                                selCell = sr to (model.spaceRun(sr, scol)?.first ?: scol)
                                commit()
                            } else toast("No free cell in this row — add a column or clear a key first")
                        },
                    ))
                }
                val actions = ArrayList<View>(3)
                if (!cellKey.isNullOrEmpty() && KbConfig.isCustomGridToken(cellKey)) {
                    actions += barButton("Copy", FG) { armedKey = cellKey; armedFresh = true; selCell = null; refreshUi() }
                }
                if (cellKey.isNullOrEmpty()) {
                    actions += barButton("Pick key…", FG) { openPicker(sr, scol) }
                } else {
                    actions += barButton("Clear", Color.parseColor("#FF6B6B")) {
                        model.spaceRun(sr, scol)?.let { run -> for (cc in run) model.clear(sr, cc) } ?: model.clear(sr, scol)
                        selCell = null; commit()
                    }
                }
                actions += barButton("Done", ACCENT) { selCell = null; refreshUi() }
                barBox.addView(barLine(*actions.toTypedArray()))
            }
        }

        // ── the "Special keys" palette ───────────────────────────────────────────────────────────
        fun paletteChip(key: String, name: String, status: String, statusColor: Int, special: GridSpecialKey?, lit: Boolean, spoken: String = status): View {
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding((8*d).toInt(), (6*d).toInt(), (10*d).toInt(), (6*d).toInt())
                minimumHeight = (52*d).toInt()
                background = GradientDrawable().apply {
                    cornerRadius = 12*d; setColor(if (lit) Color.parseColor("#241F45") else CARD)
                    setStroke(((if (lit) 2f else 1f)*d).toInt().coerceAtLeast(1), if (lit) ACCENT else Color.parseColor("#2A2738"))
                }
                isClickable = true
                contentDescription = "$name, $spoken"
                setOnClickListener { onChipTap(key) }
            }
            chip.addView(CustomGridKeyCapView(this, d).apply {
                mini = true; accent = ACCENT; inset = 1*d
                if (special != null) {
                    look = CustomGridKeyCapView.Look.SPECIAL; spaceBar = special.isSpace; iconRes = special.iconRes
                } else { look = CustomGridKeyCapView.Look.LETTER; label = key }
                spanCells = 1
                layoutParams = LinearLayout.LayoutParams((40*d).toInt(), (36*d).toInt()).apply { marginEnd = (8*d).toInt() }
            })
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply {
                text = name; textSize = 14f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
                maxLines = 1; ellipsize = null      // "Backspace" shrinks (down to 10sp) rather than break mid-word
                setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            })
            // The state is ONE short line (it shrinks, down to 9sp, before it would wrap): at 360dp a chip's text
            // column is ~90dp, and a three-line "placed · 2 cells wide" made the four chips uneven.
            col.addView(TextView(this).apply {
                text = status; textSize = 11.5f; setTextColor(statusColor)
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                setAutoSizeTextTypeUniformWithConfiguration(9, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                tag = "chipStatus"
            })
            chip.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return chip
        }

        fun rebuildPalette() {
            paletteBox.removeAllViews()
            paletteBox.addView(TextView(this).apply {
                text = "SPECIAL KEYS"; textSize = 11.5f; setTextColor(SUB)
                setTypeface(null, Typeface.BOLD); letterSpacing = 0.12f
                setPadding(0, (16*d).toInt(), 0, (2*d).toInt())
            })
            val litToken = armedKey ?: selCell?.let { model.cell(it.first, it.second) }
            val shiftOnRow = KbConfig.rowItems(prefs).split(",").any { it.trim() == "shift" }
            CUSTOM_GRID_SPECIALS.chunked(2).forEach { pair ->
                val line = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { topMargin = (6*d).toInt() }
                }
                pair.forEachIndexed { i, sp ->
                    val cells = model.count(sp.token)
                    val fixed = sp.token in KbConfig.CUSTOM_GRID_FIXED_TOKENS
                    // The state is ONE short line of at most 12 characters, so all four chips draw it at the same size even in a
                    // 72dp text column (320dp): the long form is the chip's spoken description, below.
                    val (status, color) = when {
                        sp.isSpace && cells > 0 -> {
                            val bars = model.spaceBars()
                            (if (bars == 1) "$cells wide" else "$bars bars") to FG
                        }
                        cells > 0 -> (if (cells == 1) "placed" else "placed ×$cells") to FG
                        fixed -> "default spot" to AMBER
                        shiftOnRow -> "Trackpad Row" to SUB
                        else -> "not on board" to AMBER
                    }
                    // TalkBack gets the long form of the short line above.
                    val spoken = when {
                        sp.isSpace && cells > 0 && model.spaceBars() == 1 -> "placed, $cells cell${if (cells == 1) "" else "s"} wide"
                        sp.isSpace && cells > 0 -> "placed as ${model.spaceBars()} separate bars"
                        cells > 0 -> if (cells == 1) "placed" else "placed $cells times"
                        fixed -> "not in the grid; the board puts it at its default spot"
                        shiftOnRow -> "not in the grid; Shift is on the Trackpad Row"
                        else -> "not in the grid, and your board has no Shift key"
                    }
                    line.addView(paletteChip(sp.token, sp.name, status, color, sp, litToken == sp.token, spoken),
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = (8*d).toInt() })
                }
                paletteBox.addView(line)
            }
            // Letters that are not in the grid (after a Clear, a swap onto a placed key, or a smaller grid).
            val missing = model.unplacedLetters()
            if (missing.isNotEmpty()) {
                paletteBox.addView(TextView(this).apply {
                    text = "UNPLACED LETTERS · ${missing.size}"; textSize = 11.5f; setTextColor(AMBER)
                    setTypeface(null, Typeface.BOLD); letterSpacing = 0.12f
                    setPadding(0, (14*d).toInt(), 0, (4*d).toInt())
                })
                val tray = android.widget.GridLayout(this).apply { columnCount = 6 }
                missing.forEach { letter ->
                    val lit = armedKey == letter.toString()
                    tray.addView(TextView(this).apply {
                        text = letter.toString(); gravity = Gravity.CENTER; textSize = 16f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(if (lit) Color.parseColor("#0A0910") else FG)
                        contentDescription = "Unplaced letter $letter"
                        background = GradientDrawable().apply {
                            cornerRadius = 10*d
                            if (lit) setColor(ACCENT) else { setColor(CARD); setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#6A5A2E")) }
                        }
                        layoutParams = android.widget.GridLayout.LayoutParams().apply {
                            width = (44*d).toInt(); height = (44*d).toInt()
                            setMargins((2*d).toInt(), (2*d).toInt(), (2*d).toInt(), (2*d).toInt())
                        }
                        isClickable = true
                        setOnClickListener { onChipTap(letter.toString()) }
                    })
                }
                paletteBox.addView(tray)
            }
            // PUNCTUATION: the board's ten punctuation keys are cells like any other (round 22): tap one,
            // then a cell. The optional punctuation ROW under the grid is a separate fixed row.
            paletteBox.addView(TextView(this).apply {
                text = "PUNCTUATION"; textSize = 11.5f; setTextColor(SUB)
                setTypeface(null, Typeface.BOLD); letterSpacing = 0.12f
                setPadding(0, (18*d).toInt(), 0, (2*d).toInt())
            })
            PortraitKeyPlan.PUNC_CHARS.chunked(5).forEach { chars ->
                val prow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { topMargin = (6*d).toInt() }
                }
                chars.forEachIndexed { i, ch ->
                    val token = KbConfig.CUSTOM_GRID_PUNC_TOKENS.entries.first { it.value == ch }.key
                    val name = CUSTOM_GRID_PUNC_NAMES[token] ?: ch
                    val n = model.count(token)
                    val lit = litToken == token
                    val chip = android.widget.FrameLayout(this).apply {
                        minimumHeight = (44*d).toInt()
                        background = GradientDrawable().apply {
                            cornerRadius = 12*d; setColor(if (lit) Color.parseColor("#241F45") else CARD)
                            setStroke(((if (lit) 2f else 1f)*d).toInt().coerceAtLeast(1),
                                if (lit) ACCENT else if (n > 0) Color.parseColor("#668E7BFF") else Color.parseColor("#2A2738"))
                        }
                        isClickable = true
                        contentDescription = "$name, " + when { n == 0 -> "not in the grid"; n == 1 -> "placed"; else -> "placed $n times" }
                        setOnClickListener { onChipTap(token) }
                    }
                    chip.addView(CustomGridKeyCapView(this, d).apply {
                        look = CustomGridKeyCapView.Look.LETTER; label = ch; mini = true; accent = ACCENT; inset = 1*d
                    }, android.widget.FrameLayout.LayoutParams((40*d).toInt(), (34*d).toInt(), Gravity.CENTER))
                    if (n > 0) chip.addView(TextView(this).apply {
                        text = if (n == 1) "✓" else "×$n"; textSize = 9.5f; setTextColor(ACCENT)
                        setTypeface(null, Typeface.BOLD)
                    }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
                        .apply { topMargin = (3*d).toInt(); marginEnd = (6*d).toInt() })
                    prow.addView(chip, LinearLayout.LayoutParams(0, (44*d).toInt(), 1f).apply { if (i > 0) marginStart = (6*d).toInt() })
                }
                paletteBox.addView(prow)
            }
            // The fixed punctuation ROW: all ten keys in one row under the grid (its own pref).
            val puncOn = prefs.getBoolean("punc_row", false)
            val puncHead = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (10*d).toInt(), 0, 0)
            }
            puncHead.addView(TextView(this).apply {
                text = "Punctuation row"
                textSize = 12f; setTextColor(SUB)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (10*d).toInt() })
            puncHead.addView(TextView(this).apply {
                text = if (puncOn) getString(R.string.state_on) else getString(R.string.s_off); gravity = Gravity.CENTER; textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (puncOn) Color.parseColor("#0A0910") else FG)
                minimumWidth = (64*d).toInt(); minimumHeight = (44*d).toInt()
                contentDescription = "Punctuation row ${if (puncOn) "on" else "off"}"
                background = GradientDrawable().apply {
                    cornerRadius = 12*d
                    if (puncOn) setColor(ACCENT) else { setColor(CARD); setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#2A2738")) }
                }
                isClickable = true
                setOnClickListener {
                    prefs.edit().putBoolean("punc_row", !puncOn).apply(); notifyChanged(); rebuildPalette()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (44*d).toInt()))
            paletteBox.addView(puncHead)
            paletteBox.addView(TextView(this).apply {
                text = "Reset to the default layout"; textSize = 13.5f; setTextColor(SUB)
                setTypeface(null, Typeface.BOLD)
                minimumHeight = (44*d).toInt(); gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setOnClickListener {
                    android.app.AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("Reset the grid?")
                        .setMessage("Puts every key back where the standard keyboard has it — letters, Space, Enter and Backspace.")
                        .setPositiveButton("Reset") { _, _ ->
                            model = CustomGridModel.parse(KbConfig.defaultCustomGrid(prefs))
                            selCell = null; armedKey = null
                            commit()
                        }
                        .setNegativeButton("Keep mine", null)
                        .show()
                }
            })
        }

        // The overview strip + its caption exist only while the grid is wider than the screen; the strip's
        // frame is the part the scroller shows, and a tap or drag on it moves that window.
        fun syncOverview() {
            val scrolls = gridScroll.scrolls()
            val vis = if (scrolls) View.VISIBLE else View.GONE
            if (overview.visibility != vis) overview.visibility = vis
            if (!scrolls) return
            val (a, b) = CustomGridScrollMath.viewportFractions(gridScroll.scrollX, gridScroll.viewportWidthPx(), gridScroll.contentWidthPx())
            overview.setWindow(a, b)
        }
        gridScroll.onWindowChanged = { syncOverview() }
        gridScroll.onScrollableChanged = { syncOverview() }
        overview.onSeek = { centre ->
            gridScroll.scrollTo(CustomGridScrollMath.scrollForCentre(centre, gridScroll.viewportWidthPx(), gridScroll.contentWidthPx()), 0)
        }
        refreshUi = {
            rebuildGrid(); rebuildBar(); rebuildPalette(); updateStatus()
            overview.setGrid(model.snapshot(), selCell)
            val h = overview.heightFor(model.rowCount)
            if (overview.layoutParams.height != h) { overview.layoutParams.height = h; overview.requestLayout() }
            syncOverview()
        }

        // ── rows / columns ───────────────────────────────────────────────────────────────────────
        fun keyNames(cells: List<String>): String = cells.joinToString(", ") { if (CustomGridModel.isLetter(it)) it else keyName(it) }
        lateinit var rebuildControls: () -> Unit
        fun reshape(change: () -> Boolean, limitMsg: String, after: () -> Unit = {}) {
            if (!change()) { toast(limitMsg); return }
            selCell = null; armedKey = null
            after()
            commit(); rebuildControls()
        }
        fun addRow() = reshape({ model.addRow() }, "Up to ${CustomGridModel.MAX_ROWS} rows")
        // a new column is added at the far end, off screen on a phone: scroll it into view so the tap visibly did something
        fun addCol() = reshape({ model.addCol() }, "Up to ${CustomGridModel.MAX_COLS} columns") { gridScroll.revealColumns(model.cols - 1, model.cols - 1) }
        fun removeRow() {
            if (model.rowCount <= CustomGridModel.MIN_ROWS) return
            val lost = model.keysInRow(model.rowCount - 1)
            val doIt = { reshape({ model.removeLastRow() }, "") }
            if (lost.isEmpty()) { doIt(); return }
            android.app.AlertDialog.Builder(this)
                .setTitle("Remove the last row?")
                .setMessage("This row holds ${keyNames(lost)} — removing it takes those keys out of the grid.")
                .setPositiveButton("Remove") { _, _ -> doIt() }
                .setNegativeButton("Keep it", null)
                .show()
        }
        fun removeCol() {
            if (model.cols <= CustomGridModel.MIN_COLS) return
            val lost = model.keysInColumn(model.cols - 1)
            val doIt = { reshape({ model.removeLastCol() }, "") }
            if (lost.isEmpty()) { doIt(); return }
            android.app.AlertDialog.Builder(this)
                .setTitle("Remove the last column?")
                .setMessage("This column holds ${keyNames(lost)} — removing it takes those keys out of the grid.")
                .setPositiveButton("Remove") { _, _ -> doIt() }
                .setNegativeButton("Keep it", null)
                .show()
        }

        fun stepBtn(label: String, enabled: Boolean, desc: String, onTap: () -> Unit): View = TextView(this).apply {
            text = label; gravity = Gravity.CENTER; textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (enabled) ACCENT else Color.parseColor("#4A4658"))
            contentDescription = desc
            background = GradientDrawable().apply {
                cornerRadius = 10*d; setColor(Color.TRANSPARENT)
                setStroke((1.5f*d).toInt().coerceAtLeast(1), if (enabled) Color.parseColor("#4D8E7BFF") else Color.parseColor("#2A2738"))
            }
            isClickable = enabled; isEnabled = enabled
            if (enabled) setOnClickListener { onTap() }
        }
        fun stepGroup(label: String, minus: View, plus: View): View = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@SettingsActivity).apply {
                text = label; textSize = 13f; setTextColor(FG)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(minus, LinearLayout.LayoutParams((44*d).toInt(), (44*d).toInt()).apply { marginEnd = (6*d).toInt() })
            addView(plus, LinearLayout.LayoutParams((44*d).toInt(), (44*d).toInt()))
        }
        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        rebuildControls = {
            controlsRow.removeAllViews()
            controlsRow.addView(stepGroup("Rows",
                stepBtn("−", model.rowCount > CustomGridModel.MIN_ROWS, "Remove a row") { removeRow() },
                stepBtn("+", model.rowCount < CustomGridModel.MAX_ROWS, "Add a row") { addRow() }
            ), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (10*d).toInt() })
            controlsRow.addView(stepGroup("Cols",
                stepBtn("−", model.cols > CustomGridModel.MIN_COLS, "Remove a column") { removeCol() },
                stepBtn("+", model.cols < CustomGridModel.MAX_COLS, "Add a column") { addCol() }
            ), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        wrap.addView(controlsRow)
        wrap.addView(dimsLabel)
        wrap.addView(gridFrame)
        wrap.addView(overview)
        wrap.addView(statusText)
        wrap.addView(statusNote)
        wrap.addView(barBox)
        wrap.addView(paletteBox)

        // Advanced: the raw JSON field, tucked behind a disclosure — still the
        // same pref, still writable directly, kept in sync with the grid above.
        val advancedBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
        }
        val advancedToggle = TextView(this).apply {
            text = "▸ Advanced: raw JSON"; textSize = 12.5f; setTextColor(SUB)
            setPadding(0, (14*d).toInt(), 0, (4*d).toInt())
            minimumHeight = (44*d).toInt(); gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener {
                val show = advancedBody.visibility != View.VISIBLE
                advancedBody.visibility = if (show) View.VISIBLE else View.GONE
                text = (if (show) "▾" else "▸") + " Advanced: raw JSON"
                setTextColor(if (show) ACCENT else SUB)
            }
        }
        jsonField = EditText(this).apply {
            hint = """["QWERTYUIOP","ASDFGHJKL","ZXCVBNM"]"""
            setTextColor(FG); setHintTextColor(Color.parseColor("#555566")); textSize = 15f
            setBackgroundColor(CARD)
            setPadding((12*d).toInt(), (12*d).toInt(), (12*d).toInt(), (12*d).toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            addTextChangedListener(simpleWatcher { text ->
                if (syncingJson) return@simpleWatcher
                usingDefault = false
                prefs.edit().putString("custom_grid", text).apply(); notifyChanged()
                // Best-effort sync back into the visual grid: only when the typed
                // text is at least a structurally valid JSON array of strings —
                // a mid-keystroke parse failure (an open quote, a trailing comma)
                // just leaves the grid as it was; the status line below still
                // reflects whatever was last saved to the pref via KbConfig's
                // own read-time validation, so nothing silently goes stale.
                val rows = parseRows(text)?.takeIf { it.isNotEmpty() } ?: return@simpleWatcher
                model = CustomGridModel.parse(rows)
                selCell = null; armedKey = null
                refreshUi(); rebuildControls()
            })
            fixMultilineCaret(this)
        }
        advancedBody.addView(jsonField)
        wrap.addView(advancedToggle)
        wrap.addView(advancedBody)

        customGridStarterRefresh = {
            // Nothing saved yet: the grid shown is the default board for the geometry in effect, which just changed.
            if (usingDefault) {
                model = CustomGridModel.parse(KbConfig.defaultCustomGrid(prefs))
                selCell = null; armedKey = null
                refreshUi(); rebuildControls(); pushJsonFromGrid()
            }
        }
        rebuildControls()
        refreshUi()
        pushJsonFromGrid()
        return wrap
    }

    /** Editable letter assignments for the Ctrl+SHIFT tier (item R54-1), stored as
     *  JSON letter->action in "ctrl_shift_combos" — independent of, and checked
     *  before, the plain Ctrl combos above. No built-in default letters (unlike
     *  ctrlComboEditor): every row starts blank until the user assigns one. */
    private fun ctrlShiftComboEditor(d: Float): View {
        data class Cmd(val action: String, val label: String)
        val cmds = listOf(
            Cmd("copy", "Copy"), Cmd("paste", "Paste"), Cmd("cut", "Cut"),
            Cmd("selectall", "Select all"), Cmd("undo", "Undo"), Cmd("redo", "Redo"),
            Cmd("hidekb", "Hide keyboard"), Cmd("emoji", "Open emoji"),
            Cmd("tools", "Open tools"), Cmd("onehand", "One-handed mode")
        )
        val cur = HashMap<String, String>()   // action -> letter
        runCatching {
            val o = org.json.JSONObject(prefs.getString("ctrl_shift_combos", "") ?: "")
            for (k in o.keys()) cur[o.optString(k)] = k.lowercase()
        }
        val fields = HashMap<String, EditText>()
        fun persist() {
            val o = org.json.JSONObject()
            for (c in cmds) {
                val letter = fields[c.action]?.text?.toString()?.trim()?.lowercase() ?: ""
                if (letter.length == 1 && letter[0] in 'a'..'z') o.put(letter, c.action)
            }
            prefs.edit().putString("ctrl_shift_combos", o.toString()).apply()
            notifyChanged()
        }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cmds.chunked(2).forEach { pair ->
            val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { c ->
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; tag = OPTION_TAG
                    background = GradientDrawable().apply {
                        setColor(CARD); cornerRadius = 14*d
                        setStroke((1*d).toInt(), Color.parseColor("#23202F"))
                    }
                    setPadding((14*d).toInt(), (10*d).toInt(), (10*d).toInt(), (10*d).toInt())
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { rightMargin = (8*d).toInt(); bottomMargin = (8*d).toInt() }
                }
                cell.addView(TextView(this).apply {
                    text = c.label; textSize = 14f; setTextColor(FG)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                val field = EditText(this).apply {
                    setText(cur[c.action] ?: ""); textSize = 16f; setTextColor(ACCENT)
                    typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    filters = arrayOf(android.text.InputFilter.LengthFilter(1))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#0A0A10")); cornerRadius = 10*d
                        setStroke((1*d).toInt(), Color.parseColor("#2A2738"))
                    }
                    setPadding(0, (8*d).toInt(), 0, (8*d).toInt())
                    layoutParams = LinearLayout.LayoutParams((44*d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
                    addTextChangedListener(object : TextWatcher {
                        override fun afterTextChanged(s: Editable?) {
                            val v = (s?.toString() ?: "").lowercase()
                            if (v.length == 1) fields.forEach { (a, f) ->
                                if (a != c.action && f.text.toString().lowercase() == v) f.setText("")
                            }
                            persist()
                        }
                        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, cc: Int) {}
                        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, cc: Int) {}
                    })
                }
                fields[c.action] = field
                cell.addView(field)
                rowv.addView(cell)
            }
            grid.addView(rowv)
        }
        return grid
    }

    /** Editable letter assignments for the ctrl commands (stored as JSON letter to
     *  action in "ctrl_combos"; the keyboard lights the mapped keys while ctrl is on). */
    private fun ctrlComboEditor(d: Float): View {
        data class Cmd(val action: String, val label: String, val defLetter: String)
        val cmds = listOf(
            Cmd("copy", "Copy", "c"), Cmd("paste", "Paste", "v"), Cmd("cut", "Cut", "x"),
            Cmd("selectall", "Select all", "a"), Cmd("undo", "Undo", "z"), Cmd("redo", "Redo", "y"))
        // current letter per action, from the stored map (letter -> action)
        val cur = HashMap<String, String>()   // action -> letter
        runCatching {
            val o = org.json.JSONObject(prefs.getString("ctrl_combos", "") ?: "")
            for (k in o.keys()) cur[o.optString(k)] = k.lowercase()
        }
        if (cur.isEmpty()) cmds.forEach { cur[it.action] = it.defLetter }
        val fields = HashMap<String, EditText>()
        fun persist() {
            val o = org.json.JSONObject()
            for (c in cmds) {
                val letter = fields[c.action]?.text?.toString()?.trim()?.lowercase() ?: ""
                if (letter.length == 1 && letter[0] in 'a'..'z') o.put(letter, c.action)
            }
            prefs.edit().putString("ctrl_combos", o.toString()).apply()
            notifyChanged()
        }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cmds.chunked(2).forEach { pair ->
            val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { c ->
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; tag = OPTION_TAG
                    background = GradientDrawable().apply {
                        setColor(CARD); cornerRadius = 14*d
                        setStroke((1*d).toInt(), Color.parseColor("#23202F"))
                    }
                    setPadding((14*d).toInt(), (10*d).toInt(), (10*d).toInt(), (10*d).toInt())
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { rightMargin = (8*d).toInt(); bottomMargin = (8*d).toInt() }
                }
                cell.addView(TextView(this).apply {
                    text = c.label; textSize = 14f; setTextColor(FG)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                val field = EditText(this).apply {
                    setText(cur[c.action] ?: ""); textSize = 16f; setTextColor(ACCENT)
                    typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    filters = arrayOf(android.text.InputFilter.LengthFilter(1))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#0A0A10")); cornerRadius = 10*d
                        setStroke((1*d).toInt(), Color.parseColor("#2A2738"))
                    }
                    setPadding(0, (8*d).toInt(), 0, (8*d).toInt())
                    layoutParams = LinearLayout.LayoutParams((44*d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
                    addTextChangedListener(object : TextWatcher {
                        override fun afterTextChanged(s: Editable?) {
                            val v = (s?.toString() ?: "").lowercase()
                            // a letter can only run ONE command: typing it here clears
                            // it from any other command's field
                            if (v.length == 1) fields.forEach { (a, f) ->
                                if (a != c.action && f.text.toString().lowercase() == v) f.setText("")
                            }
                            persist()
                        }
                        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, cc: Int) {}
                        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, cc: Int) {}
                    })
                }
                fields[c.action] = field
                cell.addView(field)
                rowv.addView(cell)
            }
            grid.addView(rowv)
        }
        return grid
    }

    private fun modSymToString() = if (prefs.getBoolean("mod_symbols", false)) "mac" else "text"

    private fun buildAppearance(d: Float) {
        add(boolCar(getString(R.string.s_reduce_motion), "reduced_motion", false, d))
        add(sectionHeader(getString(R.string.s_theme), d))
        addOpt(themePickerRow(d))
        add(actionButton(getString(R.string.s_import_theme), d) { pickTheme() })
        // Shape FIRST, colour second: the colour tiles are rendered with the
        // classic (soft) caps, so picking the shape first sets the context —
        // candy/jelly/holo wear the colourways very differently.
        add(sectionHeader(getString(R.string.s_keycap_shape), d))
        addOpt(keyShapeCards(d))
        // Cap size only exists for the sculpted candy/jelly caps (they float
        // within the key cell); the bevel styles always fill their cell. Shown/
        // hidden live by keyShapeCards' restyle (no section re-render).
        capSizeRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(floatSlider("Keycap size", "cap_size", 0.75f, 1.15f, 0.05f, 1.0f, d))
            visibility = if (KbConfig.keyStyle(prefs) in setOf("candy", "jelly")) View.VISIBLE else View.GONE
        }
        add(capSizeRow!!)

        add(carSelect(getString(R.string.s_keycap_legend), "legend_style", "printed", listOf(
            Opt("printed",getString(R.string.s_printed), seg = getString(R.string.s_printed)),
            Opt("blank",getString(R.string.s_blank), seg = getString(R.string.s_blank)),
            Opt("braille",getString(R.string.s_braille), seg = getString(R.string.s_braille)),
            Opt("stealth",getString(R.string.s_stealth), seg = getString(R.string.s_stealth))
        ), d))

        add(carSelect(getString(R.string.s_space_bar_animation), "space_anim", "none", listOf(
            Opt("none",getString(R.string.s_off), seg = getString(R.string.s_off)),
            Opt("glow",getString(R.string.s_glow), seg = getString(R.string.s_glow)),
            Opt("pulse",getString(R.string.s_pulse), seg = getString(R.string.s_pulse)),
            Opt("fire",getString(R.string.s_fire), seg = getString(R.string.s_fire)),
            Opt("burst",getString(R.string.s_burst), seg = getString(R.string.s_burst)),
            Opt("scene",getString(R.string.s_scene), seg = getString(R.string.s_scene))
        ), d))

        add(sectionHeader(getString(R.string.s_keys_case_colour), d))
        add(carSelect(null, "colorway", "black", listOf(
            Opt("black","Full Black", swatch = 0xFF161616.toInt()),
            Opt("silver","Silver", swatch = 0xFFC9C9C9.toInt()),
            Opt("violet","Violet", swatch = 0xFF8E7BFF.toInt()),
            Opt("forest","Forest", swatch = 0xFF3F7D56.toInt()),
            Opt("red","Red", swatch = 0xFFC0392B.toInt()),
            Opt("grey","Grey", swatch = 0xFF7A7A7A.toInt())
        ), d, onPick = { reRenderSection() }))

        add(carSelect(getString(R.string.s_horizontal_swipe), "swipe_across", "glide", listOf(
            Opt("glide",getString(R.string.s_glide_type), icon = "ic_swipe"),
            Opt("delete",getString(R.string.s_wipe_to_delete), icon = "ic_eraser"),
            Opt("off",getString(R.string.s_off), icon = "ic_power", danger = true)
        ), d))

        add(sectionHeader(getString(R.string.s_glide_trail), d))
        add(carSelect(null, "glide_color", "", listOf(
            Opt("",getString(R.string.s_match_glow), swatch = ACCENT),
            Opt("#FF5CA2","Pink", swatch = 0xFFFF5CA2.toInt()),
            Opt("#3DA5FF","Blue", swatch = 0xFF3DA5FF.toInt()),
            Opt("#43A047","Green", swatch = 0xFF43A047.toInt()),
            Opt("#F9A825","Gold", swatch = 0xFFF9A825.toInt())
        ), d, caseInsensitive = true, picker = true))
        add(floatSlider("Trail length", "glide_len", 0.4f, 2.0f, 0.1f, 1.0f, d,
            R.drawable.ic_comet, R.drawable.ic_ribbon))

        fretColorRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionHeader(getString(R.string.s_fret_colour), d))
            addView(carSelect(null, "fret_colorway", "silver", listOf(
                Opt("silver","Silver", swatch = 0xFFC9C9C9.toInt()),
                Opt("black","Black", swatch = 0xFF1d1d1d.toInt()),
                Opt("violet","Violet", swatch = 0xFF8E7BFF.toInt()),
                Opt("forest","Forest", swatch = 0xFF3F7D56.toInt()),
                Opt("gold","Gold", swatch = 0xFFD4AF37.toInt())
            ), d))
            // Fret-less styles (candy/jelly/holo/…) draw no frets, so hide this.
            visibility = if (KbConfig.keyStyle(prefs) in KbConfig.NO_FRET_STYLES) View.GONE else View.VISIBLE
        }
        add(fretColorRow!!)
        add(sectionHeader(getString(R.string.s_quick_pull_reveal), d))
        // Matches the Kotlin config builders' own colour-conditional default
        // (HorizKeebService/KbConfig) — without this the picker highlighted
        // "Smoke" as pre-selected even on Silver, where the keyboard itself was
        // actually already defaulting to "Fog".
        val quickPullDefault = when (prefs.getString("colorway", "black")) {
            "black" -> "smoke"; "silver" -> "fog"; else -> "glow"
        }
        add(carSelect(null, "quick_pull_fx", quickPullDefault, listOf(
            Opt("fog", "Fog", swatch = 0xFFD8D4EE.toInt()),
            Opt("glow", "Glow", swatch = 0xFFFFFFFF.toInt()),
            Opt("smoke", "Smoke", swatch = 0xFF15131C.toInt()),
            Opt("material", "Material", swatch = 0xFF8E7BFF.toInt())
        ), d))


        add(sectionHeader(getString(R.string.s_glyph_colour), d))
        add(carSelect(null, "primary_color", "#f2f2f2", listOf(
            Opt("#f2f2f2","White", swatch = 0xFFF2F2F2.toInt()),
            Opt("#E9E4FF","Soft Lilac", swatch = 0xFFE9E4FF.toInt()),
            Opt("#CFE8FF","Ice Blue", swatch = 0xFFCFE8FF.toInt()),
            Opt("#FFE6B0","Warm Amber", swatch = 0xFFFFE6B0.toInt()),
            Opt("#BFF3C8","Mint", swatch = 0xFFBFF3C8.toInt())
        ), d, caseInsensitive = true, picker = true,
            onPick = { reRenderSection() }))
        add(contrastCheckHint(d))
        add(floatSlider("Glyph brightness", "glyph_bright", 0.3f, 1.0f, 0.05f, 1.0f, d))

        add(sectionHeader(getString(R.string.s_colour_blind_preview), d))
        add(carSelect(null, "color_blind_sim", "none", listOf(
            Opt("none",getString(R.string.s_off), seg = getString(R.string.s_off)),
            Opt("deuteranopia",getString(R.string.s_deuteranopia), seg = getString(R.string.s_deut)),
            Opt("protanopia",getString(R.string.s_protanopia), seg = getString(R.string.s_prot)),
            Opt("tritanopia",getString(R.string.s_tritanopia), seg = getString(R.string.s_trit))
        ), d))
        add(carSelect(getString(R.string.s_glyph_effect), "primary_effect", "none", listOf(
            Opt("none",getString(R.string.s_none), seg = getString(R.string.s_off)),
            Opt("glow",getString(R.string.s_glow), seg = getString(R.string.s_glow)),
            Opt("gradient",getString(R.string.s_gradient), seg = getString(R.string.s_grad)),
            Opt("shimmer",getString(R.string.s_shimmer), seg = getString(R.string.s_shine)),
            Opt("shift",getString(R.string.s_colour_shift), seg = getString(R.string.s_shift))
        ), d))
        add(boolCar(getString(R.string.s_ambient_light_brightness), "ambient_glyph", false, d))
        add(boolCar(getString(R.string.s_icons_glow_on_tap), "icon_glow", true, d))

        add(sectionHeader(getString(R.string.s_board_lighting), d))
        add(carSelect(null, "key_light_effect", "none", listOf(
            Opt("none",getString(R.string.s_off), seg = getString(R.string.s_off)),
            Opt("breathing",getString(R.string.s_breathing), seg = getString(R.string.s_breathe)),
            Opt("splash",getString(R.string.s_splash), seg = getString(R.string.s_splash)),
            Opt("gradient",getString(R.string.s_gradient), seg = getString(R.string.s_grad)),
            Opt("swirl",getString(R.string.s_swirl), seg = getString(R.string.s_swirl))
        ), d))
        add(carSelect(null, "key_light_color", "", listOf(
            Opt("","Follow Glow", swatch = 0xFF8E7BFF.toInt()),
            Opt("#f2f2f2","White", swatch = 0xFFF2F2F2.toInt()),
            Opt("#FFA43D","Amber", swatch = 0xFFFFA43D.toInt()),
            Opt("#36C58F","Green", swatch = 0xFF36C58F.toInt()),
            Opt("#FF7AB6","Pink", swatch = 0xFFFF7AB6.toInt())
        ), d, caseInsensitive = true, picker = true))
        add(boolCar(getString(R.string.s_tint_modifier_keys), "mod_tint", false, d))

        add(sectionHeader(getString(R.string.s_trackpad_row), d, "Hold and drag a tile to reorder it; drag it up into the tray to remove it. Up to 4 tiles fit on each side of the trackpad."))
        addOpt(rowEditor(d))

        add(sectionHeader(getString(R.string.s_alt_symbol_glyphs), d))
        add(carSelect(null, "alt_color", "", listOf(
            Opt("","Follow Glow", swatch = 0xFF8E7BFF.toInt()),
            Opt("#f2f2f2","White", swatch = 0xFFF2F2F2.toInt()),
            Opt("#FFA43D","Amber", swatch = 0xFFFFA43D.toInt()),
            Opt("#36C58F","Green", swatch = 0xFF36C58F.toInt()),
            Opt("#FF7AB6","Pink", swatch = 0xFFFF7AB6.toInt())
        ), d, caseInsensitive = true, picker = true))
        add(carSelect(getString(R.string.s_alt_glyph_effect), "alt_effect", "none", listOf(
            Opt("none",getString(R.string.s_none), seg = getString(R.string.s_off)),
            Opt("glow",getString(R.string.s_glow), seg = getString(R.string.s_glow)),
            Opt("gradient",getString(R.string.s_gradient), seg = getString(R.string.s_grad)),
            Opt("shimmer",getString(R.string.s_shimmer), seg = getString(R.string.s_shine)),
            Opt("shift",getString(R.string.s_colour_shift), seg = getString(R.string.s_shift))
        ), d))

        add(sectionHeader(getString(R.string.s_glow_accent_colour), d))
        add(carSelect(null, "glow_color", "#8E7BFF", listOf(
            Opt("#8E7BFF","Violet", swatch = 0xFF8E7BFF.toInt()),
            Opt("#5AA0FF","Blue", swatch = 0xFF5AA0FF.toInt()),
            Opt("#36C58F","Green", swatch = 0xFF36C58F.toInt()),
            Opt("#FF7AB6","Pink", swatch = 0xFFFF7AB6.toInt()),
            Opt("#FFA43D","Amber", swatch = 0xFFFFA43D.toInt())
        ), d, caseInsensitive = true, picker = true))

        add(sectionHeader(getString(R.string.s_app_profiles), d))
        addOpt(buildAppProfileTiles(d))

        add(boolCar(getString(R.string.s_suggestion_row), "sugg_row", true, d))
        add(floatSlider("Suggestion size", "sugg_size", 0.8f, 1.6f, 0.05f, 1.0f, d))
        add(floatSlider("Suggestion magnification", "sugg_mag", 0f, 1.6f, 0.1f, 1.0f, d))

        add(sectionHeader(getString(R.string.s_caps_lock_light), d))
        add(boolCar(getString(R.string.s_show_caps_indicator), "caps_bar", true, d))
        add(carSelect(getString(R.string.s_light_mode), "caps_mode", "battery", listOf(
            Opt("caps",getString(R.string.s_caps_lock), seg = getString(R.string.s_caps)),
            Opt("battery",getString(R.string.s_battery), seg = getString(R.string.s_batt))
        ), d,
            onPick = { reRenderSection() }))   // swap the colour block for the battery rules
        if ((prefs.getString("caps_mode", "battery") ?: "battery") == "battery") {
            // Battery lamp: three level colours + the % thresholds that switch between
            // them (mirrors the live rule in keyboard.html's updateCapsBar).
            add(carSelect(getString(R.string.s_healthy_colour), "batt_high_color", "#54E0B0", listOf(
                Opt("#54E0B0","Green", swatch = 0xFF54E0B0.toInt()),
                Opt("#9BE07B","Lime", swatch = 0xFF9BE07B.toInt()),
                Opt("#2EC2B0","Teal", swatch = 0xFF2EC2B0.toInt())
            ), d, caseInsensitive = true, picker = true))
            add(intSlider("Healthy at or above", "batt_high", 30, 90, 60, d, unit = "%"))
            add(carSelect(getString(R.string.s_middling_colour), "batt_mid_color", "#FFA43D", listOf(
                Opt("#FFA43D","Amber", swatch = 0xFFFFA43D.toInt()),
                Opt("#F0B85A","Gold", swatch = 0xFFF0B85A.toInt()),
                Opt("#F5D45A","Yellow", swatch = 0xFFF5D45A.toInt())
            ), d, caseInsensitive = true, picker = true))
            add(carSelect(getString(R.string.s_low_colour), "batt_low_color", "#FF5C5C", listOf(
                Opt("#FF5C5C","Red", swatch = 0xFFFF5C5C.toInt()),
                Opt("#FF6B7A","Coral", swatch = 0xFFFF6B7A.toInt()),
                Opt("#E0576A","Crimson", swatch = 0xFFE0576A.toInt())
            ), d, caseInsensitive = true, picker = true))
            add(intSlider("Low at or below", "batt_low", 5, 40, 25, d, unit = "%"))
        } else {
            add(carSelect(null, "caps_color", "#3DA5FF", listOf(
                Opt("#3DA5FF","Blue", swatch = 0xFF3DA5FF.toInt()),
                Opt("#54E0B0","Green", swatch = 0xFF54E0B0.toInt()),
                Opt("#FF6B7A","Red", swatch = 0xFFFF6B7A.toInt()),
                Opt("#FFFFFF","White", swatch = 0xFFFFFFFF.toInt())
            ), d, caseInsensitive = true, picker = true))
        }

        add(sectionHeader(getString(R.string.s_bottom_chin), d))
        if (isPro()) add(boolCar(getString(R.string.s_show_bottom_chin), "chin_on", false, d))
        else add(proLockedRow("Show bottom chin", "Hiding the bottom chin", d))
        add(boolCar(getString(R.string.s_chin_discovery_tips), "chin_hints", true, d))
        if (isPro()) addOpt(EditText(this).apply {
            setText(prefs.getString("chin_text", "") ?: "")
            hint = "Engraved chin text (e.g. your name)"; setTextColor(FG)
            setHintTextColor(Color.parseColor("#666677")); textSize = 15f
            setBackgroundColor(CARD)
            setPadding((12*d).toInt(), (12*d).toInt(), (12*d).toInt(), (12*d).toInt())
            addTextChangedListener(simpleWatcher { prefs.edit().putString("chin_text", it).apply(); notifyChanged() })
        }) else add(proLockedRow("Engrave your own chin text", "Engraving your own chin text", d))
        add(carSelect(getString(R.string.s_chin_skin), "chin_bg", "", listOf(
            Opt("","Match board",swatch = 0xFF0D0D10.toInt()),
            Opt("leather","Leather", swatch = 0xFF2A1C14.toInt()),
            Opt("carbon","Carbon",   swatch = 0xFF1E1E22.toInt()),
            Opt("marble","Marble",   swatch = 0xFFE8E8EC.toInt()),
            Opt("wood","Wood",       swatch = 0xFFB0703A.toInt()),
            Opt("metal","Metal",     swatch = 0xFF3D4046.toInt()),
            Opt("glass","Glass",     swatch = 0xFFCFCFD4.toInt()),
            Opt("fret","Fret-match", swatch = 0xFFB0B0B0.toInt())
        ), d, picker = true))
        add(actionButton(getString(R.string.s_use_a_custom_image), d) { pickChinImage() })
        if ((prefs.getString("chin_bg", "") ?: "").startsWith("url(")) {
            add(actionButton(getString(R.string.s_clear_chin_image), d) {
                prefs.edit().putString("chin_bg", "").apply(); notifyChanged(); reRenderSection()
            })
        }
        add(intSlider("Chin height", "chin_h", 36, 120, 64, d))

        add(carSelect(getString(R.string.s_chin_display), "chin_mode", "off", listOf(
            Opt("off",getString(R.string.s_off), seg = getString(R.string.s_off)),
            Opt("text",getString(R.string.s_text), seg = getString(R.string.s_text)),
            Opt("marquee",getString(R.string.s_marquee), seg = getString(R.string.s_marquee)),
            Opt("clock",getString(R.string.s_clock), seg = getString(R.string.s_clock)),
            Opt("word",getString(R.string.s_word), seg = getString(R.string.s_word)),
            Opt("meter",getString(R.string.s_meter), seg = getString(R.string.s_meter)),
            Opt("eq",getString(R.string.s_eq), seg = getString(R.string.s_eq))
        ), d))

        add(sectionHeader(getString(R.string.s_chin_decoration), d))
        add(stickerPalette(d))
        add(actionButton(getString(R.string.s_clear_all_stickers), d) {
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
     *  metadata; language-wide buckets are the ones without an @. Delegates
     *  to [VernacularStore] (shared with the item5-x4 tools-panel tab and
     *  item5-c's spacebar pause toggle) rather than re-parsing here. */
    private fun vernacularStore(): org.json.JSONObject = VernacularStore.load(prefs)

    /** Distinct learned words across all language buckets, summed counts. */
    private fun vernacularWords(store: org.json.JSONObject): Map<String, Int> = VernacularStore.words(store)

    /** Layer 2's `_pairs` bucket (`{"<lang>"|"<lang>@<pkg>": {"prev word": count}}`,
     *  see keyboard.html's vernFlush/pairBucket) is a SEPARATE store from the
     *  flat word buckets `vernacularWordList`'s per-word forget purges — so
     *  forgetting "ex" out of the word buckets left "my ex" alive in `_pairs`,
     *  still leading suggestions and still protected from proofread rewrite.
     *  Removes every pair key where either half equals [w] from every
     *  language/app pair bucket. Mutates [store] in place; caller persists.
     *  Delegates to [VernacularStore] (item5-x4) so this exact behaviour is
     *  shared with the tools-panel Vernacular tab instead of re-derived. */
    private fun purgeWordFromPairs(store: org.json.JSONObject, w: String) =
        VernacularStore.purgeWordFromPairs(store, w)

    /** Learned-vernacular chips, strongest first; tapping one forgets it from
     *  every language and app bucket (6e), AND from every layer-2 pair it
     *  appears in (purgeWordFromPairs) — otherwise the pair layer would keep
     *  suggesting/protecting a word the user just asked to forget. */
    private fun vernacularWordList(d: Float): View {
        val store = vernacularStore()
        val words = vernacularWords(store)
        if (words.isEmpty()) {
            return TextView(this).apply {
                text = "Nothing learned yet."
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

    // ════════════════════════════════════════════════════════════════════════
    //  item5-b — "What Clackpad learned": the full detail view behind the
    //  chip strip above. A full-screen Dialog rather than a new Section (see
    //  showSection's fixed 12-entry list) — this is a detail drill-down off
    //  Typing, not a first-class nav destination.
    //
    //  Deliberately does NOT restate Personal Dictionary / Never Correct —
    //  those are separate stores a tap away in this same section (footer
    //  links below, via showSection's anchor-scroll) — see item5-b's own
    //  spec amendment on cross-linking rather than merging the three "what
    //  does Clackpad know about my words" surfaces.
    // ════════════════════════════════════════════════════════════════════════

    private fun showLearnedScreen() {
        val d = resources.displayMetrics.density
        val dlg = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding((18*d).toInt(), (18*d).toInt(), (18*d).toInt(), (28*d).toInt())
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dlg.setContentView(scroll)

        fun appLabel(pkg: String): String = runCatching {
            packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
        }.getOrDefault(pkg)

        fun render() {
            col.removeAllViews()
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@SettingsActivity).apply {
                    text = "What Clackpad learned"; textSize = 20f; setTextColor(FG)
                    setTypeface(null, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = "Close"; textSize = 15f; setTextColor(ACCENT); isClickable = true
                    minHeight = (44*d).toInt(); gravity = Gravity.CENTER
                    setPadding((12*d).toInt(), 0, (4*d).toInt(), 0)
                    setOnClickListener { dlg.dismiss() }
                })
            })

            val store = vernacularStore()
            val words = vernacularWords(store)
            val pairsMap = VernacularStore.pairs(store)
            val offApps = VernacularStore.offApps(store)
            val appPkgs = store.keys().asSequence().filter { it.contains("@") }
                .map { it.substringAfter("@") }.toSet()

            col.addView(TextView(this).apply {
                text = if (words.isEmpty()) "Nothing learned yet."
                       else buildString {
                           append(words.size); append(if (words.size == 1) " word" else " words")
                           append(" learned")
                           if (appPkgs.isNotEmpty()) { append(" across "); append(appPkgs.size)
                               append(if (appPkgs.size == 1) " app" else " apps") }
                       }
                textSize = 14f; setTextColor(Color.parseColor("#8a84a8"))
                setPadding(0, (8*d).toInt(), 0, (2*d).toInt())
            })

            // ── Paused in these apps — the only surface for _offApps ──
            if (offApps.isNotEmpty()) {
                col.addView(sectionHeader(getString(R.string.s_paused_in_these_apps), d))
                offApps.sorted().forEach { pkg ->
                    col.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = (44*d).toInt()
                        addView(TextView(this@SettingsActivity).apply {
                            text = appLabel(pkg); textSize = 15f; setTextColor(FG)
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        })
                        addView(TextView(this@SettingsActivity).apply {
                            text = "Resume"; textSize = 14f; setTextColor(ACCENT); isClickable = true
                            minHeight = (44*d).toInt(); gravity = Gravity.CENTER
                            setPadding((12*d).toInt(), 0, 0, 0)
                            setOnClickListener {
                                VernacularStore.resumeApp(store, pkg)
                                VernacularStore.save(prefs, store)
                                notifyChanged(); render()
                            }
                        })
                    })
                }
            }

            // ── Vertical word list, real 44dp touch targets ──
            col.addView(sectionHeader(getString(R.string.s_learned_words), d))
            if (words.isEmpty()) {
                col.addView(TextView(this).apply {
                    text = "Nothing learned yet."; textSize = 13f; setTextColor(Color.parseColor("#8a84a8"))
                })
            } else {
                words.entries.sortedByDescending { it.value }.forEach { (w, count) ->
                    col.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = (44*d).toInt()
                        addView(TextView(this@SettingsActivity).apply {
                            text = w; textSize = 15f; setTextColor(FG)
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        })
                        addView(TextView(this@SettingsActivity).apply {
                            text = count.toString(); textSize = 13f; setTextColor(Color.parseColor("#8a84a8"))
                            setPadding(0, 0, (12*d).toInt(), 0)
                        })
                        addView(TextView(this@SettingsActivity).apply {
                            text = "✕"; textSize = 16f; setTextColor(Color.parseColor("#8a84a8")); isClickable = true
                            minWidth = (44*d).toInt(); minHeight = (44*d).toInt(); gravity = Gravity.CENTER
                            setOnClickListener {
                                VernacularStore.purgeWord(store, w)
                                VernacularStore.save(prefs, store)
                                notifyChanged(); render()
                            }
                        })
                    })
                }
            }

            // ── Phrasing (layer 2 pairs) ──
            col.addView(sectionHeader(getString(R.string.s_learned_phrasing), d))
            if (pairsMap.isEmpty()) {
                col.addView(TextView(this).apply {
                    text = "No phrasing learned yet."; textSize = 13f; setTextColor(Color.parseColor("#8a84a8"))
                })
            } else {
                pairsMap.entries.sortedByDescending { it.value }.forEach { (pairKey, count) ->
                    col.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = (44*d).toInt()
                        addView(TextView(this@SettingsActivity).apply {
                            text = "“$pairKey”"; textSize = 15f; setTextColor(FG)
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        })
                        addView(TextView(this@SettingsActivity).apply {
                            text = count.toString(); textSize = 13f; setTextColor(Color.parseColor("#8a84a8"))
                            setPadding(0, 0, (12*d).toInt(), 0)
                        })
                        addView(TextView(this@SettingsActivity).apply {
                            text = "✕"; textSize = 16f; setTextColor(Color.parseColor("#8a84a8")); isClickable = true
                            minWidth = (44*d).toInt(); minHeight = (44*d).toInt(); gravity = Gravity.CENTER
                            setOnClickListener {
                                VernacularStore.purgePair(store, pairKey)
                                VernacularStore.save(prefs, store)
                                notifyChanged(); render()
                            }
                        })
                    })
                }
                col.addView(actionButton(getString(R.string.s_forget_all_phrasing), d) {
                    VernacularStore.clearAllPairs(store)
                    VernacularStore.save(prefs, store)
                    notifyChanged(); render()
                })
            }

            // ── Vernacular-only backup (item5-x3's merge-import) ──
            col.addView(sectionHeader(getString(R.string.s_vernacular_backup), d))
            col.addView(actionButton(getString(R.string.s_export_vernacular_only), d) { exportVernacular() })
            col.addView(actionButton(getString(R.string.s_import_merge_vernacular), d) { importVernacularMergePick() })

            // ── Cross-links (not restated here) ──
            col.addView(sectionHeader(getString(R.string.s_see_also), d))
            col.addView(linkAction(getString(R.string.s_personal_dictionary2), d) { dlg.dismiss(); showSection("typing", "Personal Dictionary") })
            col.addView(linkAction(getString(R.string.s_never_correct2), d) { dlg.dismiss(); showSection("typing", "Never Correct") })
        }

        render()
        dlg.show()
    }

    // ════════════════════════════════════════════════════════════════════════
    //  "Never Correct" management UI — per the feedback this answers (quoted
    //  in full above the summary card that opens this screen): a). the plain
    //  CSV chip field is "hard to work against (hard to find and fix
    //  mistakes)" once the list has more than a handful of words, and b). a
    //  lot of entries are "done by accident or I don't want them to be
    //  ignored" — the chip field alone gives no way to tell a word reverted
    //  dozens of times from one added once and forgotten.
    //
    //  [NeverCorrectStats] is the new per-word frequency counter this screen
    //  reads/writes (see that object's own doc for why ZERO frequency data
    //  existed before it). This dialog is built exactly like [showLearnedScreen]
    //  above — same fullscreen Dialog shell, same header-row-with-Close,
    //  same render()-closure-rebuilds-on-mutation shape — with a search field
    //  added (addresses (a) directly) and a real table whose rows carry a
    //  coloured-dot frequency meter (addresses (b): a word with an empty
    //  meter was added but never actually reverted).
    //
    //  VISUAL NOTE: no reference screenshot of the requested "coloured dots
    //  meter" was available while building this — the 5-dot, grey/green/
    //  amber/red bucket scale below is this implementation's best judgement
    //  at a clean visual consistent with the rest of this screen (reusing the
    //  app-profile tile's own GradientDrawable OVAL dot primitive), not a
    //  pinned design. Revisit once a reference image exists.
    // ════════════════════════════════════════════════════════════════════════

    /** The `"no_correct"` CSV pref, parsed the same way [tagChipField]'s own
     *  (private, can't be called from here) `currentWords()` does — kept as
     *  its own function so the summary card and [showNeverCorrectScreen]
     *  read the EXACT list the chip field itself edits, rather than a second,
     *  possibly-drifting parse of the same pref. */
    private fun neverCorrectWords(): List<String> =
        (prefs.getString("no_correct", "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** Removes [w] from the `no_correct` CSV pref AND its [NeverCorrectStats]
     *  entry — [showNeverCorrectScreen]'s own remove button. Mirrors
     *  [tagChipField]'s chip-× persist(words - word) for the pref half, plus
     *  clears the stat entry that chip field's own × has no reason to know
     *  about (it predates [NeverCorrectStats] and is deliberately left
     *  untouched elsewhere — see that section's own comment). */
    private fun removeNeverCorrectWord(w: String) {
        prefs.edit().putString("no_correct", neverCorrectWords().filterNot { it == w }.joinToString(",")).apply()
        val stats = NeverCorrectStats.load(prefs)
        NeverCorrectStats.remove(stats, w)
        NeverCorrectStats.save(prefs, stats)
    }

    /** Compact stat card above the chip field: word count + aggregate
     *  "corrections avoided" (summed per-word counts — "frequency of use"
     *  per the feedback), tapping it opens [showNeverCorrectScreen]. Mirrors
     *  the role of `linkAction("What Clackpad learned →", d) {
     *  showLearnedScreen() }` (a tappable row opening the same kind of
     *  fullscreen detail dialog) while giving the two numbers the feedback
     *  specifically asked be shown "in a nice visual" more visual weight
     *  than a plain text link — see this section's own VISUAL NOTE above. */
    private fun neverCorrectSummaryRow(d: Float): View {
        val words = neverCorrectWords()
        val total = NeverCorrectStats.counts(NeverCorrectStats.load(prefs)).values.sum()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            background = GradientDrawable().apply { cornerRadius = 14*d; setColor(CARD) }
            setPadding((14*d).toInt(), (12*d).toInt(), (14*d).toInt(), (12*d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8*d).toInt() }
            setOnClickListener { showNeverCorrectScreen() }
        }
        fun stat(value: String, caption: String): View = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@SettingsActivity).apply {
                text = value; textSize = 20f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            })
            addView(TextView(this@SettingsActivity).apply {
                text = caption.uppercase(); textSize = 10.5f; setTextColor(SUB); letterSpacing = 0.06f
                setPadding(0, (2*d).toInt(), 0, 0)
            })
        }
        card.addView(stat(words.size.toString(), if (words.size == 1) "word" else "words"))
        card.addView(stat(total.toString(), "corrections avoided"))
        card.addView(TextView(this).apply {
            text = "›"; textSize = 22f; setTextColor(ACCENT)
            setPadding((10*d).toInt(), 0, 0, 0)
        })
        return card
    }

    /** Grey/green/amber/red bucket scale for [frequencyDots] — [ratio] is
     *  word count / max count in the current list. Intensity scale, not a
     *  good/bad judgement: red just means "the word this list's current
     *  heaviest hitter is, relatively, closest to". Reuses this screen's own
     *  [AMBER]/[RED] (the app's one warning/danger colours) rather than
     *  introducing a second unrelated amber/red. */
    private fun neverCorrectDotColor(ratio: Float): Int = when {
        ratio > 0.75f -> RED                            // heaviest use
        ratio > 0.5f  -> AMBER
        ratio > 0.25f -> Color.parseColor("#54E0B0")    // green — same tone contrastCheckHint's "pass" uses
        else           -> Color.parseColor("#5A5668")    // grey — barely reverted
    }

    /**
     * The per-word frequency meter: 5 small dots (reusing the app-profile
     * tile's own `GradientDrawable().apply { shape = OVAL; setColor(...) }`
     * primitive), filled proportionally to [count] relative to [maxCount] —
     * the strongest word in the current (filtered) list always shows all 5
     * lit. A [count] of exactly 0 — added manually or via the chip field,
     * never actually reverted — renders as a muted dash instead of an
     * all-unlit meter, so it reads as "deliberate, no revert history" at a
     * glance rather than looking like a rendering gap (feedback complaint
     * (b): surfacing which entries were deliberate vs. an accidental single
     * revert).
     */
    private fun frequencyDots(count: Int, maxCount: Int, d: Float): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (count <= 0) {
            row.addView(TextView(this).apply {
                text = "–"; textSize = 14f; setTextColor(Color.parseColor("#5A5668"))
            })
            return row
        }
        val ratio = if (maxCount > 0) count.toFloat() / maxCount.toFloat() else 1f
        val filled = Math.round(ratio * 5f).coerceIn(1, 5)
        val color = neverCorrectDotColor(ratio)
        val dotSize = (9*d).toInt()
        for (i in 0 until 5) {
            row.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                    if (i > 0) marginStart = (4*d).toInt()
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (i < filled) setColor(color)
                    else { setColor(Color.TRANSPARENT); setStroke(Math.max(1, (1*d).toInt()), Color.parseColor("#3A3750")) }
                }
            })
        }
        return row
    }

    private fun showNeverCorrectScreen() {
        val d = resources.displayMetrics.density
        val dlg = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding((18*d).toInt(), (18*d).toInt(), (18*d).toInt(), (28*d).toInt())
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dlg.setContentView(scroll)

        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@SettingsActivity).apply {
                text = "Never Correct"; textSize = 20f; setTextColor(FG)
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(this@SettingsActivity).apply {
                text = "Close"; textSize = 15f; setTextColor(ACCENT); isClickable = true
                minHeight = (44*d).toInt(); gravity = Gravity.CENTER
                setPadding((12*d).toInt(), 0, (4*d).toInt(), 0)
                setOnClickListener { dlg.dismiss() }
            })
        })

        // Search field — a plain always-visible EditText, not rebuilt by
        // render() (unlike showLearnedScreen's single whole-column rebuild),
        // so typing never loses focus or the caret position mid-filter.
        var filterText = ""
        val searchInput = EditText(this).apply {
            hint = "Search words…"
            setTextColor(FG); setHintTextColor(Color.parseColor("#555566")); textSize = 15f
            background = GradientDrawable().apply { cornerRadius = 10*d; setColor(CARD) }
            setPadding((12*d).toInt(), (10*d).toInt(), (12*d).toInt(), (10*d).toInt())
            inputType = InputType.TYPE_CLASS_TEXT
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (4*d).toInt(); bottomMargin = (10*d).toInt() }
        }
        col.addView(searchInput)

        val summaryLine = TextView(this).apply {
            textSize = 14f; setTextColor(Color.parseColor("#8a84a8"))
            setPadding(0, 0, 0, (6*d).toInt())
        }
        col.addView(summaryLine)

        // Only this body container is rebuilt on every mutation/filter
        // change — the header, hint, search field and summary line above
        // stay put, same reasoning as the search field's own comment.
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(body)

        fun render() {
            body.removeAllViews()
            val words = neverCorrectWords()
            val counts = NeverCorrectStats.counts(NeverCorrectStats.load(prefs))
            val total = counts.values.sum()
            summaryLine.text = if (words.isEmpty()) "No never-correct words yet."
                else "${words.size} ${if (words.size == 1) "word" else "words"} · $total correction${if (total == 1) "" else "s"} avoided"

            // Sorted by count descending by default (strongest signal first,
            // same convention showLearnedScreen's own word list uses).
            val maxCount = words.maxOfOrNull { counts[it] ?: 0 } ?: 0
            val filtered = words.filter { filterText.isBlank() || it.contains(filterText.trim(), ignoreCase = true) }
                .sortedByDescending { counts[it] ?: 0 }

            if (words.isEmpty()) {
                body.addView(TextView(this).apply {
                    text = "Nothing here yet."
                    textSize = 13f; setTextColor(Color.parseColor("#8a84a8"))
                    setPadding(0, (8*d).toInt(), 0, (8*d).toInt())
                })
            } else if (filtered.isEmpty()) {
                body.addView(TextView(this).apply {
                    text = "No words match “${filterText.trim()}”."
                    textSize = 13f; setTextColor(Color.parseColor("#8a84a8"))
                    setPadding(0, (8*d).toInt(), 0, (8*d).toInt())
                })
            } else {
                filtered.forEach { w ->
                    val count = counts[w] ?: 0
                    body.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = (44*d).toInt()
                        addView(TextView(this@SettingsActivity).apply {
                            text = w; textSize = 15f; setTextColor(FG)
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        })
                        addView(TextView(this@SettingsActivity).apply {
                            text = count.toString(); textSize = 13f; setTextColor(Color.parseColor("#8a84a8"))
                            minWidth = (26*d).toInt()
                            setPadding(0, 0, (12*d).toInt(), 0)
                        })
                        addView(frequencyDots(count, maxCount, d).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                (70*d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT
                            )
                        })
                        addView(TextView(this@SettingsActivity).apply {
                            text = "✕"; textSize = 16f; setTextColor(Color.parseColor("#8a84a8")); isClickable = true
                            minWidth = (44*d).toInt(); minHeight = (44*d).toInt(); gravity = Gravity.CENTER
                            setOnClickListener {
                                removeNeverCorrectWord(w)
                                notifyChanged(); render()
                            }
                        })
                    })
                }
            }
        }

        searchInput.addTextChangedListener(simpleWatcher { text -> filterText = text; render() })

        render()
        dlg.show()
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

    /** Horizontal gallery of joystick skins; tapping one sets joy_style and the
     *  live preview swaps to that stick. Thumbnails are the actual rendered sticks. */
    private fun joyStyleScroller(d: Float): View {
        val styles = listOf(
            "metal_amber" to "Metal · Amber", "reactor" to "Reactor Orb",
            "analog" to "Analog", "halo" to "Halo Dimple",
            "metal_green" to "Metal · Green", "chrome" to "Chrome Dome")
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((2*d).toInt(), (8*d).toInt(), (2*d).toInt(), (4*d).toInt())
        }
        val side = (128*d).toInt()
        lateinit var rebuild: () -> Unit
        fun tile(key: String, label: String): View {
            val sel = key == (prefs.getString("joy_style", "analog") ?: "analog")
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (12*d).toInt() }
            }
            col.addView(ImageView(this).apply {
                val id = resources.getIdentifier("joy_style_$key", "drawable", packageName)
                if (id != 0) setImageResource(id)
                scaleType = ImageView.ScaleType.FIT_CENTER
                clipToOutline = true
                setPadding((4*d).toInt(), (4*d).toInt(), (4*d).toInt(), (4*d).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 16*d; setColor(Color.parseColor("#0E0E14"))
                    setStroke(((if (sel) 2f else 1f)*d).toInt().coerceAtLeast(1),
                        if (sel) ACCENT else Color.parseColor("#2A2738"))
                }
                layoutParams = LinearLayout.LayoutParams(side, side)
            })
            col.addView(TextView(this).apply {
                text = label; textSize = 12f; gravity = Gravity.CENTER
                setTextColor(if (sel) FG else Color.parseColor("#B7B3CC"))
                setPadding(0, (6*d).toInt(), 0, 0)
            })
            col.setOnClickListener {
                prefs.edit().putString("joy_style", key).apply(); notifyChanged(); rebuild()
            }
            return col
        }
        rebuild = { row.removeAllViews(); styles.forEach { (k, l) -> row.addView(tile(k, l)) } }
        rebuild()
        scroller.addView(row)
        return scroller
    }

    private fun buildTrackpad(d: Float) {
        add(sectionHeader(getString(R.string.s_cursor_control), d))
        add(carSelect(null, "port_cursor", "pad", listOf(
            Opt("pad",getString(R.string.s_optical_pad), icon = "ic_mouse"),
            Opt("orb",getString(R.string.s_trackball_orb), icon = "ic_orb"),
            Opt("joystick",getString(R.string.s_joystick), icon = "ic_joystick"),
            Opt("off",getString(R.string.s_off), icon = "ic_power", danger = true)
        ), d,
            onPick = { reRenderSection() }))   // swap the colour picker to match the device

        if (KbConfig.keyStyle(prefs) == "holo") {
            add(boolCar(getString(R.string.s_discreet_holo_trackpad), "holo_tpad_discreet", false, d))
        }

        add(sectionHeader(getString(R.string.s_precision_bloom), d))
        add(carSelect(null, "pad_bloom", "keyboard", listOf(
            Opt("keyboard",getString(R.string.s_whole_keyboard), icon = "ic_keys"),
            Opt("pad",getString(R.string.s_gridlined_pad), icon = "ic_trackpad"),
            Opt("off",getString(R.string.s_off), icon = "ic_power")
        ), d, onPick = { reRenderSection() }))
        // Expansion multiplier while the finger drags across the pad: the slider rests at the
        // mode's own default (2.4x Whole Keyboard / 3.2x Gridlined Pad) until it is moved.
        val bloomMode = TrackpadMath.normalizePadBloomMode(prefs.getString("pad_bloom", "keyboard"))
        if (bloomMode != "off") {
            val bloomDef = TrackpadMath.engagedPadScale(bloomMode)
            add(floatSlider(getString(R.string.s_bloom_size), "pad_bloom_size",
                1.5f, 4.0f, 0.1f, bloomDef, d))   // = TrackpadMath.BLOOM_SIZE_MIN..MAX
        }

        add(sectionHeader(getString(R.string.s_corner_radius), d))
        add(cornerRadiusSlider(d))

        // Vertical breathing room around the trackpad/function row (pushes the keys
        // down so the pad sits in a calmer band). 0 = flush, as before.
        add(sectionHeader(getString(R.string.s_trackpad_row_spacing), d))
        add(intSlider("Space above the row", "pad_gap_top", 0, 120, 0, d))
        add(intSlider("Space below the row", "pad_gap_bottom", 0, 120, 0, d))

        // Multi-finger gesture mapping moved to its own Gestures section.
        add(sectionHeader(getString(R.string.s_click_buttons), d))
        add(carSelect(null, "tp_click_mode", "", listOf(
            Opt("", getString(R.string.s_ask_when_needed)),
            Opt("mouse", "Mouse clicks (needs Shizuku)", icon = "ic_mouse"),
            Opt("shortcuts", getString(R.string.s_copy_paste), icon = "ic_keys")
        ), d))

        val cursorKind = prefs.getString("port_cursor", "pad") ?: "pad"
        if (cursorKind != "off") {
            val isOrb = cursorKind == "orb"
            val isJoy = cursorKind == "joystick"

            // How the cursor responds to a drag.
            add(sectionHeader(getString(R.string.s_cursor_feel), d))
            add(floatSlider("Sensitivity", "pad_sens", 0.4f, 2.2f, 0.1f, 1.0f, d))
            if (!isJoy) add(floatSlider("Acceleration", "pad_accel", 0.0f, 1.0f, 0.1f, 0.5f, d))
            if (!isJoy) add(boolCar(getString(R.string.s_select_gestures), "pad_select_gestures", true, d))

            // P5.1 — trackpad editing-mode overlay: select/delete word·line·paragraph,
            // granular cursor jumps, clipboard preview. Long-pressing the pad is the
            // sole entry point (the discoverability badge this section used to expose
            // a toggle for has been removed).

            // The joystick swaps the pad/orb colour-&-bezel picker for a scrolling
            // gallery of stick skins.
            if (isJoy) {
                add(sectionHeader(getString(R.string.s_joystick_style), d))
                addOpt(joyStyleScroller(d))
                return
            }
            if (isOrb) {
                if (isPro()) add(boolCar(getString(R.string.s_lively_trackball_colour), "trackball_lively", false, d))
                else add(proLockedRow("Lively trackball colour", "The lively trackball finish", d))
            }
            // R8-9 — corner style only applies to the square optical pad; the
            // trackball orb is round regardless (no .cporb.padShape CSS rule,
            // and none needed — see NativeTrackpad.drawPad's own doc).
            if (!isOrb) {
                add(carSelect(getString(R.string.s_trackpad_shape), "pad_shape", "rounded", listOf(
                    Opt("rounded",getString(R.string.s_rounded), icon = "ic_orb"),
                    Opt("boxy",getString(R.string.s_boxy), icon = "ic_shape_sharp")
                ), d))
            }
            val noun = if (isOrb) "Trackball" else "Optical Pad"
            add(sectionHeader("$noun Colour & Bezel", d))
            addOpt(cursorPlusPicker(isOrb, d))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
                setPadding(0, (8*d).toInt(), 0, 0) }
            row.addView(actionButton(getString(R.string.s_custom_colour), d) {
                if (!proGate("Custom colours")) return@actionButton
                val initC = runCatching { Color.parseColor(prefs.getString("cursor_color", "#8E7BFF")) }.getOrDefault(ACCENT)
                ColorPickerDialog.show(this, initC) { c ->
                    prefs.edit().putString("cursor_color", String.format("#%06X", 0xFFFFFF and c)).apply()
                    notifyChanged(); reRenderSection() }
            }.apply { (layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; rightMargin = (6*d).toInt() } })
            row.addView(actionButton(getString(R.string.s_custom_bezel), d) {
                if (!proGate("Custom colours")) return@actionButton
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
            if (colours[ci].first.startsWith("marble:") && !proGate("Marble trackball finishes")) return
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
     * A horizontal coverflow strip of cursor previews (orb or pad). Scroll it -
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
            onPick = { v ->
                if (v.startsWith("marble:") && !proGate("Marble trackball finishes")) return@coverflowStrip
                prefs.edit().putString(key, v).apply(); notifyChanged()
            },
            onCustom = {
                if (!proGate("Custom colours")) return@coverflowStrip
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
            // hugging its edge - proportioned like the real trackball, not a big hoop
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
            // drawn by the same drawable - never a circle.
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
        // Cells scale up to ~1.17x around their own centre as they near the middle
        // of the strip (applyMag below) - a plain transform, not a layout resize,
        // so the magnified cell's own caption can draw past its un-scaled bounds.
        // Left clipping on (the ViewGroup default), that overflow got sliced off
        // instead of shown - a long caption like "Animalcules" came out cut off
        // mid-word the moment its tile was centred and magnified, on every
        // coverflowStrip, not just this one. Same fix as badgedIcon() above.
        val hsv = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = false; clipToPadding = false
        }
        val rowv = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            clipChildren = false; clipToPadding = false
        }
        // Provisional estimate, corrected below once the strip's real width is
        // known: the raw screen width ignores the column's own horizontal
        // padding, so the lead/trail spacer used to be sized too wide for the
        // strip's actual (narrower, padding-inset) viewport — leaving no room
        // to scroll the first/last tile fully into view, so it settled clipped
        // against the strip's edge instead of centred with a clean peek.
        val side = (resources.displayMetrics.widthPixels / 2 - slot / 2).coerceAtLeast(0)
        fun spacer(w: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(w, 1) }
        val leadSpacer = spacer(side); val trailSpacer = spacer(side)
        rowv.addView(leadSpacer)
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
        rowv.addView(trailSpacer)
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
        var spacerCorrected = false
        hsv.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (!spacerCorrected) {
                    spacerCorrected = true
                    val realSide = (hsv.width / 2 - slot / 2).coerceAtLeast(0)
                    if (realSide != side) {
                        leadSpacer.layoutParams = LinearLayout.LayoutParams(realSide, 1)
                        trailSpacer.layoutParams = LinearLayout.LayoutParams(realSide, 1)
                        return // the resize triggers another pass; finish once it lands
                    }
                }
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

    /** The colours every language tile in Settings is drawn with: the dark chip of the other
     *  Settings controls (SEG, with its 1dp outline) and the screen's accent for the selected
     *  one. The Dictionary tab draws the very same tiles in the board's own accent. */
    private fun langTileColors() = LangTilePainter.Colors(
        accent = ACCENT, tileFill = SEG, tileStroke = Color.parseColor("#2A2738"),
    )

    /** The line under a language grid that names the chosen language IN FULL. A tile is a glyph and
     *  two letters (Tl, Ml, Id, Ro ... say little to someone who has not met them), so the name the
     *  tile hides is spelled out for the selected one; the other tiles' names stay a tap away and
     *  TalkBack reads them from the tile itself (hence not an accessibility node of its own). */
    private fun langCaption(d: Float): TextView = TextView(this).apply {
        textSize = 12.5f; setTextColor(FG)
        setPadding((4*d).toInt(), (2*d).toInt(), (2*d).toInt(), (6*d).toInt())
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Second-language picker: a wrapping grid of [LangTiles] tiles -- a big glyph of the
     *  language's script over a two-letter name (あ Jp, Ñ Es) -- filling the row's width;
     *  the selected one is accent-filled. The pref values ("off" = English, es, ja, ...) are
     *  untouched: only what is drawn changed. */
    private fun langChips(d: Float): View {
        // pref value, tile code (what to draw), full name
        val langs = listOf(
            Triple("off", "en", "English"), Triple("hi", "hi", "Hindi"), Triple("es", "es", "Spanish"),
            Triple("fr", "fr", "French"), Triple("de", "de", "German"), Triple("it", "it", "Italian"),
            Triple("pt", "pt", "Portuguese"), Triple("nl", "nl", "Dutch"), Triple("pl", "pl", "Polish"),
            Triple("tr", "tr", "Turkish"), Triple("id", "id", "Indonesian"), Triple("ro", "ro", "Romanian"),
            Triple("tl", "tl", "Tagalog"), Triple("ta", "ta", "Tamil"), Triple("ml", "ml", "Malayalam"),
            Triple("ja", "ja", "Japanese"), Triple("ko", "ko", "Korean"), Triple("zh", "zh", "Chinese"))
        val grid = LangTileGrid(this).apply {
            setPadding((2*d).toInt(), (10*d).toInt(), (2*d).toInt(), (4*d).toInt())
        }
        val colors = langTileColors()
        val caption = langCaption(d)
        fun rebuild() {
            grid.removeAllViews()
            val cur = prefs.getString("lang2", "off") ?: "off"
            for ((value, code, name) in langs) {
                grid.addView(LangTileView(this, LangTiles.of(code), colors).apply {
                    isSelected = value == cur
                    contentDescription = if (value == "off") "$name, no second language" else name
                    setOnClickListener {
                        prefs.edit().putString("lang2", value).apply(); notifyChanged(); rebuild()
                    }
                })
            }
            caption.text = langs.firstOrNull { it.first == cur }?.let { (value, _, name) ->
                if (value == "off") "English (no second language)" else name
            } ?: ""
        }
        rebuild()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(grid); addView(caption)
        }
    }

    /** Same language tiles as langChips(), for the inline-translation target
     *  language — "en" is a real, selectable option here (unlike lang2's "off"),
     *  since translating incoming foreign text back to English is a real case. */
    private fun translateLangChips(d: Float): View {
        // pref value (= tile code), full name
        val langs = listOf(
            "en" to "English", "hi" to "Hindi", "es" to "Spanish",
            "fr" to "French", "de" to "German", "it" to "Italian",
            "pt" to "Portuguese", "nl" to "Dutch", "pl" to "Polish",
            "tr" to "Turkish", "id" to "Indonesian", "ro" to "Romanian")
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val grid = LangTileGrid(this).apply {
            setPadding((2*d).toInt(), (10*d).toInt(), (2*d).toInt(), (4*d).toInt())
        }
        wrap.addView(grid)
        val caption = langCaption(d)
        wrap.addView(caption)
        // The pack state is a corner mark on each tile (tick = downloaded, arrow = downloads on first use).
        val colors = langTileColors()
        // item6-x1 — real state per tile, from ML Kit's own RemoteModelManager
        // (queried once, batched — see [TranslateEngine.downloadedTags] —
        // rather than once per tile) instead of the picker knowing nothing
        // at all about what's actually on disk.
        val downloaded = HashSet<String>()
        val downloading = HashSet<String>()
        var queried = false
        lateinit var rebuild: () -> Unit
        fun refreshDownloadedSet() {
            TranslateEngine.downloadedTags(langs.map { it.first }) { set ->
                queried = true
                downloaded.clear(); downloaded.addAll(set)
                runOnUiThread { rebuild() }
            }
        }
        fun tile(value: String, name: String): View {
            val sel = value == (prefs.getString("translate_lang", "es") ?: "es")
            val ready = downloaded.contains(value)
            val busy = downloading.contains(value)
            return LangTileView(this, LangTiles.of(value), colors).apply {
                isSelected = sel
                // item6-x1 — the pack's own state, honest about only ever
                // speaking for the TARGET side (the source is auto-detected per
                // request, so it has no fixed state to show here).
                badge = when {
                    busy -> LangTileView.Badge.BUSY
                    !queried -> LangTileView.Badge.NONE
                    ready -> LangTileView.Badge.READY
                    else -> LangTileView.Badge.DOWNLOADABLE
                }
                contentDescription = "$name. ${if (ready) "Pack downloaded" else "Pack downloads on first use, about 30 megabytes"}. Tap to select, long-press to ${if (ready) "delete" else "download"} the pack."
                setOnClickListener {
                    prefs.edit().putString("translate_lang", value).apply(); notifyChanged(); rebuild()
                }
                setOnLongClickListener {
                    when {
                        busy -> {}
                        ready -> confirmDeleteModel("the $name language pack", "~30 MB") {
                            TranslateEngine.deleteModel(value) {
                                downloaded.remove(value)
                                runOnUiThread { toast("$name pack deleted."); rebuild() }
                            }
                        }
                        else -> {
                            downloading.add(value); rebuild()
                            TranslateEngine.ensureModel(value, onReady = {
                                downloading.remove(value); downloaded.add(value)
                                runOnUiThread { toast("$name pack ready."); rebuild() }
                            }, onError = { err ->
                                downloading.remove(value)
                                runOnUiThread { toast("Couldn't download $name: $err"); rebuild() }
                            })
                        }
                    }
                    true
                }
            }
        }
        rebuild = {
            grid.removeAllViews(); langs.forEach { (v, n) -> grid.addView(tile(v, n)) }
            val cur = prefs.getString("translate_lang", "es") ?: "es"
            caption.text = langs.firstOrNull { it.first == cur }?.second ?: ""
        }
        rebuild()
        refreshDownloadedSet()
        return wrap
    }

    /** Horizontal Fixed nav layout needs exactly 7 of the 11 tools-panel tabs
     *  chosen — same tile-row idiom as langChips(), but multi-select capped at
     *  7 (tapping an 8th does nothing; deselect one first). Stored as a CSV
     *  pref ("nav_fixed_tabs") that keyboard.html reads as an ordered array. */
    private fun navTabsPicker(d: Float): View {
        val allTabs = listOf(
            "clip" to "Clipboard", "gif" to "GIFs", "sym" to "Symbols", "ai" to "AI",
            "xform" to "Transform", "macro" to "Macros",
            "sticker" to "Stickers", "voice" to "Voice", "sign" to "Sign", "pwgen" to "Generator",
            "define" to "Dictionary", "jot" to "Jot"
        )
        // Mirrors keyboard.html's own hfixed fallback exactly (see NAV_TABS/
        // navTabsPicker default in buildClipboard) — this list had drifted to
        // reference a "dev" tab the Dev panel removal already deleted, which
        // would render as a dead/blank slot for anyone who never touched this
        // picker.
        // item9-b: unified with NativeToolsPanel.DEFAULT_FIXED_TABS,
        // KbConfig/HorizKeebService's CFG.navFixedTabs fallback, and
        // keyboard.html:11623 -- 'define' replaces 'sign' so the Dictionary
        // tab is reachable from a default install's bottom bar.
        val defaultTabs = listOf("clip","gif","sym","ai","sticker","voice","define")
        fun current(): MutableList<String> {
            val csv = prefs.getString("nav_fixed_tabs", "") ?: ""
            val list = if (csv.isBlank()) defaultTabs
                else csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            return list.toMutableList()
        }
        fun persist(list: List<String>) {
            prefs.edit().putString("nav_fixed_tabs", list.joinToString(",")).apply(); notifyChanged()
        }

        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val countLabel = TextView(this).apply {
            textSize = 13f; setTextColor(SUB); gravity = Gravity.CENTER
            setPadding(0, 0, 0, (8*d).toInt())
        }
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((2*d).toInt(), (4*d).toInt(), (2*d).toInt(), (6*d).toInt())
        }
        lateinit var rebuild: () -> Unit
        fun tile(id: String, label: String): View {
            val sel = current().contains(id)
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isClickable = true
                background = GradientDrawable().apply {
                    cornerRadius = 16*d; setColor(if (sel) SEGSEL else SEG)
                    setStroke(((if (sel) 1.8f else 1f)*d).toInt().coerceAtLeast(1),
                        if (sel) ACCENT else Color.parseColor("#2A2738"))
                }
                setPadding((18*d).toInt(), (16*d).toInt(), (18*d).toInt(), (16*d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (10*d).toInt() }
            }
            col.addView(TextView(this).apply {
                text = label; textSize = 14f; gravity = Gravity.CENTER
                setTypeface(typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (sel) FG else Color.parseColor("#C9C4E6"))
            })
            col.setOnClickListener {
                val list = current()
                if (list.contains(id)) { list.remove(id); persist(list); rebuild() }
                else if (list.size < 7) { list.add(id); persist(list); rebuild() }
                // already at 7 and this tab isn't in it — tap does nothing;
                // the count label below already explains why.
            }
            return col
        }
        rebuild = {
            row.removeAllViews(); allTabs.forEach { (id, label) -> row.addView(tile(id, label)) }
            val n = current().size
            countLabel.text = "$n of 7 selected" + (if (n < 7) " — pick ${7-n} more" else "")
        }
        rebuild()
        scroller.addView(row)
        wrap.addView(countLabel)
        wrap.addView(scroller)
        return wrap
    }

    // ── Gestures: what each multi-finger gesture on the keys does ─────────────
    private val GESTURE_ACTIONS = listOf(
        "none" to "Off", "volume" to "Volume", "wordjump" to "Word jump",
        "undo" to "Undo", "redo" to "Redo", "copy" to "Copy", "paste" to "Paste",
        "selectall" to "Select all", "hidekb" to "Hide keyboard",
        "emoji" to "Emoji", "tools" to "Tools panel", "onehand" to "One-handed")

    /** Hyle's on/off switch: a Material3-style sliding pill (52x32dp track,
     *  16dp/24dp thumb) reproduced as plain Views since this screen has no
     *  Compose dependency. Colours match Hyle's own token values exactly
     *  (ON track/thumb #8E7BFF/#ECE8E4, OFF track/thumb #121212/#ECE8E4@42%,
     *  OFF track gets Hyle's 8%-white hairline border it uses only when off). */
    private fun hyleSwitch(checkedInit: Boolean, d: Float, onToggle: (Boolean) -> Unit): View {
        val trackW = (52*d).toInt(); val trackH = (32*d).toInt()
        val thumbOnSz = (24*d).toInt(); val thumbOffSz = (16*d).toInt()
        var checked = checkedInit
        val track = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(trackW, trackH)
            isClickable = true
        }
        val thumb = View(this)
        track.addView(thumb)
        fun paint(animate: Boolean) {
            track.background = GradientDrawable().apply {
                cornerRadius = trackH / 2f
                if (checked) { setColor(ACCENT) }
                else { setColor(Color.parseColor("#121212")); setStroke((2*d).toInt().coerceAtLeast(1), Color.parseColor("#14FFFFFF")) }
            }
            val size = if (checked) thumbOnSz else thumbOffSz
            val margin = (trackH - size) / 2
            thumb.layoutParams = android.widget.FrameLayout.LayoutParams(size, size).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START; marginStart = margin
            }
            thumb.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (checked) Color.parseColor("#ECE8E4") else Color.parseColor("#6BECE8E4"))
            }
            val targetX = if (checked) (trackW - size - margin).toFloat() else 0f
            if (animate) thumb.animate().translationX(targetX).setDuration(150).start() else thumb.translationX = targetX
        }
        paint(false)
        track.setOnClickListener {
            checked = !checked
            paint(true)
            onToggle(checked)
        }
        return track
    }

    /** A boolean row using the Hyle switch instead of an Off/On pill — used on
     *  this screen only (boolCar's pill is still the norm everywhere else). */
    private fun hyleToggleRow(label: String, key: String, def: Boolean, d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10*d).toInt(), 0, (10*d).toInt())
        }
        row.addView(TextView(this).apply {
            text = label; textSize = 15f; setTextColor(FG)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(hyleSwitch(prefs.getBoolean(key, def), d) { on ->
            prefs.edit().putBoolean(key, on).apply(); notifyChanged()
        })
        return row
    }

    /** Round on/off toggle used only in the Gestures section — a filled-circle
     *  power button instead of the pill switch used everywhere else, since it
     *  sits directly beside its action wheel rather than heading its own row. */
    private fun roundToggle(checkedInit: Boolean, d: Float, onToggle: (Boolean) -> Unit): View {
        val sz = (44*d).toInt()
        var checked = checkedInit
        val btn = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            isClickable = true
        }
        val icon = iconView("ic_power", 20, Color.WHITE, d)
        btn.addView(icon, android.widget.FrameLayout.LayoutParams(
            (20*d).toInt(), (20*d).toInt(), Gravity.CENTER))
        fun paint() {
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (checked) setColor(ACCENT)
                else { setColor(Color.parseColor("#121018")); setStroke((2*d).toInt().coerceAtLeast(1), Color.parseColor("#33313E")) }
            }
            icon.setColorFilter(if (checked) Color.WHITE else Color.parseColor("#6B6B78"))
        }
        paint()
        btn.setOnClickListener { checked = !checked; paint(); onToggle(checked) }
        return btn
    }

    /** One gesture row: label, a round on/off button, then — only while armed —
     *  a compact pill showing the current action; tapping it opens a single-
     *  choice list dialog instead of spinning a wheel. Replaces the old
     *  NumberPicker, which rendered at a fixed ~3-row height no matter what —
     *  across 8 rows that was most of this section's excess empty space.
     *  Turning the row off writes "none" to [key] but remembers the last real
     *  action picked (in "${key}_action") so switching back on restores it
     *  instead of resetting to the top of the list. [labelOverrides] lets two
     *  rows that share a stored action value (e.g. both swipe-up/down default
     *  to "volume", which scrubs continuously in either direction) show
     *  distinct row-specific text ("Volume Up" vs "Volume Down") without
     *  splitting the underlying action. */
    private fun gestureToggleWheel(
        label: String, key: String, def: String, d: Float,
        labelOverrides: Map<String, String> = emptyMap()
    ): View {
        val actionKey = "${key}_action"
        val actions = GESTURE_ACTIONS.filter { it.first != "none" }
        fun labelFor(id: String) = labelOverrides[id] ?: actions.first { it.first == id }.second
        val cur = prefs.getString(key, def) ?: def
        val isOn = cur != "none"
        val lastAction = prefs.getString(actionKey, null)
            ?: cur.takeIf { it != "none" } ?: actions.first().first

        // Every row in this family lines up the same way regardless of how long its
        // own label or action name is: the power toggle pinned at a fixed x on the
        // far left, the label centered in whatever space is left, and a pill on the
        // far right that's the SAME fixed width on every row (rather than
        // wrap-content, which let a longer action name like "Volume Up" push its own
        // pill wider than a row reading "Word jump", staggering the right edges).
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10*d).toInt(), 0, (10*d).toInt())
        }

        val pillWidth = (128*d).toInt()
        val pill = TextView(this).apply {
            textSize = 13f; setTextColor(FG); gravity = Gravity.CENTER
            ellipsize = android.text.TextUtils.TruncateAt.END; maxLines = 1
            setPadding((10*d).toInt(), (7*d).toInt(), (10*d).toInt(), (7*d).toInt())
            background = GradientDrawable().apply { cornerRadius = 16*d; setColor(SEG) }
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(pillWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = (10*d).toInt() }
            visibility = if (isOn) View.VISIBLE else View.INVISIBLE
        }
        fun setPillAction(action: String) { pill.text = labelFor(action) + "  ▾"; pill.tag = action }
        setPillAction(lastAction)
        pill.setOnClickListener {
            val curAction = pill.tag as? String ?: lastAction
            val labels = actions.map { labelFor(it.first) }.toTypedArray()
            val selIdx = actions.indexOfFirst { it.first == curAction }.coerceAtLeast(0)
            android.app.AlertDialog.Builder(this)
                .setTitle(label)
                .setSingleChoiceItems(labels, selIdx) { dialog, which ->
                    val action = actions[which].first
                    prefs.edit().putString(key, action).putString(actionKey, action).apply()
                    setPillAction(action)
                    notifyChanged()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        // Far left, same x-position on every row regardless of label/pill length.
        row.addView(roundToggle(isOn, d) { on ->
            if (on) {
                val action = prefs.getString(actionKey, null) ?: actions.first().first
                prefs.edit().putString(key, action).apply()
                setPillAction(action)
                pill.visibility = View.VISIBLE
            } else {
                prefs.edit().putString(key, "none").apply()
                pill.visibility = View.INVISIBLE
            }
            notifyChanged()
        })
        // Centered in whatever space is left between the toggle and the fixed-width pill.
        row.addView(TextView(this).apply {
            text = label; textSize = 15f; setTextColor(FG); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = (12*d).toInt() }
        })
        row.addView(pill)
        return row
    }

    private fun buildGestures(d: Float) {
        addOpt(hyleToggleRow("Multi-finger gestures", "multi_gestures", true, d))
        add(sectionHeader(getString(R.string.s_one_handed), d))
        addOpt(hyleToggleRow("Swipe trackpad row to toggle", "one_hand_gesture", false, d))
        add(sectionHeader(getString(R.string.s_two_finger_swipes), d))
        addOpt(gestureToggleWheel("Swipe up", "gest_2up", "volume", d, mapOf("volume" to "Volume Up")))
        addOpt(gestureToggleWheel("Swipe down", "gest_2down", "volume", d, mapOf("volume" to "Volume Down")))
        addOpt(gestureToggleWheel("Swipe left", "gest_2left", "wordjump", d))
        addOpt(gestureToggleWheel("Swipe right", "gest_2right", "wordjump", d))
        add(sectionHeader(getString(R.string.s_pinch), d))
        addOpt(gestureToggleWheel("Pinch in", "gest_pinch_in", "none", d))
        addOpt(gestureToggleWheel("Pinch out", "gest_pinch_out", "none", d))
        add(sectionHeader(getString(R.string.s_three_finger_swipes), d))
        addOpt(gestureToggleWheel("Swipe up", "gest_3up", "none", d))
        addOpt(gestureToggleWheel("Swipe down", "gest_3down", "none", d))
    }

    private fun buildTyping(d: Float) {
        add(boolCar(getString(R.string.s_auto_capitalize_sentences), "autocap_on", true, d))
        add(boolCar(getString(R.string.s_double_space_inserts_period), "dblspace_on", true, d))
        add(boolCar(getString(R.string.s_auto_replace_spelling_mistakes), "autocorrect_on", true, d))
        // round7/items5-6 — NEW, no keyboard.html equivalent. Deliberately its
        // own toggle rather than folded under "Auto-replace spelling
        // mistakes" above: NativeTypingEngine.applyPrefs reads fix_casing
        // independently of autocorrect_on, so turning typo-autocorrect off
        // must not silently take this with it.
        add(boolCar(getString(R.string.s_fix_acronyms_names), "fix_casing", true, d))
        add(boolCar("Microsoft → Microslop", "microslop", true, d))
        add(boolCar(getString(R.string.s_auto_close_brackets), "auto_pair", true, d))
        add(boolCar(getString(R.string.s_continue_lists), "list_continue", true, d))
        add(boolCar(getString(R.string.s_auto_indent), "auto_indent", true, d))
        add(boolCar(getString(R.string.s_smart_paste_cleanup), "smart_paste", true, d))
        add(boolCar(getString(R.string.s_inline_calculator), "inline_calc", true, d))

        add(carSelect(getString(R.string.s_correction_strength), "ac_strength", "balanced", listOf(
            Opt("gentle",getString(R.string.s_gentle), seg = getString(R.string.s_soft)),
            Opt("balanced",getString(R.string.s_balanced), seg = getString(R.string.s_std)),
            Opt("aggressive",getString(R.string.s_aggressive), seg = getString(R.string.s_bold))
        ), d))

        add(sectionHeader(getString(R.string.s_spoken_feedback), d))
        add(carSelect(null, "speech_echo", "off", listOf(
            Opt("off",getString(R.string.s_off), seg = getString(R.string.s_off)),
            Opt("char",getString(R.string.s_character), seg = getString(R.string.s_char)),
            Opt("word",getString(R.string.s_word), seg = getString(R.string.s_word))
        ), d))

        add(boolCar(getString(R.string.s_smart_action_chips), "smart_chips", true, d))

        add(sectionHeader(getString(R.string.s_extra_dictionaries), d))
        add(boolCar(getString(R.string.s_tech_coding_terms), "dict_tech", false, d))
        add(boolCar(getString(R.string.s_internet_slang), "dict_slang", false, d))
        add(boolCar(getString(R.string.s_common_names), "dict_names", false, d))

        add(sectionHeader(getString(R.string.s_your_vernacular), d))
        add(boolCar(getString(R.string.s_learn_my_vernacular), "vernacular_on", true, d, info = "A word you type 3 times stops being autocorrected; nothing is learned in password fields, incognito tabs or private apps. Learned words are included in Settings backups."))
        add(boolCar(getString(R.string.s_learn_my_phrasing), "vernacular_pairs_on", true, d))
        add(boolCar(getString(R.string.s_etched_spacebar_glyphs), "state_glyphs", false, d))
        add(vernacularWordList(d))
        add(linkAction(getString(R.string.s_what_clackpad_learned), d) { showLearnedScreen() })
        run {
            val n = vernacularWords(vernacularStore()).size
            if (n > 0) add(actionButton("Forget all $n learned words", d) {
                prefs.edit().putString("learned_words", "{}").apply()
                notifyChanged(); reRenderSection()
            })
        }

        add(sectionHeader(getString(R.string.s_personal_dictionary), d))
        addOpt(EditText(this).apply {
            setText((prefs.getString("user_words", "") ?: "").replace(",", "\n"))
            hint = "clackpad\nasystemofcells\nbaliga"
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
            fixMultilineCaret(this)
        })
        add(sectionHeader(getString(R.string.s_never_correct), d))
        // "teh" used to sit here as the example — a bad one, since "teh" is
        // exactly the kind of typo autocorrect SHOULD fix. "ok" and "gonna" are
        // real words people type on purpose that autocorrect tends to "fix" anyway.
        addOpt(tagChipField("no_correct", d, "ok, gonna…"))
        // Feedback this answers, verbatim: "a) this list is hard to work against
        // (hard to find and fix mistakes), b) a lot of words it has chosen to
        // ignore are done by accident or I don't want them to be ignored." The
        // chip field above stays the quick single-word add/remove affordance;
        // this card is the summary stat + drill-down into the real, searchable,
        // sortable table (showNeverCorrectScreen) that actually lets you tell
        // deliberate adds from accidental ones.
        add(neverCorrectSummaryRow(d))

        // "Learn from my typing" (personalize_on) + "Clear learned words" are
        // deliberately NOT here. They drove PR#7's PersonalDict, which was the
        // same feature as "Your Vernacular" above — which is strictly richer
        // (per-language and per-app lexicons, a learned-word list, a forget-all
        // button, spacebar quick toggles). Two competing learn-from-typing
        // switches in one Settings screen would be worse than either alone,
        // so these are gone rather than duplicated.
        add(sectionHeader(getString(R.string.s_typing_intelligence), d))
        add(boolCar(getString(R.string.s_local_proofreading), "proofread_on", true, d))
        add(boolCar(getString(R.string.s_adaptive_touch_calibration), "touch_cal_on", true, d))

        add(sectionHeader(getString(R.string.s_second_language), d))
        addOpt(langChips(d))

        add(sectionHeader(getString(R.string.s_voice_stickers_sign), d))
        val micOk = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!micOk) add(actionButton(getString(R.string.s_enable_microphone_for_voice_typing), d) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }) else add(hint(getString(R.string.s_microphone_enabled), d))
        add(carSelect(getString(R.string.s_voice_input), "voice_hold_mode", "false", listOf(
            Opt("false", getString(R.string.s_tap_to_talk), icon = "ic_tap"),
            Opt("true", getString(R.string.s_press_hold), icon = "ic_hold")
        ), d,
            boolKey = true))

        add(sectionHeader(getString(R.string.s_tools_panel_nav), d))
        add(carSelect(null, "nav_label_mode", "both", listOf(
            Opt("both",getString(R.string.s_icon_text), seg = getString(R.string.s_both)),
            Opt("icon",getString(R.string.s_icon_only), seg = getString(R.string.s_icon)),
            Opt("text",getString(R.string.s_text_only), seg = getString(R.string.s_text))
        ), d))
        add(carSelect(null, "nav_bar_layout", "hfixed", listOf(
            Opt("hscroll",getString(R.string.s_horizontal_scroll), seg = getString(R.string.s_scroll)),
            Opt("vscroll",getString(R.string.s_vertical_scroll), seg = getString(R.string.s_vertical)),
            Opt("hfixed",getString(R.string.s_horizontal_fixed), seg = getString(R.string.s_fixed_7))
        ), d,
            onPick = { reRenderSection() }))
        if ((prefs.getString("nav_bar_layout", "hfixed") ?: "hfixed") == "hfixed") {
            addOpt(navTabsPicker(d))
        }

        add(sectionHeader(getString(R.string.s_snippets), d))
        addOpt(EditText(this).apply {
            setText(prefs.getString("snippets", "") ?: "")
            hint = "/addr=221B Baker Street, London\n/sig=Sent from Clackpad, {date}\n/todo=- {cursor}"
            setTextColor(FG); setHintTextColor(Color.parseColor("#555566")); textSize = 15f
            setBackgroundColor(CARD)
            setPadding((12*d).toInt(), (12*d).toInt(), (12*d).toInt(), (12*d).toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            addTextChangedListener(simpleWatcher { prefs.edit().putString("snippets", it).apply(); notifyChanged() })
            fixMultilineCaret(this)
        })
    }

    private fun buildFeedback(d: Float) {
        add(boolCar(getString(R.string.s_key_press_popup), "popup_on", true, d))
        add(boolCar(getString(R.string.s_vibrate_on_keypress), "vibrate_on", true, d))
        add(intSlider("Haptics intensity", "haptics_intensity_int", 0, 10, 7, d))

        add(sectionHeader(getString(R.string.s_haptic_effect), d))
        addOpt(buildHapticTiles(d))
        add(hapticTestRow(d))

        add(sectionHeader(getString(R.string.s_per_action_haptics), d))
        add(intSlider("Typing keys", "hap_key", 0, 10, 10, d))
        addOpt(hapStyleChips("key", d))
        add(intSlider("Delete", "hap_del", 0, 10, 10, d))
        addOpt(hapStyleChips("del", d))
        add(intSlider("Enter / action key", "hap_enter", 0, 10, 10, d))
        addOpt(hapStyleChips("enter", d))
        add(intSlider("Suggestion pick", "hap_suggest", 0, 10, 10, d))
        addOpt(hapStyleChips("suggest", d))
        add(intSlider("Trackpad", "hap_trackpad", 0, 10, 2, d))
        addOpt(hapStyleChips("trackpad", d))
        add(intSlider("Trackball / joystick", "hap_trackball", 0, 10, 5, d))
        addOpt(hapStyleChips("trackball", d))
        add(boolCar(getString(R.string.s_vibrate_on_autocorrect), "vibrate_autocorrect", false, d))

        add(sectionHeader(getString(R.string.s_custom_haptic_workbench), d))
        add(hapticImportRow(d))

        add(sectionHeader(getString(R.string.s_key_click_sound), d))
        addOpt(buildSoundTiles(d))
    }

    /** Fire the currently-selected haptic effect at the current intensity, so the
     *  user can feel exactly what typing will do. Shared with the IME via Haptics. */
    private fun playSelectedHaptic() = playActionHaptic("key")

    /** Play [action]'s haptic exactly as the IME resolves it: per-action style first,
     *  the global effect as fallback, "custom" = the imported Workbench waveform. */
    private fun playActionHaptic(action: String) {
        if (!prefs.getBoolean("vibrate_on", true)) {
            android.widget.Toast.makeText(this, "Turn on \"Vibrate on keypress\" to feel haptics.",
                android.widget.Toast.LENGTH_SHORT).show(); return
        }
        val v = Haptics.vibrator(this)
        if (v == null || !v.hasVibrator()) {
            android.widget.Toast.makeText(this, "This device has no vibration motor.",
                android.widget.Toast.LENGTH_SHORT).show(); return
        }
        val master = prefs.getInt("haptics_intensity_int", 7)
        val actDef = when (action) { "trackpad" -> 2; "trackball" -> 5; else -> 10 }
        val act = prefs.getInt("hap_$action", actDef)
        // Floor the test so it stays perceptible even at low slider values.
        val intensity = ((master / 10f) * (act / 10f)).coerceIn(0.25f, 1f)
        val perStyle = prefs.getString("hap_style_$action", "") ?: ""
        val style = perStyle.ifEmpty { prefs.getString("haptic_effect", "auto") ?: "auto" }
        val base = when (action) { "del" -> 9L; "enter" -> 20L; "suggest" -> 16L
            "trackpad" -> 8L; "trackball" -> 12L; else -> 13L }
        if (style == "custom" && Haptics.playCustom(v, prefs.getString("custom_haptic", null), intensity)) return
        if (style != "auto" && style != "custom" && Haptics.playStyled(v, style, intensity)) return
        Haptics.playAuto(v, base, intensity)
    }

    /** Chip row choosing one action's haptic STYLE. Empty value = follow the global
     *  effect; "custom" plays the imported Workbench waveform. Tap previews the feel. */
    /** Waveform icon per haptic style, for the compact per-action chips below;
     *  "Follow" and "Custom" aren't shapes of their own, so they stay text-only. */
    private fun hapStyleIcon(value: String): String? = when (value) {
        "auto" -> "ic_wave_auto"; "click" -> "ic_wave_click"; "tick" -> "ic_wave_tick"
        "double" -> "ic_wave_double"; "heavy" -> "ic_wave_heavy"; "soft" -> "ic_wave_soft"
        else -> null
    }

    private fun hapStyleChips(action: String, d: Float): View {
        val opts = listOf("" to "Follow", "auto" to "Auto", "click" to "Click", "tick" to "Tick",
            "double" to "Double", "heavy" to "Heavy", "soft" to "Soft", "custom" to "Custom")
        val key = "hap_style_$action"
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, (6*d).toInt()) }
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            addView(row)
        }
        val chips = ArrayList<Triple<String, LinearLayout, TextView>>()
        fun restyle() {
            val cur = prefs.getString(key, "") ?: ""
            chips.forEach { (v, chip, tv) ->
                val sel = v == cur
                val col = if (sel) Color.WHITE else SUB
                tv.setTextColor(col)
                (chip.getChildAt(0) as? ImageView)?.setColorFilter(col)
                chip.background = GradientDrawable().apply {
                    cornerRadius = 999f
                    if (sel) { setColor(0x338E7BFF); setStroke((1.5f*d).toInt(), 0x808E7BFF.toInt()) }
                    else { setColor(SEG); setStroke((1*d).toInt(), Color.parseColor("#2A2738")) }
                }
            }
        }
        opts.forEach { (v, label) ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding((13*d).toInt(), (7*d).toInt(), (13*d).toInt(), (7*d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (6*d).toInt() }
                isClickable = true
                setOnClickListener {
                    prefs.edit().putString(key, v).apply()
                    restyle(); playActionHaptic(action)
                }
            }
            hapStyleIcon(v)?.let { icon ->
                chip.addView(iconView(icon, 14, SUB, d).apply {
                    (layoutParams as LinearLayout.LayoutParams).rightMargin = (6*d).toInt()
                })
            }
            val tv = TextView(this).apply {
                text = label; textSize = 12f; setTypeface(typeface, Typeface.BOLD)
            }
            chip.addView(tv)
            chips.add(Triple(v, chip, tv)); row.addView(chip)
        }
        restyle()
        return scroller
    }

    /** Import button + current-pattern status for the custom Workbench haptic. */
    private fun hapticImportRow(d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6*d).toInt(), 0, (6*d).toInt())
        }
        val cur = prefs.getString("custom_haptic", null)
        val curName = runCatching {
            org.json.JSONObject(cur ?: "").optString("name", "")
        }.getOrDefault("")
        val status = TextView(this).apply {
            text = when {
                cur == null -> "No custom haptic imported yet"
                curName.isBlank() -> "Custom haptic loaded"
                else -> "Loaded: $curName"
            }
            textSize = 13f; setTextColor(if (cur == null) SUB else ACCENT)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btn = TextView(this).apply {
            text = "Import JSON"; textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                cornerRadius = 12*d; setColor(0x338E7BFF)
                setStroke((1*d).toInt().coerceAtLeast(1), 0x808E7BFF.toInt())
            }
            setPadding((16*d).toInt(), (11*d).toInt(), (16*d).toInt(), (11*d).toInt())
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
                }
                try { startActivityForResult(intent, REQ_HAPTIC) } catch (e: Exception) { toast("No file picker available.") }
            }
        }
        row.addView(status); row.addView(btn)
        return row
    }

    /** Import a Workbench haptic export: {"name","timings":[ms],"amplitudes":[0-255]}. */
    private fun importHaptic(uri: Uri) {
        val text = runCatching {
            contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
        }.getOrNull() ?: run { toast("Could not read the file."); return }
        if (text.length > 65536) { toast("File too large for a haptic pattern."); return }
        val ok = runCatching {
            val o = org.json.JSONObject(text)
            val t = o.getJSONArray("timings")
            t.length() in 1..64 && (0 until t.length()).all { t.getLong(it) in 0..2000 }
        }.getOrDefault(false)
        if (!ok) { toast("Not a valid haptic pattern (needs a timings array)."); return }
        prefs.edit().putString("custom_haptic", text).apply()
        val name = runCatching { org.json.JSONObject(text).optString("name", "") }.getOrDefault("")
        toast(if (name.isBlank()) "Haptic imported." else "Haptic \"$name\" imported.")
        reRenderSection()
        val v = Haptics.vibrator(this)
        if (v != null) Haptics.playCustom(v, text, 1f)
    }

    /** Copy a plain-text device haptics report to the clipboard for the user to send. */
    private fun copyHapticReport() {
        val report = Haptics.report(this)
        (getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
            ?.setPrimaryClip(android.content.ClipData.newPlainText("Clackpad haptics", report))
        android.widget.Toast.makeText(this,
            "Haptics report copied. Paste it into an email or message to send it.",
            android.widget.Toast.LENGTH_LONG).show()
    }

    /** Test buzz + copy-report buttons for the haptics section. */
    private fun hapticTestRow(d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, (6*d).toInt(), 0, (6*d).toInt())
        }
        fun btn(label: String, accent: Boolean, onTap: () -> Unit) = TextView(this).apply {
            text = label; textSize = 13f; gravity = Gravity.CENTER
            setTextColor(if (accent) Color.WHITE else FG)
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                cornerRadius = 12*d
                if (accent) { setColor(0x338E7BFF); setStroke((1*d).toInt().coerceAtLeast(1), 0x808E7BFF.toInt()) }
                else { setColor(SEG); setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#2A2738")) }
            }
            setPadding((16*d).toInt(), (12*d).toInt(), (16*d).toInt(), (12*d).toInt())
            setOnClickListener { onTap() }
        }
        row.addView(btn("Test buzz", true) { playSelectedHaptic() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(btn("Copy device report", false) { copyHapticReport() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = (10*d).toInt() })
        return row
    }

    private fun gifsDir(): java.io.File =
        java.io.File(filesDir, "gifs").apply { if (!exists()) mkdirs() }
    private fun stickersDir(): java.io.File =
        java.io.File(filesDir, "stickers").apply { if (!exists()) mkdirs() }

    /** A deletable image grid shared by My GIFs and My Stickers: each cell shows
     *  the file with a × to remove it, tapping delete re-renders this section. */
    private fun mediaGrid(files: List<java.io.File>, d: Float, sectionId: String): View {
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
                setOnClickListener {
                    f.delete()
                    // A bundled default GIF stays deleted (no-op for every other file); see DefaultGifs.
                    runCatching { DefaultGifs.noteDeleted(this@SettingsActivity, prefs, f.name) }
                    notifyChanged(); showSection(sectionId)
                }
            })
            grid.addView(cell)
        }
        return grid
    }

    private fun buildGifsAndStickers(d: Float) {

        add(sectionHeader(getString(R.string.s_my_gifs), d))
        add(actionButton(getString(R.string.s_add_a_gif_from_your_device), d) { pickGif() })
        // Never list before the bundled defaults have landed (blocks only if the copy is still
        // running, and only the first time): the grid must not open empty or half-filled.
        runCatching { DefaultGifs.seedIfNeeded(this, prefs, gifsDir()) }
        val gifs = gifsDir().listFiles { f -> f.isFile && f.name.endsWith(".gif", true) }
            ?.sortedByDescending { it.lastModified() } ?: emptyArray<java.io.File>().toList()
        if (gifs.isEmpty()) add(emptyBowl("No GIFs yet", d))
        else add(mediaGrid(gifs, d, "gifs"))

        add(sectionHeader(getString(R.string.s_my_stickers), d))
        add(actionButton(getString(R.string.s_add_a_sticker_from_your_device), d) { pickSticker() })
        val stickerExts = setOf("png", "webp", "jpg", "jpeg")
        val stickers = stickersDir().listFiles { f -> f.isFile && stickerExts.contains(f.extension.lowercase()) }
            ?.sortedByDescending { it.lastModified() } ?: emptyArray<java.io.File>().toList()
        if (stickers.isEmpty()) add(emptyBowl("No stickers yet", d))
        else add(mediaGrid(stickers, d, "gifs"))

        // Optional, off-by-default online GIF search — same "bring your own key,
        // strictly opt-in" shape as BYO-AI below, so the default experience stays
        // fully offline unless the user deliberately turns this on and supplies
        // their own free Tenor API key (developers.google.com/tenor).
        add(sectionHeader(getString(R.string.s_search_gifs_online), d))
        addOpt(byoField("Tenor API key", "tenor_key", "paste your key…", true, d))
        add(boolCar(getString(R.string.s_search_gifs_online2), "gif_online_enabled", false, d))
    }

    private fun pickGif() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "image/gif"
        }
        try { startActivityForResult(intent, REQ_GIF) }
        catch (e: Exception) { toast("Couldn't open the picker.") }
    }

    private fun pickSticker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "image/*"
        }
        try { startActivityForResult(intent, REQ_STICKER) }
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

    private fun importSticker(uri: Uri) {
        try {
            val mime = contentResolver.getType(uri) ?: "image/png"
            val ext = when {
                mime.contains("webp") -> "webp"
                mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
                else -> "png"
            }
            val out = java.io.File(stickersDir(), "sticker_${System.nanoTime()}.$ext")
            contentResolver.openInputStream(uri)?.use { input ->
                out.outputStream().use { o ->
                    var total = 0L; val buf = ByteArray(8192); var n: Int
                    while (input.read(buf).also { n = it } > 0) {
                        total += n
                        if (total > 6_000_000L) { o.close(); out.delete(); toast("That image is too large (max ~6 MB)."); return }
                        o.write(buf, 0, n)
                    }
                }
            } ?: run { toast("Couldn't read that file."); return }
            toast("Sticker added."); showSection("gifs")
        } catch (e: Exception) { toast("Couldn't import that sticker.") }
    }

    /**
     * item6-c — the Translate card's state line, using the EXACT precedence
     * `HorizKeebService.doTranslateText` applies (`RemoteAi.enabled(p)`
     * FIRST, then a local model, else on-device ML Kit) rather than the
     * flat "On-device · no network" the investigator's own correction
     * flagged as false: with a BYO endpoint configured, Translate DOES go
     * over the network, and a card that claims privacy has to say so.
     */
    private fun translateStateLine(): Pair<String, AiCardSpec.State> = when {
        RemoteAi.enabled(prefs) -> "Runs on your endpoint · sends text over the network" to AiCardSpec.State.SUB
        LocalModelAi.enabled(this, prefs) || LocalGgufAi.enabled(this, prefs) ->
            "Runs on your downloaded model · on-device" to AiCardSpec.State.ACCENT
        else -> "On-device translator · no network" to AiCardSpec.State.ACCENT
    }

    /**
     * item6-c — the Rewrite/Grammar/Complete cards' state line: the SAME
     * precedence as [translateStateLine] (mirroring `doAiRewrite`/
     * `doAiComplete` instead of `doTranslateText`), plus the two states
     * those engines have that Translate doesn't — no Pro perk, or no engine
     * at all available (Gemini Nano unsupported, no BYO key, no downloaded
     * model) — since unlike ML Kit Translate, none of these three features
     * has an always-available on-device fallback.
     */
    private fun aiEngineStateLine(): Pair<String, AiCardSpec.State> = when {
        !isPro() -> "Clackpad Pro feature" to AiCardSpec.State.AMBER
        RemoteAi.enabled(prefs) -> "Runs on your endpoint · sends text over the network" to AiCardSpec.State.SUB
        LocalModelAi.enabled(this, prefs) || LocalGgufAi.enabled(this, prefs) ->
            "Runs on your downloaded model · on-device" to AiCardSpec.State.ACCENT
        AiEngine.isSupported(this) -> "Runs on Gemini Nano · on-device" to AiCardSpec.State.ACCENT
        else -> "Needs a model" to AiCardSpec.State.AMBER
    }

    /** item6-c/item6-d — one AI-feature card: a 28dp accent icon, a bold
     *  title and a coloured state line — the shared
     *  vocabulary [AiCardSpec] documents. */
    private fun aiCard(iconRes: Int, title: String, state: Pair<String, AiCardSpec.State>, d: Float, onTap: () -> Unit): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = AiCardSpec.RADIUS_DP * d; setColor(CARD) }
            setPadding((AiCardSpec.PAD_DP * d).toInt(), (AiCardSpec.PAD_DP * d).toInt(), (AiCardSpec.PAD_DP * d).toInt(), (AiCardSpec.PAD_DP * d).toInt())
            isClickable = true; isFocusable = true
            setOnClickListener { onTap() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        card.addView(ImageView(this).apply {
            setImageResource(iconRes)
            imageTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            layoutParams = LinearLayout.LayoutParams((AiCardSpec.ICON_DP * d).toInt(), (AiCardSpec.ICON_DP * d).toInt())
        })
        card.addView(TextView(this).apply {
            text = title; textSize = AiCardSpec.TITLE_SP; setTypeface(null, Typeface.BOLD); setTextColor(FG)
            setPadding(0, (AiCardSpec.GAP_DP * d).toInt(), 0, 0)
        })
        card.addView(TextView(this).apply {
            text = state.first; textSize = AiCardSpec.STATE_SP; setTypeface(null, Typeface.BOLD)
            setTextColor(AiCardSpec.stateColor(state.second))
            setPadding(0, (6 * d).toInt(), 0, 0)
        })
        card.contentDescription = "$title. ${state.first}."
        return card
    }

    /** item6-c — two rows of two [aiCard]s. Taps navigate or toggle rather
     *  than duplicating a control that already exists further down this
     *  same section (never a second place to flip the same pref). */
    private fun aiFeatureCardsRow(d: Float): View {
        val translateState = translateStateLine()
        val engineState = aiEngineStateLine()
        val completeOn = prefs.getBoolean("ai_complete", false)
        val completeState: Pair<String, AiCardSpec.State> =
            if (!completeOn) "Off · tap to turn on" to AiCardSpec.State.SUB else engineState

        fun engineTap() {
            when {
                !isPro() -> proGate("AI rewrite tools")
                engineState.second == AiCardSpec.State.AMBER -> showSection("ai", "One-Click Models")
                else -> showSection("ai", "Bring Your Own AI")
            }
        }

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(aiCard(R.drawable.ic_tools_ai_translate, "Translate", translateState, d) {
            showSection("ai", "Inline Translation")
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (AiCardSpec.GAP_DP * d).toInt() })
        row1.addView(aiCard(R.drawable.ic_tools_ai_rephrase, "Rewrite & tone", engineState, d, ::engineTap),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (AiCardSpec.GAP_DP * d).toInt() }
        }
        row2.addView(aiCard(R.drawable.ic_tools_ai_grammar, "Fix grammar", engineState, d, ::engineTap),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (AiCardSpec.GAP_DP * d).toInt() })
        row2.addView(aiCard(R.drawable.ic_fn_ai, "Smart complete", completeState, d) {
            prefs.edit().putBoolean("ai_complete", !completeOn).apply()
            notifyChanged(); reRenderSection()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        wrap.addView(row2)
        return wrap
    }

    /**
     * item6-g — the BYO card's state, from `byo_key` plus the LAST
     * "Test connection" result ([buildByoAiCard] persists `byo_test_ok`/
     * `byo_test_msg` right after each attempt — nothing here ever fires a
     * network call itself). `byo_test_ok` is read with [SharedPreferences.contains]
     * first so "never tested" (state AVAILABLE) is distinguishable from "last
     * test failed" (state UNSUPPORTED) — both would otherwise read as
     * `getBoolean(..., false)`'s same default.
     */
    private fun byoCardState(): Pair<String, AiCardSpec.State> {
        val key = SecretPrefs.get(prefs, "byo_key").trim()
        if (key.isEmpty()) return "No key yet" to AiCardSpec.State.AMBER
        if (!prefs.contains("byo_test_ok")) return "Key saved — not tested yet" to AiCardSpec.State.SUB
        return if (prefs.getBoolean("byo_test_ok", false)) {
            val model = prefs.getString("byo_model", "")?.trim()?.ifBlank { "gpt-4o-mini" } ?: "gpt-4o-mini"
            "Working · $model" to AiCardSpec.State.ACCENT
        } else {
            val msg = prefs.getString("byo_test_msg", "") ?: ""
            "Last test failed: ${msg.ifBlank { "unknown error" }}" to AiCardSpec.State.RED
        }
    }

    /**
     * item6-g — one card owning the three BYO fields plus a live state line
     * and a "Test connection" action. The test itself: [RemoteAi.rewrite]
     * against a throwaway "hello"/"rephrase" request — no extra timeout
     * threaded through (there is none to pass; [RemoteAi.chat] hardcodes
     * `connectTimeout=12_000`/`readTimeout=30_000` and takes no timeout
     * parameter — worst case ~42s, hence the disabled "Testing…" button
     * rather than a claimed bound). Works even with `byo_enabled` off — the
     * chat call itself only rejects a blank endpoint/key, which is exactly
     * right: verify before switching it on. The key is read only to build
     * [RemoteAi.Config] and is never logged or toasted; [RemoteAi.chat]'s
     * own `NetworkAudit.record` call already logs the endpoint HOST only.
     */
    private fun buildByoAiCard(d: Float): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = AiCardSpec.RADIUS_DP * d; setColor(CARD) }
            setPadding((AiCardSpec.PAD_DP * d).toInt(), (AiCardSpec.PAD_DP * d).toInt(), (AiCardSpec.PAD_DP * d).toInt(), (AiCardSpec.PAD_DP * d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (8 * d).toInt() }
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_fn_ai)
            imageTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            layoutParams = LinearLayout.LayoutParams((AiCardSpec.ICON_DP * d).toInt(), (AiCardSpec.ICON_DP * d).toInt())
        })
        val stateTv = TextView(this).apply {
            textSize = AiCardSpec.STATE_SP; setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (AiCardSpec.GAP_DP * d).toInt() }
        }
        header.addView(stateTv)
        card.addView(header)

        fun refreshState() {
            val (label, state) = byoCardState()
            stateTv.text = label; stateTv.setTextColor(AiCardSpec.stateColor(state))
        }
        refreshState()

        card.addView(byoField("Endpoint URL", "byo_endpoint", "https://api.openai.com/v1/chat/completions", false, d))
        card.addView(byoField("API key", "byo_key", "sk-…", true, d))
        card.addView(byoField("Model", "byo_model", "gpt-4o-mini", false, d))

        val testBtn = TextView(this).apply {
            text = "Test connection"; textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply { cornerRadius = 10 * d; setColor(ACCENT) }
            setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
            isClickable = true; isFocusable = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (AiCardSpec.GAP_DP * d).toInt() }
        }
        card.addView(testBtn)
        testBtn.setOnClickListener {
            // Fresh values every tap — the fields above may have just changed.
            testBtn.isEnabled = false; testBtn.alpha = 0.6f; testBtn.text = "Testing…"
            val cfg = RemoteAi.configFrom(prefs)
            fun finish(ok: Boolean, message: String) {
                prefs.edit().putBoolean("byo_test_ok", ok).putString("byo_test_msg", message).apply()
                testBtn.isEnabled = true; testBtn.alpha = 1f; testBtn.text = "Test connection"
                refreshState()
            }
            RemoteAi.rewrite(this, cfg, "hello", "rephrase", { finish(true, "") }, { err -> finish(false, err) })
        }
        return card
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
        // item6-c — four feature cards, the first "rich card-like state"
        // Settings itself offers (everything below was toggles/hints/bare
        // text fields). See [aiEngineStateLine]/[translateStateLine] for why
        // each card's state line is DERIVED from the same engine precedence
        // `HorizKeebService.doAiRewrite`/`doTranslateText` actually use,
        // rather than a flat three-way "Ready · …" list that could claim
        // on-device privacy for a request that is actually leaving the
        // device via a configured BYO endpoint.
        add(aiFeatureCardsRow(d))
        add(boolCar(getString(R.string.s_ai_next_word_predictions), "ai_predict", true, d))
        add(boolCar(getString(R.string.s_smart_sentence_complete), "ai_complete", false, d))

        add(sectionHeader(getString(R.string.s_inline_translation), d))
        addOpt(translateLangChips(d))

        add(sectionHeader(getString(R.string.s_translate_as_you_type), d))
        if (isPro()) {
            add(carSelect(null, "auto_translate", "off", listOf(
                Opt("off", getString(R.string.s_off)),
                Opt("sentence", getString(R.string.s_each_sentence_on_device), seg = "."),
                Opt("paragraph", getString(R.string.s_each_paragraph_on_device), seg = "¶")
            ), d))
        } else {
            add(proLockedRow("Translate as you type", "Translate as you type", d))
        }

        add(sectionHeader(getString(R.string.s_nooz_models), d))
        buildNoozModelsSection(d)

        add(sectionHeader(getString(R.string.s_one_click_models), d))
        add(buildModelCoverflow(d))

        add(sectionHeader(getString(R.string.s_bring_your_own_ai), d, "Off by default. Text goes only to your own endpoint, only when you tap an AI action, and your key stays on this device."))
        add(boolCar(getString(R.string.s_use_my_own_ai_endpoint), "byo_enabled", false, d))
        add(buildByoAiCard(d))

        add(sectionHeader(getString(R.string.s_downloadable_on_device_model), d))
        val haveTask = LocalModelAi.isDownloaded(this)
        val haveGguf = LocalGgufAi.isDownloaded(this)
        val have = haveTask || haveGguf
        val activeFile = if (haveTask) LocalModelAi.modelFile(this) else if (haveGguf) LocalGgufAi.modelFile(this) else null
        val sizeMb = activeFile?.length()?.div(1024 * 1024) ?: 0
        val runtimeLabel = if (haveGguf) "llama.cpp" else "MediaPipe"
        addOpt(byoField("Model URL (.task)", "localmodel_url", "https://…/model.task", false, d))
        val statusTv = TextView(this).apply {
            text = if (have) "Status: ready (${sizeMb} MB, $runtimeLabel)" else "Status: not downloaded"
            textSize = 13f; setTextColor(if (have) ACCENT else SUB); setPadding(0, (4*d).toInt(), 0, (8*d).toInt())
        }
        add(statusTv)
        val manualProgressBar = modelProgressBar(d).apply { visibility = View.GONE }
        add(manualProgressBar)
        add(actionButton(if (have) "Re-download model" else "Download model", d) {
            downloadModel(prefs.getString("localmodel_url", "")?.trim() ?: "", ModelCatalogue.Format.TASK, statusTv, manualProgressBar)
        })
        add(actionButton(getString(R.string.s_import_a_task_file), d) { pickModelFile() })
        if (have) {
            add(boolCar(getString(R.string.s_use_my_downloaded_model), "localmodel_enabled", false, d))
            // item6-x2 — confirmed, same as every other model-delete affordance.
            add(actionButton(getString(R.string.s_delete_model), d) {
                confirmDeleteModel(if (haveGguf) "your GGUF model" else "your .task model", "${sizeMb} MB") {
                    deleteActiveModel()
                }
            })
        }
    }

    // ── Nooz model catalogue cards (value-add, cross-app) ────────────────────
    private var noozPollScheduled = false
    private fun scheduleNoozPoll() {
        if (noozPollScheduled) return
        noozPollScheduled = true
        previewHandler.postDelayed({
            noozPollScheduled = false
            if (currentSection == "ai") reRenderSection()
        }, 1200)
    }

    private fun buildNoozModelsSection(d: Float) {
        when (val result = NoozModelCatalog.query(this)) {
            is NoozModelCatalog.Result.Unavailable -> add(hint(getString(R.string.s_nooz_isn_t_installed), d))
            is NoozModelCatalog.Result.Available -> {
                if (result.models.isEmpty()) {
                    add(hint(getString(R.string.s_no_free_models_listed_right_now_ch), d))
                } else {
                    result.models.forEach { m -> add(noozModelCard(m, d)) }
                    if (result.models.any { it.state == "downloading" }) scheduleNoozPoll()
                }
            }
        }
    }

    private fun noozModelCard(m: NoozModelCatalog.NoozModel, d: Float): View {
        val fits = NoozModelCatalog.fitsOnDevice(this, m.sizeBytes)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = 14*d; setColor(CARD) }
            setPadding((14*d).toInt(), (12*d).toInt(), (14*d).toInt(), (12*d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (10*d).toInt() }
        }
        card.addView(TextView(this).apply {
            text = m.name; textSize = 15f; setTextColor(FG); setTypeface(typeface, Typeface.BOLD)
        })
        val sizeLabel = NoozModelCatalog.humanReadableSize(m.sizeBytes) + (if (fits) " · fits your phone" else " · not enough free space")
        card.addView(TextView(this).apply {
            text = sizeLabel; textSize = 12.5f
            setTextColor(if (fits) SUB else Color.parseColor("#FF6B6B"))
            setPadding(0, (2*d).toInt(), 0, 0)
        })
        val statusText = when (m.state) {
            "downloading" -> "Downloading… ${m.progressPct}%"
            "ready" -> "Ready to use"
            "failed" -> "Failed: ${m.reason.ifBlank { "unknown error" }}"
            else -> "Not downloaded"
        }
        card.addView(TextView(this).apply {
            text = statusText; textSize = 12.5f
            setTextColor(when (m.state) { "ready" -> ACCENT; "failed" -> Color.parseColor("#FF6B6B"); else -> SUB })
            setPadding(0, (2*d).toInt(), 0, 0)
        })
        // item6-e — Nooz already re-renders this card on its own 1200ms poll
        // (scheduleNoozPoll), so a plain progress bar keyed off its live
        // progressPct needs no extra plumbing here.
        if (m.state == "downloading") card.addView(modelProgressBar(d).apply { progress = m.progressPct })
        when (m.state) {
            "downloading" -> card.addView(actionButton(getString(R.string.s_cancel), d) {
                NoozModelCatalog.cancelDownload(this, m.id); reRenderSection()
            })
            "ready" -> card.addView(actionButton(getString(R.string.s_delete), d) {
                NoozModelCatalog.deleteModel(this, m.id); reRenderSection()
            })
            else -> if (fits) card.addView(actionButton(getString(R.string.s_download), d) {
                NoozModelCatalog.startDownload(this, m.id); reRenderSection()
            })
        }
        return card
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
        url: String, format: ModelCatalogue.Format, statusTv: TextView, progressBar: ProgressBar? = null,
        onSuccess: (() -> Unit)? = null
    ) {
        // https only: the file is handed to a native model loader, so a tampered plain-http download is not acceptable.
        if (url.isBlank() || !url.startsWith("https://", ignoreCase = true)) {
            toast("Enter a valid https:// model URL first."); return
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
        pollModelDownload(dm, id, format, statusTv, stopIndicatorOnce, progressBar, onSuccess)
    }

    private fun pollModelDownload(
        dm: android.app.DownloadManager, id: Long, format: ModelCatalogue.Format, statusTv: TextView,
        onDone: () -> Unit, progressBar: ProgressBar? = null, onSuccess: (() -> Unit)? = null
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
            onDone(); progressBar?.visibility = View.GONE; return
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
                    progressBar?.visibility = View.GONE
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
                    progressBar?.visibility = View.GONE
                    currentDownloadId = null; currentDownloadCatalogueId = null; currentDownloadFormat = null
                    statusTv.text = "Status: download failed"; statusTv.setTextColor(RED)
                }
                else -> {
                    // item6-e — a bar alongside the text, not text alone; the
                    // string itself keeps a two-line split ("Downloading… N%"
                    // then the byte counts on their own line) so a long MB
                    // count stops clipping the 172dp coverflow tile.
                    val pct = if (total > 0) (sofar * 100 / total).toInt() else 0
                    progressBar?.apply { visibility = View.VISIBLE; progress = pct }
                    statusTv.text = if (total > 0)
                        "Downloading… $pct%\n(${sofar / (1024 * 1024)} / ${total / (1024 * 1024)} MB)"
                    else "Downloading… ${sofar / (1024 * 1024)} MB"
                }
            }
        }
        c?.close()
        if (reschedule) statusTv.postDelayed({ pollModelDownload(dm, id, format, statusTv, onDone, progressBar, onSuccess) }, 800)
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
            return hint(getString(R.string.s_no_catalogue_entries_are_bundled_i), d)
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
            contentDescription = "Model catalogue, ${entries.size} models"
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

    /**
     * item6-e — a horizontal determinate bar for a model download's live
     * percentage, alongside the existing text status. `ProgressBar(this,
     * null, android.R.attr.progressBarStyleHorizontal)` per that item's own
     * spec correction — the "set a child View's width directly" version
     * cannot work without a measured track width; this needs none. Starts
     * at `progress=0`/invisible-looking (0% filled) until the first real
     * tick sets it — callers show/hide the bar itself (`visibility`) around
     * whether a download is actually in flight.
     */
    private fun modelProgressBar(d: Float): ProgressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        isIndeterminate = false; max = 100; progress = 0
        progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#26262C"))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (6 * d).toInt())
            .apply { topMargin = (8 * d).toInt() }
    }

    /**
     * item6-x2 — every model deletion (the coverflow tile's own button, its
     * whole-card tap having been redirected to details instead — see
     * [buildModelTile] — and the manual "Downloadable On-device Model"
     * section's own "Delete model" button) now goes through this one
     * confirmation, matching the care [confirmAndDownload] already takes on
     * the way IN: the file can be up to ~2 GB the user paid mobile data to
     * fetch, so a stray tap must never delete it silently.
     */
    private fun confirmDeleteModel(name: String, sizeLabel: String, onConfirm: () -> Unit) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Delete $name?")
            .setMessage("You'll need to download it again ($sizeLabel) to use on-device AI.")
            .setPositiveButton("Delete") { _, _ -> onConfirm() }
            .setNegativeButton("Cancel", null)
            .show()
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
        // item6-e — live download percentage as a bar, not text alone.
        val progressBar = modelProgressBar(d).apply { visibility = if (downloading) View.VISIBLE else View.GONE }
        card.addView(progressBar)
        card.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 0, 1f)
        })

        lateinit var actionBtn: TextView

        // item6-f — EVERY input re-derived FRESH, never the [downloading]/
        // [active]/[blockedByOtherDownload] vals this function captured at
        // BUILD time — see this function's own class-doc correction for why
        // that staleness is exactly what let a second tap enqueue a second
        // DownloadManager job into the same .part file.
        fun refreshTile() {
            val nowDownloading = isDownloadingEntry(entry.id)
            val nowActive = isActiveEntry(entry.id)
            val nowBlocked = !nowDownloading && currentDownloadId != null
            progressBar.visibility = if (nowDownloading) View.VISIBLE else View.GONE
            val (label, bg) = when {
                nowDownloading -> "Cancel" to Color.parseColor("#3A3550")
                nowActive -> "Delete model" to RED
                !compatible -> "Why not?" to Color.parseColor("#241F3E")
                nowBlocked -> "Please wait…" to Color.parseColor("#241F3E")
                else -> "Download" to Color.parseColor("#241F3E")
            }
            actionBtn.text = label
            actionBtn.background = GradientDrawable().apply { cornerRadius = 10 * d; setColor(bg) }
        }

        // item6-x2 — the single delete affordance: the LABELLED button only,
        // always behind [confirmDeleteModel]. Shared by the button and (for
        // every non-destructive branch) the card body below.
        fun handleAction() {
            val nowDownloading = isDownloadingEntry(entry.id)
            val nowActive = isActiveEntry(entry.id)
            val nowBlocked = !nowDownloading && currentDownloadId != null
            when {
                nowDownloading -> { cancelModelDownload(entry.id, statusTv); refreshTile() }
                nowActive -> confirmDeleteModel(entry.name, ModelFitVerdict.humanBytes(entry.sizeBytes)) {
                    deleteActiveModel()
                }
                !compatible -> showIncompatibleInfoDialog(entry)
                nowBlocked -> toast("Another model is downloading — wait for it to finish, or cancel it, first.")
                else -> confirmAndDownload(entry, statusTv, progressBar) { refreshTile() }
            }
        }

        actionBtn = tileButton("", Color.TRANSPARENT, d) { handleAction() } as TextView
        card.addView(actionBtn)
        refreshTile()

        card.contentDescription = tileContentDescription(entry, verdict, compatible, active, downloading, blockedByOtherDownload)
        // item6-x2 — the WHOLE card is still tappable, but an ACTIVE (already
        // downloaded) model now opens details instead of deleting —
        // destructive actions live on the labelled button alone. Every other
        // branch re-derives fresh state via [handleAction] exactly like the
        // button does (same staleness fix).
        card.setOnClickListener {
            if (isActiveEntry(entry.id)) showActiveModelInfoDialog(entry) else handleAction()
        }
        return card
    }

    /** item6-x2 — the active tile's whole-card tap: information only, never
     *  destructive. Deleting stays on [confirmDeleteModel] behind the
     *  labelled "Delete model" button alone. */
    private fun showActiveModelInfoDialog(entry: ModelCatalogue.Entry) {
        val metaBits = listOfNotNull(entry.params, entry.quant).joinToString(" · ")
        android.app.AlertDialog.Builder(this)
            .setTitle(entry.name)
            .setMessage(
                "This is your active on-device model.\n\n" +
                "Size: ${ModelFitVerdict.humanBytes(entry.sizeBytes)}" +
                (if (metaBits.isNotBlank()) " · $metaBits" else "") + "\n" +
                (entry.license?.let { "License: $it\n" } ?: "") +
                (entry.note.takeIf { it.isNotBlank() }?.let { "Note: $it" } ?: "")
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun confirmAndDownload(
        entry: ModelCatalogue.Entry, statusTv: TextView, progressBar: ProgressBar? = null, onStart: (() -> Unit)? = null
    ) {
        // item6-f — defense in depth: [buildModelTile]'s own callers already
        // re-check this fresh before ever reaching here, but a direct call
        // (or a future one) must not be able to enqueue a second job into
        // the same .part file just because it skipped that check.
        if (currentDownloadId != null) {
            toast("Another model is downloading — wait for it to finish, or cancel it, first.")
            return
        }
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
                downloadModel(entry.downloadUrl, entry.format, statusTv, progressBar) {
                    prefs.edit()
                        .putBoolean("localmodel_enabled", true)
                        .putString("localmodel_catalogue_id", entry.id)
                        .apply()
                    toast("${entry.name} downloaded and set as your local model.")
                }
                onStart?.invoke()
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
            orientation = LinearLayout.VERTICAL; setPadding(0, (8*d).toInt(), 0, (4*d).toInt()); tag = OPTION_TAG
        }
        wrap.addView(TextView(this).apply {
            text = label.uppercase(); textSize = 12f; setTextColor(SUB)
            letterSpacing = 0.06f; setTypeface(null, Typeface.BOLD)
        })
        wrap.addView(EditText(this).apply {
            setText(if (key in SecretPrefs.KEYS) SecretPrefs.get(prefs, key) else prefs.getString(key, "") ?: "")
            hint = hintText
            setTextColor(FG); setHintTextColor(Color.parseColor("#555566")); textSize = 15f
            setBackgroundColor(CARD)
            setPadding((12*d).toInt(), (12*d).toInt(), (12*d).toInt(), (12*d).toInt())
            inputType = if (secret)
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            addTextChangedListener(simpleWatcher {
                if (key in SecretPrefs.KEYS) SecretPrefs.put(prefs, key, it.trim()) else prefs.edit().putString(key, it.trim()).apply()
                notifyChanged()
            })
        })
        return wrap
    }

    /** A small showcase card that reacts to the page: it gets a rotation "nudge"
     *  proportional to scroll delta while it's on screen, then settles into a
     *  slow, perpetual idle spin once scrolling stops. Purely decorative, so the
     *  idle animation (and the scroll listener driving it) is torn down the
     *  moment the card is detached — leaving Advanced, or navigating back to it
     *  and rebuilding a fresh card, never leaves a stray animator or an orphaned
     *  ScrollView listener running in the background. */
    private fun spinShowcaseCard(d: Float): View {
        val icon = ImageView(this).apply {
            val id = resources.getIdentifier("ic_advanced", "drawable", packageName)
            if (id != 0) setImageResource(id)
            setColorFilter(ACCENT)
            layoutParams = LinearLayout.LayoutParams((26*d).toInt(), (26*d).toInt())
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // No card background/stroke here on purpose — this reads as a plain
            // inline note (icon + text), not another boxed card competing with the
            // real content below it (see R50's "fewer boxes in Advanced" pass).
            setPadding(0, (4*d).toInt(), 0, (4*d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10*d).toInt() }
            addView(icon)
            addView(TextView(this@SettingsActivity).apply {
                text = "Clackpad never really stops working for you."
                textSize = 14f; setTextColor(SUB)
                setPadding((14*d).toInt(), 0, 0, 0)
            })
        }

        val idleMs = 16000L
        val nudgeDegPerPx = 0.5f
        var idleSpin: android.animation.ObjectAnimator? = null
        fun startIdle() {
            idleSpin?.cancel()
            // Anchored at the CURRENT rotation (post-nudge), so handing control
            // back from a scroll-nudge to the idle loop never visually snaps.
            idleSpin = android.animation.ObjectAnimator.ofFloat(
                icon, View.ROTATION, icon.rotation, icon.rotation + 360f
            ).apply {
                duration = idleMs
                interpolator = android.view.animation.LinearInterpolator()
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.RESTART
                start()
            }
        }
        fun stopIdle() { idleSpin?.cancel(); idleSpin = null }

        val settleHandler = android.os.Handler(android.os.Looper.getMainLooper())
        var settleRunnable: Runnable? = null
        // Shares the settings list's one real scroll listener via scrollListeners
        // (see onCreate) rather than calling setOnScrollChangeListener directly,
        // which would silently replace preview auto-hide's own subscription.
        var scrollSub: ((Int, Int) -> Unit)? = null
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                startIdle()
                val sub: (Int, Int) -> Unit = { scrollY, oldScrollY ->
                    val dy = scrollY - oldScrollY
                    if (dy != 0) {
                        stopIdle()
                        icon.rotation += dy * nudgeDegPerPx
                        settleRunnable?.let { settleHandler.removeCallbacks(it) }
                        settleRunnable = Runnable { startIdle() }
                        settleHandler.postDelayed(settleRunnable!!, 260)
                    }
                }
                scrollSub = sub
                scrollListeners.add(sub)
            }
            override fun onViewDetachedFromWindow(v: View) {
                stopIdle()
                settleRunnable?.let { settleHandler.removeCallbacks(it) }
                scrollSub?.let { scrollListeners.remove(it) }
                scrollSub = null
            }
        })
        return card
    }

    // ── Privacy: per-app rules (P2.4) ──────────────────────────────────────────
    // Rules are stored/queried via AppPrivacyRules (AppPrivacyRules.kt). This
    // screen is just CRUD over that store; enforcement lives in
    // HorizKeebService — computePrivateMode() calls isForceIncognitoApp(),
    // and isNeverLearnField() (item5-x1) calls isNeverLearnApp() for the
    // separate learning gate (NOT folded into privateMode — see that
    // function's own kdoc for why). Until item5-x1, isNeverLearnApp() had
    // ZERO callers despite this comment claiming otherwise — a comment
    // asserting a privacy gate that doesn't exist is how a gate stays missing.
    private fun buildPrivacy(d: Float) {

        // P2.2 — clip-history retention. Enforcement lives in HorizKeebService's
        // purgeExpiredClips() (SharedPreferences "clip_expiry", read by both
        // buildConfigJson() and KbConfig.buildPreviewJson() for consistency with
        // every other [CFG] key, though JS itself doesn't act on it).
        add(carSelect(getString(R.string.s_clipboard_history), "clip_expiry", "24h", listOf(
            Opt("off", getString(R.string.s_keep_until_cleared), seg = getString(R.string.s_keep)),
            Opt("1h", getString(R.string.s_1_hour), seg = getString(R.string.s_1h)),
            Opt("24h", getString(R.string.s_24_hours), seg = getString(R.string.s_24h)),
            Opt("7d", getString(R.string.s_7_days), seg = getString(R.string.s_7d))
        ), d))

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
        add(carSelect(getString(R.string.s_text_recovery), "recovery_window", "off", listOf(
            Opt("off", getString(R.string.s_off), seg = getString(R.string.s_off), danger = true),
            Opt("60s", getString(R.string.s_1_minute), seg = getString(R.string.s_1_min)),
            Opt("5m", getString(R.string.s_5_minutes), seg = getString(R.string.s_5_min))
        ), d, info = "Keeps your last 5 deleted typed texts in memory only, hidden until tapped, and clears them when the keyboard restarts. Password and incognito fields are never captured."))

        buildAnalyticsPrivacy(d)

        add(sectionHeader(getString(R.string.s_curated_presets), d))
        add(actionButton(getString(R.string.s_check_for_known_sensitive_apps), d) { checkCuratedPresets() })

        add(sectionHeader(getString(R.string.s_per_app_rules), d,
            "Never learn: nothing you type in that app is added to your vernacular. Incognito also blocks clipboard capture, AI context and voice dictation there."))
        add(actionButton(getString(R.string.s_add_app_rule), d) { showAppPickerDialog { pkg, label ->
            AppPrivacyRules.addOrUpdateRule(this, AppPrivacyRule(pkg, neverLearn = true, forceIncognito = true))
            toast("Added a rule for $label."); showSection("privacy")
        } })
        val rules = AppPrivacyRules.loadRules(this).sortedBy { it.packageName }
        if (rules.isEmpty()) {
            add(hint(getString(R.string.s_no_per_app_rules_yet), d))
        } else {
            add(sectionHeader("${rules.size} rule${if (rules.size == 1) "" else "s"}", d))
            rules.forEach { add(privacyRuleRow(it, d)) }
        }

        buildNetworkActivity(d)
    }

    /**
     * Analytics & Trends' switches, where the other privacy choices live. All OFF until the user turns them on (here, or from
     * the explanation on Analytics' first visit). They are stored in `clackpad_analytics`, not in `clackpad_prefs`, so they
     * are not part of a config export and not restored from a backup (docs/ANALYTICS.md).
     */
    private fun buildAnalyticsPrivacy(d: Float) {
        add(sectionHeader(getString(R.string.s_analytics_trends), d,
            "Off by default; counts typing speed, words and apps on this phone only, never in private or password fields. Nothing is backed up or sent unless you press Export."))
        fun toggle(label: String, get: () -> Boolean, set: (Boolean) -> Unit, enabled: () -> Boolean = { true }): View {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (56*d).toInt(); setPadding(0, (6*d).toInt(), 0, (6*d).toInt())
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply { text = label; textSize = 16f; setTextColor(FG) })
                        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = (10*d).toInt() })
            row.addView(android.widget.Switch(this).apply {
                isChecked = get(); isEnabled = enabled(); contentDescription = label
                minimumHeight = (48*d).toInt(); minimumWidth = (48*d).toInt()
                setOnCheckedChangeListener { _, on -> set(on); showSection("privacy") }
            })
            return row
        }
        addOpt(toggle(getString(R.string.s_count_my_typing),
            { AnalyticsSettings.isOn(this) }, { AnalyticsSettings.setOn(this, it) }))
        addOpt(toggle(getString(R.string.s_remember_which_words),
            { prefs0().getBoolean(AnalyticsSettings.KEY_WORDS, false) }, { AnalyticsSettings.setWordLevel(this, it) }, { AnalyticsSettings.isOn(this) }))
        addOpt(toggle(getString(R.string.s_use_my_frequent_words),
            { prefs0().getBoolean(AnalyticsSettings.KEY_USE_WORDS, false) }, { AnalyticsSettings.setUseWords(this, it) }, { AnalyticsSettings.wordLevel(this) }))
        add(actionButton(getString(R.string.s_open_analytics_trends), d) { startActivity(Intent(this, AnalyticsActivity::class.java)) })
        add(linkAction(getString(R.string.s_delete_all_analytics_data), d) {
            android.app.AlertDialog.Builder(this).setTitle("Delete all analytics data?")
                .setMessage("Everything analytics has counted is removed from this phone. Collection stays on or off as you set it.")
                .setPositiveButton("Delete") { _, _ -> AnalyticsSettings.deleteAll(this); toast("Analytics data deleted."); showSection("privacy") }
                .setNegativeButton("Cancel", null).show()
        })
    }

    private fun prefs0() = AnalyticsSettings.prefs(this)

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
        add(sectionHeader(getString(R.string.s_network_activity), d))

        if (!BuildConfig.CLACKPAD_DEBUG_METRICS) {
            add(hint(getString(R.string.s_not_recorded_in_release_builds), d))
        }

        val events = NetworkAudit.readPersisted(this).sortedByDescending { it.atMs }
        val byoEvents = events.filter { it.site == "RemoteAi.chat" }
        val modelSites = setOf("SettingsActivity.downloadModel", "AiEngine.downloadFeature", "InkRecognizer.modelDownload")
        val modelEvents = events.filter { it.site in modelSites }

        add(sectionHeader(getString(R.string.s_bring_your_own_ai2), d))
        val lastByo = byoEvents.firstOrNull()
        if (lastByo == null) {
            add(hint(getString(R.string.s_no_byo_ai_requests_logged), d))
        } else {
            add(networkEventRow(lastByo, d))
            if (byoEvents.size > 1) add(hint("+ ${byoEvents.size - 1} earlier request${if (byoEvents.size - 1 == 1) "" else "s"} in the log.", d))
        }

        add(sectionHeader(getString(R.string.s_model_downloads), d))
        if (modelEvents.isEmpty()) {
            add(hint(getString(R.string.s_no_model_downloads_logged), d))
        } else {
            modelEvents.take(20).forEach { add(networkEventRow(it, d)) }
        }

        add(sectionHeader(getString(R.string.s_gifs), d))

        add(actionButton(getString(R.string.s_clear_log), d) {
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
        offTv = cell(getString(R.string.s_off)); onTv = cell(getString(R.string.state_on))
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
        if (rows.isEmpty()) listHolder.addView(hint(getString(R.string.s_no_launchable_apps_found), d))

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

    private val APP_PROFILE_PALETTE = listOf(
        "#8E7BFF", "#5AA0FF", "#36C58F", "#FF7AB6", "#FFA43D",
        "#FF5C5C", "#39FF14", "#F9A825", "#4A154B", "#5865F2")

    /** Parse the "pkgSubstring=#RRGGBB" per-line app_profiles string into pairs,
     *  same format buildConfigJson()/buildPreviewJson() already read — this is
     *  just a friendlier editor over the same storage, not a new format. */
    private fun parseAppProfiles(): MutableList<Pair<String, String>> =
        (prefs.getString("app_profiles", "") ?: "").split("\n")
            .map { it.trim() }.filter { it.isNotEmpty() && it.contains("=") }
            .map { val i = it.indexOf("="); it.substring(0, i).trim() to it.substring(i + 1).trim() }
            .toMutableList()

    private fun saveAppProfiles(list: List<Pair<String, String>>) {
        prefs.edit().putString("app_profiles", list.joinToString("\n") { "${it.first}=${it.second}" }).apply()
        notifyChanged()
    }

    /** A row of colour-swatch circles the user taps to pick one — the same
     *  finish carSelect's picker swatches use, just as a standalone dialog
     *  since a per-tile colour needs its own popup rather than a settings row. */
    private fun showColorSwatchDialog(current: String, onPick: (String) -> Unit) {
        val d = density
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (16 * d).toInt(), (20 * d).toInt(), (8 * d).toInt())
        }
        var row: LinearLayout? = null
        val sz = (44 * d).toInt()
        APP_PROFILE_PALETTE.forEachIndexed { i, hex ->
            if (i % 5 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                grid.addView(row)
            }
            val sel = hex.equals(current, ignoreCase = true)
            row!!.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    setMargins((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(hex))
                    if (sel) setStroke((3 * d).toInt(), Color.WHITE)
                }
                isClickable = true
                setOnClickListener { onPick(hex) }
            })
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Accent colour")
            .setView(grid)
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** App Profiles as a tile grid: one tile per rule (app icon if resolvable,
     *  else a coloured initial avatar, the app's label/substring, and a colour
     *  dot that opens the swatch picker), plus a trailing "+" tile that opens
     *  the same app picker the macro app-rule flow already uses. Storage stays
     *  the plain "substring=#RRGGBB" text format — this is a friendlier editor
     *  over it, not a new pref. */
    private fun buildAppProfileTiles(d: Float): View {
        val apps by lazy { launchableApps() }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var rebuild: () -> Unit
        val tileSide = (72 * d).toInt()

        fun tile(pkg: String, hex: String): View {
            val match = apps.firstOrNull { it.first.contains(pkg, ignoreCase = true) || pkg.contains(it.first, ignoreCase = true) }
            val label = match?.second ?: pkg
            val color = try { Color.parseColor(hex) } catch (e: Exception) { ACCENT }
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            }
            val stack = android.widget.FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(tileSide, tileSide)
            }
            stack.addView(if (match?.third != null) {
                ImageView(this).apply {
                    setImageDrawable(match.third)
                    background = GradientDrawable().apply { cornerRadius = 14 * d; setColor(Color.parseColor("#161620")) }
                    setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
                }
            } else {
                TextView(this).apply {
                    text = (label.firstOrNull()?.uppercase() ?: "?")
                    gravity = Gravity.CENTER; textSize = 22f; setTextColor(Color.WHITE)
                    background = GradientDrawable().apply { cornerRadius = 14 * d; setColor(color) }
                }
            }, android.widget.FrameLayout.LayoutParams(tileSide, tileSide))
            val dot = View(this).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams((18 * d).toInt(), (18 * d).toInt(), Gravity.BOTTOM or Gravity.END)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color); setStroke((2 * d).toInt(), Color.parseColor("#0A0A0F")) }
                isClickable = true
                setOnClickListener {
                    showColorSwatchDialog(hex) { newHex ->
                        val list = parseAppProfiles()
                        val i = list.indexOfFirst { it.first == pkg }
                        if (i >= 0) list[i] = pkg to newHex
                        saveAppProfiles(list); rebuild()
                    }
                }
            }
            stack.addView(dot)
            val removeDot = TextView(this).apply {
                text = "✕"; textSize = 10f; setTextColor(SUB)
                layoutParams = android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
                setPadding((4 * d).toInt(), (2 * d).toInt(), (4 * d).toInt(), (2 * d).toInt())
                isClickable = true
                setOnClickListener {
                    val list = parseAppProfiles(); list.removeAll { it.first == pkg }
                    saveAppProfiles(list); rebuild()
                }
            }
            stack.addView(removeDot)
            wrap.addView(stack)
            wrap.addView(TextView(this).apply {
                text = label; textSize = 11f; gravity = Gravity.CENTER; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(FG)
                setPadding(0, (4 * d).toInt(), 0, 0)
            })
            return wrap
        }

        fun addTile(): View {
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
                isClickable = true
                setOnClickListener {
                    showAppPickerDialog { pkg, _ ->
                        val list = parseAppProfiles()
                        if (list.none { it.first == pkg }) {
                            val nextColor = APP_PROFILE_PALETTE[list.size % APP_PROFILE_PALETTE.size]
                            list.add(pkg to nextColor)
                            saveAppProfiles(list); rebuild()
                        }
                    }
                }
            }
            wrap.addView(TextView(this).apply {
                text = "+"; textSize = 26f; gravity = Gravity.CENTER; setTextColor(SUB)
                layoutParams = LinearLayout.LayoutParams(tileSide, tileSide)
                background = GradientDrawable().apply {
                    cornerRadius = 14 * d; setColor(Color.parseColor("#00000000"))
                    setStroke((2 * d).toInt(), Color.parseColor("#33313E"))
                }
            })
            wrap.addView(TextView(this).apply {
                text = "Add app"; textSize = 11f; gravity = Gravity.CENTER; setTextColor(SUB)
                setPadding(0, (4 * d).toInt(), 0, 0)
            })
            return wrap
        }

        rebuild = {
            col.removeAllViews()
            // One combined list — every rule tile, then the trailing "+" tile —
            // chunked into fixed-size rows. Tiles carry weight=1f so a short
            // last row just stretches evenly instead of needing filler spacers.
            val tiles = parseAppProfiles().map { (pkg, hex) -> tile(pkg, hex) } + addTile()
            val perRow = 4
            tiles.chunked(perRow).forEach { rowTiles ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                rowTiles.forEach { row.addView(it) }
                col.addView(row)
            }
        }
        rebuild()
        return col
    }

    private fun buildAdvanced(d: Float) {
        add(spinShowcaseCard(d))

        add(boolCar(getString(R.string.s_keep_keyboard_open), "perpetual_on", false, d))
        add(boolCar(getString(R.string.s_collapse_keyboard_preview), "preview_collapsed", false, d) {
            setPreviewCollapsed(prefs.getBoolean("preview_collapsed", false))
        })
        add(boolCar(getString(R.string.s_auto_hide_preview_while_scrolling), "preview_autohide", false, d))
        add(boolCar(getString(R.string.s_show_live_preview), "preview_enabled", true, d) {
            recreate()
        })

        add(sectionHeader(getString(R.string.s_wordbook_review), d))
        add(carSelect(getString(R.string.s_new_words_per_day), Wordbook.KEY_NEW_LIMIT, Wordbook.DEFAULT_NEW_LIMIT.toString(), listOf(
            Opt("5","5", seg = "5"),
            Opt("10","10", seg = "10"),
            Opt("20","20", seg = "20"),
            Opt("40","40", seg = "40"),
            Opt("0",getString(R.string.s_no_limit), seg = "∞")
        ), d))
        add(carSelect(getString(R.string.s_reviews_per_day), Wordbook.KEY_REVIEW_LIMIT, Wordbook.DEFAULT_REVIEW_LIMIT.toString(), listOf(
            Opt("50","50", seg = "50"),
            Opt("100","100", seg = "100"),
            Opt("200","200", seg = "200"),
            Opt("500","500", seg = "500"),
            Opt("0",getString(R.string.s_no_limit), seg = "∞")
        ), d))
        add(linkAction(getString(R.string.s_open_review), d) {
            startActivity(Intent(this, ReviewActivity::class.java))
        })

        // item1-a: the Dictionary landing's ambient word field. Four states
        // -- "off" is required here, not optional: a full-screen animated
        // backdrop on a resident screen needs a battery/taste escape hatch,
        // and there was previously no way to turn this effect off at all.
        // R5-6: default flipped from "matrix" to "drift" -- sparse individual
        // floating words, not vertical falling columns -- to match
        // KbConfig.dictLandingFx's own new default (see that file); this
        // literal is only this screen's fallback for an unset pref, so it
        // must agree with KbConfig or Settings would show "Matrix" selected
        // on a fresh install that's actually running "Drift".
        add(carSelect(getString(R.string.s_dictionary_landing_effect), "dict_landing_fx", "drift", listOf(
            Opt("matrix", getString(R.string.s_matrix), seg = getString(R.string.s_mtx)),
            Opt("matrix_green", "Matrix (green)", seg = "Grn"),
            Opt("drift", getString(R.string.s_drift), seg = getString(R.string.s_drf)),
            Opt("off", getString(R.string.s_off), seg = getString(R.string.s_off)),
        ), d))

        add(sectionHeader(getString(R.string.s_backup_restore), d))
        add(linkAction(getString(R.string.s_save_configuration_to_file), d) { exportConfig() })
        add(linkAction(getString(R.string.s_load_configuration_from_file), d) { importConfigPick() })

        add(sectionHeader(getString(R.string.s_version_history), d))
        val h1 = prefs.getString("cfg_hist_1", null)
        val h2 = prefs.getString("cfg_hist_2", null)
        if (h1 != null) add(linkAction(getString(R.string.s_restore_version_from, relTime(prefs.getLong("cfg_hist_1_ts", 0L))), d) { confirmRestoreHistory(1) })
        if (h2 != null) add(linkAction(getString(R.string.s_restore_version_from, relTime(prefs.getLong("cfg_hist_2_ts", 0L))), d) { confirmRestoreHistory(2) })
        if (h1 == null && h2 == null) add(hint(getString(R.string.s_no_prior_versions_yet), d))
        add(actionButton(getString(R.string.s_restore_defaults), d) { confirmRestoreDefaults() })

        add(sectionHeader(getString(R.string.s_play), d))
        add(linkAction(getString(R.string.s_clackpad_culture_typing_game), d) {
            startActivity(Intent(this, GameActivity::class.java))
        })
        add(linkAction(getString(R.string.s_plain_typing_speed_test), d) {
            startActivity(Intent(this, TypingGameActivity::class.java))
        })

        add(sectionHeader(getString(R.string.s_keyboard_engine), d))
        add(boolCar(getString(R.string.s_native_keyboard), "native_keyboard", KbConfig.nativeKeyboardWanted(prefs), d))
        add(latencyStatsRow(d))

        add(sectionHeader(getString(R.string.s_troubleshooting), d))
        add(boolCar(getString(R.string.s_use_simple_keyboard), "force_fallback_keyboard", false, d))
        // The healthCard() at the top of this section covers "something's off
        // right now"; this covers "what's crashed before" — every report
        // CrashRecovery has ever captured, not just whatever's still pending.
        add(linkAction(getString(R.string.s_view_crash_history), d) {
            startActivity(Intent(this, CrashHistoryActivity::class.java))
        })
        // FIX-CRASHES F1 verify — debug-only. Makes keyboard.html's buildLandPort()
        // throw on purpose, so the landscape-vanish failure this work package fixes
        // can actually be reproduced on a device instead of only reasoned about.
        // Gated on BuildConfig.CLACKPAD_DEBUG_METRICS (hardcoded false for release)
        // so this row can never appear in a shipped build, and buildConfigJson()
        // gates the pref it writes on the same constant.
        if (BuildConfig.CLACKPAD_DEBUG_METRICS) {
            add(boolCar("DEBUG: break landscape keyboard", "debug_fault_landport", false, d))
        }

        buildProSection(d)
    }

    /** Native port of the reference flip-card: front is the logo edge-to-edge with
     *  a slow "breathing" highlight; a tap flips to a back face listing the perks.
     *  Android has no backface-visibility, so a single rotated view would show its
     *  content mirrored past 90° — this uses two stacked sibling views instead,
     *  swapping which one is VISIBLE at the exact halfway point of a two-stage
     *  rotationY animation, with cameraDistance set for a real perspective feel. */
    private fun proFlipCard(d: Float, pro: Boolean, perks: List<Pair<String, Boolean>>): View {
        // Square, not a wide banner — the logo art is square and CENTER_CROP into
        // a wide rectangle was cropping most of it away on the sides.
        val cardH = (300*d).toInt()
        val corner = 20*d
        val container = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(cardH, cardH).apply {
                topMargin = (10*d).toInt(); gravity = Gravity.CENTER_HORIZONTAL
            }
            cameraDistance = 16000f * d
        }
        val front = android.widget.FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = corner; setColor(Color.BLACK) }
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val logoId = resources.getIdentifier("clackpad_logo", "drawable", packageName)
        if (logoId != 0) front.addView(ImageView(this).apply {
            setImageResource(logoId); scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        })
        // Slow "breathing" highlight over the logo, matching the reference card.
        val highlight = View(this).apply {
            background = GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = cardH * 0.62f
                colors = intArrayOf(0x80FFFFFF.toInt(), 0x1AFFFFFF.toInt(), 0x00FFFFFF)
            }
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            alpha = 0.5f
        }
        front.addView(highlight)
        android.animation.ObjectAnimator.ofFloat(highlight, View.ALPHA, 0.5f, 1f, 0.5f).apply {
            duration = 3600; repeatCount = android.animation.ValueAnimator.INFINITE; start()
        }

        val back = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = corner
                colors = intArrayOf(0xFF241F45.toInt(), 0xFF15131F.toInt())
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                setStroke((1*d).toInt(), ACCENT)
            }
            setPadding((24*d).toInt(), (24*d).toInt(), (24*d).toInt(), (24*d).toInt())
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            visibility = View.GONE
        }
        back.addView(TextView(this).apply {
            text = if (pro) "Clackpad Pro unlocked" else "Clackpad Pro"
            textSize = 19f; setTextColor(FG); setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
        })
        perks.forEach { (p, soon) ->
            back.addView(TextView(this).apply {
                // A "coming soon" perk stays SUB-coloured even once Pro is
                // unlocked — the other bullets brighten to FG to read as "yours
                // now", and this one is honestly not yours yet.
                text = if (soon) "*  $p  — coming soon" else "*  $p"
                textSize = 13f; setTextColor(if (pro && !soon) FG else SUB)
                gravity = Gravity.CENTER; setPadding(0, (7*d).toInt(), 0, 0)
            })
        }
        container.addView(front); container.addView(back)
        front.cameraDistance = 16000f * d; back.cameraDistance = 16000f * d

        var showingFront = true
        var animating = false
        container.setOnClickListener {
            if (animating) return@setOnClickListener
            animating = true
            val leaving = if (showingFront) front else back
            val entering = if (showingFront) back else front
            android.animation.ObjectAnimator.ofFloat(leaving, View.ROTATION_Y, 0f, 90f).apply {
                duration = 190
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        leaving.visibility = View.GONE
                        entering.rotationY = -90f
                        entering.visibility = View.VISIBLE
                        android.animation.ObjectAnimator.ofFloat(entering, View.ROTATION_Y, -90f, 0f).apply {
                            duration = 190
                            addListener(object : android.animation.AnimatorListenerAdapter() {
                                override fun onAnimationEnd(a2: android.animation.Animator) { animating = false }
                            })
                            start()
                        }
                    }
                })
                start()
            }
            showingFront = !showingFront
        }
        // Nothing about a flat, static image hints that it's tappable, so demo the
        // flip once automatically shortly after the card appears — flip to the back,
        // hold long enough to read a perk or two, then flip back — instead of leaving
        // the interaction a secret only discovered by accident.
        container.postDelayed({ if (showingFront && !animating) container.performClick() }, 900)
        container.postDelayed({ if (!showingFront && !animating) container.performClick() }, 900 + 380 + 1600)
        return container
    }

    /** Clackpad Pro - one-time unlock. Lists perks; shows Unlock (with live price)
     *  or an "unlocked" state, plus Restore. The whole keyboard stays free. */
    private fun buildProSection(d: Float) {
        add(sectionHeader(getString(R.string.s_clackpad_pro), d))
        val pro = prefs.getBoolean("pro_unlocked", false)
        add(hint(getString(R.string.s_clackpad_is_free_forever_pro_is_a), d))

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
        add(proFlipCard(d, pro, perks))

        if (pro) {
            add(hint(getString(R.string.s_thank_you_for_supporting_clackpad), d))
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
            add(actionButton(getString(R.string.s_pro_unlock_coming_soon_on_this_sto), d) {}.apply {
                isEnabled = false
                alpha = 0.5f
            })
            add(hint(getString(R.string.s_this_build_doesn_t_include_play_bi), d))
            return
        }

        val price = billing?.priceText ?: "$4.99"
        add(actionButton("Unlock Clackpad Pro ($price, one-time)", d) {
            val ok = billing?.launchPurchase(this) ?: false
            if (!ok) toast("Pro will be purchasable once the app is live on Play. Hang tight!")
        })
        add(stepLink(getString(R.string.s_restore_purchase), "", d).apply {
            text = "Restore purchase"
            setOnClickListener { billing?.queryOwned(); toast("Checking your purchases…") }
        })
    }

    private fun buildAbout(d: Float) {
        // The hero, the house card and everything after the language picker live in
        // AboutSection (asystemofcells branding; see docs/BRANDING.md).
        add(AboutSection.hero(this, d, getString(R.string.about_version, appVersion(), BuildConfig.VERSION_CODE)))

        add(sectionHeader(getString(R.string.s_interface_language), d))
        // Language names stay in their own language (so a wrong pick is always readable). The pick is stored and
        // applied by AppLocale (LocaleManager on Android 13+, a wrapped base context below), then the screen is
        // recreated so the whole of Settings is re-read in the new language at once.
        add(carSelect(null, AppLocale.KEY, "", listOf(
            Opt("", getString(R.string.s_system), icon = "ic_language", seg = getString(R.string.s_auto)),
            Opt("en", "English", icon = "ic_language", seg = "En"),
            Opt("hi", "हिन्दी", icon = "ic_language", seg = "Hi"),
            Opt("es", "Español", icon = "ic_language", seg = "Es"),
            Opt("de", "Deutsch", icon = "ic_language", seg = "De")
        ), d, onPick = { v ->
            AppLocale.set(this, v)
            // 13+: the system recreates the foreground activity on a locale change; below that, we do.
            keepSectionOnRecreate = true
            if (!AppLocale.platformHandlesLocale) recreate()
        }))

        AboutSection.body(this, contentHolder) { sectionHeader(it, d) }
    }

    private fun appVersion(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName ?: "" }.getOrDefault("")

    // ════════════════════════════════════════════════════════════════════════
    //  CONTROL IDIOMS
    // ════════════════════════════════════════════════════════════════════════

    /** Logo keycap mark, centred. */
    private fun logoMark(d: Float, big: Boolean): View {
        val sz = if (big) 84 else 44
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (if (big) 16 else 6).times(d).toInt(), 0, 0)
        }
        // The REAL full-colour Clackpad mark (glossy black keycap, white asterisk,
        // silver base), same asset as the launcher/store icon. Never the monochrome
        // vector: that rendered as a bare white asterisk ("wrong/white logo").
        val logoId = resources.getIdentifier("clackpad_logo", "drawable", packageName)
            .takeIf { it != 0 } ?: resources.getIdentifier("ic_launcher_foreground", "mipmap", packageName)
        if (logoId != 0) {
            box.addView(ImageView(this).apply {
                setImageResource(logoId)
                layoutParams = LinearLayout.LayoutParams((sz*d).toInt(), (sz*d).toInt())
            })
        }
        return box
    }

    private data class Opt(
        val value: String, val label: String,
        val icon: String? = null, val swatch: Int? = null, val seg: String? = null,
        val danger: Boolean = false, val badge: String? = null   // e.g. "2x" to signal a double-tap gesture
    )

    /**
     * Car-button exclusive select (per the mockups): a flat dark bar of physical
     * segments split by tall metallic dividers. The chosen segment's glyph lights
     * up bright white - or red for a destructive “Off” - and its name shows
     * beneath. No highlight box. Writes [key] as a String pref unless [onPick] is
     * supplied (then the caller persists the derived value).
     */
    private fun carSelect(
        sectionTitle: String?, key: String, def: String, options: List<Opt>,
        d: Float, caseInsensitive: Boolean = false,
        picker: Boolean = false, luminous: Boolean = false,
        // When true, [key] is a Boolean pref ("true"/"false" option values map to
        // putBoolean/getBoolean) instead of a String pref — lets an existing boolCar
        // toggle upgrade to this icon car-button look without migrating its stored type.
        boolKey: Boolean = false,
        // Only meaningful with a [sectionTitle]: the (i) hangs off that title's row (see [sectionHeader]).
        info: String? = null,
        onPick: ((String) -> Unit)? = null
    ): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = OPTION_TAG }
        when {
            sectionTitle != null && info != null -> wrap.addView(sectionHeader(sectionTitle, d, info))
            sectionTitle != null -> wrap.addView(sectionHeader(sectionTitle, d))
        }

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
        // Colour choices render as REAL keyboard crops (the rows & rails tile idiom):
        // exact renders for fixed options, a base render + live-tinted overlay for
        // free-colour families, so every option previews true-to-life. Rows without
        // a render family fall back to the Hyle swatch chips.
        val isColourRow = options.any { it.swatch != null }
        if (isColourRow) {
            val fam = snapFamily(key)
            val rowView: View = if (fam != null)
                snapTileRow(key, def, options, fam.first, fam.second, d, caseInsensitive, picker, labelBelow, onPick)
            else
                colourSwatchRow(key, def, options, d, caseInsensitive, picker, luminous, labelBelow, onPick)
            wrap.addView(rowView,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (8*d).toInt() })
            wrap.addView(labelBelow)
            wrap.addView(spacer(d, 10))
            return wrap
        }
        // The SAME seated metallic pill as every other car-button. On colour rows
        // the area flanking the pill is filled with the neighbouring colours (not
        // dark) so the colour butts straight up to the pill - no grey/dark strip.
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
        val nameLabels = ArrayList<TextView>()   // transient labels flashed on press-hold (B1)
        options.forEachIndexed { i, opt ->
            if (i > 0) container.addView(divider(options[i-1].swatch, opt.swatch))
            val seg = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                minimumHeight = (80*d).toInt(); isClickable = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setPadding((4*d).toInt(), (12*d).toInt(), (4*d).toInt(), (12*d).toInt())
            }
            // Hidden name label under icon options (icons alone can be ambiguous). It is
            // INVISIBLE (reserves space, no layout jump) and flashed on press-hold below.
            fun ghostNameLbl() = TextView(this).apply {
                text = opt.label; textSize = 9.5f; setTextColor(SUB)
                gravity = Gravity.CENTER; maxLines = 1
                setPadding(0, (3*d).toInt(), 0, 0)
                visibility = View.INVISIBLE
            }
            // A twin of the flash label goes ABOVE the icon too (never made visible,
            // never flashed) purely so its reserved height balances the real one below.
            // Without this, the icon+label block centres as a whole and the icon itself
            // reads as pushed above true-centre — the "car" buttons look vertically
            // misaligned even though the row is honestly centring its full content.
            if (opt.icon != null) seg.addView(ghostNameLbl())
            when {
                opt.icon != null && opt.seg != null -> {
                    // Icon + its always-visible short code (languages): one shared
                    // glyph can't tell locales apart the way a flag would, so the
                    // code stays on screen instead of only flashing on press-hold
                    // like icon-only options do.
                    seg.addView(iconView(opt.icon, 22, SUB, d).apply {
                        (layoutParams as LinearLayout.LayoutParams).bottomMargin = (5*d).toInt()
                    })
                    seg.addView(TextView(this).apply {
                        text = opt.seg.uppercase(); textSize = 11.5f
                        letterSpacing = 0.08f; setTypeface(typeface, Typeface.BOLD)
                        setTextColor(SUB); gravity = Gravity.CENTER
                    })
                }
                opt.icon != null -> {
                    val iv = iconView(opt.icon, 38, SUB, d)
                    seg.addView(if (opt.badge != null) badgedIcon(iv, opt.badge, d) else iv)
                }
                opt.swatch != null -> { /* whole segment is filled with the colour in restyle() */ }
                // Only used where an icon truly can't convey it (ctrl/alt): render
                // in refined SMALL CAPS, true to the car-button style.
                else -> seg.addView(TextView(this).apply {
                    text = (opt.seg ?: opt.label).uppercase(); textSize = 13f
                    letterSpacing = 0.10f; setTypeface(typeface, Typeface.BOLD)
                    setTextColor(SUB); gravity = Gravity.CENTER
                })
            }
            if (opt.icon != null) {
                val nameLbl = ghostNameLbl()
                seg.addView(nameLbl); nameLabels.add(nameLbl)
            }
            container.addView(seg)
            segViews.add(Triple(opt.value, seg, opt.danger))
        }
        // Press-and-hold anywhere on the option row briefly flashes every option's
        // name, so icon-only choices are identifiable without committing to one.
        fun flashNames() {
            for (lbl in nameLabels) {
                lbl.animate().cancel()
                lbl.alpha = 0f; lbl.visibility = View.VISIBLE
                lbl.animate().alpha(1f).setDuration(120).withEndAction {
                    lbl.animate().alpha(0f).setStartDelay(1100).setDuration(320)
                        .withEndAction { lbl.visibility = View.INVISIBLE }.start()
                }.start()
            }
        }
        segViews.forEach { (_, seg, _) -> seg.setOnLongClickListener { flashNames(); true } }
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
                if (!proGate("Custom colours")) return@setOnClickListener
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
            val cur = if (boolKey) prefs.getBoolean(key, def == "true").toString()
                      else (prefs.getString(key, def) ?: def)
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
                    // Tint every direct child (icon+code combos have two: the glyph
                    // and its visible short code) so selection state reads on both.
                    for (ci in 0 until seg.childCount) {
                        when (val child = seg.getChildAt(ci)) {
                            is ImageView -> child.setColorFilter(tint)
                            is TextView -> child.setTextColor(tint)
                            // badged icon: tint the icon (child 0), leave the badge pill styled
                            is android.widget.FrameLayout -> (child.getChildAt(0) as? ImageView)?.setColorFilter(tint)
                            else -> {}
                        }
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
                if (boolKey) prefs.edit().putBoolean(key, value == "true").apply()
                else prefs.edit().putString(key, value).apply()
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

    // Tokens the function row can hold and how each renders in the editor.
    // 'gif'/'ai'/'xform'/'macro'/'sticker'/'voice'/'sign'/'pwgen'/'define' are
    // direct-jump shortcuts into those tools-panel-nav tabs (JS: e.g.
    // gifDirectBtn → panelTab='gif'; showClipboard()), the same idiom 'clip'
    // already used for Clipboard — added so every action the tools panel
    // offers (see keyboard.html's NAV_TABS) is reachable as a row tile too,
    // not just the handful that used to be hard-coded here.
    private val ROW_GLYPH = mapOf(
        "shift" to "⇧", "sym" to "?123", "emoji" to "☺", "tools" to "⋯",
        "hand" to "✋", "punct" to ".,?", "ctrl" to "ctrl", "alt" to "alt", "collapse" to "⌄",
        "gif" to "GIF", "ai" to "✦", "xform" to "Tt", "macro" to "●",
        "sticker" to "STK", "voice" to "MIC", "sign" to "SIGN", "pwgen" to "ID", "define" to "DEF", "jot" to "✎")
    private val ROW_NAME = NativeFunctionRow.NAME
    private val ROW_ALL = listOf(
        "shift", "sym", "emoji", "tools", "clip", "hand", "punct", "ctrl", "alt", "collapse",
        "gif", "ai", "xform", "macro", "sticker", "voice", "sign", "pwgen", "define", "jot",
        "pad", "blank")
    // Tokens whose ROW_GLYPH is a short word/abbreviation rather than one symbol
    // — rendered smaller so it fits the tile (see glyphView's else branch).
    private val ROW_WORDLIKE_GLYPHS = setOf(
        "sym", "punct", "ctrl", "alt", "gif", "xform", "sticker", "voice", "sign", "pwgen", "define")
    // Not persisted: purely which face of this ONE section is showing right now.
    private var rowEditorEditing = false
    // The candy/jelly-only "Keycap size" slider row; keyShapeCards toggles its
    // visibility in place when the shape changes (avoids a scroll-jumping rebuild).
    private var capSizeRow: LinearLayout? = null
    // The Fret Colour section, hidden live for fret-less styles (candy/jelly/holo/…)
    // since they draw no fret bars — an irrelevant option otherwise.
    private var fretColorRow: LinearLayout? = null
    // Re-fills the Keys & Case Colour tiles for the current key style; keyShapeCards
    // invokes it so the colour tiles swap shape in place (no section rebuild).
    private var cwTileRefresh: (() -> Unit)? = null

    /**
     * Two faces, one section. AT REST: the real trackpad row, shown as an actual
     * crop of the keyboard (not an abstract stand-in), with an Edit button.
     * EDITING: the Android quick-settings idiom - the live row up top (hold and
     * drag a tile to reorder, drag one up into the tray to remove it), and a
     * wrapping GRID below holding the WHOLE palette - every token the row can
     * hold, in-use ones included and marked as such - filling the space the key
     * rows normally occupy, exactly where you'd reach to drag one down into the
     * row. Showing only the spare tokens made the palette look like it offered
     * just "Collapse" and "Blank" on a default row; the full palette is what
     * makes this WYSIWYG. Every palette tile is the SAME glyphView the row draws,
     * so the tile you drag is the tile you get. Tap toggles a token in/out; hold
     * and drag still places it exactly. 'pad' (the trackpad/stick, 2x wide) can
     * sit anywhere, 'blank' leaves a gap and may repeat, and there's no fixed
     * count. Removing 'tools' (the ⋯ button) is confirmed first, since it is the
     * only door to the tools panel. Writes "row_items" for the keyboard to read.
     */
    private fun rowEditor(d: Float): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (!rowEditorEditing) {
            val imgId = resources.getIdentifier("trackpad_row_screengrab", "drawable", packageName)
            if (imgId != 0) wrap.addView(ImageView(this).apply {
                setImageResource(imgId)
                scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true
                background = GradientDrawable().apply {
                    cornerRadius = 14*d; setColor(Color.parseColor("#0C0B12"))
                    setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#242231"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8*d).toInt() }
            })
            wrap.addView(actionButton(getString(R.string.s_edit), d) { rowEditorEditing = true; reRenderSection() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = (10*d).toInt() })
            return wrap
        }

        val items = ((prefs.getString("row_items", null)?.takeIf { it.isNotBlank() })
            ?: KbConfig.rowItems(prefs)).split(",").map { it.trim() }.filter { it.isNotEmpty() }
            .toMutableList()

        val H = (56*d).toInt()

        fun keyBg(strong: Boolean = false) = GradientDrawable().apply {
            cornerRadius = 10*d
            colors = intArrayOf(Color.parseColor("#26262E"), Color.parseColor("#17171D"))
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            setStroke((1*d).toInt().coerceAtLeast(1),
                if (strong) ACCENT else Color.parseColor("#33313E"))
        }
        // Visual for a token's glyph face; used in both the row and the tray.
        fun glyphView(token: String): View = when (token) {
            "pad" -> android.widget.FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 10*d; setColor(Color.parseColor("#0A0910"))
                    setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#3A3550"))
                }
                addView(iconView("ic_trackpad", 22, ACCENT, d).apply {
                    layoutParams = android.widget.FrameLayout.LayoutParams(
                        (22*d).toInt(), (22*d).toInt(), Gravity.CENTER)
                })
            }
            "blank" -> View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 10*d; setColor(Color.parseColor("#100F16"))
                    setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#332F44"))
                    // a dashed look isn't available on GradientDrawable stroke here;
                    // the dim fill reads clearly as an empty gap.
                }
            }
            // Real stroke icons (same SVG paths as the live keyboard's IC.emoji/
            // IC.hand/IC.clip) on the same dark chip background the toolbar itself
            // uses, instead of a pictographic emoji character reading as a
            // placeholder/cartoon.
            "emoji", "hand", "clip" -> android.widget.FrameLayout(this).apply {
                background = keyBg()
                addView(iconView(when (token) {
                    "emoji" -> "ic_row_emoji"; "hand" -> "ic_row_hand"; else -> "ic_row_clip"
                }, 20, Color.parseColor("#C9C4E6"), d).apply {
                    layoutParams = android.widget.FrameLayout.LayoutParams(
                        (20*d).toInt(), (20*d).toInt(), Gravity.CENTER)
                })
            }
            else -> TextView(this).apply {
                text = ROW_GLYPH[token] ?: token
                // Multi-character glyphs (word-ish abbreviations, not a single
                // symbol) need the smaller size to fit the tile without clipping.
                textSize = if (token in ROW_WORDLIKE_GLYPHS) 13f else 20f
                setTextColor(Color.parseColor("#C9C4E6")); gravity = Gravity.CENTER
                background = keyBg()
            }
        }

        // The live row strip (drop target for adds / reorders).
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 14*d; setColor(Color.parseColor("#0C0B12"))
                setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#242231"))
            }
            setPadding((7*d).toInt(), (7*d).toInt(), (7*d).toInt(), (7*d).toInt())
        }
        // The spare-tiles tray: a wrapping grid filling the space the key rows
        // normally occupy (the reference for this is Android's own quick-settings
        // tile editor), not a cramped single-line scroller.
        val tray = android.widget.GridLayout(this).apply {
            columnCount = 4
            background = GradientDrawable().apply {
                cornerRadius = 14*d; setColor(Color.parseColor("#0A0910"))
                setStroke((1*d).toInt().coerceAtLeast(1), Color.parseColor("#242231"))
            }
            setPadding((10*d).toInt(), (14*d).toInt(), (10*d).toInt(), (14*d).toInt())
        }

        lateinit var rebuild: () -> Unit
        fun save() { prefs.edit().putString("row_items", items.joinToString(",")).apply(); notifyChanged() }
        fun insertIndexAt(x: Float): Int {
            for (i in 0 until strip.childCount) {
                val c = strip.getChildAt(i)
                if (x < c.left + c.width / 2f) return i
            }
            return strip.childCount
        }
        // The keyboard renders at most 4 columns on each side of the centred
        // trackpad (or up to 10 across when there's no trackpad). Reject any drop
        // that would exceed that, so the editor never lets a tile be added that
        // silently vanishes off the real row (matches buildPortrait's placeZone).
        fun placementOk(list: List<String>): Boolean {
            val padIdx = list.indexOf("pad")
            return if (padIdx < 0) list.size <= 10
            else padIdx <= 4 && (list.size - padIdx - 1) <= 4
        }
        // Tap-to-add from the palette: drop the token at the end of the row, or at
        // the first legal slot walking back from there (a full right-hand zone
        // then places it on the left of the pad instead of silently failing).
        fun addToken(type: String) {
            if (type != "blank" && items.contains(type)) return
            for (idx in items.size downTo 0) {
                val cand = items.toMutableList().apply { add(idx, type) }
                if (placementOk(cand)) { items.add(idx, type); save(); rebuild(); return }
            }
            toast("Up to 4 on each side of the trackpad")
        }
        fun dropToken(idx: Int) {
            if (idx !in items.indices) return
            val removed = items.removeAt(idx)
            // Taking the trackpad out changes the row from "up to 4 tiles on each
            // side of the pad" to one single 10-wide zone (see placementOk /
            // the keyboard's own placeZone) — a row that was comfortably full
            // either side of the pad can suddenly be well under 10 tiles wide,
            // which placeZone centres with equal dead space on both edges. Back
            // it with spares from the palette so removing the trackpad reads as
            // "the row got wider", not "half the row went missing". This only
            // fires on the trackpad's own removal — removing any tile after
            // this still just shrinks the row, same as it always has, so the
            // user can still empty it out on purpose.
            if (removed == "pad") {
                val spares = ROW_ALL.filter { it != "pad" && it != "blank" && it !in items }.iterator()
                while (items.size < 10 && spares.hasNext()) items.add(spares.next())
            }
            save(); rebuild()
        }
        /**
         * Removal, gated on the one token whose loss strands other features: 'tools'
         * (the ⋯ button) is the only entry point to the tools panel — clipboard,
         * GIFs, symbols, stickers, voice, macros, the generator, the dictionary and
         * the rest all live behind it. Warn, but let the user proceed.
         */
        fun removeToken(idx: Int) {
            val tok = items.getOrNull(idx) ?: return
            if (tok != "tools") { dropToken(idx); return }
            android.app.AlertDialog.Builder(this)
                .setTitle("Remove the ⋯ button?")
                .setMessage(
                    "⋯ is the only way into the tools panel from the keyboard — clipboard, " +
                    "GIFs, symbols, stickers, voice, macros, transforms, the password generator " +
                    "and the dictionary all open from it. Take it off the row and none of them " +
                    "are reachable until you add it back here."
                )
                .setPositiveButton("Remove anyway") { _, _ -> dropToken(idx) }
                .setNegativeButton("Keep it", null)
                .show()
        }

        strip.setOnDragListener { _, e ->
            when (e.action) {
                android.view.DragEvent.ACTION_DRAG_STARTED -> true
                android.view.DragEvent.ACTION_DROP -> {
                    val ls = e.localState as? Pair<*, *> ?: return@setOnDragListener true
                    val src = ls.first as? String ?: return@setOnDragListener true
                    var idx = insertIndexAt(e.x).coerceIn(0, items.size)
                    if (src == "add") {
                        val type = ls.second as? String ?: return@setOnDragListener true
                        if (type == "blank" || !items.contains(type)) {
                            val cand = items.toMutableList().apply { add(idx, type) }
                            if (placementOk(cand)) { items.add(idx, type); save(); rebuild() }
                            else toast("Up to 4 on each side of the trackpad")
                        }
                    } else {
                        val from = ls.second as? Int ?: return@setOnDragListener true
                        if (from in items.indices) {
                            val moved = items[from]
                            var to = idx; if (to > from) to -= 1
                            val cand = items.toMutableList().apply { removeAt(from); add(to.coerceIn(0, size), moved) }
                            if (placementOk(cand)) {
                                items.removeAt(from); items.add(to.coerceIn(0, items.size), moved); save(); rebuild()
                            } else toast("Up to 4 on each side of the trackpad")
                        }
                    }
                    true
                }
                else -> true
            }
        }
        tray.setOnDragListener { _, e ->
            when (e.action) {
                android.view.DragEvent.ACTION_DRAG_STARTED -> true
                android.view.DragEvent.ACTION_DROP -> {
                    val ls = e.localState as? Pair<*, *> ?: return@setOnDragListener true
                    if (ls.first == "row") {
                        val from = ls.second as? Int ?: return@setOnDragListener true
                        removeToken(from)   // warns first when it's the ⋯ button
                    }
                    true
                }
                else -> true
            }
        }

        rebuild = {
            strip.removeAllViews()
            items.forEachIndexed { i, tok ->
                val v = glyphView(tok).apply {
                    layoutParams = LinearLayout.LayoutParams(0, H, if (tok == "pad") 2f else 1f)
                        .apply { marginStart = (3*d).toInt(); marginEnd = (3*d).toInt() }
                    isClickable = true
                    setOnLongClickListener { view ->
                        val data = android.content.ClipData.newPlainText("row", tok)
                        @Suppress("DEPRECATION")
                        view.startDragAndDrop(data, View.DragShadowBuilder(view), Pair("row", i), 0)
                        view.alpha = 0.3f; true
                    }
                    setOnDragListener { vv, e ->
                        if (e.action == android.view.DragEvent.ACTION_DRAG_ENDED) vv.alpha = 1f
                        false   // let the parent strip handle drops
                    }
                }
                strip.addView(v)
            }
            tray.removeAllViews()
            // The WHOLE palette, always: every token the row can hold (the same set
            // the keyboard's row builder knows how to draw). Tokens already in the
            // row stay listed but read as in-use and tap to come out again; 'blank'
            // is a spacer, so it never counts as used and can be added repeatedly.
            ROW_ALL.forEachIndexed { i, type ->
                val inRow = type != "blank" && items.contains(type)
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                    layoutParams = android.widget.GridLayout.LayoutParams().apply {
                        width = 0; height = ViewGroup.LayoutParams.WRAP_CONTENT
                        columnSpec = android.widget.GridLayout.spec(i % 4, 1f)
                        rowSpec = android.widget.GridLayout.spec(i / 4)
                        setMargins((6*d).toInt(), (6*d).toInt(), (6*d).toInt(), (6*d).toInt())
                    }
                }
                // Exactly the tile the row draws for this token — icon and all — so
                // the palette is a true preview of what lands in the row.
                cell.addView(glyphView(type).apply {
                    layoutParams = LinearLayout.LayoutParams((60*d).toInt(), (52*d).toInt())
                    alpha = if (inRow) 0.35f else 1f
                })
                cell.addView(TextView(this).apply {
                    text = ROW_NAME[type] ?: type; textSize = 11f
                    setTextColor(Color.parseColor(if (inRow) "#5F5A7A" else "#9A94BE"))
                    gravity = Gravity.CENTER
                    setPadding(0, (6*d).toInt(), 0, 0)
                })
                cell.addView(TextView(this).apply {
                    text = if (inRow) "IN ROW" else ""
                    textSize = 9f; letterSpacing = 0.08f; setTypeface(null, Typeface.BOLD)
                    setTextColor(ACCENT); gravity = Gravity.CENTER
                    setPadding(0, (2*d).toInt(), 0, 0)
                })
                cell.isClickable = true
                // Tap toggles membership; hold-and-drag still places a token exactly.
                cell.setOnClickListener {
                    if (inRow) removeToken(items.indexOf(type)) else addToken(type)
                }
                if (!inRow) cell.setOnLongClickListener { view ->
                    val data = android.content.ClipData.newPlainText("add", type)
                    @Suppress("DEPRECATION")
                    view.startDragAndDrop(data, View.DragShadowBuilder(view), Pair("add", type), 0)
                    true
                }
                tray.addView(cell)
            }
        }
        rebuild()

        wrap.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = (10*d).toInt() })
        wrap.addView(tray, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = (14*d).toInt() })
        val doneBtn = actionButton(getString(R.string.s_done), d) { rowEditorEditing = false; reRenderSection() }
        wrap.addView(doneBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (12*d).toInt() })
        val resetBtn = actionButton(getString(R.string.s_reset_row_to_default), d) {
            prefs.edit().remove("row_items").remove("strip_order").apply()
            items.clear(); items.addAll(KbConfig.rowItems(prefs).split(","))
            notifyChanged(); rebuild()
        }
        wrap.addView(resetBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (8*d).toInt() })
        return wrap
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
        val kind = swKindFor(key, luminous)
        // [variant] carries the option's own value, so a row whose preview differs
        // per option (Quick-pull's fog/glow/smoke/material) can draw each one for
        // real rather than four flat dots. Colour rows ignore it.
        options.forEach { opt -> addChip(opt.value, CapSwatch(kind, d, opt.value), false) }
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
                    if (custom) {
                        // Show the picked custom colour as a real render too, with a
                        // small dropper badge so it still reads as the "any colour" chip.
                        val base = runCatching { Color.parseColor(cur) }.getOrDefault(ACCENT)
                        fr.background = null
                        fr.addView(CapSwatch(kind, d).apply { swColor = base },
                            android.widget.FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                        fr.addView(iconView("ic_dropper", 16, Color.WHITE, d),
                            android.widget.FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                                Gravity.BOTTOM or Gravity.END))
                    } else {
                        fr.background = chipBg(Color.parseColor("#1E1E26"), false)
                        fr.addView(iconView("ic_dropper", 22, SUB, d),
                            android.widget.FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                    }
                } else {
                    val col = options[i].swatch ?: SUB
                    val cap = sw.chip as? CapSwatch
                    if (cap != null) cap.swColor = col else sw.chip.background = chipBg(col, luminous)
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
                    if (!proGate("Custom colours")) return@setOnClickListener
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

    /**
     * Maps a colour pref to its pre-rendered tile family (tools/settings-tiles).
     * Second = exact (one true render per option value); false = tintable (a base
     * render + a white overlay tinted to the option's colour at runtime).
     */
    private fun snapFamily(key: String): Pair<String, Boolean>? = when (key) {
        "colorway"        -> "cw" to true
        "fret_colorway"   -> "fret" to true
        "chin_bg"         -> "chin" to true
        "primary_color"   -> "glyph" to false
        "alt_color"       -> "alt" to false
        "glide_color"     -> "trail" to false
        "glow_color"      -> "glow" to false
        "caps_color", "batt_high_color", "batt_mid_color", "batt_low_color" -> "lamp" to false
        else -> null
    }

    /**
     * Real-render option tiles in the Extra Rows & Rails idiom: 132dp square true
     * crops of the keyboard, label beneath, accent ring on the selection, and a
     * dropper tile (live-tinted to the picked colour) when [picker] is set.
     */
    private fun snapTileRow(
        key: String, def: String, options: List<Opt>, family: String, exact: Boolean,
        d: Float, caseInsensitive: Boolean, picker: Boolean,
        labelBelow: TextView, onPick: ((String) -> Unit)?
    ): View {
        val side = (132*d).toInt()
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            setPadding(0, (10*d).toInt(), 0, (4*d).toInt()) }
        val presetValues = options.map { it.value }
        fun isCustomActive(cur: String) = picker && presetValues.none {
            if (caseInsensitive) it.equals(cur, true) else it == cur
        }
        fun drawableId(name: String) = resources.getIdentifier(name, "drawable", packageName)
        /** Tint colour for a tintable option: its own colour, or the follow-target. */
        fun tintFor(value: String, swatch: Int?): Int {
            if (value.isNotEmpty()) return runCatching { Color.parseColor(value) }.getOrDefault(swatch ?: ACCENT)
            // '' = follow glow (alt/trail rows); glow itself always has a value
            return runCatching { Color.parseColor(prefs.getString("glow_color", "#8E7BFF") ?: "#8E7BFF") }
                .getOrDefault(ACCENT)
        }
        /** Fill [frame] with the option's true render (exact tile, or base+tinted overlay). */
        fun fillTile(frame: android.widget.FrameLayout, value: String, swatch: Int?, customColour: Int?) {
            frame.removeAllViews()
            val mp = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (exact) {
                val vName = if (value.isEmpty()) "default" else value
                // Case-colourway tiles exist per key style (tile_cw_<style>_<cw>) so the
                // tile shows the shape the user actually has; soft uses the plain tile.
                val styled = if (family == "cw") {
                    val st = KbConfig.keyStyle(prefs)
                    if (st != "soft") drawableId("tile_cw_${st}_$vName") else 0
                } else 0
                val id = if (styled != 0) styled else drawableId("tile_${family}_$vName")
                if (id != 0) {
                    frame.addView(ImageView(this).apply {
                        setImageResource(id); scaleType = ImageView.ScaleType.CENTER_CROP
                    }, mp)
                    return
                }
                // no render for this value (e.g. chin fret-match): flat swatch fallback
                frame.addView(View(this).apply {
                    background = GradientDrawable().apply { setColor(swatch ?: CARD); cornerRadius = 16*d }
                }, mp)
                return
            }
            val baseId = drawableId("tile_${family}_base"); val ovId = drawableId("tile_${family}_overlay")
            if (baseId == 0 || ovId == 0) {
                frame.addView(View(this).apply {
                    background = GradientDrawable().apply { setColor(swatch ?: CARD); cornerRadius = 16*d }
                }, mp)
                return
            }
            frame.addView(ImageView(this).apply {
                setImageResource(baseId); scaleType = ImageView.ScaleType.CENTER_CROP
            }, mp)
            frame.addView(ImageView(this).apply {
                setImageResource(ovId); scaleType = ImageView.ScaleType.CENTER_CROP
                colorFilter = android.graphics.PorterDuffColorFilter(
                    customColour ?: tintFor(value, swatch), android.graphics.PorterDuff.Mode.SRC_IN)
            }, mp)
        }
        data class Tile(val value: String, val frame: android.widget.FrameLayout,
                        val ring: View, val cap: TextView, val isCustom: Boolean)
        val tiles = ArrayList<Tile>()
        var restyleTiles: () -> Unit = {}   // assigned below; captured by click handlers
        fun addTile(value: String, label: String, swatch: Int?, isCustom: Boolean) {
            val outer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (12*d).toInt() }
            }
            val holder = android.widget.FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(side, side)
            }
            val frame = android.widget.FrameLayout(this).apply {
                clipToOutline = true
                background = GradientDrawable().apply { cornerRadius = 16*d; setColor(Color.parseColor("#0A0A0F")) }
            }
            val ring = View(this)
            holder.addView(frame, android.widget.FrameLayout.LayoutParams(side, side))
            holder.addView(ring, android.widget.FrameLayout.LayoutParams(side, side))
            outer.addView(holder)
            val cap = TextView(this).apply {
                text = label; textSize = 13f; setTextColor(SUB)
                gravity = Gravity.CENTER; setPadding(0, (9*d).toInt(), 0, 0)
            }
            outer.addView(cap)
            if (!isCustom) fillTile(frame, value, swatch, null)
            tiles.add(Tile(value, frame, ring, cap, isCustom))
            outer.setOnClickListener {
                if (isCustom) {
                    if (!proGate("Custom colours")) return@setOnClickListener
                    val curC = runCatching { Color.parseColor(prefs.getString(key, def) ?: def) }.getOrDefault(ACCENT)
                    ColorPickerDialog.show(this, curC) { c ->
                        prefs.edit().putString(key, String.format("#%06X", 0xFFFFFF and c)).apply()
                        onPick?.invoke(prefs.getString(key, def) ?: def)
                        restyleTiles(); notifyChanged()
                    }
                } else {
                    prefs.edit().putString(key, value).apply()
                    onPick?.invoke(value)
                    restyleTiles(); notifyChanged()
                }
            }
            rowv.addView(outer)
        }
        options.forEach { addTile(it.value, it.label, it.swatch, false) }
        if (picker) addTile("__custom__", "Custom", null, true)
        restyleTiles = {
            val cur = prefs.getString(key, def) ?: def
            val custom = isCustomActive(cur)
            tiles.forEach { t ->
                val sel = if (t.isCustom) custom
                    else if (caseInsensitive) t.value.equals(cur, true) else t.value == cur
                t.ring.background = GradientDrawable().apply {
                    cornerRadius = 16*d; setColor(Color.TRANSPARENT)
                    setStroke(((if (sel) 2.5f else 1f)*d).toInt(), if (sel) ACCENT else Color.parseColor("#2A2738"))
                }
                t.cap.setTextColor(if (sel) ACCENT else SUB)
                t.frame.alpha = if (sel || t.isCustom) 1f else 0.86f
                if (t.isCustom) {
                    // Live render of the picked colour with a dropper badge on top.
                    val colour = if (custom) runCatching { Color.parseColor(cur) }.getOrDefault(ACCENT) else null
                    if (colour != null && !exact) fillTile(t.frame, "", null, colour)
                    else {
                        t.frame.removeAllViews()
                        t.frame.addView(View(this).apply {
                            background = GradientDrawable().apply {
                                setColor(colour ?: Color.parseColor("#1E1E26")); cornerRadius = 16*d
                            }
                        }, android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    }
                    t.frame.addView(iconView("ic_dropper", 20, if (custom) Color.WHITE else SUB, d).apply {
                        layoutParams = android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM or Gravity.END
                        ).apply { bottomMargin = (8*d).toInt(); marginEnd = (8*d).toInt() }
                    })
                } else if (!exact) {
                    // Glow colour may have changed: re-tint follow-glow options live.
                    fillTile(t.frame, t.value, options.firstOrNull { it.value == t.value }?.swatch, null)
                }
            }
            labelBelow.text = if (custom) "Custom  $cur"
                else options.firstOrNull {
                    if (caseInsensitive) it.value.equals(cur, true) else it.value == cur
                }?.label ?: ""
        }
        restyleTiles()
        if (family == "cw" && exact) cwTileRefresh = {
            tiles.forEach { t ->
                if (!t.isCustom) fillTile(t.frame, t.value,
                    options.firstOrNull { it.value == t.value }?.swatch, null)
            }
        }
        scroller.addView(rowv)
        return scroller
    }

    /** The role a colour swatch plays, so its preview is a real render of what the
     *  colour actually changes on the keyboard rather than a flat tile. */
    private enum class SwKind { GLYPH, ALT, CASE, FRET, TRAIL, GLOW, QPULL, PLAIN }

    private fun swKindFor(key: String, luminous: Boolean): SwKind = when {
        luminous               -> SwKind.GLOW
        key == "primary_color" -> SwKind.GLYPH
        key == "alt_color"     -> SwKind.ALT
        key == "colorway"      -> SwKind.CASE
        key == "fret_colorway" -> SwKind.FRET
        key == "glide_color"   -> SwKind.TRAIL
        key == "glow_color"    -> SwKind.GLOW
        // Quick-pull reveal isn't a colour choice at all — each option is a
        // different veil over the keys, so it draws the veil itself.
        key == "quick_pull_fx" -> SwKind.QPULL
        else                   -> SwKind.PLAIN
    }

    /**
     * A colour swatch that draws a real crop of the keyboard showing exactly what
     * the colour drives: a lettered keycap for glyph colours, a tinted cap for the
     * case colourway, a fret bar, a glide trail, or a glow orb. WYSIWYG, so picking
     * a glyph colour shows real coloured glyphs instead of an abstract tile.
     */
    private inner class CapSwatch(
        private val kind: SwKind, private val d: Float, private val variant: String = ""
    ) : View(this@SettingsActivity) {
        var swColor: Int = Color.GRAY
            set(v) { field = v; invalidate() }
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val rf = android.graphics.RectF()

        private fun deck(c: android.graphics.Canvas, w: Float, h: Float, r: Float) {
            p.shader = null; p.style = android.graphics.Paint.Style.FILL
            p.color = 0xFF0C0C10.toInt()
            rf.set(0f, 0f, w, h); c.drawRoundRect(rf, r, r, p)
        }

        /** A metallic keycap body, optionally tinted toward [tint] (the case colour). */
        private fun cap(c: android.graphics.Canvas, l: Float, t: Float, rr: Float, bb: Float,
                        rad: Float, tint: Int?) {
            val top = if (tint != null) lighten(tint, 0.42f) else 0xFF54545E.toInt()
            val mid = tint ?: 0xFF34343C.toInt()
            val bot = if (tint != null) darken(tint, 0.42f) else 0xFF1C1C22.toInt()
            rf.set(l, t, rr, bb)
            p.style = android.graphics.Paint.Style.FILL
            p.shader = android.graphics.LinearGradient(l, t, l, bb,
                intArrayOf(top, mid, bot), null, android.graphics.Shader.TileMode.CLAMP)
            c.drawRoundRect(rf, rad, rad, p); p.shader = null
            p.color = 0x40FFFFFF                                   // top specular gloss
            rf.set(l + 2f*d, t + 2f*d, rr - 2f*d, t + (bb - t) * 0.5f)
            c.drawRoundRect(rf, rad, rad, p)
            p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 1f*d; p.color = 0x2EFFFFFF
            rf.set(l, t, rr, bb); c.drawRoundRect(rf, rad, rad, p)
            p.style = android.graphics.Paint.Style.FILL
        }

        private fun glyph(c: android.graphics.Canvas, cxp: Float, cyp: Float, sizePx: Float,
                          ch: String, col: Int) {
            p.shader = null; p.color = col; p.textSize = sizePx
            p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = android.graphics.Paint.Align.CENTER
            val fm = p.fontMetrics
            c.drawText(ch, cxp, cyp - (fm.ascent + fm.descent) / 2f, p)
        }

        override fun onDraw(c: android.graphics.Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); if (w <= 0f || h <= 0f) return
            val r = 8f * d
            when (kind) {
                SwKind.PLAIN -> {
                    p.shader = null; p.style = android.graphics.Paint.Style.FILL; p.color = swColor
                    rf.set(0f, 0f, w, h); c.drawRoundRect(rf, r, r, p)
                }
                SwKind.GLOW -> {
                    p.style = android.graphics.Paint.Style.FILL
                    p.shader = android.graphics.RadialGradient(w*0.38f, h*0.32f, w*0.66f,
                        intArrayOf(lighten(swColor, 0.55f), swColor, darken(swColor, 0.4f)),
                        floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP)
                    rf.set(0f, 0f, w, h); c.drawRoundRect(rf, r, r, p); p.shader = null
                    p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 1f*d; p.color = 0x2EFFFFFF
                    c.drawRoundRect(rf, r, r, p); p.style = android.graphics.Paint.Style.FILL
                }
                SwKind.FRET -> {
                    deck(c, w, h, r)
                    val bt = h*0.40f; val botH = h*0.60f
                    rf.set(w*0.12f, bt, w*0.88f, botH)
                    p.shader = android.graphics.LinearGradient(0f, bt, 0f, botH,
                        intArrayOf(lighten(swColor, 0.45f), swColor, darken(swColor, 0.45f)), null,
                        android.graphics.Shader.TileMode.CLAMP)
                    c.drawRoundRect(rf, (botH-bt)/2f, (botH-bt)/2f, p); p.shader = null
                }
                SwKind.TRAIL -> {
                    deck(c, w, h, r)
                    val path = android.graphics.Path().apply {
                        moveTo(w*0.16f, h*0.68f)
                        quadTo(w*0.42f, h*0.16f, w*0.60f, h*0.52f)
                        quadTo(w*0.74f, h*0.80f, w*0.86f, h*0.34f)
                    }
                    p.style = android.graphics.Paint.Style.STROKE
                    p.strokeCap = android.graphics.Paint.Cap.ROUND; p.shader = null
                    p.color = (swColor and 0x00FFFFFF) or 0x40000000; p.strokeWidth = 7f*d
                    c.drawPath(path, p)                            // soft wide glow
                    p.color = swColor; p.strokeWidth = 3f*d
                    c.drawPath(path, p)                            // bright core
                    p.style = android.graphics.Paint.Style.FILL
                }
                SwKind.CASE -> {
                    deck(c, w, h, r)
                    cap(c, w*0.14f, h*0.14f, w*0.86f, h*0.86f, r*0.8f, swColor)
                    glyph(c, w*0.5f, h*0.5f, h*0.42f, "A", 0xFFECECEC.toInt())
                }
                SwKind.ALT -> {
                    deck(c, w, h, r)
                    cap(c, w*0.14f, h*0.14f, w*0.86f, h*0.86f, r*0.8f, null)
                    glyph(c, w*0.44f, h*0.54f, h*0.40f, "A", 0xFFBEBEC6.toInt())
                    glyph(c, w*0.72f, h*0.30f, h*0.26f, "#", swColor)   // alt corner symbol
                }
                SwKind.GLYPH -> {
                    deck(c, w, h, r)
                    cap(c, w*0.14f, h*0.14f, w*0.86f, h*0.86f, r*0.8f, null)
                    glyph(c, w*0.5f, h*0.5f, h*0.46f, "A", swColor)     // the coloured glyph
                }
                // Quick-pull reveal is not a colour choice: each option is a
                // different veil dropped over the keys, so the preview draws the
                // veil itself over a real strip of keycaps. Fog mists in the key
                // colour, Glow blooms white, Smoke is Glow's dark counterpart, and
                // Material grows a hard-edged disc from the centre.
                SwKind.QPULL -> {
                    deck(c, w, h, r)
                    val capT = h*0.30f; val capB = h*0.74f
                    val gap = w*0.05f; val capW = (w*0.84f - gap*2f) / 3f
                    for (i in 0 until 3) {
                        val l = w*0.08f + i*(capW + gap)
                        cap(c, l, capT, l + capW, capB, r*0.45f, null)
                    }
                    p.shader = null; p.style = android.graphics.Paint.Style.FILL
                    val cxp = w*0.5f; val cyp = h*0.56f
                    if (variant == "material") {
                        p.color = (swColor and 0x00FFFFFF) or 0x66000000     // soft outer bleed
                        c.drawCircle(cxp, cyp, w*0.44f, p)
                        p.color = swColor                                    // the disc itself
                        c.drawCircle(cxp, cyp, w*0.31f, p)
                    } else {
                        val rgb: Int = when (variant) {
                            "glow"  -> 0x00FFFFFF                 // always white
                            "smoke" -> 0x00000000                 // black haze
                            else    -> swColor and 0x00FFFFFF     // fog: the key colour
                        }
                        // Fog spreads wide and thin; glow/smoke bloom tighter and denser.
                        val aIn: Int  = if (variant == "fog") 0xA0000000.toInt() else 0xEE000000.toInt()
                        val aMid: Int = if (variant == "fog") 0x5A000000 else 0x82000000.toInt()
                        val spread: Float = if (variant == "fog") w*0.86f else w*0.62f
                        p.shader = android.graphics.RadialGradient(cxp, cyp, spread,
                            intArrayOf(rgb or aIn, rgb or aMid, rgb),
                            floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP)
                        rf.set(0f, 0f, w, h); c.drawRoundRect(rf, r, r, p); p.shader = null
                    }
                    p.style = android.graphics.Paint.Style.FILL
                }
            }
        }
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
                    if (!proGate("Custom colours")) return@orbSlot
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
        // Jellybean / Blocky are parked for now (revisiting later); Candy and
        // Jelly are the fresh colourway-aware tilted-cap builds.
        // Their keycap_*.png snapshots were deleted in DEBLOAT D2 (665,693 B of
        // art no code path could reach: this list is the ONLY source of the
        // `key` that keycap_$key is built from, and KbConfig.KEY_STYLES clamps a
        // stored jellybean/blocky back to soft). Un-parking either shape means
        // re-rendering its snapshot with tools/keycap-snapshot; without one the
        // getIdentifier below returns 0 and the drawn keyCluster() stands in.
        val shapes = listOf(
            "soft" to "Soft", "sharp" to "Sharp", "angled" to "Angled",
            "candy" to "Candy", "jelly" to "Jelly", "holo" to "Holo", "stone" to "Stone",
            // R8-10 — chalk/slate/katli have no keycap_*.png snapshot (no tools/
            // keycap-snapshot render exists for them yet), so every tile below falls
            // through to the procedural keyCluster()/keycapPreview() fallback.
            "chalk" to "Chalk", "slate" to "Slate", "katli" to "Katli")
        var cur = prefs.getString("key_style", "soft") ?: "soft"
        // Reset any parked shape so it can't override the colourway on the live keys.
        if (shapes.none { it.first == cur }) { cur = "soft"; prefs.edit().putString("key_style", "soft").apply() }
        val tile = (132*d).toInt()   // match the colourway/fret tile size (snapTileRow's `side`)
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
                // DEBLOAT D3: these snapshots are 1283x1235 nodpi PNGs and seven of
                // them are on screen at once. decodeBounded() caps each decode at the
                // tile's own pixel size; it returns null (and we fall back to the
                // unbounded path) rather than ever leaving the tile empty.
                val snapBmp = decodeBounded(snapId, tile)
                if (snapBmp != null) setImageBitmap(snapBmp) else setImageResource(snapId)
                // the snapshot already carries the keyboard's dark deck, so fill the
                // whole tile with it (CENTER_CROP) - reads as a real keyboard crop.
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
                // Show the cap-size slider only for the sculpted candy/jelly caps.
                capSizeRow?.visibility = if (key == "candy" || key == "jelly") View.VISIBLE else View.GONE
                // Hide the Fret Colour section for fret-less styles (candy/jelly/holo/…).
                fretColorRow?.visibility = if (key in KbConfig.NO_FRET_STYLES) View.GONE else View.VISIBLE
                // Swap the colour tiles below to renders of the newly picked shape.
                cwTileRefresh?.invoke()
            }
            rowv.addView(outer)
        }
        restyleTiles()   // set the initial selection ring (foreground overlay)
        scroller.addView(rowv)
        return scroller
    }

    /** One named look: a full bundle of prefs applied together in one tap. */
    private data class QuickTheme(
        val id: String, val label: String, val blurb: String,
        val swatch: Int, val keyStyle: String, val apply: () -> Unit, val matches: () -> Boolean
    )

    private val ROW_DEFAULT = "shift,sym,emoji,tools,pad,clip,punct,ctrl,alt"

    private fun quickThemePresets(): List<QuickTheme> {
        // A preset writes the FULL set of look-defining prefs so it's deterministic
        // no matter what the user had before (cursor kind, chin, trackpad trim all
        // get set, not just colours). cursor='pad' is the optical trackpad, 'orb' a
        // trackball. chinBg ""=match board, or a raw colour. ring=trackpad/ball trim.
        fun bundle(cw: String, style: String, fret: String, row: String, effect: String,
                   cursor: String = "pad", chinBg: String = "", ring: String = "",
                   tbLively: Boolean = false) {
            prefs.edit()
                .putString("colorway", cw).putString("key_style", style)
                .putString("fret_colorway", fret).putString("chin_bg", chinBg)
                .putString("row_items", row).putString("port_cursor", cursor)
                .putString("cursor_ring", ring)
                // Clear any stale custom trackball tint so the preset's own colour
                // (lively hue-shift, or the default violet) always shows through.
                .putString("cursor_color", "")
                .putBoolean("trackball_lively", tbLively)
                .putString("primary_effect", effect).putString("alt_effect", effect)
                .apply()
        }
        // Match on the discriminating props (colour + shape + fret + cursor + effect);
        // enough to light the right tile without over-fitting every field.
        fun matches(cw: String, style: String, fret: String, effect: String, cursor: String = "pad",
                    tbLively: Boolean = false) =
            (prefs.getString("colorway", "black") ?: "black") == cw &&
            (prefs.getString("key_style", "soft") ?: "soft") == style &&
            (prefs.getString("fret_colorway", "silver") ?: "silver") == fret &&
            (prefs.getString("port_cursor", "pad") ?: "pad") == cursor &&
            prefs.getBoolean("trackball_lively", false) == tbLively &&
            (prefs.getString("primary_effect", "none") ?: "none") == effect
        return listOf(
            // Everything black, no key shapes (holo), no frets (holo hides them).
            QuickTheme("ortho", "Ortho", "All black, no shapes or frets",
                0xFF0E0E0E.toInt(), "holo",
                { bundle("black", "holo", "silver", ROW_DEFAULT, "none") },
                { matches("black", "holo", "silver", "none") }),
            // Silver frets, black keys, soft caps, optical trackpad.
            QuickTheme("classic", "Classic", "Silver frets, black keys, trackpad",
                0xFF1A1A1A.toInt(), "soft",
                { bundle("black", "soft", "silver", ROW_DEFAULT, "none") },
                { matches("black", "soft", "silver", "none") }),
            // Palm-style (candy) caps, TRACKBALL instead of the pad, all-white, shifting hue.
            QuickTheme("playful", "Playful", "Palm keys, trackball, shifting colours",
                0xFFE8E8EC.toInt(), "candy",
                { bundle("silver", "candy", "silver", ROW_DEFAULT, "shift", cursor = "orb", tbLively = true) },
                { matches("silver", "candy", "silver", "shift", cursor = "orb", tbLively = true) }),
            // Red keys, black frets, red chin, black (default) trackpad, angled caps.
            QuickTheme("fast", "Fast", "Red keys, black frets, red chin, angled",
                0xFFC0392B.toInt(), "angled",
                { bundle("red", "angled", "black", ROW_DEFAULT, "none", chinBg = "#8f1f14") },
                { matches("red", "angled", "black", "none") }),
            // Grey case, curve (jelly) caps, black trackpad with a silver trim ring.
            QuickTheme("vintage", "Vintage", "Grey, curve keys, silver-trim trackpad",
                0xFF7A7A7A.toInt(), "jelly",
                { bundle("grey", "jelly", "silver", ROW_DEFAULT, "none", ring = "#c8c8cc") },
                { matches("grey", "jelly", "silver", "none") })
        )
    }

    /** Named looks, each a full bundle (colours, key shape, rows, effects)
     *  applied in one tap. Tiles show the theme's dominant colour behind a mini
     *  keycap rendered in its actual shape; the docked live preview below shows
     *  the true result the instant you tap. */
    private fun quickThemeTiles(d: Float): View {
        val side = (132*d).toInt()
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            setPadding(0, (10*d).toInt(), 0, (4*d).toInt()) }
        data class Tile(val theme: QuickTheme, val frame: android.widget.FrameLayout, val cap: TextView)
        val tiles = ArrayList<Tile>()
        var restyleTiles: () -> Unit = {}
        quickThemePresets().forEach { theme ->
            val outer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (12*d).toInt() }
            }
            val frame = android.widget.FrameLayout(this).apply {
                clipToOutline = true
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(lighten(theme.swatch, 0.16f), theme.swatch, darken(theme.swatch, 0.30f))).apply {
                    cornerRadius = 16*d
                }
                layoutParams = LinearLayout.LayoutParams(side, side)
            }
            // Real render of the theme (a true keyboard crop, same idiom as the
            // colourway/fret tiles). Falls back to the drawn keycap hint if the
            // snapshot asset is missing.
            val snapId = resources.getIdentifier("tile_theme_${theme.id}", "drawable", packageName)
            if (snapId != 0) {
                frame.addView(ImageView(this).apply {
                    setImageResource(snapId); scaleType = ImageView.ScaleType.CENTER_CROP
                }, android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            } else if (theme.keyStyle == "holo") {
                frame.addView(TextView(this).apply {
                    text = "Aa"; textSize = 20f; setTextColor(Color.WHITE)
                    setTypeface(null, Typeface.BOLD)
                }, android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            } else {
                val capPx = (46*d).toInt()
                frame.addView(View(this).apply {
                    background = keycapPreview(theme.keyStyle, capPx, d)
                }, android.widget.FrameLayout.LayoutParams(capPx, capPx, Gravity.CENTER))
                frame.addView(TextView(this).apply {
                    text = "Aa"; textSize = 14f; setTextColor(Color.WHITE)
                    setTypeface(null, Typeface.BOLD)
                }, android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            }
            outer.addView(frame)
            val cap = TextView(this).apply {
                text = theme.label; textSize = 13f
                gravity = Gravity.CENTER; setPadding(0, (9*d).toInt(), 0, 0)
            }
            outer.addView(cap)
            tiles.add(Tile(theme, frame, cap))
            outer.setOnClickListener {
                theme.apply()
                restyleTiles(); forcePreviewRefresh()
            }
            rowv.addView(outer)
        }
        restyleTiles = {
            tiles.forEach { t ->
                val sel = t.theme.matches()
                t.frame.foreground = GradientDrawable().apply {
                    cornerRadius = 16*d; setColor(Color.TRANSPARENT)
                    setStroke(((if (sel) 2.5f else 1f)*d).toInt(), if (sel) ACCENT else Color.parseColor("#2A2738"))
                }
                t.cap.setTextColor(if (sel) ACCENT else SUB)
            }
        }
        restyleTiles()
        scroller.addView(rowv)
        return scroller
    }

    /** A clustered 2×2 of mini keycaps (Q W / A S) rendered in [shape]. */
    private fun keyCluster(shape: String, sel: Boolean, d: Float): View {
        val keyW = (30*d).toInt(); val keyH = (28*d).toInt(); val gap = (4*d).toInt()
        val letters = listOf(listOf("Q", "W"), listOf("A", "S"))
        // R8-10: chalk/katli are the light-board systems (KbConfig.LIGHT_BOARD_STYLES)
        // — their swatch is light, so the glyph needs a dark ink regardless of `sel`
        // (the generic near-white text is settings-CHROME contrast, unrelated to the
        // keycap swatch's own surface colour).
        val lightBoard = shape in KbConfig.LIGHT_BOARD_STYLES
        fun key(ch: String): View {
            val fr = android.widget.FrameLayout(this).apply {
                background = keycapPreview(shape, keyH, d)
                layoutParams = LinearLayout.LayoutParams(keyW, keyH).apply { rightMargin = gap }
                // katli (diamond lattice) has no dedicated geometry yet — tilt this
                // preview 45 degrees as a cheap visual hint of the rotated-square grid
                // rather than reusing the plain rounded-rect any other unbuilt style gets.
                if (shape == "katli") rotation = 45f
            }
            fr.addView(TextView(this).apply {
                text = ch; textSize = 12f
                setTextColor(if (lightBoard) Color.parseColor("#393B38") else if (sel) FG else Color.parseColor("#D8D8E0"))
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
            "jelly"     -> hPx * 0.44f        // domed, arced cap (quick-theme tile has no PNG)
            "jellybean" -> hPx * 0.40f        // domed rounded-rect
            "soft"      -> hPx * 0.26f
            "angled"    -> hPx * 0.16f
            "blocky"    -> hPx * 0.09f        // near-square
            "sharp"     -> hPx * 0.06f        // crisp corners
            "chalk"     -> hPx * 0.08f        // `.tallkey{border-radius:5px}` — small, near-sharp
            "slate"     -> hPx * 0.14f        // `.gridkey{border-radius:9px}` — the "black deck" grid
            "katli"     -> hPx * 0.06f        // near-sharp square, rotated 45deg by keyCluster()
            else        -> hPx * 0.26f
        }
        // Blocky is matte/flat; candy is glossiest; others mid. R8-10: chalk is the
        // light-board system (KbConfig.LIGHT_BOARD_STYLES) — `.tallkey{background:
        // linear-gradient(100deg,#f8f6ef,#e9e7e0)}` — everything else here stays dark.
        val body = when (shape) {
            "blocky" -> intArrayOf(0xFF3A3A40.toInt(), 0xFF2A2A30.toInt(), 0xFF1D1D22.toInt())
            "chalk"  -> intArrayOf(0xFFF8F6EF.toInt(), 0xFFEFEDE6.toInt(), 0xFFE9E7E0.toInt())
            "slate"  -> intArrayOf(0xFF313331.toInt(), 0xFF272925.toInt(), 0xFF222422.toInt()) // .gridkey
            else     -> intArrayOf(0xFF52525C.toInt(), 0xFF34343C.toInt(), 0xFF1C1C22.toInt())
        }
        val stroke = if (shape == "chalk") 0xFFC9C8C1.toInt() else 0x2EFFFFFF
        val base = GradientDrawable(GradientDrawable.Orientation.TL_BR, body).apply {
            cornerRadius = r; setStroke((1*d).toInt(), stroke)
        }
        // top specular gloss - bigger/wetter for candy, faint for blocky/chalk (a flat slab).
        val glossTop = when (shape) {
            "candy" -> 0xCCFFFFFF.toInt(); "jellybean" -> 0x99FFFFFF.toInt()
            "blocky", "chalk" -> 0x22FFFFFF.toInt()
            else -> 0x60FFFFFF.toInt()
        }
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
        // No ring/border at all - the bare sphere reads cleaner.
    }

    /** Inline boolean rendered as a compact On/Off car button. */
    private fun boolCar(
        label: String, key: String, def: Boolean, d: Float, info: String? = null,
        onChange: (() -> Unit)? = null
    ): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            setPadding(0, (10*d).toInt(), 0, 0); tag = OPTION_TAG }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        // The (i), only for the few non-obvious options, follows the label so every On/Off pill stays flush right.
        val labelTv = TextView(this).apply {
            text = label; textSize = 16f; setTextColor(FG)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        if (info == null) row.addView(labelTv)
        else row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(labelTv); addView(infoIcon(label, info, d))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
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
        offTv = cell(getString(R.string.s_off)); onTv = cell(getString(R.string.state_on))
        fun restyle() {
            val on = prefs.getBoolean(key, def)
            onTv.background = GradientDrawable().apply { cornerRadius = 9*d; setColor(if (on) ACCENT else Color.TRANSPARENT) }
            offTv.background = GradientDrawable().apply { cornerRadius = 9*d; setColor(if (!on) Color.parseColor("#3A3550") else Color.TRANSPARENT) }
            onTv.setTextColor(if (on) Color.WHITE else SUB)
            offTv.setTextColor(if (!on) FG else SUB)
        }
        onTv.setOnClickListener { prefs.edit().putBoolean(key, true).apply(); restyle(); notifyChanged(); onChange?.invoke() }
        offTv.setOnClickListener { prefs.edit().putBoolean(key, false).apply(); restyle(); notifyChanged(); onChange?.invoke() }
        restyle()
        seg.addView(offTv); seg.addView(onTv)
        row.addView(seg)
        wrap.addView(row)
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
                isClickable = true; tag = OPTION_TAG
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
        d: Float, startIcon: Int? = null, endIcon: Int? = null
    ): View {
        val steps = Math.round((max - min) / step)
        val cur = Math.round((prefs.getFloat(key, def) - min) / step).coerceIn(0, steps)
        val defP = Math.round((def - min) / step).coerceIn(0, steps)
        return sliderRow(label, steps, cur, defP, d, startIcon, endIcon) { p ->
            prefs.edit().putFloat(key, min + p * step).apply(); notifyChanged()
        }
    }

    /** `pad_corner_radius`: 0 (square) .. 100 (fully round), absent = Auto (the skin's own corner).
     *  The readout says "Auto" until the thumb moves; the Auto chip (48dp tall) removes the pref again. */
    private fun cornerRadiusSlider(d: Float): View {
        val key = "pad_corner_radius"
        val auto = getString(R.string.s_auto)
        val label = getString(R.string.s_corner_radius)
        fun curPct(): Int? = if (prefs.contains(key)) prefs.getInt(key, -1).takeIf { it in 0..100 } else null
        val row = sliderRow(label, 100, curPct() ?: 20, 20, d, valueLabel = { p -> "$p%" }) { p ->
            prefs.edit().putInt(key, p).apply(); notifyChanged()
        }
        val wrap = row as LinearLayout
        val labelRow = wrap.getChildAt(0) as LinearLayout
        val valueTv = labelRow.findViewWithTag<TextView>("sliderValue")
        val seek = findSeek(wrap)
        val chip = TextView(this).apply {
            text = auto; textSize = 13f; gravity = Gravity.CENTER; isAllCaps = false
            setTypeface(null, Typeface.BOLD)
            minimumHeight = (48*d).toInt(); minimumWidth = (48*d).toInt()
            setPadding((14*d).toInt(), 0, (14*d).toInt(), 0)
            isClickable = true; isFocusable = true
        }
        fun refresh() {
            val c = curPct()
            valueTv?.text = c?.let { "$it%" } ?: auto
            chip.setTextColor(if (c == null) ACCENT else SUB)
            chip.background = GradientDrawable().apply {
                cornerRadius = 14*d; setColor(Color.TRANSPARENT)
                setStroke((1*d).toInt().coerceAtLeast(1), if (c == null) ACCENT else HINT)
            }
            chip.contentDescription = "$auto, $label"
            seek?.contentDescription = "$label, ${c?.let { "$it%" } ?: auto}"
        }
        chip.setOnClickListener {
            prefs.edit().remove(key).apply(); notifyChanged()
            seek?.progress = 20
            refresh()
        }
        seek?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) { prefs.edit().putInt(key, p).apply(); notifyChanged(); refresh() }
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        labelRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = (10*d).toInt() })
        refresh()
        return wrap
    }

    private fun findSeek(v: View): SeekBar? = when (v) {
        is SeekBar -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findSeek(v.getChildAt(it)) }
        else -> null
    }

    /** Int slider bound to an Int pref. [unit] ("%", "ms", ...), when given, adds a
     *  live right-aligned "NN<unit>" readout to the label row that tracks the drag. */
    private fun intSlider(
        label: String, key: String, min: Int, max: Int, def: Int, d: Float,
        startIcon: Int? = null, endIcon: Int? = null, unit: String? = null
    ): View {
        val cur = (prefs.getInt(key, def) - min).coerceIn(0, max - min)
        val valueLabel: ((Int) -> String)? = if (unit != null) { p -> "${min + p}$unit" } else null
        return sliderRow(label, max - min, cur, (def - min).coerceIn(0, max - min), d, startIcon, endIcon, valueLabel) { p ->
            prefs.edit().putInt(key, min + p).apply(); notifyChanged()
        }
    }

    /**
     * A tap-recorder button: the user double-taps it, we measure the gap between
     * the two taps and store it (with a little headroom) as the double-tap window,
     * so they never have to guess a millisecond value. Re-renders the section so
     * the slider snaps to the calibrated value.
     */
    private fun dblTapCalibrator(key: String, min: Int, max: Int, def: Int, d: Float): View {
        var firstTapAt = 0L
        val btn = TextView(this).apply {
            text = "Double-tap here to set your speed"; textSize = 15f; isAllCaps = false
            gravity = Gravity.CENTER; setTextColor(FG)
            setPadding((16*d).toInt(), (14*d).toInt(), (16*d).toInt(), (14*d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 14*d; setColor(Color.parseColor("#241F45"))
                setStroke((1*d).toInt().coerceAtLeast(1), ACCENT)
            }
            isClickable = true
        }
        btn.setOnClickListener {
            val now = System.currentTimeMillis()
            val gap = now - firstTapAt
            // A valid second tap: within a generous 1.2s of the first. Otherwise this
            // click STARTS a fresh measurement (also covers the very first tap).
            if (firstTapAt != 0L && gap in 40..1200) {
                // Store a bit above the measured gap so a slightly slower tap still
                // registers next time; clamp to the slider's range.
                val window = Math.round(gap * 1.3).toInt().coerceIn(min, max)
                prefs.edit().putInt(key, window).apply()
                firstTapAt = 0L
                notifyChanged(); toast("Double-tap window set to ${window}ms")
                reRenderSection()
            } else {
                firstTapAt = now
                btn.text = "Now tap again…"
                btn.postDelayed({
                    if (firstTapAt == now) { firstTapAt = 0L; btn.text = "Double-tap here to set your speed" }
                }, 1300)
            }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8*d).toInt(), 0, 0)
            addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    /**
     * A hold-recorder button: the user presses and holds it, we measure the
     * ACTION_DOWN → ACTION_UP gap and store it as the long-press hold, so they
     * never have to guess a millisecond value. Re-renders the section so the
     * slider snaps to the calibrated value. NEW behaviour beyond keyboard.html —
     * the legacy WebView engine has no touch-timing recorder like this; it
     * exists only in native Settings.
     */
    private fun holdCalibrator(key: String, min: Int, max: Int, def: Int, d: Float): View {
        var downAt = 0L
        val idleText = "Press and hold here to set your hold"
        val btn = TextView(this).apply {
            text = idleText; textSize = 15f; isAllCaps = false
            gravity = Gravity.CENTER; setTextColor(FG)
            setPadding((16*d).toInt(), (14*d).toInt(), (16*d).toInt(), (14*d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 14*d; setColor(Color.parseColor("#241F45"))
                setStroke((1*d).toInt().coerceAtLeast(1), ACCENT)
            }
            isClickable = true
        }
        btn.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downAt = System.currentTimeMillis()
                    btn.text = "Keep holding…"
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (downAt != 0L) {
                        val held = (System.currentTimeMillis() - downAt).toInt().coerceIn(min, max)
                        prefs.edit().putInt(key, held).apply()
                        downAt = 0L
                        notifyChanged(); toast("Set to ${held} ms")
                        reRenderSection()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> { downAt = 0L; btn.text = idleText; true }
                else -> false
            }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8*d).toInt(), 0, 0)
            addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    /**
     * A slider matching the mockup: thin track, a violet vertical-pill thumb, and
     * a small tick marking the default value. [onSet] receives the 0..[max] step.
     * [valueLabel], when given, formats the current step into a right-aligned
     * "NN<unit>" readout inline in the label row that tracks every drag.
     */
    private fun sliderRow(
        label: String, max: Int, cur: Int, defProg: Int,
        d: Float, startIcon: Int? = null, endIcon: Int? = null,
        valueLabel: ((Int) -> String)? = null, onSet: (Int) -> Unit
    ): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            setPadding(0, (12*d).toInt(), 0, (2*d).toInt()); tag = OPTION_TAG }
        val labelRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        labelRow.addView(TextView(this).apply {
            text = label.uppercase(); textSize = 13f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.08f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        // Right-aligned live value readout ("60%", "400ms"), pushed to the label
        // row's end by the label's weight=1 above. Falls back to null (no view)
        // when the caller doesn't opt in a unit, so unlabelled sliders are unchanged.
        val valueTv: TextView? = valueLabel?.let { fmt ->
            TextView(this).apply {
                text = fmt(cur); textSize = 13f; setTextColor(SUB)
                setTypeface(null, Typeface.BOLD)
                tag = "sliderValue"
            }
        }
        if (valueTv != null) labelRow.addView(valueTv)
        wrap.addView(labelRow)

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
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    valueLabel?.let { valueTv?.text = it(p) }
                    if (fromUser) onSet(p)
                }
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

    private fun sectionHeaderText(title: String, d: Float): TextView =
        TextView(this).apply {
            text = title.uppercase(); textSize = 13f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.10f
            setPadding(0, (18*d).toInt(), 0, (2*d).toInt())
        }

    /** Bare title (unchanged: still a plain TextView so search-navigation's
     *  flash-to-section keeps finding it directly). */
    private fun sectionHeader(title: String, d: Float): View = sectionHeaderText(title, d)

    /** Title with a small (i) at the END of the SAME row; tapping it opens [info] in a
     *  dialog. The row keeps the col > row > title shape search-navigation's
     *  flash-to-section walks. Use sparingly: see [infoIcon] and docs/SETTINGS_HELP_AUDIT.md. */
    private fun sectionHeader(title: String, d: Float, info: String): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(sectionHeaderText(title, d), LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(infoIcon(title, info, d))
        col.addView(row)
        return col
    }

    /**
     * THE one help affordance in Settings: a small (i) with a 48dp touch target and an
     * "About <option>" content description; tapping it shows [text] in a dialog. There is no
     * always-visible or expandable help text anywhere else, and [text] must stay at two short
     * sentences. Only genuinely non-obvious options get one (about 5%): the exact list is
     * pinned by SettingsHelpGuardTest, so adding help later is a deliberate act.
     * [legal] marks the required licence notices in About, which are not help and are not
     * counted against that budget.
     */
    private fun infoIcon(about: String, text: String, d: Float, legal: Boolean = false): View =
        TextView(this).apply {
            this.text = "ⓘ"; textSize = 16f; setTextColor(SUB); gravity = Gravity.CENTER
            minimumWidth = (48*d).toInt(); minimumHeight = (48*d).toInt()
            contentDescription = getString(R.string.about_option_desc, about)
            tag = if (legal) INFO_LEGAL_TAG else INFO_TAG
            isClickable = true; isFocusable = true
            setOnClickListener {
                android.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle(about)
                    .setMessage(text)
                    .setPositiveButton(getString(R.string.got_it), null)
                    .show()
            }
        }

    // ── Colour-blind-safe theme checker (value-add) ─────────────────────────
    // "Keys & Case Colour" is a fixed preset (colorway), not a raw hex, so the
    // WCAG check runs against the same swatch hexes the picker itself shows
    // for each preset — the truest available proxy for the rendered key face.
    private val COLORWAY_SWATCH_HEX = mapOf(
        "black" to "#161616", "silver" to "#C9C9C9", "violet" to "#8E7BFF",
        "forest" to "#3F7D56", "red" to "#C0392B", "grey" to "#7A7A7A"
    )
    private fun relLuminance(hex: String): Double {
        val c = runCatching { Color.parseColor(hex) }.getOrDefault(Color.GRAY)
        fun chan(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * chan(Color.red(c)) + 0.7152 * chan(Color.green(c)) + 0.0722 * chan(Color.blue(c))
    }
    private fun contrastRatio(hexA: String, hexB: String): Double {
        val l1 = relLuminance(hexA); val l2 = relLuminance(hexB)
        val lighter = maxOf(l1, l2); val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }
    /** Live WCAG contrast readout for the current glyph colour against the
     *  current key-face preset. 3:1 is the WCAG AA threshold for large/bold
     *  text, which is the closest match to a printed keycap legend. */
    private fun contrastCheckHint(d: Float): View {
        val glyphHex = prefs.getString("primary_color", "#f2f2f2") ?: "#f2f2f2"
        val colorway = prefs.getString("colorway", "black") ?: "black"
        val faceHex = COLORWAY_SWATCH_HEX[colorway] ?: "#161616"
        val ratio = runCatching { contrastRatio(glyphHex, faceHex) }.getOrDefault(0.0)
        val pass = ratio >= 3.0
        return TextView(this).apply {
            text = (if (pass) "✓ " else "⚠ ") + "Contrast %.1f:1 against %s keys — %s".format(
                ratio, colorway, if (pass) "readable" else "hard to read, try a lighter or darker glyph colour")
            textSize = 12.5f
            setTextColor(if (pass) Color.parseColor("#54E0B0") else Color.parseColor("#FF6B6B"))
            setPadding(0, (2*d).toInt(), 0, (10*d).toInt())
        }
    }

    /** A one-line STATE/status note ("No per-app rules yet.", licence attribution lines) - never help. */
    private fun hint(msg: String, d: Float): View = TextView(this).apply {
        text = msg; textSize = 12.5f; setTextColor(HINT)
        setPadding(0, (2*d).toInt(), 0, (4*d).toInt())
    }

    /** One line of "Input latency (this session)" — reads a bucket
     *  ({"count","p50","p90","p95","max"}, all in ms) out of the
     *  "input_latency_stats" JSON pref. Absent bucket or a zero count both
     *  read as "no samples yet" rather than a misleading "p50 0 ms". [label]
     *  is padded to line the numbers up between the "Native"/"WebView" rows. */
    private fun latencyLine(label: String, stats: org.json.JSONObject?): String {
        val padded = label.padEnd(7)
        val n = stats?.optInt("count", 0) ?: 0
        if (stats == null || n <= 0) return "$padded no samples yet"
        val p50 = Math.round(stats.optDouble("p50", 0.0))
        val p95 = Math.round(stats.optDouble("p95", 0.0))
        return "$padded p50 $p50 ms · p95 $p95 ms · n=$n"
    }

    private fun latencyBody(): String {
        val root = prefs.getString("input_latency_stats", null)
            ?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
        return latencyLine("Native", root?.optJSONObject("native.commit")) + "\n" +
            latencyLine("WebView", root?.optJSONObject("webview.commit"))
    }

    /** Advanced → next to "Native keyboard": a read-only look at which path is
     *  actually faster on THIS device, so the engine toggle above isn't a
     *  guess. Purely local — [latencyBody] only ever reads prefs a keyboard
     *  process on this device already wrote; nothing here calls out anywhere. */
    private fun latencyStatsRow(d: Float): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (10*d).toInt(), 0, 0)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "Input latency (this session)"; textSize = 16f; setTextColor(FG)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        lateinit var body: TextView
        header.addView(linkAction(getString(R.string.s_reset), d) {
            // InputLatencyProbe.reset also drops the in-memory ring buffers, not
            // just these two prefs — without that, a keyboard session already
            // running would just rewrite the "cleared" prefs from its stale
            // buffers at its next periodic persist (every 25 samples).
            InputLatencyProbe.reset(prefs)
            body.text = latencyBody()
        })
        wrap.addView(header)
        body = TextView(this).apply {
            text = latencyBody(); textSize = 13f; setTextColor(SUB)
            setLineSpacing((3*d), 1f)
            setPadding(0, (2*d).toInt(), 0, 0)
            // Monospace so the "p50 12 ms · p95 20 ms" columns line up between
            // the Native/WebView rows instead of drifting with digit width.
            typeface = Typeface.MONOSPACE
        }
        wrap.addView(body)
        return wrap
    }

    private fun simpleWatcher(onChange: (String) -> Unit) = object : TextWatcher {
        override fun afterTextChanged(s: Editable?) = onChange(s?.toString() ?: "")
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    }

    /** Multi-line EditTexts sitting inside the settings screen's outer ScrollView
     *  fight it for touch events: tapping to place the caret on any line but the
     *  first can get swallowed as a scroll gesture instead, so the caret lands
     *  somewhere other than where you tapped. Disallowing the parent's intercept
     *  for the duration of the touch (not just at ACTION_DOWN) fixes it, releasing
     *  the hold once the gesture ends so the page scrolls normally again. */
    private fun fixMultilineCaret(et: EditText) {
        et.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE ->
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                else -> v.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
    }

    /** Wraps children onto additional rows instead of clipping or scrolling —
     *  just enough flow-layout to stack word chips left-to-right and wrap, with
     *  no external dependency (the app otherwise avoids pulling in a design
     *  library just for this). */
    private class FlowLayout(context: Context) : ViewGroup(context) {
        var hGap = 0
        var vGap = 0
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val maxWidth = MeasureSpec.getSize(widthSpec)
            var x = 0; var y = 0; var rowH = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                child.measure(
                    MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                val cw = child.measuredWidth; val ch = child.measuredHeight
                if (x > 0 && x + cw > maxWidth) { x = 0; y += rowH + vGap; rowH = 0 }
                x += cw + hGap
                rowH = maxOf(rowH, ch)
            }
            setMeasuredDimension(maxWidth, y + rowH)
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val maxWidth = r - l
            var x = 0; var y = 0; var rowH = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                val cw = child.measuredWidth; val ch = child.measuredHeight
                if (x > 0 && x + cw > maxWidth) { x = 0; y += rowH + vGap; rowH = 0 }
                child.layout(x, y, x + cw, y + ch)
                x += cw + hGap
                rowH = maxOf(rowH, ch)
            }
        }
    }

    /**
     * A removable-chip word field backing a CSV pref: existing words render as
     * pill chips with an inline × to delete, stacking and wrapping like the
     * recipient chips in an email "To:" field, with a trailing plain text input
     * that appends a new word on space/enter/done — or, on backspace against an
     * already-empty input, deletes the last chip (same "To:" field muscle memory).
     * Used for both manually-typed and auto-detected (never-correct) entries,
     * since both are just words in the same CSV pref underneath.
     */
    private fun tagChipField(prefKey: String, d: Float, hintText: String): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = 14*d; setColor(CARD) }
            setPadding((10*d).toInt(), (8*d).toInt(), (10*d).toInt(), (8*d).toInt())
        }
        val flow = FlowLayout(this).apply { hGap = (6*d).toInt(); vGap = (6*d).toInt() }

        fun currentWords(): MutableList<String> =
            (prefs.getString(prefKey, "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        fun persist(words: List<String>) {
            prefs.edit().putString(prefKey, words.distinct().joinToString(",")).apply()
            notifyChanged()
        }

        lateinit var input: EditText
        lateinit var rebuild: () -> Unit

        fun addChip(word: String, words: MutableList<String>) {
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply { cornerRadius = 16*d; setColor(SEG) }
                setPadding((12*d).toInt(), (6*d).toInt(), (8*d).toInt(), (6*d).toInt())
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            chip.addView(TextView(this).apply { text = word; textSize = 14f; setTextColor(FG) })
            chip.addView(TextView(this).apply {
                text = "✕"; textSize = 12f; setTextColor(SUB)
                setPadding((8*d).toInt(), 0, 0, 0)
                isClickable = true
                setOnClickListener { words.remove(word); persist(words); rebuild() }
            })
            flow.addView(chip)
        }

        fun tryCommit() {
            val raw = input.text.toString().trim().lowercase()
            if (raw.isEmpty() || !raw.matches(Regex("[a-z']{1,32}"))) { input.setText(""); return }
            val words = currentWords()
            if (raw !in words) { words.add(raw); persist(words) }
            input.setText("")
            rebuild()
        }

        input = EditText(this).apply {
            setTextColor(FG); setHintTextColor(Color.parseColor("#555566")); textSize = 14f
            setBackgroundColor(Color.TRANSPARENT)
            setPadding((6*d).toInt(), (6*d).toInt(), (6*d).toInt(), (6*d).toInt())
            minWidth = (70*d).toInt()
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, actionId, ev ->
                if (actionId == EditorInfo.IME_ACTION_DONE || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { tryCommit(); true }
                else false
            }
            setOnKeyListener { _, keyCode, ev ->
                if (keyCode == KeyEvent.KEYCODE_DEL && ev.action == KeyEvent.ACTION_DOWN && text.isEmpty()) {
                    val words = currentWords()
                    if (words.isNotEmpty()) { words.removeAt(words.size - 1); persist(words); rebuild() }
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    // Space (or a trailing comma, pasted lists) commits the word just
                    // typed, exactly like tapping "," does in an email "To:" field.
                    if (s != null && (s.endsWith(" ") || s.endsWith(","))) tryCommit()
                }
            })
        }

        rebuild = {
            flow.removeAllViews()
            val words = currentWords()
            words.forEach { addChip(it, words) }
            input.hint = if (words.isEmpty()) hintText else ""
            flow.addView(input)
        }
        rebuild()
        outer.addView(flow)
        return outer
    }

    private fun stepLink(label: String, url: String, d: Float): TextView = TextView(this).apply {
        text = "$label  ↗"; textSize = 15f; setTextColor(ACCENT)
        setPadding(0, (8*d).toInt(), 0, (10*d).toInt())
        setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    /** stepLink with its required licence notice behind the shared (i) on the SAME row. */
    private fun stepLink(label: String, url: String, d: Float, noticeMsg: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(stepLink(label, url, d), LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(infoIcon(label, noticeMsg, d, legal = true))
        return row
    }

    /** Shared "nothing here yet" illustration (the empty bowl), used wherever a
     *  personal, on-device collection (GIFs, stickers, ...) has nothing in it. */
    private fun emptyBowl(msg: String, d: Float): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (16*d).toInt(), 0, (10*d).toInt())
        }
        val imgId = resources.getIdentifier("empty_bowl", "drawable", packageName)
        if (imgId != 0) wrap.addView(ImageView(this).apply {
            setImageResource(imgId)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams((170*d).toInt(), (170*d).toInt())
                .apply { bottomMargin = (12*d).toInt() }
        })
        wrap.addView(TextView(this).apply {
            text = msg; textSize = 14f; setTextColor(SUB); gravity = Gravity.CENTER
        })
        return wrap
    }

    /** A plain text link for a secondary action — same visual weight as "Restore
     *  purchase" below the Pro button. Several full bordered-pill actionButtons
     *  stacked one after another read as a wall of boxes; reserve the pill for
     *  the one action per section that's actually a primary call-to-action. */
    private fun linkAction(label: String, d: Float, onTap: () -> Unit): View =
        TextView(this).apply {
            text = label; textSize = 15f; setTextColor(ACCENT)
            setPadding(0, (10*d).toInt(), 0, (10*d).toInt())
            isClickable = true
            setOnClickListener { onTap() }
        }


    // ════════════════════════════════════════════════════════════════════════
    //  HEALTH-RECOVERY H4b — keyboard health card
    //
    //  The owner's second complaint, in full: "After the keyboard failed to
    //  appear, going to Clackpad didn't give me the crash recovery thing - I know
    //  it's not a crash, but we should detect issues." H3 wires the crash screen,
    //  which covers throwables and OS-recorded deaths. This covers the other half
    //  — the NON-FATAL degradations, where nothing crashed, no ApplicationExitInfo
    //  record exists, and the only trace was a Log.w line no Play user can reach.
    //
    //  Non-nagging rules, implemented exactly:
    //    • It renders NOTHING at all unless the keyboard actually degraded in the
    //      last 48 hours. A user whose keyboard is fine never sees it, ever.
    //    • It is passive: no dialog, no toast, no interruption. It sits at the top
    //      of the screen the user chose to open, and it ages itself out.
    //    • Dismiss hides THAT event, not the feature.
    //    • Nothing leaves the device unless the user taps Share, which is an
    //      ACTION_SEND hand-off to an app they pick. No HTTP, ever.
    // ════════════════════════════════════════════════════════════════════════

    /**
     * The card, or null when there is nothing worth saying. Callers add the result
     * only when it is non-null.
     *
     * Every read is individually runCatching-guarded: these keys are written by
     * the IME process while this one reads them, and an imported config can leave
     * a pref of the wrong type (FIX-CRASHES F4). Neither may turn "your keyboard
     * had a problem" into "Settings won't open". Each guard logs as well as
     * degrading, so a card that silently stops appearing leaves a trace instead
     * of looking like a healthy keyboard — matching the identical reads in
     * FarewellActivity.healthSummaryOrNull.
     */
    private fun healthCard(d: Float): View? = runCatching {
        val lastMs = runCatching { prefs.getLong("kb_health_last_ms", 0L) }
            .onFailure { android.util.Log.w("Clackpad", "healthCard: kb_health_last_ms unreadable", it) }
            .getOrDefault(0L)
        val dismissedMs = runCatching { prefs.getLong("kb_health_dismissed_ms", 0L) }
            .onFailure { android.util.Log.w("Clackpad", "healthCard: kb_health_dismissed_ms unreadable", it) }
            .getOrDefault(0L)
        val reason = runCatching { prefs.getString("kb_health_last_reason", "") ?: "" }
            .onFailure { android.util.Log.w("Clackpad", "healthCard: kb_health_last_reason unreadable", it) }
            .getOrDefault("")
        // Blank for a dismissal written before this pref existed, which simply
        // falls back to the old timestamp-only behaviour rather than misfiring.
        val dismissedReason = runCatching { prefs.getString("kb_health_dismissed_reason", "") ?: "" }
            .onFailure { android.util.Log.w("Clackpad", "healthCard: kb_health_dismissed_reason unreadable", it) }
            .getOrDefault("")
        val now = System.currentTimeMillis()
        // The whole "does this ever bother a happy user?" decision, in one pure
        // function with its own unit tests — see KeyboardHealth.
        if (!KeyboardHealth.shouldShow(lastMs, dismissedMs, now, reason, dismissedReason))
            return@runCatching null
        val age = now - lastMs

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(CARD); cornerRadius = 14*d
                setStroke((1*d).toInt(), AMBER)
            }
            setPadding((16*d).toInt(), (14*d).toInt(), (16*d).toInt(), (12*d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (16*d).toInt() }
        }
        box.addView(TextView(this).apply {
            text = "Keyboard health"; textSize = 16f; setTextColor(AMBER)
            setTypeface(null, Typeface.BOLD)
        })
        box.addView(TextView(this).apply {
            text = KeyboardHealth.sentenceFor(reason); textSize = 14f; setTextColor(FG)
            setPadding(0, (6*d).toInt(), 0, 0)
        })
        box.addView(TextView(this).apply {
            text = KeyboardHealth.whenText(age) + "  \u00b7  Nothing has been sent anywhere."
            textSize = 12f; setTextColor(SUB)
            setPadding(0, (6*d).toInt(), 0, 0)
        })

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (8*d).toInt(), 0, 0)
        }
        fun chip(label: String, tint: Int, onTap: () -> Unit): View =
            TextView(this).apply {
                text = label; textSize = 14f; setTextColor(tint)
                setPadding((12*d).toInt(), (9*d).toInt(), (12*d).toInt(), (9*d).toInt())
                isClickable = true
                background = GradientDrawable().apply {
                    cornerRadius = 12*d; setColor(Color.TRANSPARENT)
                    setStroke((1*d).toInt(), tint)
                }
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { rightMargin = (8*d).toInt() }
                gravity = Gravity.CENTER
                setOnClickListener { onTap() }
            }
        row.addView(chip("Reset keyboard", ACCENT) { resetKeyboardHealth() })
        row.addView(chip("Share report", ACCENT) { shareHealthReport(reason, lastMs) })
        row.addView(chip("Dismiss", SUB) {
            // The reason goes in alongside the timestamp: without it a dismissal
            // only hid one occurrence, and a condition that keeps recurring
            // rewrites kb_health_last_ms and brings the card straight back. See
            // the RECURRING clause in KeyboardHealth.shouldShow.
            runCatching {
                prefs.edit()
                    .putLong("kb_health_dismissed_ms", lastMs)
                    .putString("kb_health_dismissed_reason", reason)
                    .apply()
            }.onFailure {
                // Never silent: a dismissal that did not persist is a card that
                // comes back, and the user is owed an explanation rather than a
                // button that looks broken. The card itself stays up (the
                // re-render below reads the prefs that did not change), which is
                // the honest outcome — nothing is hidden that was not saved.
                android.util.Log.e("Clackpad", "dismissing the health card failed", it)
                toast("Couldn't dismiss that — it may come back.")
            }
            rerenderCurrentScreen()
        })
        box.addView(row)
        box
    }.onFailure {
        android.util.Log.e("Clackpad", "healthCard failed; omitting it", it)
    }.getOrNull()

    /**
     * Undo whatever self-protection the keyboard applied, and forget the event.
     * Deliberately the only control here that CHANGES anything: the card is
     * otherwise passive.
     */
    private fun resetKeyboardHealth() {
        runCatching {
            val e = prefs.edit()
            // The lifeboat's manual latch. Cleared unconditionally: this button
            // means "give me the real keyboard back".
            e.putBoolean("force_fallback_keyboard", false)
            // Only re-enable Float if CLACKPAD turned it off (see the auto-disable
            // in HorizKeebService.populateInputView). Turning it on for someone who
            // never used it would be a setting change they did not ask for.
            if (prefs.getBoolean("float_auto_disabled", false)) {
                e.putBoolean("float_mode", true)
                e.putBoolean("float_auto_disabled", false)
            }
            // Forget the ledger, including the per-reason tallies: the label says
            // Reset, so it resets.
            prefs.all.keys.filter { it.startsWith("kb_health_") }.forEach { e.remove(it) }
            // …and tell the IME to drop its IN-MEMORY renderer-crash burst, which no
            // pref can reach from here (the counter lives in HorizKeebService, in
            // another component's memory). Without this, a keyboard sitting in the
            // lifeboat on renderer_crashed_3x would come straight back to the
            // lifeboat at the next field focus and this button would be exactly the
            // kind of lie H2 removed from the recovery banner. Deliberately NOT
            // kb_health_-prefixed so the wipe above cannot swallow it.
            // HorizKeebService.consumeKeyboardResetRequest() consumes and clears it.
            e.putLong("keyboard_reset_requested_ms", System.currentTimeMillis())
            e.apply()
            toast("Keyboard reset. Tap a text field to bring it back.")
        }.onFailure {
            android.util.Log.e("Clackpad", "resetKeyboardHealth failed", it)
            toast("Couldn't reset the keyboard.")
        }
        rerenderCurrentScreen()
    }

    /**
     * Hand the ledger to whatever app the user picks. An ACTION_SEND intent and
     * nothing else — no HTTP, no upload, no background send; this app's whole
     * promise is that it makes no network calls, and a diagnostics feature is
     * exactly where that promise would be easiest to quietly break.
     */
    private fun shareHealthReport(reason: String, lastMs: Long) {
        runCatching {
            val counts = prefs.all.keys
                .filter { it.startsWith("kb_health_count_") }
                .sorted()
                .joinToString("\n") { k ->
                    "  ${k.removePrefix("kb_health_count_")}: ${runCatching { prefs.getInt(k, 0) }.getOrDefault(0)}"
                }
            val body = buildString {
                appendLine("Clackpad keyboard health report")
                appendLine()
                appendLine(KeyboardHealth.sentenceFor(reason))
                appendLine()
                appendLine("Reason code: $reason")
                appendLine("When: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(lastMs))}")
                appendLine("Renderer crashes (last session): ${runCatching { prefs.getInt("kb_health_renderer_crashes", 0) }.getOrDefault(0)}")
                appendLine("Renderer memory kills (last session): ${runCatching { prefs.getInt("kb_health_renderer_oom", 0) }.getOrDefault(0)}")
                if (counts.isNotEmpty()) { appendLine("Totals:"); appendLine(counts) }
                appendLine()
                appendLine("Clackpad ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                appendLine("Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                appendLine("${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine()
                appendLine("Sent by hand from Clackpad Config. Nothing was collected automatically.")
            }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Clackpad keyboard health report")
                putExtra(Intent.EXTRA_TEXT, body)
                putExtra(Intent.EXTRA_EMAIL, arrayOf(SUPPORT_EMAIL))
            }
            startActivity(Intent.createChooser(send, "Share report"))
        }.onFailure {
            android.util.Log.e("Clackpad", "shareHealthReport failed", it)
            toast("No app available to share the report.")
        }
    }

    /** Redraw whichever screen is currently up, so a card action takes effect
     *  immediately instead of on the next navigation. */
    private fun rerenderCurrentScreen() {
        runCatching {
            when (val sec = currentSection) {
                null -> showHome()
                else -> showSection(sec)
            }
        }.onFailure { android.util.Log.e("Clackpad", "re-render after a health action failed", it) }
    }

    private fun actionButton(label: String, d: Float, onTap: () -> Unit): View =
        Button(this).apply {
            text = label; isAllCaps = false; setTextColor(ACCENT); textSize = 16f
            // Flat, outlined pill (no filled box, no Material drop shadow) - a solid
            // fill on every action row read as an old-fashioned, boxy button stack.
            stateListAnimator = null; elevation = 0f
            background = GradientDrawable().apply {
                cornerRadius = 14*d; setColor(Color.TRANSPARENT)
                setStroke((1.5f*d).toInt(), Color.parseColor("#4D8E7BFF"))
            }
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
    private val REQ_HAPTIC = 4808
    private val REQ_STICKER = 4809
    private val REQ_EXPORT_VERN = 4810
    private val REQ_IMPORT_VERN_MERGE = 4811
    private val REQ_THEME = 4812
    private val MAX_KEYSOUND_BYTES = 512 * 1024

    // ── Theme packs (ThemePack / ThemeRegistry / ThemeStore) ───────────────────────────────
    /** One row per theme: preview chip, name, a tick on the active one, and a delete button on imported ones. */
    private fun themePickerRow(d: Float): View {
        ThemeStore.ensureLoaded(this)
        ExtensionThemes.sync(this)
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = OPTION_TAG }
        val active = (prefs.getString(ThemeStore.ACTIVE_KEY, ThemeRegistry.DEFAULT_ID) ?: ThemeRegistry.DEFAULT_ID)
            .ifBlank { ThemeRegistry.DEFAULT_ID }
        for (e in ThemeRegistry.all()) {
            val id = e.pack.id
            val label = if (id == ThemeRegistry.DEFAULT_ID) getString(R.string.s_theme_default) else e.pack.name
            val sel = id == active
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (52*d).toInt(); isClickable = true
                setPadding((8*d).toInt(), 0, 0, 0)
                contentDescription = label
                background = GradientDrawable().apply {
                    cornerRadius = 12*d; setColor(Color.TRANSPARENT)
                    setStroke(((if (sel) 2f else 1f)*d).toInt(), if (sel) ACCENT else Color.parseColor("#2A2738"))
                }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = (6*d).toInt() }
                setOnClickListener {
                    prefs.edit().putString(ThemeStore.ACTIVE_KEY, id).apply()
                    forcePreviewRefresh(); reRenderSection()
                }
            }
            row.addView(View(this).apply {
                background = GradientDrawable().apply { cornerRadius = 8*d; setColor(e.pack.swatchColor()); setStroke((1*d).toInt(), Color.parseColor("#3A3750")) }
                layoutParams = LinearLayout.LayoutParams((32*d).toInt(), (32*d).toInt()).apply { rightMargin = (12*d).toInt() }
            })
            row.addView(TextView(this).apply {
                text = label; textSize = 15f; setTextColor(if (sel) ACCENT else FG)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (e.source == ThemeSource.IMPORTED) {
                row.addView(TextView(this).apply {
                    text = "\u2715"; textSize = 18f; setTextColor(SUB); gravity = Gravity.CENTER
                    minimumWidth = (48*d).toInt(); minimumHeight = (48*d).toInt(); isClickable = true
                    contentDescription = getString(R.string.s_delete_theme_cd, label)
                    setOnClickListener {
                        ThemeStore.of(this@SettingsActivity).uninstall(id)
                        if (id == active) prefs.edit().putString(ThemeStore.ACTIVE_KEY, ThemeRegistry.DEFAULT_ID).apply()
                        toast(getString(R.string.s_theme_deleted)); forcePreviewRefresh(); reRenderSection()
                    }
                })
            }
            wrap.addView(row)
        }
        return wrap
    }

    private fun pickTheme() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
        try { startActivityForResult(intent, REQ_THEME) }
        catch (e: Exception) { toast(getString(R.string.s_theme_picker_unavailable)) }
    }

    private fun importTheme(uri: Uri) {
        try {
            val cap = ThemeLimits.MAX_BUNDLE_BYTES + 1
            val bytes = contentResolver.openInputStream(uri)?.use { ins ->
                val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
                while (out.size() < cap) { val n = ins.read(buf, 0, minOf(buf.size, cap - out.size())); if (n < 0) break; out.write(buf, 0, n) }
                out.toByteArray()
            } ?: run { toast(getString(R.string.s_theme_import_failed, "")); return }
            val r = ThemeStore.of(this).install(bytes)
            val pack = r.pack
            if (pack == null) { toast(getString(R.string.s_theme_import_failed, r.errors.firstOrNull() ?: "")); return }
            prefs.edit().putString(ThemeStore.ACTIVE_KEY, pack.id).apply()
            toast(getString(if (r.warnings.any { it.contains("auto-corrected") }) R.string.s_theme_imported_adjusted else R.string.s_theme_imported, pack.name))
            forcePreviewRefresh(); reRenderSection()
        } catch (e: Exception) { toast(getString(R.string.s_theme_import_failed, "")) }
    }

    private fun pickChinImage() {
        if (!proGate("Your own chin image")) return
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
    private val NON_PORTABLE_PREFS = setOf("pro_unlocked") + SecretPrefs.KEYS

    /**
     * crash-oom1 — [maybeSnapshotHistory]'s own bookkeeping keys, which must
     * NEVER be embedded by [configJson]. `cfg_hist_1`/`cfg_hist_2` each hold
     * a full PRIOR [configJson] dump as a plain String preference. Before
     * this fix, [configJson] serialized `prefs.all` unscoped — so it swept
     * up its own history keys too, and every subsequent snapshot embedded
     * the last one or two snapshots inside itself as an escaped JSON
     * string. That's exponential self-inclusion: size roughly doubled on
     * every single Settings open, with no bound. On-device, `cfg_hist_1`
     * grew past ~140 MB after enough opens, and `JSONObject.toString()`
     * building the NEXT snapshot couldn't get a contiguous allocation that
     * large — `OutOfMemoryError` inside [configJson], thrown from
     * [maybeSnapshotHistory]'s call in `onCreate`, which made Settings
     * crash on every single launch attempt from then on (see the crash
     * report: `Arrays.copyOf`←`StringBuilder.append`←`JSONStringer.value`←
     * `JSONObject.writeTo`, requesting a single ~144 MB char[]).
     *
     * These are device-local rollback bookkeeping, never a portable user
     * *setting* — the same standard [NON_PORTABLE_PREFS] already applies —
     * so excluding them from export/snapshot is correct on its own terms
     * too, independent of the crash. Kept as its own set (not folded into
     * [NON_PORTABLE_PREFS]) because the two exist for different reasons:
     * that one is a security boundary enforced on import as well; this one
     * only needs to stop [configJson] embedding these two keys in what it
     * produces. [applyConfigJsonText] doesn't need a matching guard — an
     * imported/restored `cfg_hist_1` already funnels through that
     * function's generic (non-`learned_words`/`chin_stickers`/`snippets`)
     * 4096-char cap, which bounds it regardless.
     */
    private val SNAPSHOT_BOOKKEEPING_PREFS = setOf("cfg_hist_1", "cfg_hist_1_ts", "cfg_hist_2", "cfg_hist_2_ts")

    /**
     * crash-oom1 — a real [configJson] dump is at most a few hundred KB even
     * fully loaded (the bundled per-string caps: `learned_words` 131072,
     * `chin_stickers`/`snippets` 65536 each, everything else small). Anything
     * past this can only be leftover corruption from the self-inclusion bug
     * [SNAPSHOT_BOOKKEEPING_PREFS] documents — kept as a defensive ceiling
     * (not a normal limit) so a future bug of the same shape degrades into a
     * skipped history checkpoint instead of an OOM crash loop.
     */
    private val MAX_HISTORY_JSON_LEN = 1_000_000

    /**
     * [skipKeys] (item5-x3) additionally omits keys from THIS ONE export —
     * unlike [NON_PORTABLE_PREFS], which is a permanent security boundary
     * enforced on both export AND import, this is a per-export user choice
     * (e.g. "learned_words", when sharing a config file without handing
     * along your vernacular). Deliberately NOT added to [NON_PORTABLE_PREFS]
     * itself: that set is also consulted by [applyConfigJsonText], and a
     * user's OWN version-history checkpoints/imports must still be able to
     * restore their own learned words — see that val's own kdoc.
     */
    private fun configJson(skipKeys: Set<String> = emptySet()): String {
        val prefsObj = org.json.JSONObject()
        for ((k, v) in prefs.all) {
            // entitlement, this snapshot's own history bookkeeping (crash-oom1), or this export's own opt-out
            if (k in NON_PORTABLE_PREFS || k in SNAPSHOT_BOOKKEEPING_PREFS || k in skipKeys) continue
            val item = org.json.JSONObject()
            when (v) {
                is Boolean -> { item.put("t", "b"); item.put("v", v) }
                is Int     -> { item.put("t", "i"); item.put("v", v) }
                is Float   -> { if (!v.isFinite()) continue; item.put("t", "f"); item.put("v", v.toDouble()) }   // JSON has no NaN: put() would throw and the whole export with it
                is Long    -> { item.put("t", "l"); item.put("v", v) }
                is String  -> { item.put("t", "s"); item.put("v", v) }
                else -> continue
            }
            prefsObj.put(k, item)
        }
        return org.json.JSONObject().put("clackpad_config", 1).put("prefs", prefsObj).toString(2)
    }

    /** item5-x3 — asks before every export whether the learned-vernacular
     *  blob (words, phrasing, AND the `_offApps` paused-app list it leaks —
     *  see that gap's spec) should ride along. Nothing in the file names
     *  this today, and a config file is explicitly expected to be handed to
     *  someone else ([importConfigFrom]'s own comment). */
    private fun exportConfig() {
        android.app.AlertDialog.Builder(this)
            .setTitle("Export settings")
            .setMessage("Your learned vernacular (words you've typed, and which apps you typed them in) can be included. Include it?")
            .setPositiveButton("Include") { _, _ -> startExportConfig(skipVernacular = false) }
            .setNegativeButton("Leave it out") { _, _ -> startExportConfig(skipVernacular = true) }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private var pendingExportSkipsVernacular = false

    private fun startExportConfig(skipVernacular: Boolean) {
        pendingExportSkipsVernacular = skipVernacular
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

    /** item5-x3/item5-b — exports JUST the `learned_words` blob, in the same
     *  configJson()-shaped envelope so [extractLearnedWordsBlob] (and a
     *  human skimming the file) can tell it apart from a full config. */
    private fun exportVernacular() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "clackpad-vernacular.json")
        }
        try { startActivityForResult(intent, REQ_EXPORT_VERN) }
        catch (e: Exception) { toast("Couldn't open the file picker.") }
    }

    private fun importVernacularMergePick() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
        }
        try { startActivityForResult(intent, REQ_IMPORT_VERN_MERGE) }
        catch (e: Exception) { toast("Couldn't open the file picker.") }
    }

    /** Pulls the `learned_words` JSON object out of EITHER a full
     *  configJson()-shaped export (`{"prefs":{"learned_words":{"t":"s","v":…}}}`)
     *  OR a bare vernacular-only export produced by [exportVernacular] (same
     *  shape, since that's just configJson() scoped to one key) OR, as a
     *  last resort, a raw `{"_offApps":…}`-shaped blob someone hand-saved.
     *  Returns null if none of those parse. */
    private fun extractLearnedWordsBlob(text: String): org.json.JSONObject? = runCatching {
        val root = org.json.JSONObject(text)
        if (root.has("clackpad_config")) {
            val fromConfig = root.optJSONObject("prefs")?.optJSONObject("learned_words")?.optString("v")
                ?: return@runCatching null   // a real config export with nothing under learned_words
            return@runCatching org.json.JSONObject(fromConfig)
        }
        // Not configJson()-shaped: accept only if it actually looks like a
        // raw learned_words blob, so an unrelated JSON file doesn't silently
        // "merge" as zero words with a misleading success toast.
        if (root.has("_offApps") || root.has("_pairs")) root else null
    }.getOrNull()

    /** item5-b/item5-x3's MERGE import: unlike [importConfigFrom] (which
     *  REPLACES every pref, including learned_words, wholesale), this takes
     *  the MAX count per word/pair key and UNIONS `_offApps`, so restoring
     *  an old vernacular backup never discards anything learned since. Safe
     *  to import the same backup twice — counts never inflate, only ever
     *  rise to the max of the two sides. */
    private fun mergeVernacularBlob(incomingText: String) {
        val incoming = extractLearnedWordsBlob(incomingText)
        if (incoming == null) { toast("Not a Clackpad vernacular file."); return }
        val current = vernacularStore()
        for (key in incoming.keys().asSequence().toList()) {
            when (key) {
                "_offApps" -> {
                    val merged = (VernacularStore.offApps(current) + VernacularStore.offApps(incoming)).distinct()
                    current.put("_offApps", org.json.JSONArray(merged))
                }
                "_pairs" -> {
                    val curPairs = current.optJSONObject("_pairs") ?: org.json.JSONObject().also { current.put("_pairs", it) }
                    val incPairs = incoming.optJSONObject("_pairs") ?: org.json.JSONObject()
                    for (bucketKey in incPairs.keys()) {
                        val curBucket = curPairs.optJSONObject(bucketKey) ?: org.json.JSONObject().also { curPairs.put(bucketKey, it) }
                        val incBucket = incPairs.getJSONObject(bucketKey)
                        for (pairKey in incBucket.keys()) {
                            curBucket.put(pairKey, maxOf(curBucket.optInt(pairKey, 0), incBucket.optInt(pairKey, 0)))
                        }
                    }
                }
                else -> {
                    val incBucket = incoming.optJSONObject(key) ?: continue
                    val curBucket = current.optJSONObject(key) ?: org.json.JSONObject().also { current.put(key, it) }
                    for (w in incBucket.keys()) {
                        curBucket.put(w, maxOf(curBucket.optInt(w, 0), incBucket.optInt(w, 0)))
                    }
                }
            }
        }
        VernacularStore.save(prefs, current)
        notifyChanged()
        toast("Vernacular merged.")
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_EXPORT -> try {
                val skip = if (pendingExportSkipsVernacular) setOf("learned_words") else emptySet()
                contentResolver.openOutputStream(uri)?.use { it.write(configJson(skip).toByteArray()) }
                toast("Settings saved.")
            } catch (e: Exception) { toast("Save failed.") }
            REQ_IMPORT -> importConfigFrom(uri)
            REQ_EXPORT_VERN -> try {
                val payload = org.json.JSONObject().put("clackpad_config", 1)
                    .put("prefs", org.json.JSONObject().put("learned_words",
                        org.json.JSONObject().put("t", "s").put("v", vernacularStore().toString())))
                contentResolver.openOutputStream(uri)?.use { it.write(payload.toString(2).toByteArray()) }
                toast("Vernacular saved.")
            } catch (e: Exception) { toast("Save failed.") }
            REQ_IMPORT_VERN_MERGE -> try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                if (text != null) mergeVernacularBlob(text) else toast("Couldn't read that file.")
            } catch (e: Exception) { toast("Couldn't read that file.") }
            REQ_KEYSOUND -> importKeySound(uri)
            REQ_CHINIMG -> importChinImage(uri)
            REQ_GIF -> importGif(uri)
            REQ_STICKER -> importSticker(uri)
            REQ_MODEL -> importModelFile(uri)
            REQ_HAPTIC -> importHaptic(uri)
            REQ_THEME -> importTheme(uri)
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
            // Reachable from any app (exported VIEW): refuse our own private files, and never read an unbounded stream
            // into memory (a multi-GB "config" would OOM the process the keyboard lives in).
            if (IntentGuards.isOwnPrivateFile(dataDir, uri.scheme, uri.path)) { toast("Not a Clackpad config."); return }
            val text = contentResolver.openInputStream(uri)?.use { IntentGuards.readTextBounded(it) }
            if (text == null) { toast("That file is too large to be a Clackpad config."); return }
            // A standalone layers keymap (docs/KEYMAP.md, `.cpkeymap.json`): stored in its canonical form and switched on.
            KeymapModel.parse(text).takeIf { it.ok }?.let { km ->
                prefs.edit().putString("keymap_v1", km.canonical).putBoolean("keymap_on", true).apply()
                toast(getString(R.string.s_keymap_imported))
                recreate()
                return
            }
            if (!applyConfigJsonText(text)) { toast("Not a Clackpad config."); return }
            toast("Settings restored.")
            recreate()
        } catch (e: Exception) { toast("Couldn't read that config file.") }
    }

    /** Parses a configJson()-shaped string (from a file import OR a version-
     *  history slot — same format either way) and overwrites every pref it
     *  names. Returns false (no prefs touched) if the text isn't shaped right. */
    private fun applyConfigJsonText(text: String): Boolean {
        val root = org.json.JSONObject(text)
        val o = root.optJSONObject("prefs") ?: return false
        val e = prefs.edit()
        // FIX-CRASHES F4b — a config file declares its own type per key ("t"),
        // and until now that declaration was obeyed unconditionally. One
        // hand-edited or version-skewed entry ({"fret_h":{"t":"s","v":"28"}})
        // therefore wrote a String where the keyboard reads an Int, and
        // SharedPreferences.getInt then threw ClassCastException on EVERY
        // subsequent attempt to build the keyboard — permanently, because the
        // bad value is persisted. HorizKeebService's prefInt/prefFloat/… helpers
        // are the hard guarantee; this is the layer that stops the poison
        // landing in the first place, and tells the user it happened.
        //
        // The authority for a key's type is the type that key ALREADY holds on
        // this device — the same source configJson() exports from (prefs.all).
        // A hand-maintained key→type table was considered and rejected: it would
        // silently drop any key that drifted out of the table, and losing
        // settings on import is a worse outcome than the bug being fixed. Keys
        // this device has never seen are accepted as declared, because the
        // primary use of import is restoring onto a FRESH install where nothing
        // is known yet; those are covered by the read-side helpers.
        val known = runCatching { prefs.all }.getOrDefault(emptyMap())
        var wrongType = 0
        for (k in o.keys()) {
            // The actual security boundary — see NON_PORTABLE_PREFS. A config
            // file is untrusted input: it can be hand-edited, or shared by
            // someone else. Never let one write an entitlement.
            if (k in NON_PORTABLE_PREFS) continue
            val it = o.getJSONObject(k)
            val declared = it.optString("t")
            val existing = known[k]
            val actual = when (existing) {
                null       -> null
                is Boolean -> "b"
                is Int     -> "i"
                is Float   -> "f"
                is Long    -> "l"
                is String  -> "s"
                else       -> null
            }
            if (actual != null && actual != declared) {
                android.util.Log.w("Clackpad",
                    "config import: '$k' declares type '$declared' but this device stores '$actual'; skipped")
                wrongType++
                continue
            }
            when (declared) {
                "b" -> e.putBoolean(k, it.getBoolean("v"))
                "i" -> e.putInt(k, it.getInt("v"))
                "f" -> e.putFloat(k, it.getDouble("v").toFloat())
                "l" -> e.putLong(k, it.getLong("v"))
                // Imported strings are untrusted: they end up interpolated into
                // the config JSON pushed at the WebView, so strip control chars
                // and cap the length. The JSON-shaped stores keep their newlines
                // out anyway; nothing else legitimately needs them.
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
        PrefSanitizer.sanitize(prefs)   // a file can carry NaN, or a number far outside a slider's range
        if (wrongType > 0) {
            toast(if (wrongType == 1) "1 setting in this file was ignored (wrong type)."
                  else "$wrongType settings in this file were ignored (wrong type).")
        }
        return true
    }

    // ── Version history: 2 prior checkpoints + the live config (3 total) ──
    // Snapshotted once per Config session (see onCreate) rather than per
    // edit, so dragging a slider doesn't spam the history with intermediate
    // values — each entry is "how things looked the last time you opened
    // Config", which is the granularity a rollback actually needs.
    private fun maybeSnapshotHistory() {
        // crash-oom1 — self-heal a device whose cfg_hist_1/cfg_hist_2 already
        // grew huge before SNAPSHOT_BOOKKEEPING_PREFS existed (see that val's
        // own doc for how). Both are already resident in memory the moment
        // SharedPreferences loads — reading them here to check .length costs
        // no new large allocation — so drop anything past the sane ceiling
        // outright, before it's ever compared against, embedded, or offered
        // as a "Restore version from…" target again.
        var healed = false
        val heal = prefs.edit()
        for (slot in 1..2) {
            val v = prefs.getString("cfg_hist_$slot", null)
            if (v != null && v.length > MAX_HISTORY_JSON_LEN) {
                heal.remove("cfg_hist_$slot").remove("cfg_hist_${slot}_ts")
                healed = true
            }
        }
        if (healed) heal.apply()

        val current = configJson()
        // Defensive ceiling, not a normal path now that configJson() excludes
        // its own history keys — see MAX_HISTORY_JSON_LEN's own doc. Skipping
        // this checkpoint beats writing an ever-growing blob to
        // SharedPreferences (which keeps the WHOLE file resident in memory
        // for every read/write in the app, not just this one).
        if (current.length > MAX_HISTORY_JSON_LEN) return
        val last1 = prefs.getString("cfg_hist_1", null)
        if (last1 == current) return   // unchanged since the last checkpoint — don't duplicate it
        val last1Ts = prefs.getLong("cfg_hist_1_ts", 0L)
        val e = prefs.edit()
        if (last1 != null) e.putString("cfg_hist_2", last1).putLong("cfg_hist_2_ts", last1Ts)
        e.putString("cfg_hist_1", current).putLong("cfg_hist_1_ts", System.currentTimeMillis())
        e.apply()
    }

    private fun confirmRestoreHistory(slot: Int) {
        val json = prefs.getString("cfg_hist_$slot", null) ?: return
        val ts = prefs.getLong("cfg_hist_${slot}_ts", 0L)
        android.app.AlertDialog.Builder(this)
            .setTitle("Restore this version?")
            .setMessage("Replaces ALL current settings with how they were ${relTime(ts)}. This can't be undone beyond the next checkpoint.")
            .setPositiveButton("Restore") { _, _ ->
                if (applyConfigJsonText(json)) { toast("Settings restored."); recreate() }
                else toast("Couldn't read that version.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRestoreDefaults() {
        android.app.AlertDialog.Builder(this)
            .setTitle("Restore Defaults?")
            .setMessage("Resets every Clackpad setting to its default. Your current settings are kept as a version-history checkpoint first, so this specific action can be undone from Version History — but nothing further back than that.")
            .setPositiveButton("Restore Defaults") { _, _ ->
                maybeSnapshotHistory()
                prefs.edit().clear().apply()
                toast("Settings restored to defaults.")
                recreate()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Coarse relative-time label ("just now" / "3 hours ago" / "5 days ago"). */
    private fun relTime(ts: Long): String {
        if (ts <= 0L) return getString(R.string.ago_previously)
        val mins = (System.currentTimeMillis() - ts) / 60000
        return when {
            mins < 1 -> getString(R.string.ago_just_now)
            mins < 60 -> resources.getQuantityString(R.plurals.ago_minutes, mins.toInt(), mins.toInt())
            mins < 1440 -> { val h = (mins / 60).toInt(); resources.getQuantityString(R.plurals.ago_hours, h, h) }
            else -> { val days = (mins / 1440).toInt(); resources.getQuantityString(R.plurals.ago_days, days, days) }
        }
    }


    /** The bundled "Full" (~119k) dictionary, served to keyboard.html's loadFullDict().
     *  It is fetched with fetch() from a file:// page, whose origin is opaque, so the
     *  request is cross-origin and the browser enforces CORS on the reply. Without an
     *  Access-Control-Allow-Origin header the fetch REJECTS, loadFullDict()'s .catch
     *  quietly falls back to the small bootstrap list and real words like "patent"
     *  keep getting corrected into "parent". The GIF panel gets away with no header
     *  because <img> isn't CORS-gated; fetch() is. */
    private fun dictFullResponse(): android.webkit.WebResourceResponse =
        android.webkit.WebResourceResponse(
            "text/plain", "utf-8", 200, "OK",
            mapOf("Access-Control-Allow-Origin" to "*"),
            assets.open("dict_full_en.txt"))

    /** One shard of the WordNet-derived definitions/thesaurus data, keyed by the
     *  headword's first letter (assets/defs/<a-z>.txt). Sharding keeps a lookup
     *  from paying for the whole ~11 MB corpus: the keyboard fetches only the
     *  letter it needs and caches a couple of them. Same CORS header, same reason
     *  as above. Any path outside [a-z].txt is refused rather than reflected into
     *  an asset path. */
    private fun defsShardResponse(letter: String): android.webkit.WebResourceResponse {
        // A null return from shouldInterceptRequest means "go to the real network",
        // so a malformed shard path would trigger an actual DNS lookup of
        // dict.clackpad.local. Answer 404 ourselves instead. The reason phrase must
        // be non-empty — the 5-arg constructor throws on a null/blank one.
        if (letter.length != 1 || letter[0] !in 'a'..'z')
            return android.webkit.WebResourceResponse(
                "text/plain", "utf-8", 404, "Not Found",
                mapOf("Access-Control-Allow-Origin" to "*"),
                java.io.ByteArrayInputStream(ByteArray(0)))
        return android.webkit.WebResourceResponse(
            "text/plain", "utf-8", 200, "OK",
            mapOf("Access-Control-Allow-Origin" to "*"),
            assets.open("defs/$letter.txt"))
    }

    /** One file of the bundled multilingual dictionary / stroke-order data, for
     *  the live preview. Same strict whitelist as HorizKeebService's copy —
     *  anything not matching 404s here rather than returning null, because null
     *  means "go to the real network" and would turn a bad path into a genuine
     *  DNS lookup of dict.clackpad.local. */
    private fun mlDictResponse(path: String): android.webkit.WebResourceResponse {
        val notFound = {
            android.webkit.WebResourceResponse(
                "text/plain", "utf-8", 404, "Not Found",
                mapOf("Access-Control-Allow-Origin" to "*"),
                java.io.ByteArrayInputStream(ByteArray(0)))
        }
        val parts = path.split('/')
        if (parts.size != 2) return notFound()
        val (lang, file) = parts
        if (lang !in MultiLangDict.ASSET_DIRS) return notFound()
        val mime = when {
            file == "index.json" -> "application/json"
            file.matches(Regex("^s\\d{2}\\.txt$")) -> "text/plain"
            lang == "words" && file.matches(Regex("^[a-z_]{2,5}\\.txt$")) -> "text/plain"
            else -> return notFound()
        }
        return runCatching {
            android.webkit.WebResourceResponse(
                mime, "utf-8", 200, "OK",
                mapOf("Access-Control-Allow-Origin" to "*"),
                assets.open("mldict/$lang/$file"))
        }.getOrElse { notFound() }
    }

    private fun toast(msg: String) =
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()

    // ════════════════════════════════════════════════════════════════════════
    //  Docked WYSIWYG preview (unchanged)
    // ════════════════════════════════════════════════════════════════════════
    /** Collapses/expands the live-preview dock's body (test field + rendered
     *  keyboard) in place, wherever the dock's own chevron or the Advanced-
     *  section toggle triggers it — both just call this. */
    private fun setPreviewCollapsed(v: Boolean) {
        prefs.edit().putBoolean("preview_collapsed", v).apply()
        previewBody?.visibility = if (v) View.GONE else View.VISIBLE
        previewChevron?.text = if (v) "▸" else "▾"
    }

    /** Fallback for when [buildPreviewDock] fails before it can build the real
     *  WebView-backed dock (see FIX-CRASHES F7 at the call site). Matches the
     *  dock's own chrome so it doesn't read as broken — just as a preview that
     *  isn't available right now, with everything else on the screen intact. */
    private fun buildPreviewUnavailableDock(d: Float): View {
        val gap8 = (8 * d).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14*d).toInt(), gap8, (14*d).toInt(), gap8)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#08070D")); setStroke((1*d).toInt(), Color.parseColor("#1C1A28"))
            }
            addView(TextView(this@SettingsActivity).apply {
                text = "LIVE PREVIEW"; textSize = 10f; setTextColor(Color.parseColor("#7A6FB0"))
                letterSpacing = 0.18f; setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, gap8 / 2)
            })
            addView(TextView(this@SettingsActivity).apply {
                text = "Preview unavailable right now — Android's WebView component " +
                    "didn't start (often mid system update). Everything else on this " +
                    "screen still works; the preview will come back once it's ready."
                textSize = 13f; setTextColor(Color.parseColor("#8C89A0")); setLineSpacing(2f, 1f)
            })
        }
    }

    // SetJavaScriptEnabled: the live preview is the bundled keyboard.html (file:///android_asset/, preview=1) behind a
    // no-op-ish PreviewBridge; no remote or user-supplied content is loaded and nothing here reaches the network.
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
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
        val collapsed = prefs.getBoolean("preview_collapsed", false)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "LIVE PREVIEW"; textSize = 10f; setTextColor(Color.parseColor("#7A6FB0"))
            letterSpacing = 0.18f; setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        // Quick collapse/expand — for whenever the preview itself is what's in the
        // way, right where you're looking, no trip to Advanced required.
        val chevron = TextView(this).apply {
            text = if (collapsed) "▸" else "▾"; textSize = 14f; setTextColor(Color.parseColor("#7A6FB0"))
            setPadding((10*d).toInt(), 0, (4*d).toInt(), 0); isClickable = true
            setOnClickListener { setPreviewCollapsed(previewBody?.visibility == View.VISIBLE) }
        }
        previewChevron = chevron
        header.addView(chevron)
        header.setPadding(0, 0, 0, gap8 / 2)
        header.isClickable = true
        header.setOnClickListener { setPreviewCollapsed(previewBody?.visibility == View.VISIBLE) }
        dock.addView(header)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (collapsed) View.GONE else View.VISIBLE
        }
        previewBody = body
        dock.addView(body)
        val testField = EditText(this).apply {
            hint = "Type here to try the keyboard"
            setTextColor(FG); setHintTextColor(Color.parseColor("#666677")); textSize = 15f
            setBackgroundColor(Color.parseColor("#16141F"))
            setPadding((12*d).toInt(), (10*d).toInt(), (12*d).toInt(), (10*d).toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                        InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isFocusable = true; isFocusableInTouchMode = true
            showSoftInputOnFocus = false; maxLines = 2
        }
        body.addView(testField, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).also { it.bottomMargin = gap8 })

        // "Native keyboard" (Advanced) is read once here, same as
        // preview_enabled above — toggling it takes effect the next time this
        // dock is (re)built, matching that row's own "takes effect the next
        // time you tap into a text field" copy for the real IME. Exactly one
        // of [nativePreview]/[preview] ends up non-null. Defaults to on
        // (Wave F) via the shared KbConfig.nativeKeyboardWanted() helper.
        if (KbConfig.nativeKeyboardWanted(prefs)) {
            val nv = NativeKeyboardView(this).apply {
                listener = PreviewNativeListener(testField)
            }
            nativePreview = nv
            nv.applyPrefs(prefs)
            nv.onFieldStart()
            // An enabled extension's `frets` surface shows in the preview with starter words (typing shows real ones).
            if (ExtensionRegistry.surfaceFor("frets") != null) nv.setSuggestions(PREVIEW_FRET_WORDS)
            // Full dock width; the view measures its own height from that width
            // (see NativeKeyboardView.onMeasure) — no previewSizePx() math needed.
            // The board sits in a WRAP_CONTENT frame with the definition sheet over it,
            // exactly as the IME's input view hosts them; the sheet measures to the
            // board's height, so opening it never changes the dock's size.
            val boardFrame = android.widget.FrameLayout(this)
            boardFrame.addView(nv, android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val sheet = NativeDefineSheet(this).apply {
                onFeedback = { type -> PreviewBridge.vibrate(this@SettingsActivity, type) }
                onSynonymTap = { word -> replacePreviewWord(testField, word) }
            }
            previewDefineSheet = sheet
            boardFrame.addView(sheet, android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            nv.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
                val w = r - l
                if (w > 0) {
                    val scale = w.toFloat() / PortraitLayout.KBW
                    sheet.setGeometry(PortraitLayout.KBW, Math.round((b - t) / scale), scale)
                }
            }
            body.addView(boardFrame, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return dock
        }

        val pv = WebView(this).apply {
            settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true
                allowFileAccess = false; allowContentAccess = false   // android_asset (the page itself) is unaffected
                setSupportZoom(false); builtInZoomControls = false; displayZoomControls = false
                loadWithOverviewMode = true; useWideViewPort = true
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            setBackgroundColor(0xFF07060D.toInt())
            addJavascriptInterface(PreviewBridge(this@SettingsActivity, testField, onBootFailure = { stage, detail ->
                // FIX-CRASHES F8 — keyboard.html itself reported a boot/rebuild
                // failure that left NO board on screen (see PreviewBridge's kdoc
                // on this callback). That is precisely the "blank, dark, no
                // placeholder" state the F7 guard below was supposed to catch
                // and couldn't, because this bridge had no way to say so until
                // now. Retire the dead WebView into the same placeholder
                // onRenderProcessGone already uses, so the failure is at least
                // visible instead of silent.
                android.util.Log.w("Clackpad", "Live preview failed to draw a keyboard [$stage]: $detail")
                runCatching { retirePreview(this@apply) }
                    .onFailure { android.util.Log.e("Clackpad", "retirePreview failed after boot failure", it) }
            }) { steps ->
                // Scroll the settings list from the docked trackpad/trackball.
                (contentHolder.parent as? ScrollView)?.smoothScrollBy(0, (steps * 22 * density).toInt())
            }, "AndroidBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    previewReady = true; lastPreviewJson = null; refreshPreview()   // fresh document: force the first apply
                }
                /**
                 * FIX-CRASHES F6 — without this override the inherited
                 * `return false` lets the framework kill the app process when
                 * the shared renderer dies. This app has no android:process
                 * anywhere, so that process is ALSO the IME's: a renderer death
                 * while Settings was open cost the user their keyboard.
                 *
                 * Deliberately does NOT finish() the way GraphActivity/
                 * GameActivity do — losing the preview must not close Settings
                 * out from under someone mid-edit. The preview is replaced with
                 * a one-line placeholder and everything else keeps working.
                 */
                override fun onRenderProcessGone(
                    view: WebView?, detail: android.webkit.RenderProcessGoneDetail?
                ): Boolean {
                    android.util.Log.w("Clackpad",
                        "Renderer gone in SettingsActivity preview; dropping the preview, keeping process alive")
                    runCatching { retirePreview(view) }
                        .onFailure { android.util.Log.e("Clackpad", "retirePreview failed after renderer death", it) }
                    return true
                }
                // FIX-CRASHES F8 — the WebView's own load-level failures (blocked
                // asset, bad scheme, etc.), as distinct from a JS build exception
                // inside a page that DID load (see reportBootFailure above). Never
                // seen in the field before because nothing logged it either.
                override fun onReceivedError(
                    view: WebView, request: android.webkit.WebResourceRequest,
                    error: android.webkit.WebResourceError
                ) {
                    if (request.isForMainFrame) android.util.Log.w("Clackpad",
                        "Live preview main-frame load error: ${error.errorCode} ${error.description} (${request.url})")
                }
                // Same "Full" dictionary asset serving as HorizKeebService: modern WebView
                // blocks file:// fetch of a sibling asset outright.
                override fun shouldInterceptRequest(
                    view: WebView, request: android.webkit.WebResourceRequest
                ): android.webkit.WebResourceResponse? {
                    if (request.url.host == "dict.clackpad.local") {
                        val p = request.url.path ?: ""
                        if (p.startsWith("/defs/")) {
                            val letter = p.removePrefix("/defs/").removeSuffix(".txt")
                            return runCatching { defsShardResponse(letter) }.getOrNull()
                        }
                        // Multilingual dictionary + stroke order, so the live
                        // preview's Dictionary tab behaves like the real keyboard
                        // instead of 404ing every non-English lookup.
                        if (p.startsWith("/ml/")) {
                            return runCatching { mlDictResponse(p.removePrefix("/ml/")) }.getOrNull()
                        }
                        return runCatching { dictFullResponse() }.getOrNull()
                    }
                    return super.shouldInterceptRequest(view, request)
                }
            }
            // FIX-CRASHES F8 — console.error()/console.warn() from keyboard.html
            // (every catch block in the boot/rebuild path logs to console FIRST,
            // before it ever reaches the bridge — see buildPortrait's callers)
            // otherwise vanish into the WebView's own renderer process with no
            // way to see them from here. This is the one channel that survives
            // even a bridge call that itself throws.
            webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onConsoleMessage(msg: android.webkit.ConsoleMessage): Boolean {
                    if (msg.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR ||
                        msg.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.WARNING) {
                        android.util.Log.w("Clackpad",
                            "Live preview console: ${msg.message()} (${msg.sourceId()}:${msg.lineNumber()})")
                    }
                    return true
                }
            }
            loadUrl("file:///android_asset/keyboard.html?mode=port&preview=1")
        }
        preview = pv
        val (pw0, ph0) = previewSizePx()
        body.addView(pv, LinearLayout.LayoutParams(pw0, ph0).apply { gravity = Gravity.CENTER_HORIZONTAL })
        return dock
    }

    /** A synonym tapped in the preview's definition sheet replaces the word the sheet was
     *  opened on while it is still the last word before the caret (same rule as the real
     *  board, [DefineMath.swapPlan]); otherwise it is simply inserted. */
    private fun replacePreviewWord(field: EditText, replacement: String) {
        val sheet = previewDefineSheet
        val caret = field.selectionEnd.coerceIn(0, field.text.length)
        val before = field.text.substring(maxOf(0, caret - 64), caret)
        val plan = DefineMath.swapPlan(before, sheet?.currentWord() ?: "", replacement)
        if (plan != null) {
            val (deleteBack, text) = plan
            field.text.replace(caret - deleteBack, caret, text)
            field.setSelection((caret - deleteBack + text.length).coerceAtMost(field.text.length))
        } else {
            field.text.insert(caret, replacement)
            field.setSelection((caret + replacement.length).coerceAtMost(field.text.length))
        }
        sheet?.close()
    }

    /** Types [NativeKeyboardView]'s intents into the docked preview's test
     *  field — the native-preview analogue of [PreviewBridge], which does the
     *  same job for keyboard.html/WebView. Same philosophy as that class's own
     *  kdoc: real text editing works, everything else (tools panel, gestures,
     *  one-hand mode, ctrl combos…) has no meaningful analogue against a plain
     *  EditText and is a quiet no-op — except the one thing a curious user
     *  might actually go looking for, the function row's tools-panel token,
     *  which gets the same "not in preview" toast style as elsewhere. */
    private inner class PreviewNativeListener(private val field: EditText) : NativeKeyboardListener {
        private fun commit(text: String) {
            val s = field.selectionStart.coerceAtLeast(0)
            val e = field.selectionEnd.coerceAtLeast(0)
            field.text.replace(minOf(s, e), maxOf(s, e), text)
            field.setSelection((minOf(s, e) + text.length).coerceAtMost(field.text.length))
        }
        override fun onChar(ch: String) = commit(ch)
        override fun onBackspace() {
            val s = field.selectionStart; val e = field.selectionEnd
            if (s != e) field.text.delete(minOf(s, e), maxOf(s, e))
            else if (s > 0) field.text.delete(s - 1, s)
        }
        override fun onEnter() = commit("\n")
        override fun onSuggestionPicked(word: String, replacing: String) {
            val s = field.selectionStart.coerceAtLeast(0)
            val start = (s - replacing.length).coerceIn(0, s)
            field.text.replace(start, s, "$word ")
            field.setSelection((start + word.length + 1).coerceAtMost(field.text.length))
        }
        // No suggestion lookup is wired into the live preview (same reasoning as
        // PreviewBridge's clipHistory()/gifList() no-ops) — the strip just stays empty.
        override fun onPrefixChanged(prefix: String) {
            // The strip stays empty in the preview; only an enabled `frets` surface gets words, from the same dictionary.
            val words = if (ExtensionRegistry.surfaceFor("frets") == null) emptyList()
                else if (prefix.isEmpty()) PREVIEW_FRET_WORDS
                else runCatching { NativeSuggest.suggest(this@SettingsActivity, prefix, 5) }.getOrDefault(emptyList())
            nativePreview?.setSuggestions(words)
        }
        // The strip's pinned Define / Similar actions open the same sheet the real board does.
        override fun onDefineRequest(word: String, similar: Boolean) {
            val sheet = previewDefineSheet ?: return
            val glow = runCatching { Color.parseColor(prefs.getString("glow_color", "#8E7BFF")) }
                .getOrDefault(0xFF8E7BFF.toInt())
            sheet.setTheme(SkinTheme(glowColor = glow))
            sheet.open(word, if (similar) NativeDefineSheet.Mode.SIMILAR else NativeDefineSheet.Mode.DEFINE,
                prefs.getString("dict_lang", MultiLangDict.ENGLISH) ?: MultiLangDict.ENGLISH)
        }
        override fun onFeedback(type: String) = PreviewBridge.vibrate(this@SettingsActivity, type)
        override fun onCursorMove(dx: Int, dy: Int) {
            if (dy != 0) {
                (contentHolder.parent as? ScrollView)?.smoothScrollBy(0, (dy * 22 * density).toInt())
                return
            }
            if (dx != 0) field.setSelection((field.selectionStart + dx).coerceIn(0, field.text.length))
        }
        override fun onCursorClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, direction: Int) {}
        override fun onSelectionDragEnd() {}
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onEditHome(selecting: Boolean) { field.setSelection(0) }
        override fun onEditEnd(selecting: Boolean) { field.setSelection(field.text.length) }
        override fun onEditPageUp(selecting: Boolean) {}
        override fun onEditPageDown(selecting: Boolean) {}
        override fun onEditSelectAll() { field.selectAll() }
        override fun onToken(token: String) { toast("Not available in the live preview") }
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
    }

    /** Fit the preview into a bounding box instead of always deriving its height
     *  from the full available width: a tall configured chin used to make the
     *  height-from-width math balloon past the screen itself, squeezing the
     *  settings list down to nothing and pushing the chin off the bottom edge
     *  (it kept its full aspect-correct height even though there was no longer
     *  room for it). Capping height and, when a tall chin needs more than that,
     *  going narrower instead preserves the real aspect ratio - nothing crops. */
    private fun previewSizePx(): Pair<Int, Int> {
        val sidePad = (14 * resources.displayMetrics.density).toInt() * 2
        val maxW = resources.displayMetrics.widthPixels - sidePad
        val maxH = (resources.displayMetrics.heightPixels * 0.42f).toInt()
        val kbh = KbConfig.portraitCanvasHeight(prefs).coerceAtLeast(1.0)
        val scale = minOf(maxW / 1637.0, maxH / kbh)
        val w = (1637.0 * scale).toInt().coerceAtLeast(1)
        val h = (kbh * scale).toInt().coerceAtLeast(120)
        return w to h
    }

    private fun resizePreview() {
        val pv = preview ?: return
        val lp = pv.layoutParams as? LinearLayout.LayoutParams ?: return
        val (w, h) = previewSizePx()
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; pv.layoutParams = lp }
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

    // ── Haptic effect tiles: same idiom as the sound tiles above, but each bar
    // pattern traces that effect's actual pulse shape (a flat spike for Click, a
    // sustained plateau for Heavy, a gentle rise-and-fall for Soft, ...) instead
    // of an arbitrary "loudness" silhouette. ──────────────────────────────────
    private val hapticTiles = HashMap<String, android.widget.FrameLayout>()
    private val hapticCaps = HashMap<String, TextView>()

    private fun hapticGradientColors(value: String): IntArray = when (value) {
        "auto"   -> intArrayOf(0xFF778292.toInt(), 0xFF2A2E38.toInt())
        "click"  -> intArrayOf(0xFF5AA0FF.toInt(), 0xFF1E3A66.toInt())
        "tick"   -> intArrayOf(0xFFA7ADC2.toInt(), 0xFF3A3E4D.toInt())
        "double" -> intArrayOf(0xFFB07CFF.toInt(), 0xFF4A2E7A.toInt())
        "heavy"  -> intArrayOf(0xFFE0A23C.toInt(), 0xFF6A4A12.toInt())
        "soft"   -> intArrayOf(0xFF8FB3A0.toInt(), 0xFF31403A.toInt())
        else     -> intArrayOf(0xFF6E7787.toInt(), 0xFF2A2E38.toInt())
    }
    private fun hapticWavePattern(value: String): IntArray = when (value) {
        "auto"   -> intArrayOf(46, 46, 46, 46, 46, 46, 46)   // plain, even pulse
        "click"  -> intArrayOf(16, 16, 20, 96, 20, 16, 16)   // one sharp, tall spike
        "tick"   -> intArrayOf(16, 16, 18, 52, 18, 16, 16)   // one short, quick spike
        "double" -> intArrayOf(16, 78, 20, 16, 20, 78, 16)   // two spikes, a gap between
        "heavy"  -> intArrayOf(64, 82, 90, 90, 90, 82, 64)   // wide, sustained plateau
        "soft"   -> intArrayOf(18, 32, 46, 56, 46, 32, 18)   // gentle rise and fall
        else     -> intArrayOf(30, 62, 46, 40, 34, 30, 26)
    }

    private fun hapticTile(value: String, label: String, d: Float): View {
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
        frame.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, hapticGradientColors(value))
                .apply { cornerRadius = 16*d }
            layoutParams = android.widget.FrameLayout.LayoutParams(side, side)
        })
        frame.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
            val maxH = 46f * d
            hapticWavePattern(value).forEach { h ->
                addView(View(this@SettingsActivity).apply {
                    background = GradientDrawable().apply { cornerRadius = 3*d; setColor(0xC8FFFFFF.toInt()) }
                    layoutParams = LinearLayout.LayoutParams((5*d).toInt(), (maxH*h/100f).toInt())
                        .apply { rightMargin = (4*d).toInt() }
                })
            }
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, (46*d).toInt(), Gravity.CENTER)
        })
        // selected-border overlay (styled in styleHapticTile)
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
            prefs.edit().putString("haptic_effect", value).apply()
            refreshHapticTiles(); playSelectedHaptic()
        }
        hapticTiles[value] = frame; hapticCaps[value] = cap
        styleHapticTile(value, (prefs.getString("haptic_effect", "auto") ?: "auto") == value, d)
        return outer
    }

    private fun styleHapticTile(value: String, selected: Boolean, d: Float) {
        val frame = hapticTiles[value] ?: return
        val border = frame.getChildAt(frame.childCount - 1)
        border.background = GradientDrawable().apply {
            cornerRadius = 16*d; setColor(Color.TRANSPARENT)
            setStroke(((if (selected) 3f else 1f)*d).toInt(),
                if (selected) ACCENT else Color.parseColor("#2A2738"))
        }
        frame.alpha = if (selected) 1f else 0.55f
        hapticCaps[value]?.setTextColor(if (selected) ACCENT else SUB)
    }

    private fun refreshHapticTiles() {
        val cur = prefs.getString("haptic_effect", "auto") ?: "auto"
        val d = resources.displayMetrics.density
        hapticTiles.keys.forEach { value -> styleHapticTile(value, value == cur, d) }
    }

    private fun buildHapticTiles(d: Float): View {
        hapticTiles.clear(); hapticCaps.clear()
        val tiles = listOf("auto" to "Auto", "click" to "Click", "tick" to "Tick",
            "double" to "Double", "heavy" to "Heavy", "soft" to "Soft")
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (-22*d).toInt(); marginEnd = (-22*d).toInt() }
        }
        val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL
            setPadding((22*d).toInt(), (10*d).toInt(), (22*d).toInt(), (4*d).toInt()) }
        tiles.forEach { (value, label) -> rowv.addView(hapticTile(value, label, d)) }
        scroller.addView(rowv)
        return scroller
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
        // ▶ preview - hidden for Silent, and for Custom until a clip is loaded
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
            if (value == "custom" && !proGate("Custom key sounds")) return@setOnClickListener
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

    /**
     * FIX-CRASHES F6 — tear the live preview out of the layout and put a plain
     * label in its place. Used by the renderer-gone path, where the WebView is
     * already dead and re-loading it would just spin the renderer up again into
     * whatever killed it. Never throws.
     */
    private fun retirePreview(view: WebView?) {
        val pv = (view as? WebView) ?: preview ?: return
        val parent = pv.parent as? ViewGroup
        val idx = parent?.indexOfChild(pv) ?: -1
        runCatching { parent?.removeView(pv) }
            .onFailure { android.util.Log.w("Clackpad", "dead preview detach failed", it) }
        runCatching { pv.destroy() }
            .onFailure { android.util.Log.w("Clackpad", "dead preview destroy() failed", it) }
        if (pv === preview) { preview = null; previewReady = false; lastPreviewJson = null }
        if (parent != null && idx >= 0) {
            runCatching {
                parent.addView(TextView(this).apply {
                    text = "Preview unavailable"
                    setTextColor(Color.parseColor("#666677")); textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(0, (16 * density).toInt(), 0, (16 * density).toInt())
                }, idx)
            }.onFailure { android.util.Log.w("Clackpad", "preview placeholder insert failed", it) }
        }
    }

    override fun onDestroy() {
        preview?.let { runCatching { it.destroy() } }
        preview = null
        nativePreview = null
        previewDefineSheet = null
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
        // Every settings-change path funnels through here (notifyChanged/
        // forcePreviewRefresh -> refreshRunnable -> refreshPreview) — the one
        // choke point task A's "re-apply prefs live" hooks into. Re-laying-out
        // is cheap enough (no IPC, no JSON, no rebuild-the-whole-DOM cost the
        // WebView path pays) to just do it unconditionally rather than
        // threading a second lastPreviewJson-style diff through this.
        nativePreview?.applyPrefs(prefs)
        val pv = preview ?: return
        if (!previewReady) return
        resizePreview()
        // The magnified chin sticker editor only belongs on the Appearance screen
        // (where you arrange stickers). Elsewhere it would sit stuck over the preview
        // with no way to dismiss it, so gate it on the current section.
        val stickerEdit = currentSection == "appearance"
        val json = KbConfig.buildPreviewJson(prefs, AiEngine.isSupported(this), stickerEdit)
        if (json == lastPreviewJson) return   // config unchanged: skip the costly rebuild
        lastPreviewJson = json
        // try/catch so a mid-rebuild JS error can't leave the page in a state
        // where this and every later apply silently no-ops (stale preview).
        pv.evaluateJavascript(
            "try{typeof applyConfig==='function' && applyConfig($json)}catch(e){}", null)
    }
}
